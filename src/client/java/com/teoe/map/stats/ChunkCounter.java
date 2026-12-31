package com.teoe.map.stats;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.blocks.BlockStore;
import com.teoe.map.blocks.BlockTile;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.TileKey;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StateTile;
import com.teoe.map.storage.TileFiles;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Conta in background i chunk di un mondo (WP-157): quelli dei tile L0 di ogni dimensione, per tipo, e quelli mappati
 * ({@link BlockStore}) di Overworld ed End. Uno per sessione; {@link #refresh} a ogni apertura della schermata: la prima
 * volta conta tutto, poi solo i tile cambiati ({@link ChunkCounts}).
 * <p>
 * <b>Dimensioni:</b> le tre vanilla e quelle già aperte passano dal loro store, che vede anche i chunk non ancora
 * scritti; lo store di una vanilla si apre solo se la sua cartella esiste. Le altre cartelle con dei tile sono di
 * dimensioni custom non aperte: si leggono i file direttamente ({@link TileFiles}), perché dal nome della cartella non si
 * ricava l'id che serve allo store. Il nome viene dalle dimensioni dichiarate dal server, se c'è. Se lo store di una
 * dimensione cambia (cancellata con {@code /teoemap wipe}, custom aperta dopo) i suoi conteggi ripartono da zero.
 * <p>
 * <b>Thread:</b> {@link #refresh} e {@link #dims()} dal main thread; il lavoro sta sull'executor passato (in gioco il
 * thread {@code teoe-map-stats}). Il thread di IO legge un tile per task, quindi gli altri lavori passano in mezzo.
 */
public final class ChunkCounter {
	/** Le dimensioni sempre presenti, nell'ordine della schermata. */
	static final List<DimKey> VANILLA = List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END);
	/** Le dimensioni con i chunk mappati. */
	static final List<DimKey> MAPPED = List.of(DimKey.OVERWORLD, DimKey.END);

	/**
	 * Una dimensione contata.
	 *
	 * @param dim    {@code null} se si conosce solo la cartella (custom non dichiarata dal server)
	 * @param folder la cartella nel mondo
	 * @param counts i conteggi, con i tipi di {@link ChunkCounts#ofStates}
	 */
	public record Dim(@Nullable DimKey dim, String folder, ChunkCounts counts) {
	}

	/** I conteggi di una dimensione e da dove vengono (lo store, o la cartella). */
	private record Counted(Object from, ChunkCounts.Source source, Dim dim) {
	}

	private final MapStorage storage;
	private final IoExecutor io;
	private final Function<DimKey, BlockStore> blocks;
	private final BooleanSupplier closed;
	private final Executor worker;

	// solo sul thread di lavoro
	private final Map<String, Counted> counted = new LinkedHashMap<>();
	private final Map<DimKey, ChunkCounts.Source> mappedSources = new LinkedHashMap<>();

	private final Map<DimKey, ChunkCounts> mapped = new LinkedHashMap<>();
	private volatile List<Dim> dims;

	/**
	 * @param blocks i blocchi mappati di una dimensione
	 * @param closed {@code true} quando la sessione è finita: il conteggio si ferma
	 * @param worker dove si conta, un lavoro alla volta
	 */
	public ChunkCounter(MapStorage storage, IoExecutor io, Function<DimKey, BlockStore> blocks, BooleanSupplier closed,
			Executor worker) {
		this.storage = storage;
		this.io = io;
		this.blocks = blocks;
		this.closed = closed;
		this.worker = worker;
		List<Dim> first = new ArrayList<>();
		for (DimKey dim : VANILLA) {
			first.add(new Dim(dim, dim.folderName(), new ChunkCounts(ChunkCounts.STATES)));
		}
		dims = List.copyOf(first);
		for (DimKey dim : MAPPED) {
			mapped.put(dim, new ChunkCounts(1));
		}
	}

	/**
	 * Le dimensioni, prima le vanilla e poi le custom. Finché {@link ChunkCounts#ready()} è falso i
	 * numeri non sono completi.
	 */
	public List<Dim> dims() {
		return dims;
	}

	/** I chunk mappati di Overworld o End, un tipo solo. */
	public ChunkCounts mapped(DimKey dim) {
		return mapped.get(dim);
	}

	/**
	 * Avvia il conteggio di quello che manca.
	 *
	 * @param serverDims le dimensioni dichiarate dal server, per i nomi delle custom
	 * @return si completa alla fine, anche se il conteggio si è fermato
	 */
	public CompletableFuture<Void> refresh(Set<DimKey> serverDims) {
		try {
			return CompletableFuture.runAsync(() -> run(serverDims), worker);
		} catch (RejectedExecutionException e) {
			return CompletableFuture.failedFuture(e);
		}
	}

	private void run(Set<DimKey> serverDims) {
		long start = System.nanoTime();
		int tiles = 0;
		try {
			tiles += countDimensions(serverDims);
			tiles += countMapped();
		} catch (Exception e) {
			if (e instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			if (closed.getAsBoolean()) {
				TeoeMapClient.LOGGER.debug("Statistiche: conteggio fermato, mondo chiuso", e);
			} else {
				TeoeMapClient.LOGGER.warn("Statistiche: conteggio dei chunk non finito, riprende alla prossima apertura", e);
			}
			return;
		}
		if (tiles > 0) {
			TeoeMapClient.LOGGER.info("Statistiche: {} tile contati in {} ms", tiles,
					(System.nanoTime() - start) / 1_000_000);
		}
	}

	private int countDimensions(Set<DimKey> serverDims) throws Exception {
		Set<String> folders = folders();
		Map<String, DimKey> open = new TreeMap<>();
		for (DimKey dim : storage.openDimensions()) {
			open.put(dim.folderName(), dim);
		}
		List<Counted> now = new ArrayList<>();
		for (DimKey dim : VANILLA) {
			boolean exists = folders.remove(dim.folderName()) | open.remove(dim.folderName()) != null;
			now.add(exists ? fromStore(dim) : missing(dim));
		}
		for (DimKey dim : open.values()) {
			folders.remove(dim.folderName());
			now.add(fromStore(dim));
		}
		Map<String, DimKey> names = new HashMap<>();
		for (DimKey dim : serverDims) {
			names.put(dim.folderName(), dim);
		}
		for (String folder : folders) {
			now.add(fromFolder(folder, names.get(folder)));
		}
		counted.clear();
		List<Dim> shown = new ArrayList<>();
		for (Counted c : now) {
			counted.put(c.dim().folder(), c);
			shown.add(c.dim());
		}
		dims = List.copyOf(shown);
		int tiles = 0;
		for (Counted c : now) {
			tiles += c.dim().counts().refresh(c.source(), closed);
		}
		return tiles;
	}

	/** Le cartelle del mondo con dei tile, in ordine; {@code backup} e simili non ne hanno. */
	private Set<String> folders() {
		Set<String> out = new TreeSet<>();
		if (!Files.isDirectory(storage.root())) {
			return out;
		}
		try (DirectoryStream<Path> dirs = Files.newDirectoryStream(storage.root(), Files::isDirectory)) {
			for (Path dir : dirs) {
				if (TileFiles.isDimension(dir)) {
					out.add(dir.getFileName().toString());
				}
			}
		} catch (IOException | DirectoryIteratorException e) {
			TeoeMapClient.LOGGER.warn("Statistiche: cartella del mondo non letta", e);
		}
		return out;
	}

	private Counted fromStore(DimKey dim) {
		DimensionStore store = storage.dimension(dim);
		Counted old = counted.get(dim.folderName());
		if (old != null && old.from() == store) {
			return old;
		}
		ChunkCounts counts = new ChunkCounts(ChunkCounts.STATES);
		store.addListener(key -> { // prima dell'elenco: un tile creato in mezzo non si perde
			if (key.level() == 0) {
				counts.markChanged(ChunkCounts.pack(key.x(), key.z()));
			}
		});
		return new Counted(store, new ChunkCounts.Source() {
			@Override
			public long[] tiles() throws Exception {
				return io.submit(store::tilesL0).get();
			}

			@Override
			public int[] count(long tile) throws Exception {
				return ChunkCounts.ofStates((StateTile) store.loadTile(key(tile)).get());
			}
		}, new Dim(dim, dim.folderName(), counts));
	}

	private Counted fromFolder(String folder, @Nullable DimKey dim) {
		Counted old = counted.get(folder);
		if (old != null && old.from().equals(folder)) {
			return old;
		}
		Path dir = storage.root().resolve(folder);
		return new Counted(folder, new ChunkCounts.Source() {
			@Override
			public long[] tiles() throws Exception {
				return TileFiles.tilesL0(dir);
			}

			@Override
			public int[] count(long tile) {
				return ChunkCounts.ofStates((StateTile) TileFiles.read(dir, key(tile)));
			}
		}, new Dim(dim, folder, new ChunkCounts(ChunkCounts.STATES)));
	}

	/** Una dimensione vanilla senza dati: zero chunk, senza aprire il suo store. */
	private static Counted missing(DimKey dim) {
		return new Counted(dim, new ChunkCounts.Source() {
			@Override
			public long[] tiles() {
				return new long[0];
			}

			@Override
			public int[] count(long tile) {
				return new int[ChunkCounts.STATES];
			}
		}, new Dim(dim, dim.folderName(), new ChunkCounts(ChunkCounts.STATES)));
	}

	private int countMapped() throws Exception {
		int tiles = 0;
		for (DimKey dim : MAPPED) {
			ChunkCounts counts = mapped.get(dim);
			ChunkCounts.Source source = mappedSources.get(dim);
			if (source == null) {
				source = mappedSource(blocks.apply(dim), counts);
				mappedSources.put(dim, source);
			}
			tiles += counts.refresh(source, closed);
		}
		return tiles;
	}

	private static ChunkCounts.Source mappedSource(BlockStore store, ChunkCounts counts) {
		store.addListener(key -> {
			if (key.level() == 0) {
				counts.markChanged(ChunkCounts.pack(key.x(), key.z()));
			}
		});
		return new ChunkCounts.Source() {
			@Override
			public long[] tiles() throws Exception {
				return store.tilesB0().get().stream().mapToLong(k -> ChunkCounts.pack(k.x(), k.z())).toArray();
			}

			@Override
			public int[] count(long tile) throws Exception {
				return new int[] {store.capturedChunks(new BlockTile.Key(0, ChunkCounts.unpackX(tile),
						ChunkCounts.unpackZ(tile))).get()};
			}
		};
	}

	private static TileKey key(long tile) {
		return new TileKey(0, ChunkCounts.unpackX(tile), ChunkCounts.unpackZ(tile));
	}
}
