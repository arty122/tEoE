package com.teoe.map.link;

import com.teoe.map.core.DimKey;
import com.teoe.map.core.TileKey;
import com.teoe.map.lod.LodPyramid;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StateTile;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * {@link LinkStore} sui dati di un mondo ({@link MapStorage}), per il trasporto (WP-114, GUIDE §7.1).
 * <p>
 * <b>Thread:</b> i metodi si chiamano da qualunque thread e non aspettano; tutto il lavoro (letture dei tile, digest,
 * merge) va sul thread di IO ({@link IoExecutor}), dove {@code loadTile} restituisce un future già completato e i
 * tile non in RAM si leggono senza entrare nella cache dello store (niente tile tenuti oltre il suo budget).
 * <p>
 * <b>Cache dei digest:</b> in RAM, per dimensione (solo thread di IO), riempita alla prima richiesta con tutti i tile
 * L0 dell'indice. Un {@link com.teoe.map.storage.TileChangeListener} sullo store segna i tile L0 cambiati e basta (è
 * chiamato col lock dello store); un digest segnato si ricalcola alla richiesta successiva. Se lo store della
 * dimensione cambia ({@code wipe}) la cache riparte. Nessun file su disco. Il calcolo va a passi di al più
 * {@value #SLICE_MILLIS} ms (ognuno accoda il successivo, come l'import): il primo con 10.000 tile dura secondi
 * (GUIDE §18) e il thread di IO serve anche i tile della mappa e i flush.
 * <p>
 * <b>Contropressione dei tile</b> (WP-117): al più {@value #MAX_QUEUED_TILES} tile remoti accodati e non ancora uniti;
 * oltre, {@link #applyTile} aspetta (sul thread chiamante, il thread di rete del peer) che il thread di IO ne unisca
 * uno, al più {@value #MAX_TILE_WAIT_MILLIS} ms, poi accoda comunque. Così una sincronizzazione grande non riempie la
 * coda di IO di tile da 32 KB (memoria e ritardo dei tile della mappa limitati: ~10 ms per tile, GUIDE §18) e il peer
 * rallenta le richieste da sé, senza cambiare {@link LinkStore}. Sul thread di IO non si aspetta mai.
 * <p>
 * <b>Dimensioni ammesse</b> (WP-136): l'id della dimensione arriva dalla rete e decide la cartella dello store, quindi si
 * accettano solo le vanilla e quelle dichiarate dal server ({@link #setServerDimensions}), con un confronto esatto
 * sull'id. Per le altre non si apre mai uno store. Controllare la forma dell'id non basta: {@code minecraft:the/nether} è
 * valido e dà la cartella del Nether.
 * <p>
 * Una sola istanza per {@link MapStorage}: i listener restano registrati sugli store finché questi vivono.
 */
public final class WorldLinkStore implements LinkStore {
	private static final Logger LOG = LoggerFactory.getLogger("teoe_map/link");
	/** Ogni quanti tile remoti uniti si fa il flush dello store, come l'import (i tile scritti restano dirty in RAM). */
	static final int FLUSH_TILES = 16;
	/** Durata massima di un passo del calcolo dei digest sul thread di IO. */
	static final long SLICE_MILLIS = 25;
	private static final List<DimKey> VANILLA = List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END);
	/** Tile remoti accodati e non ancora uniti al massimo; oltre {@link #applyTile} aspetta (WP-117). */
	static final int MAX_QUEUED_TILES = 16;
	/** Attesa massima di {@link #applyTile} per un posto in coda; poi il tile si accoda comunque. */
	static final long MAX_TILE_WAIT_MILLIS = 10_000;

	private final MapStorage storage;
	private final IoExecutor io;
	/** Solo thread di IO. */
	private final Map<DimKey, DigestCache> caches = new HashMap<>();
	/** Solo thread di IO: tile remoti uniti dall'ultimo flush, per dimensione. */
	private final Map<DimKey, Integer> mergedSinceFlush = new HashMap<>();
	/** Dimensioni vanilla con dati nella cartella del mondo (lette sul thread di IO alla costruzione). */
	private volatile Set<DimKey> onDisk = Set.of();
	/** Dimensioni ammesse nei messaggi delle altre istanze (WP-136), immutabile. */
	private volatile Set<DimKey> accepted = Set.copyOf(VANILLA);
	/** Posti per i tile remoti in coda (WP-117): uno preso in {@link #applyTile}, reso a merge finito. */
	private final Semaphore tileSlots = new Semaphore(MAX_QUEUED_TILES);

	public WorldLinkStore(MapStorage storage, IoExecutor io) {
		this.storage = Objects.requireNonNull(storage, "storage");
		this.io = Objects.requireNonNull(io, "io");
		io.run(this::scanDimensions);
	}

	/**
	 * Le dimensioni dichiarate dal server al login (WP-136): da qui in poi si accettano queste e le vanilla. Sostituisce
	 * l'elenco di prima. Da qualunque thread.
	 */
	public void setServerDimensions(Set<DimKey> dims) {
		Set<DimKey> all = new HashSet<>(VANILLA);
		all.addAll(dims);
		accepted = Set.copyOf(all);
	}

	@Override
	public boolean accepts(DimKey dim) {
		return accepted.contains(dim);
	}

	@Override
	public CompletableFuture<TileDigests> digests(DimKey dim) {
		if (!accepts(dim)) {
			return CompletableFuture.completedFuture(TileDigests.EMPTY);
		}
		DimensionStore store;
		try {
			store = open(dim);
		} catch (IllegalStateException e) {
			return CompletableFuture.failedFuture(e);
		}
		CompletableFuture<TileDigests> result = new CompletableFuture<>();
		queue(() -> digestStep(cache(dim, store), result), result);
		return result;
	}

	/** Sul thread di IO: un passo del calcolo; accoda il successivo o completa {@code result}. */
	private void digestStep(DigestCache cache, CompletableFuture<TileDigests> result) {
		if (cache.advance(System.nanoTime() + SLICE_MILLIS * 1_000_000)) {
			result.complete(cache.snapshot());
		} else {
			queue(() -> digestStep(cache, result), result);
		}
	}

	/** Accoda {@code task} sul thread di IO; se fallisce (store chiuso, executor chiuso) fallisce {@code result}. */
	private void queue(IoExecutor.IoTask task, CompletableFuture<?> result) {
		io.run(task).whenComplete((v, e) -> {
			if (e != null) {
				result.completeExceptionally(e);
			}
		});
	}

	@Override
	public CompletableFuture<byte[]> tileCells(DimKey dim, int tileX, int tileZ) {
		if (!accepts(dim)) {
			return CompletableFuture.completedFuture(null);
		}
		DimensionStore store;
		try {
			store = open(dim);
		} catch (IllegalStateException e) {
			return CompletableFuture.failedFuture(e);
		}
		return io.submit(() -> cells(store, tileX, tileZ));
	}

	@Override
	public void applyCells(DimKey dim, CellBatch cells) {
		Objects.requireNonNull(cells, "cells");
		DimensionStore store = openOrNull(dim);
		if (store != null) {
			io.run(() -> merge(store, s -> RemoteMerge.applyCells(s, cells), false));
		}
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * Con {@value #MAX_QUEUED_TILES} tile già in coda aspetta che il thread di IO ne unisca uno (contropressione verso
	 * il peer, al più {@value #MAX_TILE_WAIT_MILLIS} ms): non va chiamato dal main thread.
	 *
	 * @throws IllegalArgumentException se {@code cells} non ha la lunghezza giusta o il tile è oltre il bordo del mondo
	 *         (WP-140): {@link LinkPeer} lo controlla prima, perché un'eccezione qui chiude la connessione
	 */
	@Override
	public void applyTile(DimKey dim, int tileX, int tileZ, byte[] cells) {
		RemoteMerge.checkTile(tileX, tileZ, cells);
		DimensionStore store = openOrNull(dim);
		if (store == null) {
			return;
		}
		boolean slot = acquireTileSlot();
		CompletableFuture<Void> queued = io.run(() -> {
			try {
				merge(store, s -> RemoteMerge.applyTile(s, tileX, tileZ, cells), true);
			} catch (RuntimeException e) {
				LOG.warn("Merge del tile remoto {} {},{} fallito", dim.id(), tileX, tileZ, e);
			} finally {
				if (slot) {
					tileSlots.release();
				}
			}
		});
		// Il task non lancia: il future fallisce solo se l'executor è chiuso, e allora il task non girerà.
		if (slot && queued.isCompletedExceptionally()) {
			tileSlots.release();
		}
	}

	/** Un posto in coda per un tile: aspetta al più {@value #MAX_TILE_WAIT_MILLIS} ms, mai sul thread di IO. */
	private boolean acquireTileSlot() {
		if (io.isIoThread()) {
			return tileSlots.tryAcquire();
		}
		try {
			if (tileSlots.tryAcquire(MAX_TILE_WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
				return true;
			}
			LOG.debug("Merge dei tile remoti in ritardo di oltre {} ms: tile accodato senza attendere",
					MAX_TILE_WAIT_MILLIS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return false;
	}

	/** Tile remoti accodati e non ancora uniti (test). */
	int queuedTiles() {
		return MAX_QUEUED_TILES - tileSlots.availablePermits();
	}

	@Override
	public Set<DimKey> dimensions() {
		Set<DimKey> out = new HashSet<>(onDisk);
		out.addAll(storage.openDimensions());
		return Set.copyOf(out);
	}

	// ------------------------------------------------------------------ thread di IO

	private interface Merge {
		int apply(DimensionStore store);
	}

	/**
	 * Lo store della dimensione, aperto <b>sul thread chiamante</b> prima di accodare il lavoro: uno store nuovo accoda
	 * la lettura dell'indice, che così (FIFO) arriva prima del task che lo usa.
	 *
	 * @throws IllegalStateException se il mondo è chiuso
	 */
	private DimensionStore open(DimKey dim) {
		return storage.dimension(Objects.requireNonNull(dim, "dim"));
	}

	/**
	 * Come {@link #open}, ma {@code null} (il merge si scarta) con il mondo chiuso, come dopo il DISCONNECT, e per una
	 * dimensione non ammessa (WP-136; il warning lo scrive {@link LinkPeer}).
	 */
	private @Nullable DimensionStore openOrNull(DimKey dim) {
		if (!accepts(dim)) {
			return null;
		}
		try {
			return open(dim);
		} catch (IllegalStateException e) {
			LOG.debug("Merge remoto in {} scartato: {}", dim.id(), e.getMessage());
			return null;
		}
	}

	/** Sul thread di IO: merge nello store; uno store chiuso (DISCONNECT, {@code wipe}) lo scarta. */
	private void merge(DimensionStore store, Merge merge, boolean tile) {
		try {
			merge.apply(store);
			if (tile) {
				int n = mergedSinceFlush.merge(store.dim(), 1, Integer::sum);
				if (n >= FLUSH_TILES) {
					mergedSinceFlush.put(store.dim(), 0);
					store.flush();
				}
			}
		} catch (IllegalStateException e) {
			LOG.debug("Merge remoto in {} scartato: {}", store.dim().id(), e.getMessage());
		}
	}

	/** Le celle del tile L0, o {@code null} se il tile manca o è vuoto. */
	private static byte @Nullable [] cells(DimensionStore store, int tileX, int tileZ) {
		StateTile t = (StateTile) store.loadTile(new TileKey(0, tileX, tileZ)).join();
		if (t.isEmpty()) {
			return null;
		}
		byte[] out = new byte[TILE_CELL_BYTES];
		for (int cell = 0; cell < LodPyramid.CELLS; cell++) {
			LodPyramid.setStateId(out, cell, t.stateId(cell));
		}
		return out;
	}

	private DigestCache cache(DimKey dim, DimensionStore store) {
		DigestCache c = caches.get(dim);
		if (c == null || c.store != store) {
			c = new DigestCache(store);
			caches.put(dim, c);
		}
		return c;
	}

	private void scanDimensions() {
		Set<DimKey> found = new HashSet<>();
		for (DimKey dim : VANILLA) {
			Path dir = storage.root().resolve(dim.folderName());
			if (Files.isRegularFile(dir.resolve("index.bin")) || Files.isDirectory(dir.resolve("L0"))) {
				found.add(dim);
			}
		}
		onDisk = Set.copyOf(found);
	}

	/** Digest dei tile L0 di uno store. Tutto sul thread di IO, tranne il listener. */
	private static final class DigestCache {
		private static final long[] NO_TILES = new long[0];

		final DimensionStore store;
		/** Tile L0 cambiati dopo il calcolo del loro digest: li scrive il listener (main thread o IO). */
		final Set<TileKey> stale = ConcurrentHashMap.newKeySet();
		/** Tile L0 con almeno una cella piena → digest. */
		final Map<TileKey, Long> digests = new HashMap<>();
		/** Tile dell'indice da calcolare la prima volta ({@code null} = non ancora letti) e il prossimo. */
		long @Nullable [] initial;
		int next;

		DigestCache(DimensionStore store) {
			this.store = store;
			// Prima del primo calcolo: un tile cambiato durante il calcolo resta segnato e si rifà.
			store.addListener(key -> {
				if (key.level() == 0) {
					stale.add(key);
				}
			});
		}

		/**
		 * Calcola digest fino a {@code deadline} ({@link System#nanoTime()}), almeno uno: prima i tile dell'indice
		 * (la prima volta), poi quelli segnati dal listener. Due richieste in corso sulla stessa dimensione
		 * avanzano lo stesso lavoro (tutto sul thread di IO).
		 *
		 * @return true se non resta niente da calcolare
		 */
		boolean advance(long deadline) {
			if (initial == null) {
				initial = store.tilesL0();
			}
			while (next < initial.length) {
				long k = initial[next++];
				update(new TileKey(0, (int) (k >> 32), (int) k));
				if (System.nanoTime() - deadline > 0) {
					return next == initial.length && stale.isEmpty();
				}
			}
			if (next > 0) { // primo calcolo finito: l'elenco non serve più
				initial = NO_TILES;
				next = 0;
			}
			for (Iterator<TileKey> it = stale.iterator(); it.hasNext(); ) {
				TileKey key = it.next();
				it.remove(); // prima del calcolo: una modifica nel frattempo lo segna di nuovo
				update(key);
				if (System.nanoTime() - deadline > 0) {
					return stale.isEmpty();
				}
			}
			// Un tile segnato durante l'ultimo calcolo si rifà alla richiesta dopo: così una sessione che scrive senza
			// sosta non rimanda la risposta per sempre (i digest sono comunque una fotografia).
			return true;
		}

		TileDigests snapshot() {
			int n = digests.size();
			int[] xs = new int[n];
			int[] zs = new int[n];
			long[] ds = new long[n];
			int i = 0;
			for (Map.Entry<TileKey, Long> e : digests.entrySet()) {
				xs[i] = e.getKey().x();
				zs[i] = e.getKey().z();
				ds[i] = e.getValue();
				i++;
			}
			return new TileDigests(xs, zs, ds);
		}

		private void update(TileKey key) {
			byte[] cells = cells(store, key.x(), key.z());
			OptionalLong d = cells == null ? OptionalLong.empty() : TileDigest.of(cells);
			if (d.isPresent()) {
				digests.put(key, d.getAsLong());
			} else {
				digests.remove(key);
			}
		}
	}
}
