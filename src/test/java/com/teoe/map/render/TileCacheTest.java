package com.teoe.map.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.lod.LodPyramid;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StorageOptions;
import com.teoe.map.storage.TileChangeListener;
import com.teoe.map.storage.TileSnapshot;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TileCacheTest {
	private static final TileKey A = new TileKey(0, 0, 0);
	private static final TileKey B = new TileKey(0, 1, 0);
	private static final TileKey C = new TileKey(0, 2, 0);
	private static final FakeTex EMPTY = new FakeTex(-1, null);

	@TempDir
	Path tmp;
	private IoExecutor io;
	private MapStorage storage;
	private DimensionStore real;
	private FakeStore store;
	private FakeBackend backend;

	@BeforeEach
	void setUp() {
		io = new IoExecutor();
		storage = new MapStorage(tmp.resolve("w"), io, StorageOptions.forTests());
		real = storage.dimension(DimKey.OVERWORLD);
		store = new FakeStore(real);
		backend = new FakeBackend();
	}

	@AfterEach
	void tearDown() {
		storage.closeAsync().join();
		io.close();
	}

	private TileCache<FakeTex> cache(TileCacheOptions options) {
		// Conversione sul thread chiamante: i test sono deterministici.
		return new TileCache<>(options, ColorPalette.defaults(), Runnable::run, backend, EMPTY);
	}

	private TileCache<FakeTex> cache() {
		return cache(new TileCacheOptions(128L << 20, 256, 8, 16));
	}

	/** Scrive un chunk nel tile L0 {@code key}, alla cella (0, 0). */
	private void fill(TileKey key, CellState s) {
		real.reportInitial(key.minChunkX(), key.minChunkZ(), s);
	}

	private static int abgr(int argb) {
		return ColorPalette.toAbgr(argb);
	}

	// ------------------------------------------------------------------ pipeline e deduplica

	@Test
	void missLoadsOnceAndUploadsOnTick() {
		fill(A, CellState.NEW);
		TileCache<FakeTex> c = cache();
		assertNull(c.get(store, A));
		assertNull(c.get(store, A));
		c.tickUploads();
		assertNull(c.get(store, A));
		assertEquals(1, store.loads(A), "un solo caricamento in volo per chiave");

		store.complete(A);
		assertNull(c.get(store, A), "l'upload avviene solo in tickUploads");
		c.tickUploads();
		FakeTex t = c.get(store, A);
		assertNotNull(t);
		assertEquals(A, t.key);
		assertEquals(abgr(ColorPalette.DEFAULT_NEW), t.pixels[Lod.cellIndex(0, A.minChunkX(), A.minChunkZ())]);
		assertEquals(0, t.pixels[1], "le celle EMPTY sono trasparenti");
		assertEquals(1, backend.created.size());

		c.tickUploads();
		assertSame(t, c.get(store, A));
		assertEquals(1, store.loads(A), "nessun ricaricamento senza invalidazione");
	}

	@Test
	void tileWithoutDataIsEmptyWithoutIo() {
		TileCache<FakeTex> c = cache();
		assertSame(EMPTY, c.get(store, A));
		assertSame(EMPTY, c.getBestAvailable(store, A));
		assertEquals(0, store.loads(A));
	}

	@Test
	void emptySnapshotGivesEmptyWithoutTexture() {
		store.forceHasTile.add(A);
		TileCache<FakeTex> c = cache();
		assertNull(c.get(store, A));
		store.complete(A);
		c.tickUploads();
		assertSame(EMPTY, c.get(store, A));
		assertEquals(0, backend.created.size());
		assertEquals(0, c.stats().textures());
	}

	@Test
	void maxInFlightLimitsConcurrentLoads() {
		fill(A, CellState.NEW);
		fill(B, CellState.NEW);
		fill(C, CellState.NEW);
		TileCache<FakeTex> c = cache(new TileCacheOptions(128L << 20, 256, 8, 2));
		c.get(store, A);
		c.get(store, B);
		c.get(store, C);
		assertEquals(0, store.loads(C));
		assertEquals(2, c.stats().inFlight());
		store.complete(A);
		c.tickUploads();
		c.get(store, B);
		c.get(store, C);
		assertEquals(1, store.loads(C), "si libera un posto dopo l'upload");
	}

	@Test
	void uploadsPerFrameAreCapped() {
		List<TileKey> keys = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			TileKey k = new TileKey(0, i, 3);
			fill(k, CellState.OLD);
			keys.add(k);
		}
		TileCache<FakeTex> c = cache(new TileCacheOptions(128L << 20, 256, 2, 16));
		keys.forEach(k -> c.get(store, k));
		keys.forEach(store::complete);
		c.tickUploads();
		assertEquals(2, backend.created.size());
		assertEquals(2, c.stats().uploadsLastFrame());
		keys.forEach(k -> c.get(store, k)); // ancora visibili
		c.tickUploads();
		assertEquals(4, backend.created.size());
		keys.forEach(k -> c.get(store, k));
		c.tickUploads();
		assertEquals(5, backend.created.size());
	}

	// ------------------------------------------------------------------ budget LRU

	@Test
	void textureBudgetReleasesLeastRecentlyUsed() {
		fill(A, CellState.NEW);
		fill(B, CellState.NEW);
		fill(C, CellState.NEW);
		TileCache<FakeTex> c = cache(new TileCacheOptions(128L << 20, 2, 8, 16));
		for (TileKey k : List.of(A, B, C)) {
			c.get(store, k);
			store.complete(k);
			c.tickUploads();
		}
		assertEquals(2, c.stats().textures());
		assertTrue(c.stats().withinBudget());
		assertEquals(1, backend.released.size());
		assertEquals(A, backend.released.get(0).key);
		assertEquals(1, c.stats().evictions());

		// A è ancora nella cache dati: si ricrea la texture senza IO.
		assertNull(c.get(store, A));
		c.tickUploads();
		assertNotNull(c.get(store, A));
		assertEquals(1, store.loads(A));
	}

	@Test
	void shrinkingTheTextureBudgetEvictsOnTheNextTick() {
		fill(A, CellState.NEW);
		fill(B, CellState.NEW);
		fill(C, CellState.NEW);
		TileCache<FakeTex> c = cache();
		for (TileKey k : List.of(A, B, C)) {
			c.get(store, k);
			store.complete(k);
			c.tickUploads();
		}
		assertEquals(3, c.stats().textures());

		c.setOptions(new TileCacheOptions(128L << 20, 1, 4, 16));
		assertEquals(0, backend.released.size()); // le espulsioni avvengono solo nel tick
		assertEquals(1, c.options().textureBudget());
		c.tickUploads();
		assertEquals(1, c.stats().textures());
		assertEquals(1, c.stats().textureBudget());
		assertEquals(List.of(A, B), backend.released.stream().map(t -> t.key).toList());

		c.setOptions(new TileCacheOptions(128L << 20, 8, 4, 16));
		c.tickUploads();
		assertEquals(8, c.stats().textureBudget());
	}

	@Test
	void dataBudgetEvictsSnapshots() {
		fill(A, CellState.NEW);
		fill(B, CellState.NEW);
		fill(C, CellState.NEW);
		long twoTiles = 2 * (LodPyramid.STATE_BYTES + 64L);
		TileCache<FakeTex> c = cache(new TileCacheOptions(twoTiles, 1, 8, 16));
		for (TileKey k : List.of(A, B, C)) {
			c.get(store, k);
			store.complete(k);
			c.tickUploads();
		}
		CacheStats s = c.stats();
		assertEquals(2, s.dataTiles());
		assertTrue(s.dataBytes() <= s.dataBudgetBytes());
		assertEquals(1, s.textures());

		c.get(store, A); // texture ed snapshot espulsi: serve di nuovo lo storage
		assertEquals(2, store.loads(A));
	}

	// ------------------------------------------------------------------ invalidazione e palette

	@Test
	void invalidationKeepsOldTextureVisibleAndReloads() {
		fill(A, CellState.NEW);
		TileCache<FakeTex> c = cache();
		c.get(store, A);
		store.complete(A);
		c.tickUploads();
		FakeTex t = c.get(store, A);

		real.reportInitial(A.minChunkX() + 1, A.minChunkZ(), CellState.OLD);
		store.fire(A);
		c.tickUploads();
		assertSame(t, c.get(store, A), "la versione vecchia resta visibile");
		assertEquals(2, store.loads(A), "lo snapshot vecchio è stato tolto dalla cache dati");

		store.complete(A);
		c.tickUploads();
		assertSame(t, c.get(store, A));
		assertEquals(1, backend.created.size(), "aggiornata, non ricreata");
		assertEquals(1, backend.updates);
		assertEquals(abgr(ColorPalette.DEFAULT_OLD), t.pixels[1]);
		c.tickUploads();
		c.get(store, A);
		assertEquals(2, store.loads(A));
	}

	@Test
	void invalidationDuringLoadReloadsAfterUpload() {
		fill(A, CellState.NEW);
		TileCache<FakeTex> c = cache();
		c.get(store, A);
		store.fire(A);
		c.tickUploads();
		store.complete(A);
		c.tickUploads();
		assertNotNull(c.get(store, A));
		assertEquals(2, store.loads(A), "i dati letti potevano essere vecchi: si ricarica");
	}

	@Test
	void paletteChangeReconvertsFromDataCacheWithoutIo() {
		fill(A, CellState.NEW);
		TileCache<FakeTex> c = cache();
		c.get(store, A);
		store.complete(A);
		c.tickUploads();
		FakeTex t = c.get(store, A);

		c.setPalette(ColorPalette.builder().color(CellState.NEW, 0xFF0000FF).build());
		c.tickUploads();
		assertSame(t, c.get(store, A), "nessun flicker");
		c.tickUploads();
		assertSame(t, c.get(store, A));
		assertEquals(1, store.loads(A));
		assertEquals(1, backend.updates);
		assertEquals(abgr(0xFF0000FF), t.pixels[0]);
	}

	@Test
	void loadsCompletedAfterPaletteChangeAreDiscarded() {
		fill(A, CellState.NEW);
		TileCache<FakeTex> c = cache();
		c.get(store, A);
		c.setPalette(ColorPalette.builder().color(CellState.NEW, 0xFF0000FF).build());
		store.complete(A);
		c.tickUploads();
		assertEquals(0, backend.created.size());
		assertEquals(1, c.stats().discarded());
		assertNull(c.get(store, A));
		c.tickUploads();
		FakeTex t = c.get(store, A);
		assertEquals(abgr(0xFF0000FF), t.pixels[0]);
		assertEquals(1, store.loads(A), "riconvertito dallo snapshot in cache");
	}

	// ------------------------------------------------------------------ annullamento e fallback

	@Test
	void unwantedLoadsAreCancelledAndDiscarded() {
		fill(A, CellState.NEW);
		TileCache<FakeTex> c = cache();
		c.get(store, A);
		for (int i = 0; i <= TileCache.CANCEL_AFTER_FRAMES; i++) {
			c.tickUploads();
		}
		assertEquals(1, c.stats().inFlight(), "resta in volo fino al completamento");
		c.get(store, A);
		assertEquals(1, store.loads(A), "anche annullato, deduplica il caricamento");
		for (int i = 0; i <= TileCache.CANCEL_AFTER_FRAMES; i++) {
			c.tickUploads();
		}
		store.complete(A);
		c.tickUploads();
		assertEquals(0, backend.created.size());
		assertEquals(0, c.stats().inFlight());
		assertEquals(1, c.stats().dataTiles(), "lo snapshot resta utile");

		c.get(store, A);
		c.tickUploads();
		assertNotNull(c.get(store, A));
		assertEquals(1, store.loads(A));
	}

	@Test
	void pendingUploadsOfInvisibleTilesAreDiscarded() {
		fill(A, CellState.NEW);
		fill(B, CellState.NEW);
		TileCache<FakeTex> c = cache(new TileCacheOptions(128L << 20, 256, 1, 16));
		c.get(store, A);
		c.get(store, B);
		for (int i = 1; i < TileCache.CANCEL_AFTER_FRAMES; i++) {
			c.tickUploads();
		}
		store.complete(A);
		store.complete(B);
		c.tickUploads(); // ultimo frame in cui sono ancora richiesti: uno solo per frame
		assertEquals(1, backend.created.size());
		assertEquals(1, c.stats().pendingUploads());
		c.tickUploads();
		assertEquals(1, backend.created.size(), "il secondo non è più visibile");
		assertEquals(0, c.stats().pendingUploads());
		assertEquals(0, c.stats().inFlight());
		assertEquals(1, c.stats().discarded());
	}

	@Test
	void bestAvailableFallsBackToReadyAncestor() {
		fill(A, CellState.NEW);
		TileKey parent = new TileKey(2, 0, 0);
		TileCache<FakeTex> c = cache();
		c.get(store, parent);
		store.complete(parent);
		c.tickUploads();

		FakeTex t = c.getBestAvailable(store, A);
		assertNotNull(t);
		assertEquals(parent, t.key);
		assertEquals(1, store.loads(A), "il tile richiesto viene comunque caricato");
		assertEquals(0, store.loads(new TileKey(1, 0, 0)), "gli antenati non pronti non si caricano");
		assertEquals(abgr(ColorPalette.DEFAULT_NEW), t.pixels[0]);
	}

	@Test
	void clearReleasesEverythingAndIgnoresLateResults() {
		fill(A, CellState.NEW);
		fill(B, CellState.NEW);
		TileCache<FakeTex> c = cache();
		c.get(store, A);
		store.complete(A);
		c.tickUploads();
		c.get(store, B);
		c.clear();
		assertEquals(1, backend.released.size());
		store.complete(B);
		c.tickUploads();
		assertEquals(1, backend.created.size());
		CacheStats s = c.stats();
		assertEquals(0, s.textures());
		assertEquals(0, s.dataTiles());
		assertEquals(0, s.inFlight());
		c.close();
		assertThrows(IllegalStateException.class, () -> c.get(store, A));
	}

	@Test
	void loadErrorsAreReportedAndRetried() {
		fill(A, CellState.NEW);
		TileCache<FakeTex> c = cache();
		c.get(store, A);
		store.fail(A);
		c.tickUploads();
		assertEquals(1, c.stats().errors());
		assertEquals(1, backend.errors);
		c.get(store, A);
		assertEquals(2, store.loads(A));
	}

	// ------------------------------------------------------------------ finti

	record FakeTex(int id, TileKey key, int[] pixels) {
		FakeTex(int id, TileKey key) {
			this(id, key, new int[TilePixels.COUNT]);
		}
	}

	static final class FakeBackend implements TileCache.Backend<FakeTex> {
		final List<FakeTex> created = new ArrayList<>();
		final List<FakeTex> released = new ArrayList<>();
		int updates;
		int errors;

		@Override
		public FakeTex create(TileKey key, int[] abgr) {
			FakeTex t = new FakeTex(created.size(), key);
			System.arraycopy(abgr, 0, t.pixels, 0, abgr.length);
			created.add(t);
			return t;
		}

		@Override
		public void update(FakeTex handle, int[] abgr) {
			System.arraycopy(abgr, 0, handle.pixels, 0, abgr.length);
			updates++;
		}

		@Override
		public void release(FakeTex handle) {
			released.add(handle);
		}

		@Override
		public void loadFailed(TileKey key, Throwable error) {
			errors++;
		}
	}

	/** Delega a uno store vero, ma i caricamenti si completano a mano. */
	static final class FakeStore implements DimensionStore {
		private final DimensionStore real;
		private final Map<TileKey, List<CompletableFuture<TileSnapshot>>> pending = new HashMap<>();
		private final Map<TileKey, Integer> loads = new HashMap<>();
		private final List<TileChangeListener> listeners = new ArrayList<>();
		final Set<TileKey> forceHasTile = new HashSet<>();

		FakeStore(DimensionStore real) {
			this.real = real;
		}

		int loads(TileKey key) {
			return loads.getOrDefault(key, 0);
		}

		void complete(TileKey key) {
			TileSnapshot snapshot = real.loadTile(key).join();
			for (CompletableFuture<TileSnapshot> f : pending.remove(key)) {
				f.complete(snapshot);
			}
		}

		void fail(TileKey key) {
			for (CompletableFuture<TileSnapshot> f : pending.remove(key)) {
				f.completeExceptionally(new java.io.IOException("finto"));
			}
		}

		void fire(TileKey key) {
			listeners.forEach(l -> l.tileChanged(key));
		}

		@Override
		public CompletableFuture<TileSnapshot> loadTile(TileKey key) {
			loads.merge(key, 1, Integer::sum);
			CompletableFuture<TileSnapshot> f = new CompletableFuture<>();
			pending.computeIfAbsent(key, k -> new ArrayList<>()).add(f);
			return f;
		}

		@Override
		public boolean hasTile(TileKey key) {
			return forceHasTile.contains(key) || real.hasTile(key);
		}

		@Override
		public void addListener(TileChangeListener l) {
			listeners.add(l);
		}

		@Override
		public DimKey dim() {
			return real.dim();
		}

		@Override
		public boolean reportInitial(int cx, int cz, CellState s) {
			return real.reportInitial(cx, cz, s);
		}

		@Override
		public boolean reportLateNew(int cx, int cz) {
			return real.reportLateNew(cx, cz);
		}

		@Override
		public boolean reportRecentOld(int cx, int cz) {
			return real.reportRecentOld(cx, cz);
		}

		@Override
		public void onChunkUnload(int cx, int cz) {
			real.onChunkUnload(cx, cz);
		}

		@Override
		public CellState get(int cx, int cz) {
			return real.get(cx, cz);
		}

		@Override
		public CompletableFuture<Void> flush() {
			return real.flush();
		}

		@Override
		public CompletableFuture<Void> rebuildPyramid() {
			return real.rebuildPyramid();
		}

		@Override
		public CompletableFuture<Void> closeAsync() {
			return real.closeAsync();
		}
	}
}
