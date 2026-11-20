package com.teoe.map.debug;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.render.CacheStats;
import com.teoe.map.render.ChunkLayerStyle;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.render.TileCache;
import com.teoe.map.render.TileCacheOptions;
import com.teoe.map.storage.AtomicFiles;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StorageOptions;
import com.teoe.map.storage.TileChangeListener;
import com.teoe.map.storage.TileSnapshot;
import com.teoe.map.view.Camera;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;

/**
 * Benchmark del WP12 ({@code ./gradlew benchTest}), senza Minecraft:
 * <ol>
 *   <li>generazione di {@code trails} su 200k × 200k chunk (Overworld; Nether sulla stessa area ÷ 8) con lo stesso
 *       {@link SyntheticFill} del comando, su uno storage vero in modalità di gioco: tempo di scrittura e spazio su
 *       disco;</li>
 *   <li>simulazione della camera (vista overlay, finestra 1920×1080 con GUI ×2, 60 frame/s): pan e zoom casuali per
 *       10k frame e poi 60 s di pan continuo al massimo zoom-out, richiedendo a ogni frame i {@link TileKey} visibili
 *       alla stessa {@link TileCache} della mappa (budget di default). Hit rate, latenza di {@code loadTile} (p50, p99,
 *       max), tempo CPU per frame, picco e crescita dell'heap;</li>
 *   <li>lo stesso con {@code dense} su 40k × 40k (il secondo controllo dell'operatore).</li>
 * </ol>
 * I dati vanno in {@code build/bench-data} (proprietà {@code teoe_map.bench.dir}) e si cancellano alla fine, salvo
 * {@code -PbenchKeep=true}. {@code -PbenchTrailsRadius} e {@code -PbenchFrames} riducono la prova.
 */
@Tag("bench")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MapBenchTest {
	private static final int TRAILS_RADIUS = Integer.getInteger("teoe_map.benchTrailsRadius", 100_000);
	private static final int DENSE_RADIUS = Math.min(20_000, TRAILS_RADIUS);
	private static final int FRAMES = Integer.getInteger("teoe_map.benchFrames", 10_000);
	private static final int PAN_FRAMES = Math.min(3600, FRAMES); // 60 s a 60 frame/s
	private static final boolean KEEP = Boolean.getBoolean("teoe_map.benchKeep");
	private static final long FRAME_NANOS = 1_000_000_000L / 60;
	private static final int GUI_W = 960;
	private static final int GUI_H = 540;
	private static final double GUI_SCALE = 2;
	private static final long SEED = DebugCommands.SEED;

	private Path dir;
	private IoExecutor io;

	@BeforeAll
	void setUp() throws IOException {
		String base = System.getProperty("teoe_map.bench.dir");
		Path parent = base != null ? Path.of(base) : Files.createTempDirectory("teoe-bench");
		dir = parent.resolve("run-" + System.currentTimeMillis());
		Files.createDirectories(dir);
		io = new IoExecutor();
		System.out.println(machine());
	}

	@AfterAll
	void tearDown() throws IOException {
		io.close();
		if (!KEEP) {
			AtomicFiles.deleteRecursively(dir);
			System.out.println("Dati del benchmark cancellati: " + dir);
		} else {
			System.out.println("Dati del benchmark conservati in " + dir);
		}
	}

	// ------------------------------------------------------------------ generazione

	@Test
	@Order(1)
	void generateTrails() throws IOException {
		Path world = dir.resolve("trails");
		generate(world, DimKey.OVERWORLD, SyntheticPattern.Kind.TRAILS, TRAILS_RADIUS, 0.05);
		generate(world, DimKey.NETHER, SyntheticPattern.Kind.TRAILS, TRAILS_RADIUS / DimTransform.SCALE, 0.05);
	}

	@Test
	@Order(2)
	void cameraOnTrails() {
		simulate("trails 5%", dir.resolve("trails"), TRAILS_RADIUS);
	}

	@Test
	@Order(3)
	void generateDense() throws IOException {
		Path world = dir.resolve("dense");
		generate(world, DimKey.OVERWORLD, SyntheticPattern.Kind.DENSE, DENSE_RADIUS, 1);
		generate(world, DimKey.NETHER, SyntheticPattern.Kind.DENSE, DENSE_RADIUS / DimTransform.SCALE, 1);
	}

	@Test
	@Order(4)
	void cameraOnDense() {
		simulate("dense 100%", dir.resolve("dense"), DENSE_RADIUS);
	}

	private void generate(Path world, DimKey dim, SyntheticPattern.Kind kind, int radius, double density)
			throws IOException {
		MapStorage storage = new MapStorage(world, io, StorageOptions.DEFAULT);
		DimensionStore store = storage.dimension(dim);
		ChunkRect area = new ChunkRect(-radius, -radius, radius, radius);
		long heapBefore = usedAfterGc();
		long[] peak = {0};
		SyntheticFill fill = SyntheticFill.start(store, io, area, SyntheticPattern.create(kind, density, SEED), p -> {
			peak[0] = Math.max(peak[0], used());
			System.out.printf(Locale.ROOT, "  %s %s: %.1f%% (%d/%d tile), %,d celle, %.0f s%n", kind.id(), dim.id(),
					p.fraction() * 100, p.tilesDone(), p.tilesTotal(), p.cellsWritten(), p.elapsedNanos() / 1e9);
		}, TimeUnit.SECONDS.toNanos(30));
		SyntheticFill.Result r = fill.future().join();
		long t0 = System.nanoTime();
		storage.closeAsync().join();
		double closeSec = (System.nanoTime() - t0) / 1e9;
		assertFalse(r.cancelled());
		double sec = r.elapsedNanos() / 1e9 + closeSec;
		long side = (long) area.width();
		Path dimDir = world.resolve(dim.folderName());
		DiskUsage usage = DiskUsage.scan(dimDir);
		long allocated = allocatedBytes(dimDir, 4096);
		System.out.printf(Locale.ROOT, "%n== Generazione %s %s, %d × %d chunk (densità richiesta %.2f) ==%n", kind.id(),
				dim.id(), side, side, density);
		System.out.printf(Locale.ROOT, "Celle scritte: %,d (copertura %.2f%%), tile L0: %,d%n", r.cellsWritten(),
				100.0 * r.cellsWritten() / ((double) side * side), r.tiles());
		System.out.printf(Locale.ROOT, "Tempo: %.1f s (%.1f M celle/s, %.2f ms per tile L0)%n", sec,
				r.cellsWritten() / sec / 1e6, sec * 1000 / r.tiles());
		System.out.printf(Locale.ROOT, "  di cui generazione delle celle %.1f s, report allo store %.1f s, flush e chiusura "
						+ "(compressione, file) il resto%n", r.patternNanos() / 1e9, r.reportNanos() / 1e9);
		System.out.printf(Locale.ROOT, "Disco: %s%n", usage.describe().replace("\n", "; "));
		System.out.printf(Locale.ROOT, "Disco allocato (cluster da 4 KB): %.1f MB; byte medi per tile L0: %.0f%n",
				allocated / 1048576.0, usage.bytes()[0] / (double) Math.max(1, usage.files()[0]));
		System.out.printf(Locale.ROOT, "Heap: %d MB dopo GC prima, picco campionato %d MB%n", heapBefore >> 20,
				peak[0] >> 20);
	}

	// ------------------------------------------------------------------ simulazione della camera

	private void simulate(String name, Path world, int radius) {
		MapStorage storage = new MapStorage(world, io, StorageOptions.DEFAULT);
		TimedStore ow = new TimedStore(storage.dimension(DimKey.OVERWORLD));
		TimedStore nether = new TimedStore(storage.dimension(DimKey.NETHER));
		io.drain().join(); // indici letti
		ExecutorService converter = Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, "teoe-map-tiles");
			t.setDaemon(true);
			return t;
		});
		Object empty = new Object();
		AtomicInteger liveTextures = new AtomicInteger();
		TileCache.Backend<Object> backend = new TileCache.Backend<>() {
			@Override
			public Object create(TileKey key, int[] abgr) {
				liveTextures.incrementAndGet();
				return new Object(); // la VRAM non è nell'heap: si conta solo il numero
			}

			@Override
			public void update(Object handle, int[] abgr) {
			}

			@Override
			public void release(Object handle) {
				liveTextures.decrementAndGet();
			}
		};
		// Vista overlay (SPEC §7.3): Nether pieno ×8 sotto, tracce OW sopra.
		Layer[] layers = {
				new Layer(nether, new ChunkLayerStyle(0.45f, 1f, DimTransform.SCALE)),
				new Layer(ow, new ChunkLayerStyle(1f, 0.4f, 1))};
		try (TileCache<Object> cache = new TileCache<>(TileCacheOptions.DEFAULT, ColorPalette.defaults(), converter,
				backend, empty)) {
			Camera cam = new Camera();
			cam.setViewport(GUI_W, GUI_H, GUI_SCALE);
			cam.setPixelsPerChunk(cam.minPixelsPerChunk());
			System.out.printf(Locale.ROOT, "%n== Camera, %s, overlay, %d×%d px fisici ==%n", name,
					(int) (GUI_W * GUI_SCALE), (int) (GUI_H * GUI_SCALE));
			Run random = run(cache, cam, layers, FRAMES, new Random(SEED), radius, false);
			random.print("Pan e zoom casuali", cache);
			ow.reset();
			nether.reset();
			cam.setPixelsPerChunk(cam.minPixelsPerChunk());
			Run pan = run(cache, cam, layers, PAN_FRAMES, new Random(SEED + 1), radius, true);
			pan.print("Pan continuo al massimo zoom-out (60 s)", cache);
			long budget = TileCacheOptions.DEFAULT.dataBudgetBytes();
			assertTrue(random.maxDataBytes <= budget && pan.maxDataBytes <= budget, "cache dati oltre il budget");
			assertTrue(liveTextures.get() <= TileCacheOptions.DEFAULT.textureBudget());
		} finally {
			converter.shutdownNow();
			storage.closeAsync().join();
		}
	}

	private record Layer(TimedStore store, ChunkLayerStyle style) {
	}

	/** Un "frame" ogni 1/60 s: tickUploads, tile visibili di ogni layer richiesti alla cache, poi il movimento. */
	private Run run(TileCache<Object> cache, Camera cam, Layer[] layers, int frames, Random rnd, int radius,
			boolean panOnly) {
		Run run = new Run(frames);
		long hits0 = cache.hits();
		long misses0 = cache.misses();
		long loads0 = cache.stats().loads();
		long dataHits0 = cache.dataHits();
		Motion motion = new Motion(rnd, panOnly);
		resetPeaks();
		run.heapStart = usedAfterGc();
		long next = System.nanoTime();
		for (int f = 0; f < frames; f++) {
			long t0 = System.nanoTime();
			cache.tickUploads();
			int level = cam.levelWithin(cache.stats().textureBudget() * 3 / 4);
			int visible = 0;
			int ready = 0;
			for (Layer layer : layers) {
				int dataLevel = layer.style.dataLevel(level);
				ChunkRect rect = layer.style.toDataRect(cam.visibleRect());
				for (TileKey key : rect.tilesAt(dataLevel)) {
					if (!layer.store.hasTile(key)) {
						continue;
					}
					visible++;
					if (cache.getBestAvailable(layer.store, key) != null) {
						ready++;
					}
				}
			}
			long cpu = System.nanoTime() - t0;
			run.frame(f, cpu, level, visible, ready, cache.stats());
			motion.apply(cam, radius);
			if (f > 0 && f % 2000 == 0) {
				run.heapCheckpoints.add(usedAfterGc());
				next = System.nanoTime(); // il GC esplicito non conta come ritardo
			}
			next += FRAME_NANOS;
			long wait = next - System.nanoTime();
			if (wait > 0) {
				LockSupport.parkNanos(wait);
			} else if (wait < -FRAME_NANOS * 10) {
				next = System.nanoTime();
			}
		}
		run.heapEnd = usedAfterGc();
		run.heapPeakPools = poolPeaks();
		run.hits = cache.hits() - hits0;
		run.misses = cache.misses() - misses0;
		run.loads = cache.stats().loads() - loads0;
		run.dataHits = cache.dataHits() - dataHits0;
		List<Long> lat = new ArrayList<>();
		for (Layer layer : layers) {
			lat.addAll(layer.store.latencies());
		}
		run.latencies = lat.stream().mapToLong(Long::longValue).sorted().toArray();
		run.latencyByLevel = new long[Lod.MAX_LEVEL + 1][];
		for (int l = 0; l <= Lod.MAX_LEVEL; l++) {
			List<Long> byLevel = new ArrayList<>();
			for (Layer layer : layers) {
				byLevel.addAll(layer.store.latencies(l));
			}
			run.latencyByLevel[l] = byLevel.stream().mapToLong(Long::longValue).sorted().toArray();
		}
		return run;
	}

	/**
	 * Gesti casuali di 0,5-3 s: pan a velocità costante (2-40 px della GUI per frame) oppure zoom continuo del 3-5% per
	 * frame su un punto verso un livello di zoom scelto a caso (uniforme in scala logaritmica, quindi tutti i livelli
	 * LOD). Con {@code panOnly} solo pan, allo zoom attuale.
	 */
	private static final class Motion {
		private final Random rnd;
		private final boolean panOnly;
		private int left;
		private boolean zoom;
		private double vx;
		private double vy;
		private double target;
		private double step;
		private double px;
		private double py;

		Motion(Random rnd, boolean panOnly) {
			this.rnd = rnd;
			this.panOnly = panOnly;
		}

		void apply(Camera cam, int radius) {
			if (left-- <= 0) {
				left = 30 + rnd.nextInt(151);
				zoom = !panOnly && rnd.nextDouble() < 0.35;
				double angle = rnd.nextDouble() * Math.PI * 2;
				double speed = 2 + rnd.nextDouble() * 38;
				vx = Math.cos(angle) * speed;
				vy = Math.sin(angle) * speed;
				double lo = Math.log(cam.minPixelsPerChunk());
				double hi = Math.log(cam.maxPixelsPerChunk());
				target = Math.exp(lo + rnd.nextDouble() * (hi - lo));
				step = 1.03 + rnd.nextDouble() * 0.02;
				px = rnd.nextDouble() * GUI_W;
				py = rnd.nextDouble() * GUI_H;
			}
			if (zoom) {
				double ppc = cam.pixelsPerChunk();
				if (Math.abs(Math.log(ppc / target)) > Math.log(step)) {
					cam.zoomAt(ppc < target ? step : 1 / step, px, py);
				}
			} else {
				// Rimbalzo sui bordi dell'area con i dati: la camera resta sopra il dataset.
				double cx = cam.centerX() - vx / cam.pixelsPerChunk();
				double cz = cam.centerZ() - vy / cam.pixelsPerChunk();
				if (Math.abs(cx) > radius) {
					vx = -vx;
				}
				if (Math.abs(cz) > radius) {
					vy = -vy;
				}
				cam.panPixels(vx, vy);
			}
			// Lo zoom su un punto sposta il centro: la camera resta comunque sopra il dataset.
			cam.centerOn(Math.max(-radius, Math.min(radius, cam.centerX())),
					Math.max(-radius, Math.min(radius, cam.centerZ())));
		}
	}

	private static final class Run {
		final long[] cpu;
		final int[] levels = new int[Lod.MAX_LEVEL + 1];
		long visibleSum;
		int maxVisible;
		long readySum;
		int framesAllReady;
		long maxDataBytes;
		int maxTextures;
		int maxInFlight;
		long heapStart;
		long heapEnd;
		long heapPeakPools;
		long heapPeakSampled;
		final List<Long> heapCheckpoints = new ArrayList<>();
		long hits;
		long misses;
		long loads;
		long dataHits;
		long[] latencies;
		long[][] latencyByLevel;

		Run(int frames) {
			cpu = new long[frames];
		}

		void frame(int f, long nanos, int level, int visible, int ready, CacheStats s) {
			cpu[f] = nanos;
			levels[level]++;
			visibleSum += visible;
			maxVisible = Math.max(maxVisible, visible);
			readySum += ready;
			if (ready == visible) {
				framesAllReady++;
			}
			maxDataBytes = Math.max(maxDataBytes, s.dataBytes());
			maxTextures = Math.max(maxTextures, s.textures());
			maxInFlight = Math.max(maxInFlight, s.inFlight());
			if ((f & 15) == 0) {
				heapPeakSampled = Math.max(heapPeakSampled, used());
			}
		}

		void print(String title, TileCache<Object> cache) {
			int n = cpu.length;
			long[] sorted = cpu.clone();
			Arrays.sort(sorted);
			System.out.printf(Locale.ROOT, "-- %s: %d frame --%n", title, n);
			StringBuilder lv = new StringBuilder();
			for (int l = 0; l <= Lod.MAX_LEVEL; l++) {
				if (levels[l] > 0) {
					lv.append(String.format(Locale.ROOT, " L%d %.0f%%", l, 100.0 * levels[l] / n));
				}
			}
			System.out.printf(Locale.ROOT, "Livelli:%s%n", lv);
			System.out.printf(Locale.ROOT, "Tile visibili con dati: media %.1f, max %d; frame con tutto pronto %.1f%%%n",
					visibleSum / (double) n, maxVisible, 100.0 * framesAllReady / n);
			System.out.printf(Locale.ROOT, "Hit rate (get con texture pronta): %.2f%% (%,d hit, %,d miss); tile pronti %.2f%%%n",
					100.0 * hits / Math.max(1, hits + misses), hits, misses, 100.0 * readySum / Math.max(1, visibleSum));
			System.out.printf(Locale.ROOT, "Caricamenti %,d (dalla cache dati %,d = %.1f%%), in volo max %d%n", loads,
					dataHits, 100.0 * dataHits / Math.max(1, loads), maxInFlight);
			System.out.printf(Locale.ROOT, "loadTile: %,d letture, p50 %.2f ms, p99 %.2f ms, max %.2f ms%n",
					latencies.length, pct(latencies, 0.5), pct(latencies, 0.99), pct(latencies, 1));
			for (int l = 0; l <= Lod.MAX_LEVEL; l++) {
				long[] a = latencyByLevel[l];
				if (a.length > 0) {
					System.out.printf(Locale.ROOT, "  L%d: %,d letture, p50 %.2f ms, p99 %.2f ms%n", l, a.length,
							pct(a, 0.5), pct(a, 0.99));
				}
			}
			System.out.printf(Locale.ROOT, "CPU della cache per frame: media %.3f ms, p99 %.3f ms, max %.3f ms%n",
					Arrays.stream(cpu).average().orElse(0) / 1e6, sorted[(int) Math.min(n - 1, Math.floor(n * 0.99))] / 1e6,
					sorted[n - 1] / 1e6);
			System.out.printf(Locale.ROOT, "Cache: dati max %.1f MB (budget %d), texture max %d (budget %d); fine: %s%n",
					maxDataBytes / 1048576.0, TileCacheOptions.DEFAULT.dataBudgetBytes() >> 20, maxTextures,
					TileCacheOptions.DEFAULT.textureBudget(), cache.stats().describe());
			StringBuilder cp = new StringBuilder();
			for (long h : heapCheckpoints) {
				cp.append(' ').append(h >> 20);
			}
			System.out.printf(Locale.ROOT, "Heap dopo GC: inizio %d MB, ogni 2000 frame [%s ] MB, fine %d MB; picco "
							+ "campionato %d MB, somma dei picchi dei pool %d MB%n", heapStart >> 20, cp, heapEnd >> 20,
					heapPeakSampled >> 20, heapPeakPools >> 20);
		}
	}

	private static double pct(long[] sorted, double p) {
		if (sorted.length == 0) {
			return 0;
		}
		int i = (int) Math.min(sorted.length - 1, Math.max(0, Math.ceil(p * sorted.length) - 1));
		return sorted[i] / 1e6;
	}

	/** Store che misura la latenza di ogni {@code loadTile}: dalla richiesta al completamento (coda di IO compresa). */
	private static final class TimedStore implements DimensionStore {
		private final DimensionStore delegate;
		private final List<long[]> samples = new ArrayList<>();

		TimedStore(DimensionStore delegate) {
			this.delegate = delegate;
		}

		synchronized void reset() {
			samples.clear();
		}

		synchronized List<Long> latencies() {
			return samples.stream().map(s -> s[1]).toList();
		}

		synchronized List<Long> latencies(int level) {
			return samples.stream().filter(s -> s[0] == level).map(s -> s[1]).toList();
		}

		private synchronized void add(int level, long nanos) {
			samples.add(new long[] {level, nanos});
		}

		@Override
		public CompletableFuture<TileSnapshot> loadTile(TileKey key) {
			long t0 = System.nanoTime();
			return delegate.loadTile(key).whenComplete((s, e) -> add(key.level(), System.nanoTime() - t0));
		}

		@Override
		public DimKey dim() {
			return delegate.dim();
		}

		@Override
		public boolean reportInitial(int cx, int cz, com.teoe.map.core.CellState s) {
			return delegate.reportInitial(cx, cz, s);
		}

		@Override
		public boolean reportLateNew(int cx, int cz) {
			return delegate.reportLateNew(cx, cz);
		}

		@Override
		public boolean reportRecentOld(int cx, int cz) {
			return delegate.reportRecentOld(cx, cz);
		}

		@Override
		public void onChunkUnload(int cx, int cz) {
			delegate.onChunkUnload(cx, cz);
		}

		@Override
		public com.teoe.map.core.CellState get(int cx, int cz) {
			return delegate.get(cx, cz);
		}

		@Override
		public boolean hasTile(TileKey key) {
			return delegate.hasTile(key);
		}

		@Override
		public void addListener(TileChangeListener l) {
			delegate.addListener(l);
		}

		@Override
		public CompletableFuture<Void> flush() {
			return delegate.flush();
		}

		@Override
		public CompletableFuture<Void> rebuildPyramid() {
			return delegate.rebuildPyramid();
		}

		@Override
		public CompletableFuture<Void> closeAsync() {
			return delegate.closeAsync();
		}
	}

	// ------------------------------------------------------------------ utilità

	private static long used() {
		Runtime rt = Runtime.getRuntime();
		return rt.totalMemory() - rt.freeMemory();
	}

	private static long usedAfterGc() {
		for (int i = 0; i < 3; i++) {
			System.gc();
			LockSupport.parkNanos(20_000_000L);
		}
		return used();
	}

	private static void resetPeaks() {
		for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
			if (p.getType() == MemoryType.HEAP) {
				p.resetPeakUsage();
			}
		}
	}

	private static long poolPeaks() {
		long sum = 0;
		for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
			if (p.getType() == MemoryType.HEAP) {
				sum += p.getPeakUsage().getUsed();
			}
		}
		return sum;
	}

	/** Spazio allocato stimato: ogni file arrotondato al cluster. */
	private static long allocatedBytes(Path root, int cluster) throws IOException {
		if (!Files.exists(root)) {
			return 0;
		}
		try (Stream<Path> files = Files.walk(root)) {
			return files.filter(Files::isRegularFile).mapToLong(p -> {
				try {
					long size = Files.size(p);
					return (size + cluster - 1) / cluster * cluster;
				} catch (IOException e) {
					return 0;
				}
			}).sum();
		}
	}

	private static String machine() {
		Runtime rt = Runtime.getRuntime();
		return String.format(Locale.ROOT, "Macchina: %s %s (%s), %d CPU logiche, JVM %s %s, heap max %d MB",
				System.getProperty("os.name"), System.getProperty("os.version"), System.getProperty("os.arch"),
				rt.availableProcessors(), System.getProperty("java.vm.name"), System.getProperty("java.version"),
				rt.maxMemory() >> 20);
	}
}
