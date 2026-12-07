package com.teoe.map.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.teoe.map.core.DimKey;
import com.teoe.map.importer.ImportRunner.DimResult;
import com.teoe.map.importer.ImportRunner.Phase;
import com.teoe.map.importer.ImportRunner.Result;
import com.teoe.map.importer.XaeroPlusSource.Database;
import com.teoe.map.storage.AtomicFiles;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StorageOptions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Benchmark dell'import di XaeroPlus (WP-98) su {@value #ROWS} righe sintetiche in Overworld, nei quattro database:
 * PaletteNewChunks sulle quattro highway degli assi, l'inverso sulle quattro diagonali, OldChunks su passeggiate casuali,
 * OldBiomes in un quadrato pieno attorno allo spawn (le sovrapposizioni danno gli scarti). Misura il tempo dell'import
 * (con backup di una mappa di tEoE già presente) e la memoria viva (heap dopo un GC, campionato ogni 2 s).
 * {@code ./gradlew :1.21.11:benchTest --tests '*ImportBenchTest*'}; dati in {@code build/bench-data}.
 */
@Tag("bench")
class ImportBenchTest {
	private static final int ROWS = 10_000_000;

	@Test
	void tenMillionRows() throws Exception {
		Path base = Path.of(System.getProperty("teoe_map.bench.dir", System.getProperty("java.io.tmpdir")))
				.resolve("import-bench");
		AtomicFiles.deleteRecursively(base);
		Path xaero = base.resolve("XaeroWorldMap").resolve("Multiplayer_2b2t.org");
		Files.createDirectories(xaero);
		String ow = DimKey.OVERWORLD.id();
		Random rnd = new Random(98);
		long t0 = System.nanoTime();
		// 4 highway degli assi, larghe 4 chunk, lunghe 250.000: 4 milioni
		write(xaero, Database.PALETTE_NEW, ow, axes(250_000, 4));
		// 4 diagonali larghe 3 chunk, lunghe 250.000: 3 milioni
		write(xaero, Database.PALETTE_INVERSE, ow, diagonals(250_000, 3));
		// passeggiate casuali: 2 milioni
		write(xaero, Database.OLD_CHUNKS, ow, walks(rnd, 2_000_000, 400, 200_000));
		// quadrato attorno allo spawn: 1 milione
		write(xaero, Database.OLD_BIOMES, ow, square(500));
		long sizes = 0;
		for (Database d : Database.values()) {
			sizes += Files.size(xaero.resolve(d.fileName()));
		}
		System.out.printf("Database creati in %.1f s: %,d byte%n", (System.nanoTime() - t0) / 1e9, sizes);

		try (IoExecutor io = new IoExecutor()) {
			Path world = base.resolve("teoe_map").resolve("2b2t.org_25565");
			// una mappa di tEoE già presente (20.000 celle sparse, quasi un tile L0 ciascuna), per il backup e il merge;
			// flush ogni 200 celle: i tile dirty restano in RAM fino alla scrittura
			MapStorage pre = new MapStorage(world, io, StorageOptions.DEFAULT);
			Random r2 = new Random(1);
			for (int i = 0; i < 20_000; i++) {
				pre.dimension(DimKey.OVERWORLD).reportInitial(r2.nextInt(200_000) - 100_000,
						r2.nextInt(200_000) - 100_000, com.teoe.map.core.CellState.OLD);
				if (i % 200 == 199) {
					pre.flushAll().get(1, TimeUnit.MINUTES);
				}
			}
			pre.closeAsync().get(5, TimeUnit.MINUTES);

			MapStorage storage = new MapStorage(world, io, StorageOptions.DEFAULT);
			AtomicLong peakLive = new AtomicLong();
			Thread sampler = new Thread(() -> {
				Runtime rt = Runtime.getRuntime();
				while (!Thread.currentThread().isInterrupted()) {
					System.gc();
					peakLive.accumulateAndGet(rt.totalMemory() - rt.freeMemory(), Math::max);
					try {
						Thread.sleep(2000);
					} catch (InterruptedException e) {
						return;
					}
				}
			});
			System.gc();
			long baseline = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
			sampler.start();
			long t1 = System.nanoTime();
			ImportRunner run = ImportRunner.start(storage, io, new ImportRunner.Options(xaero,
					EnumSet.allOf(Database.class), true), LocalDateTime.now());
			Result res = run.future().get(2, TimeUnit.HOURS);
			long elapsed = System.nanoTime() - t1;
			storage.closeAsync().get(5, TimeUnit.MINUTES);
			sampler.interrupt();
			sampler.join();
			assertEquals(Phase.DONE, res.phase(), String.valueOf(res.error()));
			DimResult d = res.dims().getFirst();
			System.out.printf("Import: %,d righe in %.1f s (%,.0f righe/s), backup %s%n", d.rows(), elapsed / 1e9,
					d.rows() / (elapsed / 1e9), res.backup());
			System.out.printf("Scritte %,d (NEW %,d, OLD %,d, OLD_GEN %,d), già presenti %,d, scartate %,d + %,d%n",
					d.writtenTotal(), d.written(com.teoe.map.core.CellState.NEW),
					d.written(com.teoe.map.core.CellState.OLD), d.written(com.teoe.map.core.CellState.OLD_GEN),
					d.alreadyPresent(), d.discardedNewOldGen(), d.discardedNewInverse());
			System.out.printf("Heap vivo: %d MB prima, massimo %d MB durante l'import (campioni dopo un GC ogni 2 s)%n",
					baseline >> 20, peakLive.get() >> 20);
		}
		if (!Boolean.getBoolean("teoe_map.benchKeep")) {
			AtomicFiles.deleteRecursively(base);
		}
	}

	private static void write(Path folder, Database db, String dim, long[] xz) throws Exception {
		try (Connection c = TestDbs.connect(folder.resolve(db.fileName()))) {
			try (Statement s = c.createStatement()) {
				s.execute("PRAGMA synchronous = OFF");
				s.execute("PRAGMA journal_mode = OFF");
			}
			TestDbs.createV2(c, 2, dim);
			TestDbs.insert(c, dim, sorted(xz));
			try (Statement s = c.createStatement()) {
				s.execute("PRAGMA journal_mode = WAL"); // come XaeroPlus
			}
		}
	}

	/** Le coppie ordinate per (x, z): l'inserimento in una b-tree in ordine è molto più veloce. */
	private static long[] sorted(long[] xz) {
		long[] keys = new long[xz.length / 2];
		for (int i = 0; i < keys.length; i++) {
			keys[i] = (xz[2 * i] + (1L << 31)) << 32 | (xz[2 * i + 1] + (1L << 31));
		}
		Arrays.sort(keys);
		long[] out = new long[xz.length];
		for (int i = 0; i < keys.length; i++) {
			out[2 * i] = (keys[i] >>> 32) - (1L << 31);
			out[2 * i + 1] = (keys[i] & 0xFFFFFFFFL) - (1L << 31);
		}
		return out;
	}

	private static long[] axes(int length, int width) {
		long[] xz = new long[2 * 4 * length * width];
		int k = 0;
		for (int i = 1; i <= length; i++) {
			for (int w = 0; w < width; w++) {
				long[][] p = {{i, w}, {-i, w}, {w, i}, {w, -i}};
				for (long[] q : p) {
					xz[k++] = q[0];
					xz[k++] = q[1];
				}
			}
		}
		return xz;
	}

	private static long[] diagonals(int length, int width) {
		long[] xz = new long[2 * 4 * length * width];
		int k = 0;
		for (int i = 1; i <= length; i++) {
			for (int w = 0; w < width; w++) {
				long[][] p = {{i + w, i}, {-i - w, i}, {i + w, -i}, {-i - w, -i}};
				for (long[] q : p) {
					xz[k++] = q[0];
					xz[k++] = q[1];
				}
			}
		}
		return xz;
	}

	private static long[] walks(Random rnd, int total, int walks, int range) {
		long[] xz = new long[2 * total];
		int per = total / walks;
		int k = 0;
		for (int w = 0; w < walks; w++) {
			long x = rnd.nextInt(2 * range) - range;
			long z = rnd.nextInt(2 * range) - range;
			double dir = rnd.nextDouble() * Math.PI * 2;
			for (int i = 0; i < per; i++) {
				dir += rnd.nextGaussian() * 0.1;
				x += Math.round(Math.cos(dir) * 1.4);
				z += Math.round(Math.sin(dir) * 1.4);
				xz[k++] = x;
				xz[k++] = z;
			}
		}
		return Arrays.copyOf(xz, k);
	}

	private static long[] square(int half) {
		long[] xz = new long[2 * (2 * half) * (2 * half)];
		int k = 0;
		for (int x = -half; x < half; x++) {
			for (int z = -half; z < half; z++) {
				xz[k++] = x;
				xz[k++] = z;
			}
		}
		return xz;
	}
}
