package com.teoe.map.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.importer.ImportRunner.DimResult;
import com.teoe.map.importer.ImportRunner.Phase;
import com.teoe.map.importer.ImportRunner.Result;
import com.teoe.map.importer.XaeroPlusSource.Database;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StorageOptions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Import di XaeroPlus (WP-98) con un {@code TileStore} vero in una cartella temporanea: merge (le celle già piene, anche
 * solo sul disco, non cambiano), esiti, bande ai bordi dei tile e coordinate negative, database saltati, interruzione,
 * backup, riepilogo. I database di XaeroPlus non cambiano.
 */
class ImportRunnerTest {
	private static final String OW = DimKey.OVERWORLD.id();
	private static final String NETHER = DimKey.NETHER.id();
	private static final String END = DimKey.END.id();
	private static final LocalDateTime TIME = LocalDateTime.of(2026, 12, 7, 15, 30, 45);

	@TempDir
	Path tmp;
	private IoExecutor io;
	private Path worldRoot;
	private Path xaero;

	@BeforeEach
	void setUp() throws Exception {
		io = new IoExecutor();
		worldRoot = tmp.resolve("teoe_map").resolve("2b2t.org_25565");
		xaero = tmp.resolve("XaeroWorldMap").resolve("Multiplayer_2b2t.org");
		Files.createDirectories(xaero);
	}

	@AfterEach
	void tearDown() {
		io.close();
	}

	/** Uno storage del mondo che alla chiusura aspetta il flush finale (così lo storage dopo legge i dati sul disco). */
	private record Closing(MapStorage s) implements AutoCloseable {
		@Override
		public void close() throws Exception {
			s.closeAsync().get(30, TimeUnit.SECONDS);
		}
	}

	private Closing storage() {
		return new Closing(new MapStorage(worldRoot, io, StorageOptions.forTests()));
	}

	private void db(Database db, String dim, long... xz) throws Exception {
		try (Connection c = TestDbs.connect(xaero.resolve(db.fileName()))) {
			TestDbs.createV2(c, 2, dim);
			TestDbs.insert(c, dim, xz);
		}
	}

	private Result run(MapStorage storage) throws Exception {
		ImportRunner r = ImportRunner.start(storage, io, new ImportRunner.Options(xaero), TIME);
		return r.future().get(120, TimeUnit.SECONDS);
	}

	private static DimResult dim(Result r, DimKey dim) {
		return r.dims().stream().filter(d -> d.dim().equals(dim)).findFirst().orElseThrow();
	}

	/** Lo stato di un chunk dopo l'import, da uno storage riaperto (quindi dal disco). */
	private CellState onDisk(DimKey dim, int cx, int cz) throws Exception {
		try (Closing c = storage()) {
			MapStorage s = c.s();
			return s.dimension(dim).get(cx, cz);
		}
	}

	@Test
	void everyOutcomeIsWrittenAndDiscardsAreCounted() throws Exception {
		// (0,0) N; (1,0) G; (2,0) I; (3,0) N+G; (4,0) N+I; (5,0) G+I; (6,0) N+I+G; (7,0) solo OldBiomes
		db(Database.PALETTE_NEW, OW, 0, 0, 3, 0, 4, 0, 6, 0);
		db(Database.OLD_CHUNKS, OW, 1, 0, 3, 0, 5, 0, 6, 0);
		db(Database.PALETTE_INVERSE, OW, 2, 0, 4, 0, 5, 0, 6, 0);
		db(Database.OLD_BIOMES, OW, 7, 0);
		Path[] files = Stream.of(Database.values()).map(d -> xaero.resolve(d.fileName())).toArray(Path[]::new);
		String[] before = new String[files.length];
		for (int i = 0; i < files.length; i++) {
			before[i] = TestDbs.hash(files[i]);
		}
		Result r;
		try (Closing c = storage()) {
			MapStorage s = c.s();
			r = run(s);
		}
		assertEquals(Phase.DONE, r.phase(), String.valueOf(r.error()));
		assertEquals(CellState.NEW, onDisk(DimKey.OVERWORLD, 0, 0));
		assertEquals(CellState.OLD_GEN, onDisk(DimKey.OVERWORLD, 1, 0));
		assertEquals(CellState.OLD, onDisk(DimKey.OVERWORLD, 2, 0));
		assertEquals(CellState.EMPTY, onDisk(DimKey.OVERWORLD, 3, 0), "N e G scartato");
		assertEquals(CellState.EMPTY, onDisk(DimKey.OVERWORLD, 4, 0), "N e I scartato");
		assertEquals(CellState.OLD_GEN, onDisk(DimKey.OVERWORLD, 5, 0));
		assertEquals(CellState.EMPTY, onDisk(DimKey.OVERWORLD, 6, 0), "N, I e G: scartato come N e G");
		assertEquals(CellState.OLD_GEN, onDisk(DimKey.OVERWORLD, 7, 0), "OldBiomes in Overworld");
		DimResult ow = dim(r, DimKey.OVERWORLD);
		assertEquals(1, ow.written(CellState.NEW));
		assertEquals(3, ow.written(CellState.OLD_GEN));
		assertEquals(1, ow.written(CellState.OLD));
		assertEquals(2, ow.discardedNewOldGen());
		assertEquals(1, ow.discardedNewInverse());
		assertEquals(0, ow.alreadyPresent());
		assertEquals(13, ow.rows());
		assertNotNull(r.backup(), "backup sempre (WP-99)");
		for (int i = 0; i < files.length; i++) {
			assertEquals(before[i], TestDbs.hash(files[i]), "il database " + files[i].getFileName() + " non cambia");
		}
	}

	@Test
	void oldBiomesIsIgnoredOutsideTheOverworldAndCustomDimsAreSkipped() throws Exception {
		db(Database.OLD_BIOMES, NETHER, 1, 1);
		db(Database.OLD_CHUNKS, END, 2, 2);
		db(Database.OLD_CHUNKS, "custom:dim", 3, 3);
		Result r;
		try (Closing c = storage()) {
			MapStorage s = c.s();
			r = run(s);
		}
		assertEquals(Phase.DONE, r.phase());
		assertEquals(CellState.EMPTY, onDisk(DimKey.NETHER, 1, 1));
		assertEquals(CellState.OLD_GEN, onDisk(DimKey.END, 2, 2));
		assertEquals(List.of(DimKey.END), r.dims().stream().map(DimResult::dim).toList());
		assertFalse(Files.exists(worldRoot.resolve("custom_dim")));
	}

	@Test
	void existingCellsWinEvenWhenOnlyOnDisk() throws Exception {
		try (Closing c = storage()) {
			MapStorage s = c.s();
			DimensionStore st = s.dimension(DimKey.NETHER);
			st.reportInitial(10, 10, CellState.OLD);
			st.reportInitial(-300, 5, CellState.NEW);
			s.flushAll().get(10, TimeUnit.SECONDS);
		}
		db(Database.PALETTE_NEW, NETHER, 10, 10, -300, 5, 11, 10);
		db(Database.PALETTE_INVERSE, NETHER, -300, 6);
		Result r;
		try (Closing c = storage()) { // storage nuovo: le celle sono solo sul disco
			MapStorage s = c.s();
			r = run(s);
			// le celle importate non sono upgradeable: niente SOFT_OLD dalla sessione
			assertFalse(s.dimension(DimKey.NETHER).reportSoftOld(-300, 6));
		}
		assertEquals(CellState.OLD, onDisk(DimKey.NETHER, 10, 10), "tEoE vince");
		assertEquals(CellState.NEW, onDisk(DimKey.NETHER, -300, 5));
		assertEquals(CellState.NEW, onDisk(DimKey.NETHER, 11, 10));
		assertEquals(CellState.OLD, onDisk(DimKey.NETHER, -300, 6));
		DimResult n = dim(r, DimKey.NETHER);
		assertEquals(2, n.alreadyPresent());
		assertEquals(2, n.writtenTotal());
	}

	@Test
	void tileEdgesNegativeCoordinatesAndALongLineMatchAnInMemoryMerge() throws Exception {
		Random rnd = new Random(42);
		Map<Database, long[]> data = new HashMap<>();
		Map<Long, Integer> signals = new HashMap<>();
		for (Database d : List.of(Database.PALETTE_NEW, Database.PALETTE_INVERSE, Database.OLD_CHUNKS)) {
			int n = 6000;
			long[] xz = new long[2 * n + 2 * 600 + 2 * 16];
			int k = 0;
			for (int i = 0; i < n; i++) { // sparsi in ±1000 chunk
				xz[k++] = rnd.nextInt(2001) - 1000;
				xz[k++] = rnd.nextInt(2001) - 1000;
			}
			for (int i = 0; i < 600; i++) { // una "highway" lungo z, colonna x = -1, su molti tile
				xz[k++] = -1;
				xz[k++] = -30_000 + 100L * i + d.ordinal();
			}
			long[] edges = {-257, -256, -255, -1, 0, 255, 256, 257};
			for (int i = 0; i < 8; i++) { // bordi dei tile
				xz[k++] = edges[i];
				xz[k++] = edges[(i + d.ordinal()) % 8];
			}
			data.put(d, xz);
			db(d, OW, xz);
			for (int i = 0; i < xz.length; i += 2) {
				signals.merge(xz[i] << 32 | (xz[i + 1] & 0xFFFFFFFFL), d.signal(), (a, b) -> a | b);
			}
		}
		Result r;
		try (Closing c = storage()) {
			MapStorage s = c.s();
			r = run(s);
		}
		assertEquals(Phase.DONE, r.phase(), String.valueOf(r.error()));
		long[] expected = new long[CellState.values().length];
		long discarded = 0;
		try (Closing c = storage()) {
			MapStorage s = c.s();
			DimensionStore st = s.dimension(DimKey.OVERWORLD);
			for (Map.Entry<Long, Integer> e : signals.entrySet()) {
				int cx = (int) (e.getKey() >> 32);
				int cz = (int) (long) e.getKey();
				CellState want = XaeroPlusMerge.outcome(e.getValue()).state();
				assertEquals(want == null ? CellState.EMPTY : want, st.get(cx, cz), "chunk " + cx + ", " + cz);
				if (want != null) {
					expected[want.ordinal()]++;
				} else {
					discarded++;
				}
			}
		}
		DimResult ow = dim(r, DimKey.OVERWORLD);
		for (CellState s : List.of(CellState.NEW, CellState.OLD, CellState.OLD_GEN)) {
			assertEquals(expected[s.ordinal()], ow.written(s), s.name());
		}
		assertEquals(discarded, ow.discardedNewOldGen() + ow.discardedNewInverse());
		assertEquals(data.values().stream().mapToLong(a -> a.length / 2).sum(), ow.rows() + duplicates(data));
	}

	/** Righe duplicate nei dati di prova (INSERT OR IGNORE le scarta). */
	private static long duplicates(Map<Database, long[]> data) {
		long dup = 0;
		for (long[] xz : data.values()) {
			java.util.Set<Long> seen = new java.util.HashSet<>();
			for (int i = 0; i < xz.length; i += 2) {
				if (!seen.add(xz[i] << 32 | (xz[i + 1] & 0xFFFFFFFFL))) {
					dup++;
				}
			}
		}
		return dup;
	}

	@Test
	void badDatabasesAreSkippedAndTheOthersImported() throws Exception {
		db(Database.PALETTE_NEW, OW, 1, 1);
		Files.writeString(xaero.resolve(Database.OLD_CHUNKS.fileName()), "x".repeat(200));
		try (Connection c = TestDbs.connect(xaero.resolve(Database.PALETTE_INVERSE.fileName()))) {
			TestDbs.createV2(c, 7, OW);
			TestDbs.insert(c, OW, 1, 1);
		}
		Result r;
		try (Closing c = storage()) {
			MapStorage s = c.s();
			r = run(s);
		}
		assertEquals(Phase.DONE, r.phase());
		assertEquals(2, r.warnings().size(), r.warnings().toString());
		assertTrue(r.warnings().get(0).startsWith("PaletteNewChunksInverse"), r.warnings().toString());
		assertTrue(r.warnings().get(1).startsWith("OldChunks"), r.warnings().toString());
		assertEquals(CellState.NEW, onDisk(DimKey.OVERWORLD, 1, 1), "senza il database inverso il chunk è NEW");
	}

	@Test
	void everyDatabaseInTheFolderIsReadAndTheBackupIsAlwaysMade() throws Exception {
		// WP-99: niente scelta dei database né del backup; OldBiomes si legge anche fuori da 2b2t
		db(Database.PALETTE_NEW, OW, 1, 1);
		db(Database.PALETTE_INVERSE, OW, 2, 2);
		db(Database.OLD_CHUNKS, OW, 3, 3);
		db(Database.OLD_BIOMES, OW, 4, 4);
		Result r;
		try (Closing c = storage()) {
			MapStorage s = c.s();
			r = run(s);
		}
		assertEquals(Phase.DONE, r.phase(), String.valueOf(r.error()));
		assertEquals(4, dim(r, DimKey.OVERWORLD).rows());
		assertEquals(CellState.NEW, onDisk(DimKey.OVERWORLD, 1, 1));
		assertEquals(CellState.OLD, onDisk(DimKey.OVERWORLD, 2, 2));
		assertEquals(CellState.OLD_GEN, onDisk(DimKey.OVERWORLD, 3, 3));
		assertEquals(CellState.OLD_GEN, onDisk(DimKey.OVERWORLD, 4, 4));
		assertEquals(worldRoot.resolve(ImportBackup.FOLDER).resolve("pre-import-20261207-153045"), r.backup());
		assertTrue(Files.isDirectory(r.backup().resolve(DimKey.OVERWORLD.folderName())));
	}

	@Test
	void missingDatabasesAreNotWarnings() throws Exception {
		// una cartella con un database solo: gli altri tre mancano e non sono avvisi
		db(Database.OLD_CHUNKS, NETHER, 7, 7);
		Result r;
		try (Closing c = storage()) {
			MapStorage s = c.s();
			r = run(s);
		}
		assertEquals(Phase.DONE, r.phase(), String.valueOf(r.error()));
		assertTrue(r.warnings().isEmpty(), r.warnings().toString());
		assertEquals(CellState.OLD_GEN, onDisk(DimKey.NETHER, 7, 7));
		assertNotNull(r.backup());
	}

	@Test
	void nothingToImport() throws Exception {
		db(Database.PALETTE_NEW, OW);
		Result r;
		try (Closing c = storage()) {
			MapStorage s = c.s();
			r = run(s);
		}
		assertEquals(Phase.DONE, r.phase());
		assertTrue(r.dims().isEmpty());
		assertEquals(1, r.warnings().size());
		assertNull(r.backup(), "niente da importare: niente backup");
	}

	@Test
	void cancelKeepsWhatWasWritten() throws Exception {
		long[] xz = new long[2 * 200_000];
		for (int i = 0; i < 200_000; i++) { // 200 colonne di x, 1000 z ciascuna: molti tile e molte bande
			xz[2 * i] = (i / 1000) * 300L;
			xz[2 * i + 1] = (i % 1000) * 300L;
		}
		db(Database.PALETTE_NEW, OW, xz);
		Result r;
		try (Closing c = storage()) {
			MapStorage s = c.s();
			ImportRunner run = ImportRunner.start(s, io, new ImportRunner.Options(xaero), TIME);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
			while (run.progress().rows() == 0 && !run.isDone() && System.nanoTime() < deadline) {
				Thread.onSpinWait();
			}
			run.cancel();
			r = run.future().get(60, TimeUnit.SECONDS);
		}
		assertEquals(Phase.CANCELLED, r.phase());
		long written = dim(r, DimKey.OVERWORLD).written(CellState.NEW);
		assertTrue(written > 0 && written < 200_000, "scritte " + written);
		long found = 0;
		try (Closing c = storage()) {
			MapStorage s = c.s();
			DimensionStore st = s.dimension(DimKey.OVERWORLD);
			for (int i = 0; i < 200_000; i++) {
				if (st.get((int) xz[2 * i], (int) xz[2 * i + 1]) == CellState.NEW) {
					found++;
				}
			}
		}
		assertEquals(written, found, "quello che il riepilogo conta è sul disco");
	}

	@Test
	void closedStorageStopsTheImport() throws Exception {
		long[] xz = new long[2 * 100_000];
		for (int i = 0; i < 100_000; i++) {
			xz[2 * i] = (i / 500) * 300L;
			xz[2 * i + 1] = (i % 500) * 300L;
		}
		db(Database.PALETTE_NEW, OW, xz);
		MapStorage s = storage().s();
		ImportRunner run = ImportRunner.start(s, io, new ImportRunner.Options(xaero), TIME);
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
		while (run.progress().rows() == 0 && !run.isDone() && System.nanoTime() < deadline) {
			Thread.onSpinWait();
		}
		s.closeAsync(); // come al DISCONNECT
		Result r = run.future().get(60, TimeUnit.SECONDS);
		assertEquals(Phase.CANCELLED, r.phase());
		assertTrue(r.warnings().contains("sessione chiusa durante l'import"), r.warnings().toString());
	}

	@Test
	void backupHasTheDataOfBeforeTheImport() throws Exception {
		try (Closing c = storage()) {
			MapStorage s = c.s();
			DimensionStore st = s.dimension(DimKey.OVERWORLD);
			for (int i = 0; i < 1000; i++) {
				st.reportInitial(i * 7 - 3000, i * 3 - 1500, CellState.OLD);
			}
			s.flushAll().get(10, TimeUnit.SECONDS);
		}
		Path owDir = worldRoot.resolve(DimKey.OVERWORLD.folderName());
		db(Database.PALETTE_NEW, OW, 1, 1, 100_000, 100_000);
		db(Database.OLD_CHUNKS, END, 3, 3);
		Result r;
		try (Closing c = storage()) {
			MapStorage s = c.s();
			s.dimension(DimKey.OVERWORLD).reportInitial(5001, 5001, CellState.NEW); // in RAM all'avvio
			r = run(s);
		}
		assertEquals(Phase.DONE, r.phase(), String.valueOf(r.error()));
		Path backup = r.backup();
		assertNotNull(backup);
		assertEquals(worldRoot.resolve("backup").resolve("pre-import-20261207-153045"), backup);
		Path b = backup.resolve(DimKey.OVERWORLD.folderName());
		assertTrue(Files.isRegularFile(b.resolve("index.bin")));
		assertTrue(Files.isDirectory(backup.resolve(DimKey.END.folderName())), "End senza dati: cartella vuota");
		try (Stream<Path> files = Files.list(backup.resolve(DimKey.END.folderName()))) {
			assertEquals(0, files.count());
		}
		// il backup, rimesso al posto della dimensione, è la mappa di prima (con la cella che era in RAM)
		MapStorage restored = new MapStorage(backup, io, StorageOptions.forTests());
		DimensionStore st = restored.dimension(DimKey.OVERWORLD);
		assertEquals(CellState.OLD, st.get(-3000, -1500));
		assertEquals(CellState.NEW, st.get(5001, 5001));
		assertEquals(CellState.EMPTY, st.get(1, 1), "nessun dato di XaeroPlus nel backup");
		restored.closeAsync().get(10, TimeUnit.SECONDS);
		// e i file L0 del backup sono quelli della mappa prima dell'import
		try (Stream<Path> l0 = Files.list(b.resolve("L0"))) {
			for (Path f : l0.toList()) {
				Path live = owDir.resolve("L0").resolve(f.getFileName().toString());
				assertTrue(Files.exists(live));
			}
		}
		assertEquals(CellState.NEW, onDisk(DimKey.OVERWORLD, 1, 1));
		assertEquals(0, dim(r, DimKey.OVERWORLD).alreadyPresent());
	}
}
