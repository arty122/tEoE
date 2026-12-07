package com.teoe.map.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.importer.ImportRunner.Phase;
import com.teoe.map.importer.ImportRunner.Result;
import com.teoe.map.importer.XaeroPlusSource.Database;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StorageOptions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Memoria dell'import di XaeroPlus (WP-98) con i dati della forma peggiore per le bande: una "highway" lungo z di
 * {@value #LENGTH} chunk in una sola colonna di {@code x}, cioè {@value #TILES} tile L0 nella stessa banda. Tenere i
 * segnali di tutta la banda (32 KB per tile) chiederebbe ~100 MB; l'import li tiene per un tile alla volta. Gira con
 * {@code ./gradlew heapTest} (anche dentro {@code build}), in una JVM con {@code -Xmx112m}.
 */
@Tag("heap")
class ImportHeapTest {
	private static final int LENGTH = 800_000;
	private static final int TILES = LENGTH / 256;

	@TempDir
	Path tmp;

	@Test
	void aHighwayAlongZFitsInASmallHeap() throws Exception {
		Path xaero = tmp.resolve("XaeroWorldMap").resolve("Multiplayer_2b2t.org");
		Files.createDirectories(xaero);
		String ow = DimKey.OVERWORLD.id();
		try (Connection c = TestDbs.connect(xaero.resolve(Database.PALETTE_NEW.fileName()))) {
			try (Statement s = c.createStatement()) {
				s.execute("PRAGMA synchronous = OFF");
			}
			TestDbs.createV2(c, 2, ow);
			long[] xz = new long[2 * 100_000];
			for (int from = -LENGTH / 2; from < LENGTH / 2; from += 100_000) {
				for (int i = 0; i < 100_000; i++) {
					xz[2 * i] = 7;
					xz[2 * i + 1] = from + i;
				}
				TestDbs.insert(c, ow, xz);
			}
		}
		try (IoExecutor io = new IoExecutor()) {
			MapStorage storage = new MapStorage(tmp.resolve("teoe_map").resolve("w"), io, StorageOptions.DEFAULT);
			long t0 = System.nanoTime();
			ImportRunner r = ImportRunner.start(storage, io, new ImportRunner.Options(xaero,
					EnumSet.allOf(Database.class), false), LocalDateTime.now());
			Result res = r.future().get(10, TimeUnit.MINUTES);
			storage.closeAsync().get(1, TimeUnit.MINUTES);
			Runtime rt = Runtime.getRuntime();
			System.out.printf("Import di una highway di %,d chunk (%,d tile) in %.1f s, heap massimo %d MB%n", LENGTH,
					TILES, (System.nanoTime() - t0) / 1e9, rt.maxMemory() >> 20);
			assertEquals(Phase.DONE, res.phase(), String.valueOf(res.error()));
			assertEquals(LENGTH, res.dims().getFirst().written(CellState.NEW));
		}
	}
}
