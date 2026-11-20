package com.teoe.map.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.lod.LodPyramid;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TileStoreTest {
	private static final StorageOptions GAME = StorageOptions.DEFAULT;
	private static final StorageOptions TEST = StorageOptions.forTests();
	private static final CellState[] STATES = {CellState.NEW, CellState.OLD, CellState.OLD_GEN};

	@TempDir
	Path tmp;
	private IoExecutor io;
	private Path worldRoot;

	@BeforeEach
	void setUp() {
		io = new IoExecutor();
		worldRoot = tmp.resolve("teoe_map").resolve("play.example.org_25565");
	}

	@AfterEach
	void tearDown() {
		io.close();
	}

	private MapStorage open(StorageOptions options) {
		return new MapStorage(worldRoot, io, options);
	}

	private static TileStore ow(MapStorage storage) {
		return (TileStore) storage.dimension(DimKey.OVERWORLD);
	}

	private static int mask(DimensionStore store, int level, int cx, int cz) {
		MaskTile t = (MaskTile) store.loadTile(TileKey.ofChunk(level, cx, cz)).join();
		return t.mask(Lod.cellIndex(level, cx, cz)) & 0xFF;
	}

	// ------------------------------------------------------------------ immutabilità e upgrade

	@Test
	void firstClassificationWins() {
		TileStore s = ow(open(TEST));
		assertTrue(s.reportInitial(5, -3, CellState.OLD));
		assertFalse(s.reportInitial(5, -3, CellState.NEW));
		assertEquals(CellState.OLD, s.get(5, -3));
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(CellState.OLD.bit(), mask(s, l, 5, -3));
		}
	}

	@Test
	void lateNewUpgradesWholeChain() {
		TileStore s = ow(open(TEST));
		int cx = 1000;
		int cz = -2000;
		s.reportInitial(cx, cz, CellState.OLD);
		assertTrue(s.reportLateNew(cx, cz));
		assertEquals(CellState.NEW, s.get(cx, cz));
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(CellState.NEW.bit(), mask(s, l, cx, cz), "livello " + l);
		}
		assertFalse(s.reportLateNew(cx, cz)); // già NEW
	}

	@Test
	void lateNewKeepsOtherChildrenBits() {
		TileStore s = ow(open(TEST));
		s.reportInitial(-2, 0, CellState.OLD); // stessa cella L1 di (-1, 0)
		s.reportInitial(-1, 0, CellState.OLD);
		assertTrue(s.reportLateNew(-1, 0));
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(CellState.NEW.bit() | CellState.OLD.bit(), mask(s, l, -1, 0));
		}
	}

	@Test
	void lateNewIgnoredAfterUnloadOrWithoutClassification() {
		TileStore s = ow(open(TEST));
		s.reportInitial(7, 7, CellState.OLD);
		s.onChunkUnload(7, 7);
		assertFalse(s.reportLateNew(7, 7));
		assertEquals(CellState.OLD, s.get(7, 7));
		assertEquals(CellState.OLD.bit(), mask(s, 3, 7, 7));

		// Una riclassificazione che non scrive non rende la posizione upgradeable.
		assertFalse(s.reportInitial(7, 7, CellState.OLD));
		assertFalse(s.reportLateNew(7, 7));
		assertFalse(s.reportLateNew(8, 8)); // mai classificato
		assertEquals(CellState.EMPTY, s.get(8, 8));
	}

	@Test
	void upgradeableIsNotPersisted() {
		MapStorage storage = open(TEST);
		TileStore s = ow(storage);
		s.reportInitial(1, 1, CellState.OLD);
		storage.closeAsync().join();
		TileStore reopened = ow(open(TEST));
		assertFalse(reopened.reportLateNew(1, 1));
		assertEquals(CellState.OLD, reopened.get(1, 1));
	}

	// ------------------------------------------------------------------ OLD_RECENT (WP-26)

	@Test
	void recentOldUpgradesOnlyOld() {
		TileStore s = ow(open(TEST));
		s.reportInitial(1000, -2000, CellState.OLD);
		assertTrue(s.reportRecentOld(1000, -2000));
		assertEquals(CellState.OLD_RECENT, s.get(1000, -2000));
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(0x08, mask(s, l, 1000, -2000), "livello " + l);
		}
		assertFalse(s.reportRecentOld(1000, -2000), "già OLD_RECENT");
		assertFalse(s.reportInitial(1000, -2000, CellState.NEW), "immutabile come le altre celle");

		s.reportInitial(1, 1, CellState.NEW);
		s.reportInitial(2, 1, CellState.OLD_GEN);
		assertFalse(s.reportRecentOld(1, 1));
		assertFalse(s.reportRecentOld(2, 1));
		assertFalse(s.reportRecentOld(3, 1), "mai classificato");
		assertEquals(CellState.NEW, s.get(1, 1));
		assertEquals(CellState.OLD_GEN, s.get(2, 1));
		assertEquals(CellState.EMPTY, s.get(3, 1));
	}

	@Test
	void recentOldKeepsOtherChildrenBits() {
		TileStore s = ow(open(TEST));
		s.reportInitial(-2, 0, CellState.OLD); // stessa cella L1 di (-1, 0)
		s.reportInitial(-1, 0, CellState.OLD);
		assertTrue(s.reportRecentOld(-1, 0));
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(CellState.OLD.bit() | CellState.OLD_RECENT.bit(), mask(s, l, -1, 0));
		}
		assertTrue(s.reportRecentOld(-2, 0));
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(CellState.OLD_RECENT.bit(), mask(s, l, -1, 0), "il bit OLD sparisce dalla catena");
		}
	}

	@Test
	void recentOldIgnoredAfterUnloadOrInLaterSession() {
		MapStorage storage = open(TEST);
		TileStore s = ow(storage);
		s.reportInitial(7, 7, CellState.OLD);
		s.onChunkUnload(7, 7);
		assertFalse(s.reportRecentOld(7, 7));
		assertEquals(CellState.OLD, s.get(7, 7));
		s.reportInitial(8, 8, CellState.OLD);
		storage.closeAsync().join();
		TileStore reopened = ow(open(TEST));
		assertFalse(reopened.reportRecentOld(8, 8), "upgradeable non si salva");
		assertEquals(CellState.OLD, reopened.get(8, 8));
	}

	/** Un tile con OLD_RECENT si rilegge identico, anche dopo il rebuild della piramide, senza file .corrupt. */
	@Test
	void recentOldPersistsAndRebuilds() throws IOException {
		MapStorage storage = open(TEST);
		TileStore s = ow(storage);
		Map<ChunkXZ, CellState> model = new HashMap<>();
		int[][] cells = {{0, 0}, {1, 0}, {-300, 40}, {255, 256}, {256, 256}};
		for (int[] c : cells) {
			s.reportInitial(c[0], c[1], CellState.OLD);
			model.put(new ChunkXZ(c[0], c[1]), CellState.OLD);
		}
		for (int i = 0; i < cells.length; i += 2) {
			assertTrue(s.reportRecentOld(cells[i][0], cells[i][1]));
			model.put(new ChunkXZ(cells[i][0], cells[i][1]), CellState.OLD_RECENT);
		}
		s.reportInitial(5, 5, CellState.NEW);
		model.put(new ChunkXZ(5, 5), CellState.NEW);
		storage.closeAsync().join();

		MapStorage again = open(TEST);
		TileStore r = ow(again);
		assertTilesEqual(expectedTiles(model), r);
		r.rebuildPyramid().join();
		assertTilesEqual(expectedTiles(model), r);
		assertEquals(CellState.OLD_RECENT, r.get(0, 0));
		assertEquals(CellState.OLD, r.get(1, 0));
		again.closeAsync().join();
		try (Stream<Path> files = Files.walk(worldRoot)) {
			assertTrue(files.noneMatch(f -> f.toString().endsWith(".corrupt")));
		}
	}

	@Test
	void gameModeRecentOldOnEvictedChainIsDeferred() {
		TileStore g = ow(open(new StorageOptions(0, false)));
		g.reportInitial(-20, 33, CellState.OLD);
		g.reportInitial(-19, 33, CellState.OLD_GEN);
		g.reportInitial(-18, 33, CellState.NEW);
		g.flush().join();
		assertEquals(0, g.residentTiles());

		assertTrue(g.reportRecentOld(-20, 33));
		g.reportRecentOld(-18, 33); // accodato o subito rifiutato, secondo se il thread di IO ha già riletto la catena
		io.drain().join();
		assertEquals(CellState.OLD_RECENT, g.get(-20, 33));
		assertEquals(CellState.NEW, g.get(-18, 33), "NEW non cambia mai");
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(CellState.OLD_RECENT.bit() | CellState.OLD_GEN.bit() | (l >= 2 ? CellState.NEW.bit() : 0),
					mask(g, l, -20, 33), "livello " + l);
		}
	}

	@Test
	void gameModeRecentOldWithPendingLoadIsDeferred() {
		MapStorage first = open(TEST);
		ow(first).reportInitial(0, 300, CellState.OLD_GEN);
		first.closeAsync().join();

		TileStore g = ow(open(GAME));
		g.reportInitial(1, 300, CellState.OLD); // tile in caricamento
		assertTrue(g.reportRecentOld(1, 300));
		io.drain().join();
		assertEquals(CellState.OLD_RECENT, g.get(1, 300));
		assertEquals(CellState.OLD_GEN, g.get(0, 300));
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(CellState.OLD_RECENT.bit() | CellState.OLD_GEN.bit(), mask(g, l, 1, 300));
		}
	}

	/** Il disco vince nel merge: una cella OLD della sessione annullata da un valore su disco non diventa OLD_RECENT. */
	@Test
	void gameModeRecentOldLosesToDisk() {
		MapStorage first = open(TEST);
		ow(first).reportInitial(10, 10, CellState.NEW);
		first.closeAsync().join();

		TileStore g = ow(open(GAME));
		assertTrue(g.reportInitial(10, 10, CellState.OLD));
		g.reportRecentOld(10, 10);
		io.drain().join();
		assertEquals(CellState.NEW, g.get(10, 10));
		assertEquals(CellState.NEW.bit(), mask(g, 1, 10, 10));
	}

	/**
	 * Uno stato di una versione successiva (id riservato) si legge come EMPTY, non si sovrascrive e resta nel file e
	 * nella piramide (SPEC §4.1).
	 */
	@Test
	void reservedStatesSurvive() throws IOException {
		MapStorage storage = open(TEST);
		TileStore s = ow(storage);
		s.reportInitial(1, 1, CellState.OLD);
		storage.closeAsync().join();

		Path dimDir = worldRoot.resolve("minecraft_overworld");
		TileKey k0 = new TileKey(0, 0, 0);
		byte[] l0 = TileFormat.read(dimDir, k0);
		LodPyramid.setStateId(l0, Lod.cellIndex(0, 3, 3), 5);
		TileFormat.write(dimDir, k0, l0);

		MapStorage again = open(TEST);
		TileStore r = ow(again);
		r.rebuildPyramid().join();
		assertEquals(CellState.EMPTY, r.get(3, 3));
		assertFalse(r.reportInitial(3, 3, CellState.NEW));
		assertTrue(r.reportInitial(5, 5, CellState.NEW));
		StateTile st = (StateTile) r.loadTile(k0).join();
		assertEquals(5, st.stateId(Lod.cellIndex(0, 3, 3)));
		assertEquals(CellState.EMPTY, st.get(Lod.cellIndex(0, 3, 3)));
		again.closeAsync().join();

		TileStore reopened = ow(open(TEST));
		assertEquals(5, LodPyramid.stateId(TileFormat.read(dimDir, k0), Lod.cellIndex(0, 3, 3)));
		assertEquals(CellState.NEW, reopened.get(5, 5));
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(LodPyramid.bitOf(5), mask(reopened, l, 3, 3) & LodPyramid.bitOf(5));
		}
	}

	// ------------------------------------------------------------------ stato dai soli dati in RAM (WP-49)

	@Test
	void getIfLoadedTellsTilesNotInRamFromEmptyCells() {
		MapStorage storage = open(TEST);
		TileStore s = ow(storage);
		assertNull(s.getIfLoaded(5, 5), "tile mai toccato: nessuna lettura, nemmeno con syncLoads");
		s.reportInitial(5, 5, CellState.OLD);
		assertEquals(CellState.OLD, s.getIfLoaded(5, 5));
		assertEquals(CellState.EMPTY, s.getIfLoaded(6, 5), "tile in RAM, cella vuota");
		assertNull(s.getIfLoaded(5 + 256, 5), "un altro tile");
		storage.closeAsync().join();

		MapStorage again = open(TEST);
		TileStore r = ow(again);
		assertNull(r.getIfLoaded(5, 5), "riaperto: sul disco ma non in RAM");
		assertEquals(CellState.OLD, r.get(5, 5)); // syncLoads lo legge
		assertEquals(CellState.OLD, r.getIfLoaded(5, 5));
		again.closeAsync().join();
	}

	@Test
	void getIfLoadedIgnoresTilesStillLoading() throws Exception {
		MapStorage storage = open(TEST);
		ow(storage).reportInitial(5, 5, CellState.OLD);
		storage.closeAsync().join();

		TileStore g = ow(open(GAME));
		CountDownLatch release = new CountDownLatch(1);
		io.run(release::await); // il thread di IO resta fermo: il tile resta in caricamento
		g.reportInitial(6, 5, CellState.NEW);
		assertNull(g.getIfLoaded(6, 5), "in caricamento: il disco potrebbe cambiare la cella");
		assertEquals(CellState.NEW, g.get(6, 5), "get dà i dati in RAM");
		release.countDown();
		io.drain().join();
		assertEquals(CellState.OLD, g.getIfLoaded(5, 5));
		assertEquals(CellState.NEW, g.getIfLoaded(6, 5));
	}

	// ------------------------------------------------------------------ round-trip su disco

	/** Modello di riferimento: prima classificazione vincente. */
	private static Map<ChunkXZ, CellState> randomCells(long seed, int count) {
		Random r = new Random(seed);
		int[] borders = {-257, -256, -1, 0, 255, 256};
		Map<ChunkXZ, CellState> model = new LinkedHashMap<>();
		while (model.size() < count) {
			int cx;
			int cz;
			switch (r.nextInt(3)) {
				case 0 -> { // vicino ai bordi dei tile
					cx = borders[r.nextInt(borders.length)] + r.nextInt(5) - 2;
					cz = borders[r.nextInt(borders.length)] + r.nextInt(5) - 2;
				}
				case 1 -> { // cluster lontano, negativo
					cx = -300_000 + r.nextInt(600);
					cz = -150_000 + r.nextInt(600);
				}
				default -> { // sparso
					cx = r.nextInt(4000) - 2000;
					cz = r.nextInt(4000) - 2000;
				}
			}
			model.putIfAbsent(new ChunkXZ(cx, cz), STATES[r.nextInt(3)]);
		}
		return model;
	}

	private static Map<TileKey, byte[]> expectedTiles(Map<ChunkXZ, CellState> model) {
		Map<TileKey, byte[]> out = new HashMap<>();
		model.forEach((c, s) -> {
			byte[] l0 = out.computeIfAbsent(TileKey.ofChunk(0, c.x(), c.z()), k -> new byte[LodPyramid.STATE_BYTES]);
			LodPyramid.setStateId(l0, Lod.cellIndex(0, c.x(), c.z()), s.id());
			for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
				byte[] m = out.computeIfAbsent(TileKey.ofChunk(l, c.x(), c.z()), k -> new byte[LodPyramid.MASK_BYTES]);
				m[Lod.cellIndex(l, c.x(), c.z())] |= (byte) s.bit();
			}
		});
		return out;
	}

	private static void assertTilesEqual(Map<TileKey, byte[]> expected, DimensionStore s) {
		for (Map.Entry<TileKey, byte[]> e : expected.entrySet()) {
			TileKey key = e.getKey();
			assertTrue(s.hasTile(key), "hasTile " + key);
			TileSnapshot snap = s.loadTile(key).join();
			assertEquals(key, snap.key());
			byte[] exp = e.getValue();
			if (key.level() == 0) {
				StateTile t = assertInstanceOf(StateTile.class, snap);
				for (int i = 0; i < LodPyramid.CELLS; i++) {
					if (LodPyramid.stateId(exp, i) != t.stateId(i)) {
						throw new AssertionError("Cella " + i + " di " + key + ": attesa " + LodPyramid.stateId(exp, i) + ", trovata " + t.stateId(i));
					}
				}
			} else {
				MaskTile t = assertInstanceOf(MaskTile.class, snap);
				for (int i = 0; i < LodPyramid.CELLS; i++) {
					if (exp[i] != t.mask(i)) {
						throw new AssertionError("Cella " + i + " di " + key + ": attesa " + exp[i] + ", trovata " + t.mask(i));
					}
				}
			}
		}
	}

	private static void writeAll(DimensionStore s, Map<ChunkXZ, CellState> model) {
		model.forEach((c, st) -> s.reportInitial(c.x(), c.z(), st));
		// Riclassificazioni ignorate.
		model.forEach((c, st) -> assertFalse(s.reportInitial(c.x(), c.z(), CellState.NEW)));
	}

	@Test
	void roundTripTenThousandCells() throws IOException {
		Map<ChunkXZ, CellState> model = randomCells(42, 10_000);
		MapStorage storage = open(TEST);
		writeAll(ow(storage), model);
		storage.flushAll().join();
		storage.closeAsync().join();

		Map<TileKey, byte[]> expected = expectedTiles(model);
		// Riapertura nei due modi: test (letture sincrone) e gioco (solo asincrone).
		TileStore s = ow(open(TEST));
		model.forEach((c, st) -> assertEquals(st, s.get(c.x(), c.z()), c.toString()));
		assertTilesEqual(expected, s);
		TileStore g = ow(open(GAME));
		io.drain().join(); // lettura dell'indice
		assertTilesEqual(expected, g);
		assertFalse(g.hasTile(new TileKey(0, 1000, 1000)));

		// Struttura su disco (SPEC §5.2).
		Path dimDir = worldRoot.resolve("minecraft_overworld");
		assertTrue(Files.isRegularFile(dimDir.resolve("index.bin")));
		for (TileKey key : expected.keySet()) {
			Path file = dimDir.resolve("L" + key.level()).resolve(key.x() + "." + key.z() + ".bin");
			assertTrue(Files.isRegularFile(file), file.toString());
		}
		try (Stream<Path> files = Files.walk(worldRoot)) {
			List<Path> all = files.filter(Files::isRegularFile).toList();
			assertEquals(expected.size() + 1, all.size(), "solo i tile attesi e l'indice");
			assertTrue(all.stream().noneMatch(p -> p.toString().endsWith(".tmp")));
		}
		Set<Path> levels = new HashSet<>();
		try (Stream<Path> dirs = Files.list(dimDir)) {
			dirs.filter(Files::isDirectory).forEach(levels::add);
		}
		assertEquals(Lod.MAX_LEVEL + 1, levels.size());
		keepForInspection(tmp.resolve("teoe_map"));
	}

	/** Copia l'albero in {@code build/test-output/wp02-roundtrip}, per il controllo manuale dell'operatore. */
	private static void keepForInspection(Path src) throws IOException {
		Path dst = Path.of("build", "test-output", "wp02-roundtrip");
		if (Files.exists(dst)) {
			deleteTree(dst);
		}
		try (Stream<Path> files = Files.walk(src)) {
			for (Path p : files.toList()) {
				Path target = dst.resolve(src.relativize(p).toString());
				if (Files.isDirectory(p)) {
					Files.createDirectories(target);
				} else {
					Files.copy(p, target);
				}
			}
		}
	}

	@Test
	void dimensionsAreSeparate() {
		MapStorage storage = open(TEST);
		storage.dimension(DimKey.OVERWORLD).reportInitial(0, 0, CellState.OLD);
		storage.dimension(DimKey.NETHER).reportInitial(0, 0, CellState.NEW);
		storage.closeAsync().join();
		MapStorage again = open(TEST);
		assertEquals(CellState.OLD, again.dimension(DimKey.OVERWORLD).get(0, 0));
		assertEquals(CellState.NEW, again.dimension(DimKey.NETHER).get(0, 0));
		assertEquals(CellState.EMPTY, again.dimension(DimKey.END).get(0, 0));
		assertTrue(Files.isDirectory(worldRoot.resolve("minecraft_the_nether").resolve("L0")));
	}

	// ------------------------------------------------------------------ rebuild

	@Test
	void rebuildMatchesIncrementalPyramid() throws IOException {
		Map<ChunkXZ, CellState> model = randomCells(5, 3000);
		MapStorage storage = open(TEST);
		TileStore s = ow(storage);
		writeAll(s, model);
		// Con alcuni upgrade tardivi, che tolgono bit.
		int n = 0;
		for (Map.Entry<ChunkXZ, CellState> e : model.entrySet()) {
			if (n++ % 7 == 0 && e.getValue() != CellState.NEW) {
				assertTrue(s.reportLateNew(e.getKey().x(), e.getKey().z()));
				e.setValue(CellState.NEW);
			}
		}
		Map<TileKey, byte[]> expected = expectedTiles(model);
		assertTilesEqual(expected, s);

		// Rebuild con i tile in RAM.
		s.rebuildPyramid().join();
		assertTilesEqual(expected, s);
		storage.closeAsync().join();

		// Rebuild dal disco, con i livelli superiori cancellati o rovinati.
		Path dimDir = worldRoot.resolve("minecraft_overworld");
		deleteTree(dimDir.resolve("L1"));
		deleteTree(dimDir.resolve("L5"));
		try (Stream<Path> files = Files.list(dimDir.resolve("L3"))) {
			for (Path f : files.toList()) {
				Files.write(f, new byte[] {9, 9, 9});
			}
		}
		TileStore reopened = ow(open(TEST));
		reopened.rebuildPyramid().join();
		assertTilesEqual(expected, reopened);
		TileStore again = ow(open(TEST));
		assertTilesEqual(expected, again);
	}

	private static void deleteTree(Path dir) throws IOException {
		try (Stream<Path> files = Files.walk(dir)) {
			for (Path p : files.sorted((a, b) -> b.getNameCount() - a.getNameCount()).toList()) {
				Files.delete(p);
			}
		}
	}

	// ------------------------------------------------------------------ file corrotti

	@Test
	void corruptFilesDoNotThrow() throws IOException {
		MapStorage storage = open(TEST);
		TileStore s = ow(storage);
		s.reportInitial(10, 10, CellState.OLD);
		s.reportInitial(-600, 10, CellState.NEW);
		storage.closeAsync().join();

		Path dimDir = worldRoot.resolve("minecraft_overworld");
		Path l0 = dimDir.resolve("L0").resolve("0.0.bin");
		Files.write(l0, new byte[] {1, 2, 3});
		Path l2 = dimDir.resolve("L2").resolve("0.0.bin");
		byte[] bytes = Files.readAllBytes(l2);
		bytes[4] = 99; // versione
		Files.write(l2, bytes);
		Files.write(dimDir.resolve("index.bin"), new byte[] {0, 0});

		MapStorage again = open(TEST);
		TileStore r = ow(again);
		assertTrue(r.hasTile(new TileKey(0, 0, 0)), "indice ricostruito dai file L0");
		assertTrue(r.hasTile(new TileKey(0, -3, 0)));
		assertEquals(CellState.EMPTY, r.get(10, 10));
		assertEquals(CellState.NEW, r.get(-600, 10));
		assertTrue(r.loadTile(new TileKey(2, 0, 0)).join().isEmpty());
		assertTrue(Files.exists(l0.resolveSibling("0.0.bin.corrupt")));
		assertTrue(Files.exists(l2.resolveSibling("0.0.bin.corrupt")));

		// Il tile torna utilizzabile.
		assertTrue(r.reportInitial(10, 10, CellState.OLD_GEN));
		again.closeAsync().join();
		TileStore last = ow(open(TEST));
		assertEquals(CellState.OLD_GEN, last.get(10, 10));
		RegionIndex.read(dimDir); // l'indice riscritto è valido
	}

	@Test
	void corruptFilesDoNotThrowInGameMode() throws IOException {
		MapStorage storage = open(TEST);
		ow(storage).reportInitial(10, 10, CellState.OLD);
		storage.closeAsync().join();
		Path dimDir = worldRoot.resolve("minecraft_overworld");
		Files.write(dimDir.resolve("L0").resolve("0.0.bin"), new byte[] {1, 2, 3});

		TileStore g = ow(open(GAME));
		assertTrue(g.reportInitial(10, 10, CellState.NEW));
		g.flush().join();
		assertEquals(CellState.NEW, g.get(10, 10));
		assertTrue(g.loadTile(new TileKey(0, 0, 0)).join() instanceof StateTile t && t.get(Lod.cellIndex(0, 10, 10)) == CellState.NEW);
	}

	// ------------------------------------------------------------------ modalità di gioco: merge asincrono

	@Test
	void gameModeMergesDiskDataWithFirstWins() {
		MapStorage first = open(TEST);
		TileStore a = ow(first);
		a.reportInitial(10, 10, CellState.OLD);
		a.reportInitial(11, 10, CellState.OLD);
		a.reportInitial(-5000, 300, CellState.OLD_GEN);
		first.closeAsync().join();

		MapStorage storage = open(GAME);
		TileStore g = ow(storage);
		// Tile non in RAM: creato vuoto, quindi la scrittura viene accettata subito...
		assertTrue(g.reportInitial(10, 10, CellState.NEW));
		assertTrue(g.reportInitial(12, 10, CellState.OLD_GEN));
		io.drain().join();
		// ...ma al merge vince il valore su disco, e il bit NEW propagato da (10,10) sparisce.
		assertEquals(CellState.OLD, g.get(10, 10));
		assertEquals(CellState.OLD, g.get(11, 10));
		assertEquals(CellState.OLD_GEN, g.get(12, 10));
		assertEquals(CellState.OLD.bit(), mask(g, 1, 10, 10)); // cella L1 (5,5): chunk 10 e 11
		assertEquals(CellState.OLD.bit(), mask(g, 2, 10, 10)); // cella L2 (2,2): chunk 8..11
		for (int l = 3; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(CellState.OLD.bit() | CellState.OLD_GEN.bit(), mask(g, l, 10, 10), "livello " + l);
		}
		assertEquals(CellState.OLD_GEN.bit(), mask(g, 1, -5000, 300)); // tile mai toccato: intatto
		assertFalse(g.reportLateNew(10, 10), "la cella su disco non è della sessione corrente");
		assertFalse(g.isUpgradeable(10, 10));
		assertTrue(g.reportLateNew(12, 10));
		assertEquals(CellState.NEW, g.get(12, 10));
		storage.closeAsync().join();

		TileStore r = ow(open(TEST));
		assertEquals(CellState.OLD, r.get(10, 10));
		assertEquals(CellState.NEW, r.get(12, 10));
		assertEquals(CellState.OLD_GEN, r.get(-5000, 300));
		Map<ChunkXZ, CellState> model = new HashMap<>();
		model.put(new ChunkXZ(10, 10), CellState.OLD);
		model.put(new ChunkXZ(11, 10), CellState.OLD);
		model.put(new ChunkXZ(12, 10), CellState.NEW);
		model.put(new ChunkXZ(-5000, 300), CellState.OLD_GEN);
		assertTilesEqual(expectedTiles(model), r);
	}

	@Test
	void gameModeFlushWaitsForPendingLoads() {
		MapStorage first = open(TEST);
		ow(first).reportInitial(100, 100, CellState.OLD_GEN);
		first.closeAsync().join();

		MapStorage storage = open(GAME);
		TileStore g = ow(storage);
		g.reportInitial(101, 100, CellState.OLD);
		storage.closeAsync().join(); // flush subito, con il caricamento forse ancora in coda

		TileStore r = ow(open(TEST));
		assertEquals(CellState.OLD_GEN, r.get(100, 100));
		assertEquals(CellState.OLD, r.get(101, 100));
		assertEquals(CellState.OLD_GEN.bit() | CellState.OLD.bit(), mask(r, 1, 100, 100));
	}

	@Test
	void gameModeLateNewOnEvictedChainIsDeferred() {
		TileStore g = ow(open(new StorageOptions(0, false)));
		g.reportInitial(-20, 33, CellState.OLD);
		g.reportInitial(-19, 33, CellState.OLD_GEN);
		g.flush().join();
		assertEquals(0, g.residentTiles(), "con capacità 0 i tile puliti vengono rilasciati");
		assertEquals(CellState.EMPTY, g.get(-20, 33), "in gioco get non fa IO");

		assertTrue(g.reportLateNew(-20, 33));
		io.drain().join();
		assertEquals(CellState.NEW, g.get(-20, 33));
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(CellState.NEW.bit() | CellState.OLD_GEN.bit(), mask(g, l, -20, 33));
		}
	}

	@Test
	void gameModeLateNewWithPendingLoadIsDeferred() {
		MapStorage first = open(TEST);
		ow(first).reportInitial(0, 300, CellState.OLD_GEN);
		first.closeAsync().join();

		TileStore g = ow(open(GAME));
		g.reportInitial(1, 300, CellState.OLD); // tile in caricamento
		assertTrue(g.reportLateNew(1, 300));
		io.drain().join();
		assertEquals(CellState.NEW, g.get(1, 300));
		assertEquals(CellState.OLD_GEN, g.get(0, 300));
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(CellState.NEW.bit() | CellState.OLD_GEN.bit(), mask(g, l, 1, 300));
		}
	}

	// ------------------------------------------------------------------ varie

	@Test
	void listenersReceiveEveryChangedLevel() {
		TileStore s = ow(open(TEST));
		Set<TileKey> seen = ConcurrentHashMap.newKeySet();
		s.addListener(seen::add);
		s.reportInitial(-1, -1, CellState.OLD);
		Set<TileKey> expected = new HashSet<>();
		for (int l = 0; l <= Lod.MAX_LEVEL; l++) {
			expected.add(TileKey.ofChunk(l, -1, -1));
		}
		assertEquals(expected, seen);

		seen.clear();
		s.reportInitial(-1, -1, CellState.NEW); // nessun cambiamento
		assertTrue(seen.isEmpty());
		s.reportInitial(-2, -1, CellState.OLD); // stessa cella L1: il bit c'è già
		assertEquals(Set.of(TileKey.ofChunk(0, -2, -1)), seen);
	}

	@Test
	void writeCacheReleasesOnlyCleanTiles() {
		TileStore s = ow(open(new StorageOptions(4, true)));
		for (int i = 0; i < 20; i++) {
			s.reportInitial(i * 256, 0, CellState.OLD); // un tile L0 diverso ogni volta
		}
		assertTrue(s.residentTiles() > 20, "i tile dirty restano in RAM");
		s.flush().join();
		assertTrue(s.residentTiles() <= 4);
		for (int i = 0; i < 20; i++) {
			assertEquals(CellState.OLD, s.get(i * 256, 0));
		}
	}

	@Test
	void closedStoreRejectsReports() {
		MapStorage storage = open(TEST);
		DimensionStore s = storage.dimension(DimKey.END);
		s.reportInitial(0, 0, CellState.OLD);
		storage.closeAsync().join();
		assertThrows(IllegalStateException.class, () -> s.reportInitial(1, 1, CellState.OLD));
		assertThrows(IllegalStateException.class, () -> storage.dimension(DimKey.END));
		assertThrows(IllegalArgumentException.class, () -> ow(open(TEST)).reportInitial(0, 0, CellState.EMPTY));
	}

	@Test
	void loadTileFromIoThreadDoesNotDeadlock() {
		TileStore s = ow(open(GAME));
		s.reportInitial(3, 4, CellState.OLD_GEN);
		TileSnapshot snap = io.submit(() -> s.loadTile(TileKey.ofChunk(0, 3, 4)).join()).orTimeout(10, java.util.concurrent.TimeUnit.SECONDS).join();
		assertEquals(CellState.OLD_GEN, ((StateTile) snap).get(Lod.cellIndex(0, 3, 4)));
	}

	@Test
	void reportsFromIoThreadWork() {
		// Come farà il comando fill del WP12: report in batch sul thread di IO.
		TileStore s = ow(open(GAME));
		io.run(() -> {
			for (int i = 0; i < 1000; i++) {
				s.reportInitial(i, -i, CellState.NEW);
			}
		}).join();
		s.flush().join();
		TileStore r = ow(open(TEST));
		assertEquals(CellState.NEW, r.get(999, -999));
		assertEquals(CellState.NEW.bit(), mask(r, 4, 500, -500));
	}

	@Test
	void flushBeforeIndexLoadKeepsIndex() throws Exception {
		// Sessione breve (kick subito dopo il login) con il thread di IO occupato: il flush finale arriva prima della
		// lettura dell'indice. L'indice scritto non deve perdere i tile che erano su disco.
		MapStorage first = open(TEST);
		for (int i = 0; i < 5; i++) {
			ow(first).reportInitial(i * 256, 0, CellState.OLD);
		}
		first.closeAsync().join();

		java.util.concurrent.CountDownLatch busy = new java.util.concurrent.CountDownLatch(1);
		io.run(busy::await);
		MapStorage second = open(GAME);
		ow(second).reportInitial(-256, 0, CellState.NEW); // tile L0 nuovo: indice dirty
		CompletableFuture<Void> closed = second.closeAsync();
		busy.countDown();
		closed.join();

		TileStore r = ow(open(TEST));
		for (int i = -1; i < 5; i++) {
			assertTrue(r.hasTile(new TileKey(0, i, 0)), "tile L0 " + i + " nell'indice");
		}
	}

	@Test
	void emptyAndMissingTiles() {
		TileStore s = ow(open(TEST));
		assertFalse(s.hasTile(new TileKey(0, 0, 0)));
		TileSnapshot snap = s.loadTile(new TileKey(3, 1, 1)).join();
		assertTrue(snap.isEmpty());
		assertInstanceOf(MaskTile.class, snap);
	}
}
