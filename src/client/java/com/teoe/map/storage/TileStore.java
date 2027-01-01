package com.teoe.map.storage;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.lod.LodPyramid;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Implementazione di {@link DimensionStore} (vedi lì il contratto).
 *
 * <h2>Modello</h2>
 * I tile in RAM ("pagine di scrittura") stanno in una mappa LRU. Un tile è:
 * <ul>
 *   <li><b>in caricamento</b> ({@code loading}): creato vuoto in gioco, con la lettura del file accodata sul thread di
 *       IO; contiene solo le scritture arrivate nel frattempo (overlay). Al termine della lettura si fa il merge;</li>
 *   <li><b>dirty</b>: ha modifiche non ancora scritte;</li>
 *   <li><b>in scrittura</b> ({@code writesInFlight > 0}): uno snapshot è in coda per la scrittura.</li>
 * </ul>
 * Solo i tile pronti, puliti e senza scritture in corso vengono rilasciati dall'LRU. Siccome il thread di IO è FIFO,
 * una lettura accodata dopo la scrittura dello stesso file ne vede il risultato.
 *
 * <h2>Invariante della piramide</h2>
 * Per ogni tile in RAM, ogni bit di una cella di livello L è presente anche nelle celle antenate (in RAM o su disco).
 * Per questo una nuova classificazione si ferma al primo livello in cui il bit c'è già.
 * <p>
 * Le operazioni che possono togliere bit (upgrade tardivo, override nel merge di L0) ricalcolano la catena solo su
 * tile pronti: l'OR del merge non saprebbe togliere un bit. Per questo un upgrade la cui catena non è tutta pronta
 * in RAM viene completato sul thread di IO, dove i tile mancanti si leggono in modo sincrono.
 * <p>
 * Tutto lo stato è protetto da {@link #lock}. Le letture dei file avvengono fuori dal lock, tranne nei casi rari
 * (thread di IO che deve completare un caricamento in sospeso, oppure {@link StorageOptions#syncLoads()}).
 */
final class TileStore implements DimensionStore {
	private static final Logger LOG = LoggerFactory.getLogger("teoe_map/storage");
	private static final int LEVELS = Lod.MAX_LEVEL + 1;
	private static final int NEW_ID = CellState.NEW.id();
	private static final int SOFT_OLD_ID = CellState.SOFT_OLD.id();
	/** Upgrade a NEW: da ogni stato non vuoto tranne NEW (anche gli id riservati, come in V1). */
	private static final int LATE_NEW_FROM = 0xFFFF & ~(1 | 1 << NEW_ID);
	/** Upgrade a SOFT_OLD (WP-26): solo da OLD. */
	private static final int SOFT_OLD_FROM = 1 << CellState.OLD.id();
	private static final TileChangeListener[] NO_LISTENERS = new TileChangeListener[0];

	private final DimKey dim;
	private final Path dir;
	private final IoExecutor io;
	private final StorageOptions options;
	private final Object lock = new Object();

	// --- protetti da lock ---
	private final LinkedHashMap<TileKey, Tile> tiles = new LinkedHashMap<>(64, 0.75f, true);
	/** Ultimo tile usato per livello: i report sono spazialmente coerenti, si evita la mappa quasi sempre. */
	private final Tile[] last = new Tile[LEVELS];
	private final Tile[] chain = new Tile[LEVELS];
	private final RegionIndex index = new RegionIndex();
	private boolean indexDirty;
	private final LongHashSet upgradeable = new LongHashSet();
	/** È stato creato un tile dall'ultimo {@link #trim()}. */
	private boolean grown;
	private CompletableFuture<Void> closeFuture;

	private volatile TileChangeListener[] listeners = NO_LISTENERS;

	TileStore(Path dir, DimKey dim, IoExecutor io, StorageOptions options) {
		this.dim = dim;
		this.dir = dir;
		this.io = io;
		this.options = options;
		if (options.syncLoads()) {
			loadIndex();
		} else {
			io.run(this::loadIndex);
		}
	}

	@Override
	public DimKey dim() {
		return dim;
	}

	Path directory() {
		return dir;
	}

	// ------------------------------------------------------------------ report

	@Override
	public boolean reportInitial(int cx, int cz, CellState s) {
		if (s == CellState.EMPTY) {
			throw new IllegalArgumentException("reportInitial con EMPTY");
		}
		synchronized (lock) {
			checkOpen();
			Tile t0 = acquire(0, cx, cz);
			if (t0.loading && io.isIoThread()) {
				// WP-98: dal thread di IO (fill, import) un tile creato in gioco e ancora in caricamento si unisce
				// subito al disco, così il risultato dice se la cella c'era già (non solo l'overlay in RAM)
				ensureReady(t0);
			}
			int cell = Lod.cellIndex(0, cx, cz);
			if (LodPyramid.stateId(t0.data, cell) != 0) {
				return false;
			}
			LodPyramid.setStateId(t0.data, cell, s.id());
			changed(t0);
			upgradeable.add(LongHashSet.pack(cx, cz));
			int bit = s.bit();
			for (int l = 1; l < LEVELS; l++) {
				Tile t = acquire(l, cx, cz);
				int i = Lod.cellIndex(l, cx, cz);
				int m = t.data[i];
				if ((m & bit) != 0) {
					break; // invariante: gli antenati hanno già il bit
				}
				t.data[i] = (byte) (m | bit);
				changed(t);
			}
			if (grown) { // trim scorre la mappa: solo quando è nato un tile, non a ogni report
				trim();
			}
			return true;
		}
	}

	@Override
	public boolean reportLateNew(int cx, int cz) {
		return reportUpgrade(cx, cz, LATE_NEW_FROM, NEW_ID, true);
	}

	@Override
	public boolean reportSoftOld(int cx, int cz) {
		return reportUpgrade(cx, cz, SOFT_OLD_FROM, SOFT_OLD_ID, true);
	}

	@Override
	public boolean reportRemoteSoftOld(int cx, int cz) {
		// WP-114: SOFT_OLD da un'altra istanza, senza il controllo di upgradeable (GUIDE §5.2)
		return reportUpgrade(cx, cz, SOFT_OLD_FROM, SOFT_OLD_ID, false);
	}

	/**
	 * Upgrade di una cella verso lo stato {@code toId}, se il suo stato attuale è in {@code fromIds} (bitmask sugli id
	 * 0..15) e, con {@code needUpgradeable}, se la posizione è upgradeable. Se la catena non è tutta pronta in RAM si
	 * completa sul thread di IO: subito se è il thread chiamante (WP-114, merge remoto), altrimenti accodata.
	 */
	private boolean reportUpgrade(int cx, int cz, int fromIds, int toId, boolean needUpgradeable) {
		long pos = LongHashSet.pack(cx, cz);
		synchronized (lock) {
			checkOpen();
			if (needUpgradeable && !upgradeable.contains(pos)) {
				return false;
			}
			boolean ready = true;
			for (int l = 0; l < LEVELS && ready; l++) {
				Tile t = resident(l, Lod.tileCoord(l, cx), Lod.tileCoord(l, cz));
				ready = t != null && !t.loading;
				chain[l] = t;
			}
			if (ready) {
				return applyUpgrade(cx, cz, chain, fromIds, toId);
			}
			if (io.isIoThread()) {
				boolean done = applyUpgrade(cx, cz, readyChain(cx, cz), fromIds, toId);
				trim();
				return done;
			}
		}
		io.run(() -> {
			synchronized (lock) {
				if (closeFuture != null || (needUpgradeable && !upgradeable.contains(pos))) {
					return;
				}
				applyUpgrade(cx, cz, readyChain(cx, cz), fromIds, toId);
				trim();
			}
		});
		return true;
	}

	/** Sul thread di IO, sotto lock: la catena L0..L8 del chunk, con i tile mancanti letti subito e pronti. */
	private Tile[] readyChain(int cx, int cz) {
		Tile[] c = new Tile[LEVELS];
		for (int l = 0; l < LEVELS; l++) {
			c[l] = acquire(l, cx, cz); // sul thread di IO legge subito i tile mancanti
			ensureReady(c[l]);
		}
		return c;
	}

	/**
	 * Porta la cella a {@code toId} se il suo stato è in {@code fromIds} e ricalcola i genitori. Richiede
	 * {@code chain[0..8]} pronti.
	 */
	private boolean applyUpgrade(int cx, int cz, Tile[] chain, int fromIds, int toId) {
		Tile t0 = chain[0];
		int cell = Lod.cellIndex(0, cx, cz);
		int cur = LodPyramid.stateId(t0.data, cell);
		if ((fromIds & (1 << cur)) == 0) {
			return false;
		}
		LodPyramid.setStateId(t0.data, cell, toId);
		changed(t0);
		for (int l = 1; l < LEVELS; l++) {
			if (!recomputeCell(chain[l - 1], chain[l], cx, cz)) {
				break;
			}
		}
		return true;
	}

	/** Ricalcola la cella di {@code parent} che contiene il chunk come OR dei figli in {@code child}. */
	private boolean recomputeCell(Tile child, Tile parent, int cx, int cz) {
		int l = parent.level;
		int px = Lod.cellCoord(l, cx);
		int pz = Lod.cellCoord(l, cz);
		int m = LodPyramid.aggregateCell(child.data, l - 1, px, pz);
		int i = (pz << Lod.TILE_SHIFT) | px;
		if ((parent.data[i] & 0xFF) == m) {
			return false;
		}
		parent.data[i] = (byte) m;
		changed(parent);
		return true;
	}

	@Override
	public void onChunkUnload(int cx, int cz) {
		synchronized (lock) {
			upgradeable.remove(LongHashSet.pack(cx, cz));
		}
	}

	boolean isUpgradeable(int cx, int cz) {
		synchronized (lock) {
			return upgradeable.contains(LongHashSet.pack(cx, cz));
		}
	}

	// ------------------------------------------------------------------ letture

	@Override
	public CellState get(int cx, int cz) {
		synchronized (lock) {
			checkOpen();
			Tile t = resident(0, Lod.tileCoord(0, cx), Lod.tileCoord(0, cz));
			if (t == null) {
				if (!options.syncLoads()) {
					return CellState.EMPTY;
				}
				t = acquire(0, cx, cz);
				trim();
			}
			return CellState.fromIdOrEmpty(LodPyramid.stateId(t.data, Lod.cellIndex(0, cx, cz)));
		}
	}

	@Override
	public @Nullable CellState getIfLoaded(int cx, int cz) {
		synchronized (lock) {
			checkOpen();
			Tile t = resident(0, Lod.tileCoord(0, cx), Lod.tileCoord(0, cz));
			if (t == null || t.loading) {
				return null;
			}
			return CellState.fromIdOrEmpty(LodPyramid.stateId(t.data, Lod.cellIndex(0, cx, cz)));
		}
	}

	@Override
	public CompletableFuture<TileSnapshot> loadTile(TileKey key) {
		synchronized (lock) {
			checkOpen();
		}
		if (io.isIoThread()) {
			// Dal thread di IO (es. generazione di uno screenshot) si legge subito: accodare e attendere sarebbe un deadlock.
			return CompletableFuture.completedFuture(readSnapshot(key));
		}
		return io.submit(() -> readSnapshot(key));
	}

	private TileSnapshot readSnapshot(TileKey key) {
		synchronized (lock) {
			Tile t = tiles.get(key);
			if (t != null) {
				ensureReady(t);
				return Snapshots.of(key, t.data.clone());
			}
		}
		// Fuori dal lock: un tile non in RAM non può cambiare senza diventarlo. Se nel frattempo viene creato,
		// la scrittura lo notifica e chi ascolta richiede un nuovo snapshot (accodato dopo il merge).
		return Snapshots.of(key, readQuietly(key));
	}

	@Override
	public boolean hasTile(TileKey key) {
		synchronized (lock) {
			return index.contains(key);
		}
	}

	@Override
	public long[] tilesL0() {
		synchronized (lock) {
			return index.keysAt(0);
		}
	}

	@Override
	public boolean isUnsaved(TileKey key) {
		synchronized (lock) {
			Tile t = tiles.get(key);
			return t != null && (t.dirty || t.writesInFlight > 0);
		}
	}

	@Override
	public void addListener(TileChangeListener l) {
		synchronized (lock) {
			TileChangeListener[] cur = listeners;
			TileChangeListener[] next = Arrays.copyOf(cur, cur.length + 1);
			next[cur.length] = l;
			listeners = next;
		}
	}

	// ------------------------------------------------------------------ flush, rebuild, close

	@Override
	public CompletableFuture<Void> flush() {
		List<Snapshot> snaps = new ArrayList<>();
		List<Tile> deferred = new ArrayList<>();
		synchronized (lock) {
			if (closeFuture != null) {
				return closeFuture;
			}
			for (Tile t : tiles.values()) {
				if (t.dirty) {
					if (t.loading) {
						deferred.add(t); // lo snapshot si fa dopo il merge, sul thread di IO
					} else {
						snaps.add(snapshot(t));
					}
				}
			}
		}
		return io.run(() -> write(snaps, deferred));
	}

	private void write(List<Snapshot> snaps, List<Tile> deferred) throws IOException {
		long[] indexSnap;
		synchronized (lock) {
			for (Tile t : deferred) {
				ensureReady(t);
				if (t.dirty) {
					snaps.add(snapshot(t));
				}
			}
			// Sul thread di IO, quindi dopo loadIndex (FIFO): preso prima, con il thread di IO in ritardo, l'indice
			// conterrebbe solo i tile toccati in questa sessione e sovrascriverebbe quello su disco.
			indexSnap = takeIndexSnapshot();
		}
		snaps.sort(Comparator.comparingInt(s -> s.tile.level)); // SPEC §5.2: L0, poi i livelli crescenti
		IOException failure = null;
		List<Tile> failed = new ArrayList<>();
		for (Snapshot s : snaps) {
			try {
				TileFormat.write(dir, s.tile.key, s.data);
			} catch (IOException e) {
				LOG.warn("Scrittura del tile {} di {} fallita: resta dirty", s.tile.key, dim.id(), e);
				failed.add(s.tile);
				failure = addFailure(failure, e);
			}
		}
		boolean indexFailed = false;
		if (indexSnap != null) {
			try {
				RegionIndex.write(dir, indexSnap);
			} catch (IOException e) {
				LOG.warn("Scrittura dell'indice di {} fallita", dim.id(), e);
				indexFailed = true;
				failure = addFailure(failure, e);
			}
		}
		synchronized (lock) {
			for (Snapshot s : snaps) {
				s.tile.writesInFlight--;
			}
			for (Tile t : failed) {
				t.dirty = true;
			}
			if (indexFailed) {
				indexDirty = true;
			}
			trim();
		}
		if (failure != null) {
			throw failure;
		}
	}

	@Override
	public CompletableFuture<Void> rebuildPyramid() {
		synchronized (lock) {
			checkOpen();
		}
		return io.run(this::rebuild).thenCompose(v -> flush());
	}

	/**
	 * Sul thread di IO, livello per livello: ogni tile L≥1 dell'indice è l'aggregazione dei 4 figli. I figli in RAM
	 * si leggono sotto lock (dati vivi); gli altri dal disco, fuori dal lock. Un tile risultante in RAM viene
	 * aggiornato lì (e scritto al flush), altrimenti viene scritto subito.
	 */
	private void rebuild() throws IOException {
		IOException failure = null;
		for (int l = 1; l < LEVELS; l++) {
			long[] keys;
			synchronized (lock) {
				keys = index.keysAt(l);
			}
			for (long packed : keys) {
				TileKey key = new TileKey(l, LongHashSet.unpackX(packed), LongHashSet.unpackZ(packed));
				List<TileKey> children = key.children();
				byte[][] data = new byte[4][];
				for (int q = 0; q < 4; q++) {
					boolean inRam;
					synchronized (lock) {
						inRam = tiles.containsKey(children.get(q));
					}
					if (!inRam) {
						data[q] = readQuietly(children.get(q));
					}
				}
				byte[] out = new byte[LodPyramid.MASK_BYTES];
				boolean toDisk;
				synchronized (lock) {
					for (int q = 0; q < 4; q++) {
						Tile c = tiles.get(children.get(q));
						if (c != null) {
							ensureReady(c);
							data[q] = c.data;
						}
					}
					LodPyramid.aggregateTile(data, l - 1, out);
					Tile p = tiles.get(key);
					toDisk = p == null;
					if (p != null) {
						ensureReady(p);
						if (!Arrays.equals(p.data, out)) {
							System.arraycopy(out, 0, p.data, 0, out.length);
							changed(p);
						}
					}
				}
				if (toDisk) {
					try {
						TileFormat.write(dir, key, out);
						notifyListeners(key);
					} catch (IOException e) {
						LOG.warn("Rebuild: scrittura del tile {} di {} fallita", key, dim.id(), e);
						failure = addFailure(failure, e);
					}
				}
			}
			synchronized (lock) {
				trim();
			}
		}
		if (failure != null) {
			throw failure;
		}
	}

	@Override
	public CompletableFuture<Void> closeAsync() {
		CompletableFuture<Void> f;
		synchronized (lock) {
			if (closeFuture != null) {
				return closeFuture;
			}
			f = flush();
			upgradeable.clear();
			closeFuture = f.whenComplete((v, e) -> {
				synchronized (lock) {
					tiles.clear();
					Arrays.fill(last, null);
					Arrays.fill(chain, null);
				}
			});
			return closeFuture;
		}
	}

	// ------------------------------------------------------------------ tile in RAM

	private static final class Tile {
		final TileKey key;
		final int level;
		final int x;
		final int z;
		final byte[] data;
		boolean loading;
		boolean dirty;
		int writesInFlight;

		Tile(TileKey key) {
			this.key = key;
			this.level = key.level();
			this.x = key.x();
			this.z = key.z();
			this.data = new byte[LodPyramid.bytesFor(level)];
		}
	}

	private record Snapshot(Tile tile, byte[] data) {
	}

	private Tile resident(int level, int tx, int tz) {
		Tile t = last[level];
		if (t != null && t.x == tx && t.z == tz) {
			return t;
		}
		t = tiles.get(new TileKey(level, tx, tz));
		if (t != null) {
			last[level] = t;
		}
		return t;
	}

	/**
	 * Il tile del livello {@code level} che contiene il chunk, creandolo se manca. Nei test e sul thread di IO il file
	 * viene letto subito; in gioco il tile nasce in caricamento e la lettura viene accodata (sempre, anche se l'indice
	 * non lo conosce: un indice rimasto indietro dopo un crash non deve far perdere dati).
	 * Non chiama {@link #trim()}: lo fa chi ha finito di usare i tile ottenuti.
	 */
	private Tile acquire(int level, int cx, int cz) {
		int tx = Lod.tileCoord(level, cx);
		int tz = Lod.tileCoord(level, cz);
		Tile t = resident(level, tx, tz);
		if (t != null) {
			return t;
		}
		t = new Tile(new TileKey(level, tx, tz));
		t.loading = true;
		tiles.put(t.key, t);
		last[level] = t;
		grown = true;
		if (options.syncLoads() || io.isIoThread()) {
			completeLoad(t, readQuietly(t.key));
		} else {
			Tile loading = t;
			io.run(() -> {
				if (!loading.loading) {
					return; // già completato da ensureReady
				}
				byte[] disk = readQuietly(loading.key);
				synchronized (lock) {
					if (loading.loading) {
						completeLoad(loading, disk);
						trim();
					}
				}
			});
		}
		return t;
	}

	/** Sul thread di IO: completa subito un caricamento ancora in sospeso (legge sotto lock; caso raro). */
	private void ensureReady(Tile t) {
		if (t.loading) {
			completeLoad(t, readQuietly(t.key));
		}
	}

	/**
	 * Merge dei dati su disco nel tile. L≥1: OR. L0: un valore non vuoto su disco prevale; se sostituisce un valore
	 * scritto nel frattempo, la posizione esce da upgradeable e si ricalcola la catena dei genitori, per togliere il
	 * bit propagato da quella scrittura.
	 */
	private void completeLoad(Tile t, byte[] disk) {
		t.loading = false;
		if (disk == null) {
			return;
		}
		byte[] ram = t.data;
		if (t.level == 0) {
			if (index.addL0(t.x, t.z)) {
				indexDirty = true; // indice rimasto indietro (es. crash prima della sua scrittura)
			}
			int[] overridden = null;
			int n = 0;
			for (int b = 0; b < disk.length; b++) {
				if (disk[b] == 0 || disk[b] == ram[b]) {
					continue;
				}
				for (int cell = b << 1, end = cell + 2; cell < end; cell++) {
					int d = LodPyramid.stateId(disk, cell);
					int r = LodPyramid.stateId(ram, cell);
					if (d == 0 || d == r) {
						continue;
					}
					if (r != 0) {
						if (overridden == null) {
							overridden = new int[16];
						} else if (n == overridden.length) {
							overridden = Arrays.copyOf(overridden, n * 2);
						}
						overridden[n++] = cell;
					}
					LodPyramid.setStateId(ram, cell, d);
				}
			}
			for (int k = 0; k < n; k++) {
				int cell = overridden[k];
				int cx = (t.x << Lod.TILE_SHIFT) + (cell & (Lod.TILE_SIZE - 1));
				int cz = (t.z << Lod.TILE_SHIFT) + (cell >> Lod.TILE_SHIFT);
				upgradeable.remove(LongHashSet.pack(cx, cz));
				recomputeChain(t, cx, cz);
			}
		} else {
			for (int i = 0; i < ram.length; i++) {
				ram[i] |= disk[i];
			}
		}
		if (t.dirty) {
			notifyListeners(t.key); // il contenuto in RAM è cambiato rispetto all'overlay
		}
	}

	/**
	 * Ricalcola le celle antenate del chunk partendo dal tile L0 {@code t0}. Si ferma a un livello che non cambia o
	 * che non è in RAM (in quel caso il bit da togliere non è mai stato propagato fin lì). Solo sul thread di IO, o
	 * nei test: i tile in caricamento vengono completati prima di essere usati.
	 */
	private void recomputeChain(Tile t0, int cx, int cz) {
		Tile child = t0;
		for (int l = 1; l < LEVELS; l++) {
			Tile parent = resident(l, Lod.tileCoord(l, cx), Lod.tileCoord(l, cz));
			if (parent == null) {
				return;
			}
			ensureReady(child);
			ensureReady(parent);
			if (!recomputeCell(child, parent, cx, cz)) {
				return;
			}
			child = parent;
		}
	}

	/** Segna il tile come modificato e lo notifica. */
	private void changed(Tile t) {
		if (!t.dirty) {
			t.dirty = true;
			if (t.level == 0 && index.addL0(t.x, t.z)) {
				indexDirty = true;
			}
		}
		notifyListeners(t.key);
	}

	private Snapshot snapshot(Tile t) {
		t.dirty = false;
		t.writesInFlight++;
		return new Snapshot(t, t.data.clone());
	}

	private long[] takeIndexSnapshot() {
		if (!indexDirty) {
			return null;
		}
		indexDirty = false;
		return index.keysAt(0);
	}

	/** Rilascia i tile pronti, puliti e senza scritture in corso, dal meno usato, oltre la capacità. */
	private void trim() {
		grown = false;
		int excess = tiles.size() - options.writeCacheTiles();
		if (excess <= 0) {
			return;
		}
		Iterator<Tile> it = tiles.values().iterator();
		while (excess > 0 && it.hasNext()) {
			Tile t = it.next();
			if (t.dirty || t.loading || t.writesInFlight > 0) {
				continue;
			}
			it.remove();
			if (last[t.level] == t) {
				last[t.level] = null;
			}
			excess--;
		}
	}

	private void notifyListeners(TileKey key) {
		for (TileChangeListener l : listeners) {
			try {
				l.tileChanged(key);
			} catch (RuntimeException e) {
				LOG.warn("Listener dei tile fallito", e);
			}
		}
	}

	private void checkOpen() {
		if (closeFuture != null) {
			throw new IllegalStateException("DimensionStore " + dim.id() + " chiuso");
		}
	}

	// ------------------------------------------------------------------ disco

	/**
	 * Legge un tile; {@code null} se manca. Un file illeggibile (corrotto, versione diversa, errore di IO) viene
	 * rinominato in {@code .corrupt}, così non viene sovrascritto e resta disponibile, e il tile è trattato come vuoto.
	 */
	private byte[] readQuietly(TileKey key) {
		try {
			return TileFormat.read(dir, key);
		} catch (IOException e) {
			Path file = TileFormat.path(dir, key);
			LOG.warn("Tile {} di {} illeggibile ({}): trattato come vuoto, il file diventa .corrupt. "
					+ "I livelli ≥ 1 si ricostruiscono con il comando rebuild", key, dim.id(), e.getMessage());
			try {
				Files.move(file, file.resolveSibling(file.getFileName() + ".corrupt"), StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException moveError) {
				LOG.warn("Impossibile rinominare {}", file, moveError);
			}
			return null;
		}
	}

	/** Legge {@code index.bin}; se manca o è corrotto ricava l'indice dai file di {@code L0/}. */
	private void loadIndex() {
		long[] keys;
		boolean rewrite = false;
		try {
			keys = RegionIndex.read(dir);
			if (keys == null) {
				keys = RegionIndex.scanL0(dir);
				rewrite = keys.length > 0;
			}
		} catch (IOException e) {
			LOG.warn("Indice di {} illeggibile ({}): ricostruito dai file L0", dim.id(), e.getMessage());
			rewrite = true;
			try {
				keys = RegionIndex.scanL0(dir);
			} catch (IOException scanError) {
				LOG.warn("Scansione dei tile L0 di {} fallita", dim.id(), scanError);
				keys = new long[0];
			}
		}
		synchronized (lock) {
			for (long k : keys) {
				index.addL0(LongHashSet.unpackX(k), LongHashSet.unpackZ(k));
			}
			if (rewrite) {
				indexDirty = true;
			}
		}
	}

	private static IOException addFailure(IOException first, IOException e) {
		if (first == null) {
			return e;
		}
		first.addSuppressed(e);
		return first;
	}

	// ------------------------------------------------------------------ per i test

	int residentTiles() {
		synchronized (lock) {
			return tiles.size();
		}
	}
}
