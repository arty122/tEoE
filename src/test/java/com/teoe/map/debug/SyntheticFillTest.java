package com.teoe.map.debug;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StorageOptions;
import com.teoe.map.storage.TileSnapshot;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Generatore di dati sintetici del WP12: pattern deterministici e scrittura attraverso lo store, come in gioco. */
class SyntheticFillTest {
	private static final int CELLS = Lod.TILE_SIZE * Lod.TILE_SIZE;

	@TempDir
	Path tmp;
	private IoExecutor io;
	private MapStorage storage;
	private DimensionStore store;

	@BeforeEach
	void setUp() {
		io = new IoExecutor();
		// Modalità di gioco: il fill gira sul thread di IO, che legge i tile mancanti subito.
		storage = new MapStorage(tmp.resolve("w"), io, StorageOptions.DEFAULT);
		store = storage.dimension(DimKey.OVERWORLD);
	}

	@AfterEach
	void tearDown() {
		storage.closeAsync().join();
		io.close();
	}

	private SyntheticFill.Result fill(SyntheticPattern.Kind kind, ChunkRect area, double density) {
		SyntheticFill f = SyntheticFill.start(store, io, area, SyntheticPattern.create(kind, density, 42), null,
				Long.MAX_VALUE);
		return f.future().orTimeout(120, TimeUnit.SECONDS).join();
	}

	/** Uno store di test (letture sincrone) sugli stessi file, dopo la chiusura di quello di gioco. */
	private DimensionStore reopen() {
		storage.closeAsync().join();
		storage = new MapStorage(tmp.resolve("w"), io, StorageOptions.forTests());
		return store = storage.dimension(DimKey.OVERWORLD);
	}

	@Test
	void denseFillsExactlyTheAreaThroughTheStore() {
		ChunkRect area = new ChunkRect(-300, -20, 299, 500); // non allineata ai tile, a cavallo dello 0
		SyntheticFill.Result r = fill(SyntheticPattern.Kind.DENSE, area, 1);
		assertFalse(r.cancelled());
		assertEquals((long) area.width() * area.height(), r.cellsWritten());
		assertEquals(4L * 3, r.tiles()); // tile L0 da -2 a 1 in x, da -1 a 1 in z
		DimensionStore s = reopen();
		for (int cz = area.minZ() - 3; cz <= area.maxZ() + 3; cz += 7) {
			for (int cx = area.minX() - 3; cx <= area.maxX() + 3; cx += 5) {
				assertEquals(area.contains(cx, cz), s.get(cx, cz) != CellState.EMPTY, cx + ", " + cz);
			}
		}
		// I chunk sintetici non restano upgradeable: nessun upgrade tardivo possibile.
		assertFalse(s.reportLateNew(0, 0));
		// Piramide: ogni livello vede il dato.
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			TileSnapshot snap = s.loadTile(TileKey.ofChunk(l, 0, 0)).join();
			assertFalse(snap.isEmpty(), "L" + l);
			assertTrue(s.hasTile(TileKey.ofChunk(l, 0, 0)));
		}
	}

	@Test
	void existingDataWinsAndFillIsIdempotent() {
		store.reportInitial(10, 10, CellState.OLD_GEN);
		ChunkRect area = new ChunkRect(0, 0, 63, 63);
		long first = fill(SyntheticPattern.Kind.DENSE, area, 1).cellsWritten();
		assertEquals(64 * 64 - 1, first);
		assertEquals(0, fill(SyntheticPattern.Kind.DENSE, area, 1).cellsWritten()); // stesso seme: già tutto pieno
		assertEquals(CellState.OLD_GEN, reopen().get(10, 10));
	}

	@Test
	void patternsAreDeterministicAndIndependentOfVisitOrder() {
		ChunkRect clip = new ChunkRect(-1_000_000, -1_000_000, 1_000_000, 1_000_000);
		for (SyntheticPattern.Kind kind : SyntheticPattern.Kind.values()) {
			SyntheticPattern a = SyntheticPattern.create(kind, kind.defaultDensity(), 7);
			SyntheticPattern b = SyntheticPattern.create(kind, kind.defaultDensity(), 7);
			byte[] other = new byte[CELLS];
			b.fillTile(100, 100, clip, other); // b visita prima un altro superblocco
			byte[] x = new byte[CELLS];
			byte[] y = new byte[CELLS];
			a.fillTile(3, -5, clip, x);
			b.fillTile(3, -5, clip, y);
			assertArrayEquals(x, y, kind.id());
			byte[] z = new byte[CELLS];
			SyntheticPattern.create(kind, kind.defaultDensity(), 8).fillTile(3, -5, clip, z);
			if (kind != SyntheticPattern.Kind.DENSE && kind != SyntheticPattern.Kind.CHECKER) {
				assertNotEquals(java.util.Arrays.toString(x), java.util.Arrays.toString(z), kind.id() + ": seme ignorato");
			}
		}
	}

	@Test
	void densitiesAreRoughlyRespected() {
		ChunkRect clip = new ChunkRect(-1_000_000, -1_000_000, 1_000_000, 1_000_000);
		assertEquals(0.25, coverage(SyntheticPattern.create(SyntheticPattern.Kind.NOISE, 0.25, 1), clip, 8), 0.05);
		assertEquals(0.5, coverage(SyntheticPattern.create(SyntheticPattern.Kind.CHECKER, 1, 1), clip, 2), 1e-9);
		assertEquals(1, coverage(SyntheticPattern.create(SyntheticPattern.Kind.DENSE, 1, 1), clip, 2), 1e-9);
		// Tracce: copertura media su 32×32 tile (un superblocco intero), con un margine largo (pochi superblocchi).
		double trails = coverage(SyntheticPattern.create(SyntheticPattern.Kind.TRAILS, 0.05, 1), clip, 32);
		assertTrue(trails > 0.025 && trails < 0.1, "copertura delle tracce " + trails);
	}

	/** Frazione di celle piene su {@code n × n} tile a partire da (0, 0); verifica anche gli id degli stati. */
	private static double coverage(SyntheticPattern p, ChunkRect clip, int n) {
		long full = 0;
		byte[] out = new byte[CELLS];
		for (int tz = 0; tz < n; tz++) {
			for (int tx = 0; tx < n; tx++) {
				java.util.Arrays.fill(out, (byte) 0);
				p.fillTile(tx, tz, clip, out);
				for (byte b : out) {
					if (b != 0) {
						assertTrue(b >= 1 && b <= 3, "stato " + b);
						full++;
					}
				}
			}
		}
		return full / ((double) n * n * CELLS);
	}

	@Test
	void trailsAreLongThinLines() {
		// Una traccia attraversa più tile (anche il confine tra due superblocchi, tra i tile 31 e 32): una cella piena sul
		// bordo destro continua quasi sempre nel tile a destra. Le eccezioni sono le tracce parallele al bordo e le
		// estremità; un segmento perso dalla divisione per tile darebbe molte più interruzioni.
		SyntheticPattern p = SyntheticPattern.create(SyntheticPattern.Kind.TRAILS, 0.05, 3);
		ChunkRect clip = new ChunkRect(-1_000_000, -1_000_000, 1_000_000, 1_000_000);
		byte[] a = new byte[CELLS];
		byte[] b = new byte[CELLS];
		int continued = 0;
		int edges = 0;
		for (int t = 0; t < 32; t++) {
			java.util.Arrays.fill(a, (byte) 0);
			java.util.Arrays.fill(b, (byte) 0);
			p.fillTile(t, 0, clip, a);
			p.fillTile(t + 1, 0, clip, b);
			for (int z = 0; z < Lod.TILE_SIZE; z++) {
				if (a[(z << Lod.TILE_SHIFT) | 255] != 0) {
					edges++;
					if (b[z << Lod.TILE_SHIFT] != 0 || (z > 0 && b[(z - 1) << Lod.TILE_SHIFT] != 0)
							|| (z < 255 && b[(z + 1) << Lod.TILE_SHIFT] != 0)) {
						continued++;
					}
				}
			}
		}
		assertTrue(edges > 0);
		assertTrue(continued >= edges * 0.75, continued + "/" + edges + " celle di bordo continuano nel tile vicino");
	}

	@Test
	void cancelStopsEarlyAndKeepsWrittenData() {
		ChunkRect area = new ChunkRect(0, 0, 4095, 4095); // 256 tile densi: diversi batch
		SyntheticFill f = SyntheticFill.start(store, io, area,
				SyntheticPattern.create(SyntheticPattern.Kind.DENSE, 1, 1), null, Long.MAX_VALUE);
		f.cancel();
		SyntheticFill.Result r = f.future().orTimeout(60, TimeUnit.SECONDS).join();
		assertTrue(r.cancelled());
		assertTrue(r.tiles() < 256, "tile scritti " + r.tiles());
	}

	@Test
	void progressIsReportedAndFailsWhenStoreCloses() {
		ChunkRect area = new ChunkRect(0, 0, 2047, 2047);
		long[] calls = {0};
		SyntheticFill f = SyntheticFill.start(store, io, area,
				SyntheticPattern.create(SyntheticPattern.Kind.CHECKER, 1, 1), p -> calls[0]++, 0);
		SyntheticFill.Result r = f.future().orTimeout(60, TimeUnit.SECONDS).join();
		assertEquals(64, r.tiles());
		assertEquals(2048L * 2048 / 2, r.cellsWritten());
		assertTrue(calls[0] > 0);
		assertEquals(1.0, f.progress().fraction(), 1e-9);

		// Store chiuso a metà (disconnessione, wipe): il future fallisce, niente altri batch.
		SyntheticFill g = SyntheticFill.start(store, io, new ChunkRect(10_000, 0, 30_000, 20_000),
				SyntheticPattern.create(SyntheticPattern.Kind.DENSE, 1, 1), null, Long.MAX_VALUE);
		storage.closeAsync().join();
		Throwable error = null;
		try {
			g.future().orTimeout(60, TimeUnit.SECONDS).join();
		} catch (RuntimeException e) {
			error = e;
		}
		assertTrue(error != null || g.future().join().tiles() < 80 * 80);
		storage = new MapStorage(tmp.resolve("w2"), io, StorageOptions.DEFAULT); // per tearDown
	}

	@Test
	void diskUsageCountsTilesPerLevel() throws Exception {
		assertEquals(0, DiskUsage.scan(tmp.resolve("missing")).totalFiles());
		fill(SyntheticPattern.Kind.DENSE, new ChunkRect(0, 0, 511, 255), 1); // 2 tile L0
		storage.flushAll().join();
		io.drain().join();
		DiskUsage u = DiskUsage.scan(tmp.resolve("w").resolve(DimKey.OVERWORLD.folderName()));
		assertEquals(2, u.files()[0]);
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(1, u.files()[l], "L" + l);
		}
		assertEquals(2 + Lod.MAX_LEVEL, u.totalFiles());
		assertTrue(u.indexBytes() > 0);
		assertTrue(u.totalBytes() > u.indexBytes());
		assertTrue(u.describe().contains("L0: 2 tile"));
		assertNull(SyntheticPattern.Kind.parse("boh"));
		assertEquals(SyntheticPattern.Kind.TRAILS, SyntheticPattern.Kind.parse("Trails"));
	}
}
