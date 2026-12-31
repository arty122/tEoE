package com.teoe.map.blocks;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.storage.AtomicFiles;
import com.teoe.map.storage.IoExecutor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.jetbrains.annotations.Nullable;

/**
 * I blocchi mappati di una dimensione (WP-127, Java puro): tile {@code B0..B6} in {@code <dimFolder>/blocks/}. {@code B0}
 * è il dato; {@code B1..B6} si aggiornano con lui e si ricostruiscono dai figli se il loro file manca.
 * <p>
 * <b>Scritture</b> ({@link #putChunk}, {@link #putFirstRow}, {@link #remove}, {@link #clear}): da qualsiasi thread, senza
 * attendere; si accodano sul thread di IO e lì si eseguono in ordine, quindi una cattura accodata prima di
 * un'eliminazione non fa ricomparire i blocchi. Dopo {@link #closeAsync()} si ignorano.
 * <p>
 * <b>Letture:</b> {@link #hasTile} da qualsiasi thread, senza IO; {@link #loadTile} sul thread di IO, dopo le scritture
 * accodate prima. I tile in RAM (al più {@value #MAX_TILES}, più quelli di un'operazione in corso) li tocca solo il
 * thread di IO; un tile modificato si scrive al {@link #flush()} o quando esce dalla RAM.
 */
public final class BlockStore implements BlockTiles {
	private static final Logger LOG = LoggerFactory.getLogger("teoe_map/blocks");
	/** Nome della cartella dentro quella della dimensione. */
	public static final String FOLDER = "blocks";
	/** Tile in RAM: 64 KB l'uno. */
	static final int MAX_TILES = 64;
	private static final int CHUNK = 16;

	private final DimKey dim;
	private final Path dir;
	private final IoExecutor io;
	private final List<Consumer<BlockTile.Key>> listeners = new CopyOnWriteArrayList<>();
	private volatile boolean closed;

	/**
	 * Per livello, i tile non vuoti: i B0 su disco o in RAM e tutti i loro antenati. Lo cambia il thread di IO; si legge
	 * da tutti. Protetto da se stesso.
	 */
	private final List<Set<BlockTile.Key>> index = IntStream.range(0, BlockTile.LEVELS)
			.<Set<BlockTile.Key>>mapToObj(level -> new HashSet<>()).toList();

	// --- solo thread di IO ---
	private final LinkedHashMap<BlockTile.Key, Tile> tiles = new LinkedHashMap<>(64, 0.75f, true);
	/** I tile cambiati dall'operazione in corso, da notificare alla fine. */
	private final Set<BlockTile.Key> touched = new LinkedHashSet<>();
	/** I tile B0 illeggibili trovati dall'operazione in corso: i livelli sopra vanno ricalcolati. */
	private final ArrayDeque<BlockTile.Key> corrupt = new ArrayDeque<>();

	/** @param dimDir la cartella della dimensione ({@code <worldId>/<dimFolder>}) */
	public BlockStore(Path dimDir, DimKey dim, IoExecutor io) {
		this.dim = dim;
		this.dir = dimDir.resolve(FOLDER);
		this.io = io;
		submit(this::readIndex);
	}

	public DimKey dim() {
		return dim;
	}

	// ------------------------------------------------------------------ scritture

	/**
	 * Un chunk catturato: 256 pixel per righe ({@link BlockCapture#capture}). L'array passa allo store.
	 *
	 * @param northKnown {@code false} se il chunk a nord non era caricato: nella prima riga, dove il colore di base è lo
	 *                   stesso, resta l'ombra già salvata
	 */
	public void putChunk(int cx, int cz, byte[] pixels, boolean northKnown) {
		if (pixels.length != CHUNK * CHUNK) {
			throw new IllegalArgumentException("Chunk di " + pixels.length + " pixel");
		}
		write(() -> put(cx, cz, pixels, CHUNK, northKnown));
	}

	/** La prima riga (16 pixel) di un chunk già catturato, col chunk a nord noto; se non è mai stato catturato, nulla. */
	public void putFirstRow(int cx, int cz, byte[] pixels) {
		if (pixels.length != CHUNK) {
			throw new IllegalArgumentException("Riga di " + pixels.length + " pixel");
		}
		write(() -> {
			BlockTile.Key key = BlockTile.Key.ofChunk(0, cx, cz);
			if (hasTile(key) && acquire(key).pixels[offset(cx, cz)] != MapShade.NOT_CAPTURED) {
				put(cx, cz, pixels, 1, true);
			}
		});
	}

	/**
	 * Toglie i blocchi dei chunk di {@code shape} che nessuna delle forme {@code kept} copre, e scrive subito i tile
	 * cambiati.
	 */
	public CompletableFuture<Void> remove(ChunkShape shape, List<ChunkShape> kept) {
		List<ChunkShape> others = List.copyOf(kept);
		return write(() -> {
			for (BlockTile.Key key : indexed()) {
				ChunkRect area = chunksOf(key);
				if (shape.bounds().intersects(area)) {
					removeFrom(key, area, shape, others.stream().filter(s -> s.bounds().intersects(area)).toList());
					trim();
				}
			}
			writeDirty();
		});
	}

	/** Toglie tutto ({@code /teoemap wipe}): RAM e file. Lo store resta aperto, con i suoi listener. */
	public CompletableFuture<Void> clear() {
		return write(() -> {
			for (BlockTile.Key key : indexed()) {
				touchChain(key);
			}
			tiles.clear();
			synchronized (index) {
				index.forEach(Set::clear);
			}
			AtomicFiles.deleteRecursively(dir);
		});
	}

	/** Scrive i tile cambiati, dai B0 in su. Non attende; il future fallisce se un file non si scrive (si riprova). */
	public CompletableFuture<Void> flush() {
		return write(this::writeDirty);
	}

	/** Ultimo flush, poi le scritture si ignorano. Non attende. Idempotente. */
	public synchronized CompletableFuture<Void> closeAsync() {
		if (closed) {
			return io.drain();
		}
		CompletableFuture<Void> done = write(() -> {
			writeDirty();
			tiles.clear();
		});
		closed = true;
		return done;
	}

	// ------------------------------------------------------------------ letture

	/**
	 * {@code true} se il tile ha almeno un pixel catturato. Da qualsiasi thread, senza IO. Prima che la cartella sia stata
	 * letta conosce solo i tile di questa sessione; alla fine della lettura i listener ricevono tutti quelli trovati.
	 */
	@Override
	public boolean hasTile(BlockTile.Key key) {
		synchronized (index) {
			return index.get(key.level()).contains(key);
		}
	}

	/**
	 * Una fotografia del tile, tutta a {@code 0} se non ha nulla. Si completa sul thread di IO (subito, se è il thread
	 * chiamante) e vede le scritture accodate prima.
	 */
	@Override
	public CompletableFuture<BlockTile> loadTile(BlockTile.Key key) {
		return submit(() -> new BlockTile(key, acquire(key).pixels.clone()));
	}

	/**
	 * Come {@link #loadTile}, sul thread di IO. Scorre i tile B0 esistenti, non i chunk dell'area, e si ferma al primo
	 * chunk trovato; legge solo i tile con un chunk dell'area non nascosto.
	 */
	@Override
	public CompletableFuture<Boolean> anyCaptured(ChunkShape shape, HiddenMask hidden) {
		return submit(() -> {
			for (BlockTile.Key key : indexed()) {
				ChunkRect area = chunksOf(key);
				if (shape.bounds().intersects(area) && anyCaptured(key, area, shape, hidden)) {
					return true;
				}
				trim();
			}
			return false;
		});
	}

	/**
	 * Avvisa dei tile cambiati, di ogni livello, dopo che {@link #loadTile} vede già i dati nuovi. Il listener gira sul
	 * thread di IO: dev'essere veloce e thread-safe e non aspettare lo store; chiamare {@link #loadTile} va bene. Un tile
	 * senza pixel cambiati non si notifica.
	 */
	public void addListener(Consumer<BlockTile.Key> listener) {
		listeners.add(listener);
	}

	/** Chunk mappati, tile B0 e byte di tutti i file dei blocchi. Legge ogni tile B0: per {@code /teoemap stats}. */
	public CompletableFuture<Stats> stats() {
		return submit(() -> {
			long chunks = 0;
			List<BlockTile.Key> keys = indexed();
			for (BlockTile.Key key : keys) {
				chunks += captured(key);
				trim();
			}
			long bytes = 0;
			for (int level = 0; level < BlockTile.LEVELS; level++) {
				for (Path f : files(level)) {
					bytes += Files.size(f);
				}
			}
			return new Stats(chunks, keys.size(), bytes);
		});
	}

	/** I tile B0 non vuoti (WP-157), dopo la lettura della cartella e le scritture accodate prima. */
	public CompletableFuture<List<BlockTile.Key>> tilesB0() {
		return submit(this::indexed);
	}

	/** Quanti chunk mappati ha il tile B0 (WP-157): un task per tile, per non occupare a lungo il thread di IO. */
	public CompletableFuture<Integer> capturedChunks(BlockTile.Key key) {
		if (key.level() != 0) {
			throw new IllegalArgumentException("Non è un tile B0: " + key);
		}
		return submit(() -> hasTile(key) ? captured(key) : 0);
	}

	/** I tile B0 con modifiche che il loro file non ha ancora (WP-157), dopo le scritture accodate prima. */
	public CompletableFuture<Set<BlockTile.Key>> unsavedB0() {
		return submit(() -> {
			Set<BlockTile.Key> out = new HashSet<>();
			for (Tile t : tiles.values()) {
				if (t.dirty && t.key.level() == 0) {
					out.add(t.key);
				}
			}
			return out;
		});
	}

	/** La cartella dei file dei tile B0 (WP-157). */
	public Path dirB0() {
		return BlockTileFormat.levelDir(dir, 0);
	}

	/** Il file di un tile, che può non esserci (WP-157). */
	public Path file(BlockTile.Key key) {
		return BlockTileFormat.path(dir, key);
	}

	/**
	 * Quanti chunk mappati ha il <b>file</b> di un tile B0 (WP-157), senza passare dalla RAM né dal thread di IO; 0 se
	 * manca. Mai su main o render thread.
	 *
	 * @throws IOException se il file è illeggibile o non valido; resta dov'è
	 */
	public int capturedInFile(BlockTile.Key key) throws IOException {
		byte[] pixels = BlockTileFormat.read(dir, key);
		return pixels == null ? 0 : captured(pixels);
	}

	/** Thread di IO: i chunk mappati di un tile B0. */
	private int captured(BlockTile.Key key) {
		return captured(acquire(key).pixels);
	}

	private static int captured(byte[] pixels) {
		int chunks = 0;
		for (int i = 0; i < CHUNK * CHUNK; i++) {
			if (pixels[offset(i & 15, i >> 4)] != MapShade.NOT_CAPTURED) {
				chunks++;
			}
		}
		return chunks;
	}

	/** I conteggi di {@link #stats()}. */
	public record Stats(long chunks, int tiles, long bytes) {
	}

	// ------------------------------------------------------------------ thread di IO

	private static final class Tile {
		final BlockTile.Key key;
		final byte[] pixels;
		boolean dirty;

		Tile(BlockTile.Key key, byte[] pixels) {
			this.key = key;
			this.pixels = pixels;
		}
	}

	private CompletableFuture<Void> write(IoExecutor.IoTask op) {
		if (closed) {
			return CompletableFuture.completedFuture(null);
		}
		return submit(() -> {
			op.run();
			return null;
		});
	}

	private <T> CompletableFuture<T> submit(Callable<T> op) {
		Callable<T> whole = () -> {
			try {
				return op.call();
			} finally {
				finish();
			}
		};
		if (io.isIoThread()) {
			try {
				return CompletableFuture.completedFuture(whole.call());
			} catch (Exception e) {
				return CompletableFuture.failedFuture(e);
			}
		}
		return io.submit(whole);
	}

	/** Fine di ogni operazione: livelli sopra i tile illeggibili, RAM nei limiti, notifiche. */
	private void finish() {
		for (BlockTile.Key key; (key = corrupt.poll()) != null; ) {
			Tile t = acquire(key);
			propagate(t, 0, 0, BlockTile.SIZE, BlockTile.SIZE);
			touched.add(key);
			dropIfEmpty(t);
		}
		trim();
		if (touched.isEmpty()) {
			return;
		}
		List<BlockTile.Key> changed = List.copyOf(touched);
		touched.clear(); // prima delle notifiche: un listener può chiamare loadTile, che passa di qui
		for (Consumer<BlockTile.Key> listener : listeners) {
			for (BlockTile.Key key : changed) {
				try {
					listener.accept(key);
				} catch (RuntimeException e) {
					LOG.error("Errore in un listener dei blocchi di {}", dim.id(), e);
				}
			}
		}
	}

	private Void readIndex() {
		for (Path f : files(0)) {
			BlockTile.Key key = keyOf(f);
			if (key != null) {
				addToIndex(key);
				touchChain(key);
			}
		}
		return null;
	}

	/** Da notificare: un tile B0 e i suoi genitori. */
	private void touchChain(BlockTile.Key key) {
		touched.add(key);
		while (key.level() < BlockTile.LEVELS - 1) {
			key = key.parent();
			touched.add(key);
		}
	}

	/** I file {@code .bin} di un livello; vuoto se la cartella manca o non si legge. */
	private List<Path> files(int level) {
		Path levelDir = BlockTileFormat.levelDir(dir, level);
		List<Path> out = new ArrayList<>();
		if (Files.isDirectory(levelDir)) {
			try (DirectoryStream<Path> stream = Files.newDirectoryStream(levelDir, "*.bin")) {
				stream.forEach(out::add);
			} catch (IOException | DirectoryIteratorException e) {
				LOG.warn("Cartella dei blocchi {} non letta", levelDir, e);
			}
		}
		return out;
	}

	private static BlockTile.@Nullable Key keyOf(Path file) {
		String[] parts = file.getFileName().toString().split("\\.");
		try {
			return parts.length == 3 ? new BlockTile.Key(0, Integer.parseInt(parts[0]), Integer.parseInt(parts[1])) : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private List<BlockTile.Key> indexed() {
		synchronized (index) {
			return List.copyOf(index.get(0));
		}
	}

	/** Un tile B0 non più vuoto, con i suoi antenati. */
	private void addToIndex(BlockTile.Key key) {
		synchronized (index) {
			while (index.get(key.level()).add(key) && key.level() < BlockTile.LEVELS - 1) {
				key = key.parent(); // se c'era già, ci sono anche gli antenati
			}
		}
	}

	/** Un tile B0 vuoto, con gli antenati rimasti senza figli. */
	private void removeFromIndex(BlockTile.Key key) {
		synchronized (index) {
			index.get(0).remove(key);
			while (key.level() < BlockTile.LEVELS - 1) {
				key = key.parent();
				Set<BlockTile.Key> children = index.get(key.level() - 1);
				for (int i = 0; i < 4; i++) {
					if (children.contains(key.child(i))) {
						return;
					}
				}
				index.get(key.level()).remove(key);
			}
		}
	}

	/** Il primo pixel del chunk nel suo tile B0. */
	private static int offset(int cx, int cz) {
		return (cz & 15) << (BlockTile.SHIFT + 4) | (cx & 15) << 4;
	}

	/**
	 * Il tile, dalla RAM, dal disco o (B1..B6 senza file) dai figli. Può togliere altri tile dalla RAM: chi ne modifica uno
	 * lo segna con {@link #changed} prima di chiedere il successivo.
	 */
	private Tile acquire(BlockTile.Key key) {
		Tile t = tiles.get(key);
		if (t != null) {
			return t;
		}
		byte[] pixels = null;
		boolean exists = hasTile(key);
		if (exists) {
			pixels = readQuietly(key);
		}
		t = new Tile(key, pixels != null ? pixels : new byte[BlockTile.BYTES]);
		if (exists && pixels == null) {
			if (key.level() == 0) {
				corrupt.add(key); // resta nell'indice fino a finish: i livelli sopra devono ancora leggersi dal disco
			} else {
				for (int i = 0; i < 4; i++) {
					BlockTile.Key child = key.child(i);
					if (hasTile(child)) {
						BlockTile.aggregate(child, acquire(child).pixels, t.pixels, 0, 0, BlockTile.SIZE, BlockTile.SIZE);
						trim(); // un B6 senza nessun livello sotto passerebbe da 4096 B0
					}
				}
				changed(t);
			}
		}
		tiles.put(key, t); // dopo i figli: trim non deve toglierlo mentre si riempie
		return t;
	}

	/** I pixel su disco; {@code null} se il file manca o è illeggibile (allora diventa {@code .corrupt}). */
	private byte @Nullable [] readQuietly(BlockTile.Key key) {
		try {
			return BlockTileFormat.read(dir, key);
		} catch (IOException e) {
			Path file = BlockTileFormat.path(dir, key);
			LOG.warn("Tile dei blocchi {} di {} illeggibile ({}): il file diventa .corrupt", key, dim.id(), e.getMessage());
			try {
				Files.move(file, file.resolveSibling(file.getFileName() + ".corrupt"), StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException moveError) {
				LOG.warn("Impossibile rinominare {}", file, moveError);
			}
			return null;
		}
	}

	private void put(int cx, int cz, byte[] pixels, int rows, boolean northKnown) {
		Tile t = acquire(BlockTile.Key.ofChunk(0, cx, cz));
		int base = offset(cx, cz);
		boolean changed = false;
		for (int z = 0; z < rows; z++) {
			for (int x = 0; x < CHUNK; x++) {
				int i = base + (z << BlockTile.SHIFT) + x;
				byte old = t.pixels[i];
				byte now = pixels[z * CHUNK + x];
				if (old == now || z == 0 && !northKnown && keepsShade(old, now)) {
					continue;
				}
				t.pixels[i] = now;
				changed = true;
			}
		}
		if (changed) {
			addToIndex(t.key);
			changed(t);
			propagate(t, base & BlockTile.MASK, base >> BlockTile.SHIFT, CHUNK, rows);
		}
	}

	/** Bordo nord senza vicino: stesso colore di base già salvato. L'ombra dell'acqua non guarda il nord: vale la nuova. */
	private static boolean keepsShade(byte old, byte now) {
		return old != MapShade.NOT_CAPTURED && MapShade.colorId(old) == MapShade.colorId(now)
				&& MapShade.colorId(now) != MapShade.WATER;
	}

	/** I chunk di un tile B0. */
	private static ChunkRect chunksOf(BlockTile.Key key) {
		int x = key.x() * CHUNK;
		int z = key.z() * CHUNK;
		return new ChunkRect(x, z, x + CHUNK - 1, z + CHUNK - 1);
	}

	private boolean anyCaptured(BlockTile.Key key, ChunkRect area, ChunkShape shape, HiddenMask hidden) {
		long[] hiddenBits = hidden.maskCells(dim, 0, area.minX(), area.minZ(), CHUNK, CHUNK);
		byte[] pixels = null;
		for (int cz = Math.max(area.minZ(), shape.bounds().minZ()); cz <= Math.min(area.maxZ(), shape.bounds().maxZ()); cz++) {
			int[] spans = shape.spans(cz);
			for (int s = 0; s < spans.length; s += 2) {
				for (int cx = Math.max(area.minX(), spans[s]); cx <= Math.min(area.maxX(), spans[s + 1]); cx++) {
					if (HiddenMask.isHidden(hiddenBits, (cz & 15) << 4 | cx & 15)) {
						continue;
					}
					if (pixels == null) {
						pixels = acquire(key).pixels;
					}
					if (pixels[offset(cx, cz)] != MapShade.NOT_CAPTURED) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private void removeFrom(BlockTile.Key key, ChunkRect area, ChunkShape shape, List<ChunkShape> kept) {
		Tile t = null;
		boolean changed = false;
		for (int cz = Math.max(area.minZ(), shape.bounds().minZ()); cz <= Math.min(area.maxZ(), shape.bounds().maxZ()); cz++) {
			int[] spans = shape.spans(cz);
			for (int s = 0; s < spans.length; s += 2) {
				for (int cx = Math.max(area.minX(), spans[s]); cx <= Math.min(area.maxX(), spans[s + 1]); cx++) {
					if (covered(kept, cx, cz)) {
						continue;
					}
					if (t == null) {
						t = acquire(key);
					}
					int base = offset(cx, cz);
					if (t.pixels[base] == MapShade.NOT_CAPTURED) {
						continue;
					}
					for (int z = 0; z < CHUNK; z++) {
						int from = base + (z << BlockTile.SHIFT);
						Arrays.fill(t.pixels, from, from + CHUNK, MapShade.NOT_CAPTURED);
					}
					changed = true;
				}
			}
		}
		if (changed) {
			changed(t);
			// Prima di togliere il tile dall'indice: i livelli sopra devono ancora leggersi dal disco.
			propagate(t, 0, 0, BlockTile.SIZE, BlockTile.SIZE);
			dropIfEmpty(t);
		}
	}

	private void dropIfEmpty(Tile t) {
		if (isEmpty(t.pixels)) {
			removeFromIndex(t.key);
		}
	}

	private static boolean covered(List<ChunkShape> shapes, int cx, int cz) {
		for (ChunkShape s : shapes) {
			if (s.contains(cx, cz)) {
				return true;
			}
		}
		return false;
	}

	private void changed(Tile t) {
		t.dirty = true;
		touched.add(t.key);
	}

	/** Riporta nei livelli sopra il rettangolo cambiato di {@code t}. */
	private void propagate(Tile t, int x, int z, int w, int h) {
		while (t.key.level() < BlockTile.LEVELS - 1) {
			Tile parent = acquire(t.key.parent());
			if (BlockTile.aggregate(t.key, t.pixels, parent.pixels, x, z, w, h)) {
				changed(parent);
			}
			int x1 = (x + w - 1) >> 1;
			int z1 = (z + h - 1) >> 1;
			x >>= 1;
			z >>= 1;
			w = x1 - x + 1;
			h = z1 - z + 1;
			x += (t.key.x() & 1) << (BlockTile.SHIFT - 1);
			z += (t.key.z() & 1) << (BlockTile.SHIFT - 1);
			t = parent;
		}
	}

	private static boolean isEmpty(byte[] pixels) {
		for (byte p : pixels) {
			if (p != MapShade.NOT_CAPTURED) {
				return false;
			}
		}
		return true;
	}

	private void writeDirty() throws IOException {
		List<Tile> dirty = new ArrayList<>();
		for (Tile t : tiles.values()) {
			if (t.dirty) {
				dirty.add(t);
			}
		}
		dirty.sort(Comparator.comparingInt(t -> t.key.level()));
		IOException failure = null;
		for (Tile t : dirty) {
			try {
				write(t);
			} catch (IOException e) {
				LOG.warn("Tile dei blocchi {} di {} non scritto: si riprova al prossimo flush", t.key, dim.id(), e);
				failure = e;
			}
		}
		if (failure != null) {
			throw failure;
		}
	}

	private void write(Tile t) throws IOException {
		if (isEmpty(t.pixels)) {
			Files.deleteIfExists(BlockTileFormat.path(dir, t.key));
		} else {
			BlockTileFormat.write(dir, t.key, t.pixels);
		}
		t.dirty = false;
	}

	/** Toglie dalla RAM i tile usati meno di recente, scrivendoli se serve; uno che non si scrive resta. */
	private void trim() {
		for (Iterator<Tile> it = tiles.values().iterator(); tiles.size() > MAX_TILES && it.hasNext(); ) {
			Tile t = it.next();
			if (t.dirty) {
				try {
					write(t);
				} catch (IOException e) {
					LOG.warn("Tile dei blocchi {} di {} non scritto: resta in RAM", t.key, dim.id(), e);
					continue;
				}
			}
			it.remove();
		}
	}
}
