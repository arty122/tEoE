package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.action.ActionRegistry;
import com.teoe.map.action.AreaContext;
import com.teoe.map.action.MapAction;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.NavActions.Queued;
import com.teoe.map.nav.NavActions.TrailScanAction;
import com.teoe.map.nav.plan.RowSweepPlanner;
import com.teoe.map.nav.plan.TrailAngle;
import com.teoe.map.nav.plan.TrailGapFiller;
import com.teoe.map.nav.plan.TrailGapFillerTest;
import com.teoe.map.nav.plan.TrailGrid;
import com.teoe.map.nav.plan.TrailLinePlanner;
import com.teoe.map.nav.plan.TrailLoadedFilter;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.ChunkLayerStyle;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.TestSnapshots;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * <i>Carica in OW le trail del Nether</i> (WP-19): lettura della griglia dai tile del Nether ({@link TrailGridReader}:
 * più tile, overlay e vista Nether, livelli, tile assenti), disponibilità, coda Overworld in pausa, partenza ed esiti;
 * il piano è sempre quello di {@link TrailLinePlanner} (WP-64), dopo l'esclusione del bordo e con il limite dei goal,
 * con l'angolo stimato sulla griglia finale (WP-65): trail dritte e immagini del WP-27, ripiego sulle orizzontali, log.
 */
class NavTrailScanTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");
	private static final List<CellState> TRAIL_STATES = List.of(CellState.OLD, CellState.OLD_GEN);

	private static MapView view(String id, DimKey spaceDim, DimKey... data) {
		List<com.teoe.map.render.MapLayer> layers = new ArrayList<>();
		for (DimKey d : data) {
			layers.add(new ChunkLayer(d, ChunkLayerStyle.DEFAULT));
		}
		return new MapView(id, Component.literal(id), spaceDim, layers);
	}

	private static final MapView OW = view("ow", DimKey.OVERWORLD, DimKey.OVERWORLD);
	private static final MapView NETHER = view("nether", DimKey.NETHER, DimKey.NETHER);
	private static final MapView OVERLAY = view("overlay", DimKey.OVERWORLD, DimKey.NETHER, DimKey.OVERWORLD);
	private static final MapView END = view("end", DimKey.END, DimKey.END);

	/** Lo stato sintetico del chunk del Nether {@code (cx, cz)}: un po' di tutto, con buchi. */
	static CellState state(int cx, int cz) {
		int v = Math.floorMod(cx * 7 + cz * 13 + (cx >> 3) * (cz >> 4), 11);
		return switch (v) {
			case 0 -> CellState.OLD;
			case 1 -> CellState.NEW;
			case 2 -> CellState.OLD_GEN;
			default -> CellState.EMPTY;
		};
	}

	/** Lo stato di un chunk del Nether, per i dati sintetici dei tile. */
	@FunctionalInterface
	interface StateFn {
		CellState at(int cx, int cz);
	}

	/** I dati di un tile (L0: nibble; L≥1: bitmask dei chunk sotto la cella) secondo {@link #state}. */
	static byte[] tile(TileKey key) {
		return tile(key, NavTrailScanTest::state);
	}

	/** I dati di un tile (L0: nibble; L≥1: bitmask dei chunk sotto la cella) secondo {@code states}. */
	static byte[] tile(TileKey key, StateFn states) {
		if (key.level() == 0) {
			byte[] data = new byte[Lod.TILE_SIZE * Lod.TILE_SIZE / 2];
			for (int i = 0; i < Lod.TILE_SIZE * Lod.TILE_SIZE; i++) {
				int cx = (key.x() << Lod.TILE_SHIFT) + (i & 255);
				int cz = (key.z() << Lod.TILE_SHIFT) + (i >> 8);
				int id = states.at(cx, cz).id();
				data[i >> 1] |= (byte) ((i & 1) == 0 ? id : id << 4);
			}
			return data;
		}
		int side = 1 << key.level();
		byte[] data = new byte[Lod.TILE_SIZE * Lod.TILE_SIZE];
		for (int i = 0; i < data.length; i++) {
			int lx = (key.x() << Lod.TILE_SHIFT) + (i & 255);
			int lz = (key.z() << Lod.TILE_SHIFT) + (i >> 8);
			int mask = 0;
			for (int dz = 0; dz < side; dz++) {
				for (int dx = 0; dx < side; dx++) {
					mask |= states.at(lx * side + dx, lz * side + dz).bit();
				}
			}
			data[i] = (byte) mask;
		}
		return data;
	}

	static DimensionStore store() {
		return TestSnapshots.readOnlyStore(DimKey.NETHER, NavTrailScanTest::tile);
	}

	static TrailGrid read(DimensionStore store, ChunkRect rect, int level) {
		TrailGridReader reader = new TrailGridReader(store, rect, level, TRAIL_STATES);
		while (!reader.done()) {
			reader.readNext();
		}
		return reader.grid();
	}

	// ------------------------------------------------------------------ lettura

	@Test
	void aRectangleAcrossSeveralTilesIsReadExactly() {
		ChunkRect rect = new ChunkRect(-300, -20, 280, 270); // tile x -2..1, z -1..1
		TrailGridReader reader = new TrailGridReader(store(), rect, 0, TRAIL_STATES);
		assertEquals(12, reader.tiles());
		while (!reader.done()) {
			reader.readNext();
		}
		TrailGrid grid = reader.grid();
		assertEquals(-300, grid.originX());
		assertEquals(-20, grid.originZ());
		assertEquals(rect.width(), grid.width());
		assertEquals(rect.height(), grid.height());
		long expected = 0;
		for (int cz = rect.minZ(); cz <= rect.maxZ(); cz++) {
			for (int cx = rect.minX(); cx <= rect.maxX(); cx++) {
				boolean target = TRAIL_STATES.contains(state(cx, cz));
				assertEquals(target, grid.get(cx - rect.minX(), cz - rect.minZ()), cx + " " + cz);
				expected += target ? 1 : 0;
			}
		}
		assertEquals(expected, grid.count());
		assertTrue(expected > 1000);
	}

	@Test
	void overlayAndNetherViewProduceTheSameGrid() {
		ChunkRect nether = new ChunkRect(-300, -20, 280, 270);
		// nell'overlay la selezione è in chunk dell'Overworld e non è allineata ai chunk del Nether
		ChunkRect ow = new ChunkRect(-300 * 8 + 5, -20 * 8 + 7, 280 * 8 + 2, 270 * 8);
		assertEquals(nether, TrailGridReader.netherRect(OVERLAY, ow));
		assertEquals(nether, TrailGridReader.netherRect(NETHER, nether));
		TrailGrid a = read(store(), TrailGridReader.netherRect(NETHER, nether), 0);
		TrailGrid b = read(store(), TrailGridReader.netherRect(OVERLAY, ow), 0);
		for (int z = 0; z < a.height(); z++) {
			for (int x = 0; x < a.width(); x++) {
				assertEquals(a.get(x, z), b.get(x, z));
			}
		}
		assertEquals(new ChunkRect(-2400, -160, 2247, 2167), TrailGridReader.overworldRect(nether));
	}

	@Test
	void coarseLevelsReadTheMasksAndMissingTilesAreSkipped() {
		ChunkRect rect = new ChunkRect(-1000, 0, 900, 700);
		TrailGrid grid = read(store(), rect, 2);
		assertEquals(-250, grid.originX());
		assertEquals((900 >> 2) - (-1000 >> 2) + 1, grid.width());
		for (int z = 0; z < grid.height(); z++) {
			for (int x = 0; x < grid.width(); x++) {
				boolean target = false;
				for (int dz = 0; dz < 4; dz++) {
					for (int dx = 0; dx < 4; dx++) {
						target |= TRAIL_STATES.contains(state((grid.originX() + x) * 4 + dx,
								(grid.originZ() + z) * 4 + dz));
					}
				}
				assertEquals(target, grid.get(x, z));
			}
		}
		// un tile assente nell'indice non si legge: le sue celle restano vuote
		Set<TileKey> asked = new HashSet<>();
		DimensionStore sparse = TestSnapshots.readOnlyStore(DimKey.NETHER, key -> {
			asked.add(key);
			return tile(key);
		}, key -> key.x() >= 0);
		ChunkRect two = new ChunkRect(-100, 0, 100, 10);
		TrailGridReader reader = new TrailGridReader(sparse, two, 0, TRAIL_STATES);
		assertEquals(1, reader.tiles());
		while (!reader.done()) {
			reader.readNext();
		}
		assertEquals(Set.of(new TileKey(0, 0, 0)), asked);
		for (int x = 0; x < 100; x++) {
			for (int z = 0; z <= 10; z++) {
				assertFalse(reader.grid().get(x, z), "tile assente");
			}
		}
	}

	/**
	 * WP-26: con la config di default una trail fatta solo di OLD_RECENT non è un bersaglio (né a L0 né ai livelli
	 * ≥ 1); lo diventa se l'operatore aggiunge lo stato.
	 */
	@Test
	void recentOldIsATargetOnlyWhenChosen() {
		// OLD_RECENT nelle colonne 0..4, OLD nelle colonne 10..11, il resto vuoto
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.NETHER, key -> tile(key,
				(cx, cz) -> cx >= 0 && cx <= 4 ? CellState.OLD_RECENT
						: cx >= 10 && cx <= 11 ? CellState.OLD : CellState.EMPTY));
		ChunkRect rect = new ChunkRect(0, 0, 99, 99);
		List<CellState> defaults = TeoeMapConfig.DEFAULT_NAV_TRAIL_STATES;
		assertFalse(defaults.contains(CellState.OLD_RECENT));

		TrailGrid plain = readStates(store, rect, 0, defaults);
		assertEquals(2 * 100, plain.count(), "solo le colonne OLD");
		assertFalse(plain.get(2, 50));
		assertTrue(plain.get(10, 50));
		assertEquals(0, readStates(store, new ChunkRect(0, 0, 4, 99), 0, defaults).count(),
				"una trail di soli OLD_RECENT non ha bersagli: \"Nessuna trail nell'area\"");
		assertEquals(0, readStates(store, new ChunkRect(0, 0, 7, 99), 2, defaults).count(), "anche ai livelli ≥ 1");

		List<CellState> chosen = List.of(CellState.OLD, CellState.OLD_GEN, CellState.OLD_RECENT);
		assertEquals(7 * 100, readStates(store, rect, 0, chosen).count());
		assertEquals(2 * 25, readStates(store, new ChunkRect(0, 0, 7, 99), 2, chosen).count());
	}

	private static TrailGrid readStates(DimensionStore store, ChunkRect rect, int level, List<CellState> states) {
		TrailGridReader reader = new TrailGridReader(store, rect, level, states);
		while (!reader.done()) {
			reader.readNext();
		}
		return reader.grid();
	}

	@Test
	void theLevelIsZeroWithinTheCellLimitThenTheGapSizedOne() {
		assertEquals(0, TrailGridReader.levelFor(new ChunkRect(0, 0, 19_999, 19_999), 12));
		ChunkRect huge = new ChunkRect(-40_000, -40_000, 39_999, 39_999); // 6,4 · 10^9 celle a L0
		assertEquals(-1, TrailGridReader.levelFor(huge, 12), "gap 12: cella di 1 chunk, L0 oltre il limite");
		assertEquals(-1, TrailGridReader.levelFor(huge, 15));
		assertEquals(1, TrailGridReader.levelFor(new ChunkRect(0, 0, 29_999, 29_999), 16), "gap 16: celle di 2");
		assertEquals(2, TrailGridReader.levelFor(huge, 40), "gap 40: celle di 4 (5 non è una potenza di 2)");
		assertEquals(3, TrailGridReader.levelFor(huge, 64), "gap 64: celle di 8");
		assertEquals(-1, TrailGridReader.levelFor(new ChunkRect(-50_000, -50_000, 49_999, 49_999), 40),
				"troppo anche a L2");
		assertEquals(-1, TrailGridReader.levelFor(new ChunkRect(0, 0, 499_999, 499_999), 64), "troppo anche a L3");
	}

	// ------------------------------------------------------------------ esclusione del bordo (2026-10-11)

	private static TrailGridReader readAll(DimensionStore store, ChunkRect rect, int level, int edgeChunks) {
		TrailGridReader reader = new TrailGridReader(store, rect, level, TRAIL_STATES, edgeChunks);
		while (!reader.done()) {
			reader.readNext();
		}
		return reader;
	}

	@Test
	void newChunksJustOutsideTheSelectionExcludeTheInnerEdge() {
		// trail OLD nelle colonne 0..4, new chunk nella colonna -1 (fuori dalla selezione), il resto vuoto
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.NETHER, key -> tile(key,
				(cx, cz) -> cx >= 0 && cx <= 4 ? CellState.OLD : cx == -1 ? CellState.NEW : CellState.EMPTY));
		ChunkRect rect = new ChunkRect(0, 0, 99, 99);

		TrailGridReader plain = readAll(store, rect, 0, 0);
		assertEquals(1, plain.tiles(), "senza esclusione nessun margine");
		assertEquals(0, plain.edgeCells());
		assertEquals(0, plain.grid().excludeNearNew(0));
		assertEquals(5 * 100, plain.grid().count());

		TrailGridReader one = readAll(store, rect, 0, 1);
		assertEquals(4, one.tiles(), "il margine di 1 chunk tocca i tile a ovest e a nord");
		assertEquals(1, one.edgeCells());
		TrailGrid grid = one.grid();
		assertEquals(rect.width(), grid.width(), "i bersagli restano quelli della selezione");
		assertTrue(grid.isNew(-1, 50));
		assertFalse(grid.isNew(0, 50));
		assertEquals(5 * 100, grid.count());
		assertEquals(100, grid.excludeNearNew(one.edgeCells()));
		for (int z = 0; z < 100; z++) {
			assertFalse(grid.get(0, z));
			for (int x = 1; x <= 4; x++) {
				assertTrue(grid.get(x, z));
			}
		}

		TrailGridReader three = readAll(store, rect, 0, 3);
		assertEquals(3, three.edgeCells());
		assertEquals(300, three.grid().excludeNearNew(three.edgeCells()));
		// il bordo est (colonna 4) confina solo con celle vuote: resta
		assertEquals(2 * 100, three.grid().count());
	}

	/**
	 * WP-26: un chunk OLD_RECENT accanto a una trail OLD esclude il bordo come un NEW (anche ai livelli ≥ 1); se
	 * OLD_RECENT è tra gli stati delle trail non esclude nulla, NEW sì.
	 */
	@Test
	void recentOldExcludesTheEdgeLikeNewUnlessItIsATarget() {
		// trail OLD nelle colonne 0..4, OLD_RECENT nella colonna 5, NEW nella colonna -1 (fuori dalla selezione)
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.NETHER, key -> tile(key,
				(cx, cz) -> cx >= 0 && cx <= 4 ? CellState.OLD : cx == 5 ? CellState.OLD_RECENT
						: cx == -1 ? CellState.NEW : CellState.EMPTY));
		ChunkRect rect = new ChunkRect(0, 0, 99, 99);

		TrailGridReader one = readAll(store, rect, 0, 1);
		TrailGrid grid = one.grid();
		assertTrue(grid.isNew(5, 50), "OLD_RECENT conta come NEW");
		assertTrue(grid.isNew(-1, 50));
		assertEquals(200, grid.excludeNearNew(one.edgeCells()), "tolte le colonne 0 e 4");
		for (int z = 0; z < 100; z++) {
			assertFalse(grid.get(0, z));
			assertFalse(grid.get(4, z));
			assertTrue(grid.get(2, z));
		}

		List<CellState> withRecent = List.of(CellState.OLD, CellState.OLD_GEN, CellState.OLD_RECENT);
		TrailGridReader chosen = new TrailGridReader(store, rect, 0, withRecent, 1);
		while (!chosen.done()) {
			chosen.readNext();
		}
		TrailGrid g = chosen.grid();
		assertFalse(g.isNew(5, 50), "bersaglio: non esclude");
		assertTrue(g.isNew(-1, 50), "NEW esclude sempre");
		assertEquals(6 * 100, g.count());
		assertEquals(100, g.excludeNearNew(chosen.edgeCells()), "solo la colonna 0, vicina al NEW");

		// L2 (celle di 4 chunk): la cella 1 (chunk 4..7) ha OLD e OLD_RECENT → è "NEW"
		TrailGridReader coarse = readAll(store, new ChunkRect(0, 0, 63, 63), 2, 4);
		assertTrue(coarse.grid().isNew(1, 0));
	}

	@Test
	void coarseLevelsUseTheNewBitAndConvertNToCells() {
		// a L2 (celle di 4 chunk): OLD nei chunk 0..17, NEW in 18..19 → la cella 4 ha sia OLD sia NEW
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.NETHER, key -> tile(key,
				(cx, cz) -> cx >= 0 && cx <= 17 ? CellState.OLD
						: cx >= 18 && cx <= 19 ? CellState.NEW : CellState.EMPTY));
		ChunkRect rect = new ChunkRect(0, 0, 63, 63);
		for (int n : new int[] {1, 4, 5, 8}) {
			TrailGridReader reader = readAll(store, rect, 2, n);
			int cells = (n + 3) / 4;
			assertEquals(cells, reader.edgeCells(), "N = " + n);
			TrailGrid grid = reader.grid();
			assertTrue(grid.isNew(4, 0));
			assertTrue(grid.get(4, 0), "la cella mista è anche bersaglio");
			grid.excludeNearNew(reader.edgeCells());
			for (int x = 0; x <= 4; x++) {
				assertEquals(x < 4 - cells, grid.get(x, 7), "N = " + n + ", cella " + x);
			}
		}
	}

	@Test
	void theMarginCountsInTheCellLimit() {
		ChunkRect atLimit = new ChunkRect(0, 0, 23_169, 23_169); // 23.170² celle ≤ 2^29
		assertEquals(0, TrailGridReader.levelFor(atLimit, 12, 0));
		assertEquals(-1, TrailGridReader.levelFor(atLimit, 12, 1), "il margine di 1 chunk supera il limite a L0");
		assertEquals(1, TrailGridReader.levelFor(atLimit, 16, 1));
		assertEquals(1, TrailGridReader.levelFor(atLimit, 16, 16));
		assertEquals(0, TrailGridReader.levelFor(new ChunkRect(0, 0, 19_999, 19_999), 12, 16));
	}

	@Test
	void withoutExclusionTheJobPlansTheGridAsItIs() {
		TrailGrid grid = read(store(), new ChunkRect(-300, -20, 280, 270), 0);
		BlockXZ start = new BlockXZ(0, 0);
		assertEquals(TrailLinePlanner.plan(grid, 12, start, TrailScanJob.MAX_WAYPOINTS, degrees(grid)),
				TrailScanJob.plan(grid, 0, 12, start));
	}

	// ------------------------------------------------------------------ piano a linee

	/**
	 * Tre trail lette dai tile del Nether su 581 × 291 chunk: una orizzontale larga 3 chunk, una verticale larga 2 e una
	 * diagonale larga 4, che si incrociano.
	 */
	private static TrailGrid synthetic() {
		return read(TestSnapshots.readOnlyStore(DimKey.NETHER,
				key -> tile(key, (cx, cz) -> cz >= 100 && cz <= 102
						|| cx >= 0 && cx <= 1
						|| cx - cz >= -150 && cx - cz <= -147
								? CellState.OLD : CellState.EMPTY)),
				new ChunkRect(-300, -20, 280, 270), 0);
	}

	/**
	 * Una trail OLD orizzontale larga 5 chunk (righe 10..14, colonne 0..199) con chunk NEW nella riga 9 (sopra), più
	 * una cella isolata a contatto con un NEW: con l'esclusione di 1 passo restano le righe 11..14 e la cella sparisce.
	 */
	private static TrailGrid withNewChunks() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 200, 40, 1);
		for (int z = 10; z <= 14; z++) {
			for (int x = 0; x < 200; x++) {
				grid.set(x, z);
			}
		}
		for (int x = 0; x < 200; x++) {
			grid.setNew(x, 9);
		}
		grid.set(100, 30);
		grid.setNew(101, 30);
		return grid;
	}

	/** WP-64: a parità di griglia, dalla scansione al task in coda il percorso è quello di {@link TrailLinePlanner}. */
	@Test
	void theScanQueuesTheRouteOfTheLinePlanner() {
		BlockXZ start = new BlockXZ(0, 0);
		TrailLinePlanner.Plan expected = TrailLinePlanner.plan(synthetic(), 12, start, TrailScanJob.MAX_WAYPOINTS,
				degrees(synthetic()));
		assertFalse(expected.isEmpty());
		TrailLinePlanner.Plan got = TrailScanJob.plan(synthetic(), 0, 12, start);
		assertEquals(expected, got);

		TrailScanJob.Scan scan = TrailScanJob.plan(synthetic(), null, TrailGapFiller.DEFAULT_RADIUS, 0, 12, start);
		assertEquals(expected, scan.plan(), "lo stesso piano dall'ingresso che usa la scansione");
		NavQueues queues = new NavQueues();
		List<Queued> queued = new ArrayList<>();
		assertNull(TrailScanJob.result(scan.plan(), queues, new ChunkRect(-300, -20, 280, 270), queued::add));
		assertEquals(expected.waypoints(), queued.getFirst().task().waypoints());
	}

	@Test
	void theEdgeExclusionIsAppliedBeforeThePlanner() {
		BlockXZ start = new BlockXZ(0, 0);
		TrailLinePlanner.Plan got = TrailScanJob.plan(withNewChunks(), 1, 12, start);
		TrailGrid excluded = withNewChunks();
		assertEquals(200 + 1, excluded.excludeNearNew(1), "riga 10 e la cella isolata");
		assertEquals(0, degrees(excluded), "la trail è orizzontale: le linee la attraversano in verticale");
		assertEquals(TrailLinePlanner.plan(excluded, 12, start, TrailScanJob.MAX_WAYPOINTS, 0), got);
		assertFalse(TrailScanJob.plan(withNewChunks(), 0, 12, start).equals(got), "senza esclusione il piano cambia");
		// le coppie vanno dal centro della riga 11 (la 10 è esclusa) a quello della 14 e la cella isolata non dà goal
		assertTrue(got.waypoints().stream().allMatch(w -> w.z() == 11 * 128 + 64 || w.z() == 14 * 128 + 64),
				"niente dalle righe 10 e 30");
	}

	@Test
	void beyondMaxWaypointsThePlannerGivesUpAndNothingIsQueued() {
		BlockXZ start = new BlockXZ(0, 0);
		int width = 4 * (TrailScanJob.MAX_WAYPOINTS + 5);
		TrailGrid grid = new TrailGrid(0, 0, 0, width, 1);
		for (int x = 0; x < width; x += 2) {
			grid.set(x, 0); // celle isolate: un goal ciascuna
		}
		TrailLinePlanner.Plan plan = TrailScanJob.plan(grid, 0, 12, start);
		assertTrue(plan.goals() > TrailScanJob.MAX_WAYPOINTS, plan.goals() + " goal");
		assertTrue(plan.waypoints().isEmpty(), "rinuncia prima dell'ordinamento");
		NavQueues queues = new NavQueues();
		List<Queued> queued = new ArrayList<>();
		Component msg = TrailScanJob.result(plan, queues, new ChunkRect(0, 0, width - 1, 0), queued::add);
		assertEquals("teoe_map.nav.trails.too_many", key(msg));
		assertEquals(plan.goals(), ((TranslatableContents) msg.getContents()).getArgs()[0]);
		assertTrue(queued.isEmpty());
		assertEquals(0, queues.taskCount());

		// un'area vuota: "Nessuna trail"
		TrailLinePlanner.Plan empty = TrailScanJob.plan(new TrailGrid(0, 0, 0, 10, 10), 0, 12, start);
		assertEquals("teoe_map.nav.trails.none",
				key(TrailScanJob.result(empty, queues, new ChunkRect(0, 0, 9, 9), queued::add)));
		assertTrue(queued.isEmpty());
	}

	// ------------------------------------------------------------------ angolo delle linee (WP-65)

	private static int degrees(TrailGrid grid) {
		return TrailScanJob.estimateAngle(grid).degrees();
	}

	/** La trail dritta larga 12 chunk all'angolo {@code degrees} per il centro di 200 × 200 chunk, con tutto il resto NEW. */
	private static TrailGrid straightTrail(int degrees, int edgeChunks) {
		double dx = Math.cos(Math.toRadians(degrees));
		double dz = -Math.sin(Math.toRadians(degrees));
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.NETHER, key -> tile(key, (cx, cz) ->
				Math.abs((cx - 99.5) * dz - (cz - 99.5) * dx) <= 6 ? CellState.OLD : CellState.NEW));
		TrailGridReader reader = new TrailGridReader(store, new ChunkRect(0, 0, 199, 199), 0, TRAIL_STATES, edgeChunks);
		while (!reader.done()) {
			reader.readNext();
		}
		return reader.grid();
	}

	/** Con e senza esclusione: l'angolo è sulla griglia finale e arriva al planner, con le celle NEW del lettore. */
	@ParameterizedTest
	@CsvSource({"0, 0", "45, 0", "90, 0", "135, 0", "0, 1", "45, 1", "90, 1", "135, 1"})
	void theAngleOfAStraightTrailReachesThePlanner(int degrees, int edgeChunks) {
		BlockXZ start = new BlockXZ(0, 0);
		TrailGrid grid = straightTrail(degrees, edgeChunks);
		TrailLinePlanner.Plan got = TrailScanJob.plan(grid, edgeChunks, 12, start);
		TrailGapFiller.Angle angle = TrailScanJob.estimateAngle(grid);
		assertEquals(degrees, angle.degrees());
		assertTrue(angle.continuity() > 0.5, "continuità " + angle.continuity());
		assertEquals(TrailLinePlanner.plan(grid, 12, start, TrailScanJob.MAX_WAYPOINTS, degrees), got);
		assertFalse(got.isEmpty());
	}

	/** Il caso che il WP-65 risolve: una trail orizzontale larga un chunk che cade tra due linee orizzontali. */
	@Test
	void aHorizontalTrailBetweenTwoHorizontalLinesNowGivesGoals() {
		BlockXZ start = new BlockXZ(0, 0);
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.NETHER, key -> tile(key, (cx, cz) -> {
			boolean trail = cz == 1 && cx >= 10 && cx <= 180 || cz == 0 && cx == 0;
			return trail ? CellState.OLD : CellState.NEW;
		}));
		TrailGridReader reader = new TrailGridReader(store, new ChunkRect(0, 0, 199, 49), 0, TRAIL_STATES, 0);
		while (!reader.done()) {
			reader.readNext();
		}
		TrailGrid grid = reader.grid();
		assertTrue(TrailLinePlanner.plan(grid, 12, start, TrailScanJob.MAX_WAYPOINTS, TrailLinePlanner.HORIZONTAL).waypoints()
				.stream().noneMatch(w -> w.x() >= 10 * 128), "la riga 1 cade tra la prima e la seconda linea");
		assertEquals(0, degrees(grid));
		TrailLinePlanner.Plan plan = TrailScanJob.plan(grid, 0, 12, start);
		long crossed = plan.waypoints().stream().filter(w -> w.x() >= 10 * 128 && w.z() == 128 + 64).count();
		assertEquals(114, crossed, "171 celle da 128 blocchi, una linea ogni 192");
	}

	@Test
	void withoutAnEstimateTheLinesAreHorizontal() {
		BlockXZ start = new BlockXZ(0, 0);
		TrailGrid grid = new TrailGrid(0, 0, 0, 60, 60);
		grid.set(30, 30); // una cella sola: a nessun angolo ci sono coppie di celle note
		assertNull(TrailScanJob.estimateAngle(grid));
		TrailLinePlanner.Plan plan = TrailScanJob.plan(grid, 0, 12, start);
		assertEquals(TrailLinePlanner.plan(grid, 12, start), plan);
		assertEquals(List.of(new BlockXZ(30 * 128 + 64, 30 * 128 + 64)), plan.waypoints());
		assertNull(TrailScanJob.estimateAngle(new TrailGrid(0, 0, 0, 10, 10)), "nessun bersaglio");
	}

	/** Un limite noto: senza celle NEW ogni angolo ha continuità 1 e vince il più piccolo, anche su una trail verticale. */
	@Test
	void withoutNewCellsEveryAngleTiesAndTheSmallestWins() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 100, 100);
		for (int z = 0; z < 100; z++) {
			for (int x = 45; x < 55; x++) {
				grid.set(x, z);
			}
		}
		TrailGapFiller.Angle angle = TrailScanJob.estimateAngle(grid);
		assertEquals(0, angle.degrees());
		assertEquals(1, angle.continuity());
	}

	/** Le celle lette dopo l'esclusione: una trail fine che sparisce non lascia una stima sui bersagli tolti. */
	@Test
	void theAngleIsEstimatedAfterTheExclusion() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 100, 100, 1);
		for (int i = 0; i < 100; i++) {
			grid.set(i, 50); // fine e orizzontale, attaccata ai NEW: l'esclusione la toglie
			grid.setNew(i, 49);
			for (int x = 60; x < 72; x++) {
				grid.set(x, i); // larga e verticale: resta
			}
			grid.setNew(59, i);
			grid.setNew(72, i);
		}
		TrailScanJob.plan(grid, 1, 12, new BlockXZ(0, 0));
		assertEquals(90, degrees(grid));
	}

	@Test
	void anAreaLargerThanTheSampleKeepsItsAngleAndIsDeterministic() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 1000, 1000);
		for (int z = 0; z < 1000; z++) {
			for (int x = 0; x < 1000; x++) {
				if (x >= 450 && x < 550) {
					grid.set(x, z);
				} else {
					grid.setSeenNew(x, z);
				}
			}
		}
		assertTrue(grid.count() > TrailScanJob.MAX_ANGLE_SOURCES);
		TrailGapFiller.Angle angle = TrailScanJob.estimateAngle(grid);
		assertEquals(90, angle.degrees());
		assertEquals(angle, TrailScanJob.estimateAngle(grid));
		assertTrue(angle.pairs() <= (long) TrailScanJob.MAX_ANGLE_SOURCES * 6, "solo le sorgenti del campione");
	}

	/** Le immagini del WP-27, dal riempimento e dall'esclusione di default alla stima sulla griglia finale. */
	@ParameterizedTest
	@CsvSource({"1, 90", "2, 90", "3, 90", "4, 135"})
	void theWp27ImagesGiveTheExpectedAngle(int image, int expected) throws IOException {
		TrailGapFiller.Cells cells = TrailGapFillerTest.load(image + "input.png");
		int edge = TeoeMapConfig.DEFAULT_NAV_TRAIL_EDGE_EXCLUSION;
		TrailGrid grid = new TrailGrid(0, 0, 0, cells.width(), cells.height(), edge);
		for (int z = 0; z < cells.height(); z++) {
			for (int x = 0; x < cells.width(); x++) {
				if (cells.get(x, z) == TrailGapFiller.OLD) {
					grid.set(x, z);
				} else if (cells.get(x, z) == TrailGapFiller.NEW) {
					grid.setNew(x, z);
				}
			}
		}
		TrailScanJob.Scan scan = TrailScanJob.plan(grid, cells, TrailGapFiller.DEFAULT_RADIUS, edge, 12, new BlockXZ(0, 0));
		TrailGapFiller.Angle angle = TrailScanJob.estimateAngle(grid);
		System.out.printf(Locale.ROOT, "[WP-65] immagine %d (%d×%d): %d bersagli, %s, %s%n", image, cells.width(),
				cells.height(), grid.count(), TrailScanJob.angleSummary(angle, scan.plan().lines()),
				TrailScanJob.summary(scan.plan()));
		assertEquals(expected, angle.degrees());
	}

	@Test
	void theLogLineSaysAngleContinuityAndLines() {
		assertEquals("angolo della trail 135° (continuità 0.750 su 400 coppie note), 12 linee perpendicolari",
				TrailScanJob.angleSummary(new TrailGapFiller.Angle(135, 300, 400), 12));
		assertEquals("nessuna stima dell'angolo della trail, 3 linee orizzontali (90°)",
				TrailScanJob.angleSummary(null, 3));
	}

	/** Le celle note della stima dal lettore: NEW e OLD_RECENT se non è un bersaglio, senza margine e ai livelli ≥ 1. */
	@Test
	void theReaderKeepsTheNewCellsOfTheRectangleForTheAngle() {
		StateFn states = (cx, cz) -> cx == 0 ? CellState.OLD
				: cx == 1 ? CellState.NEW
						: cx == 2 ? CellState.OLD_RECENT
								: cx == 3 ? CellState.OLD_GEN : cx == 12 ? CellState.NEW : CellState.EMPTY;
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.NETHER, key -> tile(key, states));
		ChunkRect rect = new ChunkRect(0, 0, 9, 9);
		for (int edge : new int[] {0, 4}) {
			TrailGridReader reader = new TrailGridReader(store, rect, 0, List.of(CellState.OLD), edge);
			while (!reader.done()) {
				reader.readNext();
			}
			TrailGrid grid = reader.grid();
			assertEquals(TrailAngle.TRAIL, grid.angleClass(0, 5));
			assertEquals(TrailAngle.OTHER, grid.angleClass(1, 5));
			assertEquals(TrailAngle.OTHER, grid.angleClass(2, 5), "OLD_RECENT conta come NEW");
			assertEquals(TrailAngle.UNKNOWN, grid.angleClass(3, 5), "uno stato che non è delle trail non conta");
			assertEquals(TrailAngle.UNKNOWN, grid.angleClass(4, 5));
			assertEquals(TrailAngle.UNKNOWN, grid.angleClass(12, 5), "fuori dal rettangolo");
		}
		TrailGridReader own = new TrailGridReader(store, rect, 0, List.of(CellState.OLD, CellState.OLD_RECENT), 0);
		while (!own.done()) {
			own.readNext();
		}
		assertEquals(TrailAngle.TRAIL, own.grid().angleClass(2, 5), "un OLD_RECENT tra le trail è un bersaglio");
		TrailGridReader coarse = new TrailGridReader(store, new ChunkRect(0, 0, 15, 15), 2, List.of(CellState.OLD_GEN), 0);
		while (!coarse.done()) {
			coarse.readNext();
		}
		assertEquals(TrailAngle.TRAIL, coarse.grid().angleClass(0, 1), "bersaglio e NEW nella cella: conta il bersaglio");
		assertEquals(TrailAngle.OTHER, coarse.grid().angleClass(3, 1), "una cella col bit di NEW");
		assertEquals(TrailAngle.UNKNOWN, coarse.grid().angleClass(1, 1));
	}

	@Test
	void theLabelCountsTheStretches() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 200, 50);
		for (int x = 0; x < 200; x++) {
			grid.set(x, 25);
		}
		grid.set(10, 40);
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, 12, new BlockXZ(0, 0));
		String km = String.format(Locale.ROOT, "%.1f", RowSweepPlanner.length(plan.waypoints()) / 1000.0);
		ChunkRect rect = new ChunkRect(0, 0, 199, 49);
		TranslatableContents label = (TranslatableContents) TrailScanAction.label(rect, plan).getContents();
		assertEquals("teoe_map.nav.trails.label.lines", label.getKey());
		assertEquals(List.of(200, 50, 2L, km), List.of(label.getArgs()), "linee, 2 tratti");
	}

	@Test
	void theLogLineSaysLinesStretchesAndOrder() {
		TrailLinePlanner.Plan plan = new TrailLinePlanner.Plan(List.of(new BlockXZ(0, 0), new BlockXZ(1000, 0)), 3, 1, 2,
				1000, 2000);
		assertEquals("3 linee, 1 tratti, 2 goal, ordine: nearest-neighbour 2.0 km, finale 1.0 km (-50.0%)",
				TrailScanJob.summary(plan));
		assertEquals("3 linee, 5 tratti, 9 goal (troppi, non ordinati)",
				TrailScanJob.summary(new TrailLinePlanner.Plan(List.of(), 3, 5, 9, 0, 0)));
	}

	// ------------------------------------------------------------------ azione e coda

	@Test
	void availableInTheNetherViewAndTheOverlayWhateverThePlayer() {
		assertTrue(TrailScanAction.isAvailable(new AreaContext(WORLD, NETHER, new ChunkRect(0, 0, 9, 9)), true));
		assertTrue(TrailScanAction.isAvailable(new AreaContext(WORLD, OVERLAY, new ChunkRect(0, 0, 9, 9)), true));
		assertFalse(TrailScanAction.isAvailable(new AreaContext(WORLD, OW, new ChunkRect(0, 0, 9, 9)), true));
		assertFalse(TrailScanAction.isAvailable(new AreaContext(WORLD, END, new ChunkRect(0, 0, 9, 9)), true));
		assertFalse(TrailScanAction.isAvailable(new AreaContext(WORLD, NETHER, new ChunkRect(0, 0, 9, 9)), false));
	}

	@Test
	void theStartIsThePlayerInOverworldCoordinates() {
		ChunkRect nether = new ChunkRect(10, 20, 29, 39); // OW 80..239 × 160..319
		BlockXZ pos = new BlockXZ(100, -50);
		assertEquals(pos, TrailScanAction.start(nether, DimKey.OVERWORLD, pos), "in Overworld");
		assertEquals(new BlockXZ(800, -400), TrailScanAction.start(nether, DimKey.NETHER, pos), "dal Nether ×8");
		BlockXZ center = new BlockXZ(RowSweepPlanner.center(159), RowSweepPlanner.center(239));
		assertEquals(center, TrailScanAction.start(nether, DimKey.END, pos), "dall'End il centro dell'area");
		assertEquals(center, TrailScanAction.start(nether, null, null));
	}

	@Test
	void aPlanLandsInTheOverworldQueueWithLookAndDoesNotStartIt() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 200, 50);
		for (int x = 0; x < 200; x++) {
			grid.set(x, 25);
		}
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, 12, new BlockXZ(0, 0));
		NavQueues queues = new NavQueues();
		List<Queued> queued = new ArrayList<>();
		assertNull(TrailScanJob.result(plan, queues, new ChunkRect(0, 0, 199, 49), queued::add));
		assertEquals(1, queued.size());
		Queued q = queued.getFirst();
		assertSame(queues.get(DimKey.OVERWORLD), q.queue());
		NavTask t = q.task();
		assertEquals(NavTask.Kind.TRAIL_SCAN, t.kind());
		assertEquals(DimKey.OVERWORLD, t.dim());
		assertEquals(NavTask.Mode.LOOK, t.mode());
		assertEquals(plan.waypoints(), t.waypoints());
		assertFalse(t.label().isBlank(), "etichetta (nei test senza lingua è la chiave)");
		assertFalse(queues.isRunning(), "accodare non fa partire la navigazione");
		assertEquals(1, queues.taskCount(), "niente nelle altre code");
	}

	@Test
	void noTrailsTooManyGoalsOrNoSessionQueueNothing() {
		NavQueues queues = new NavQueues();
		List<Queued> queued = new ArrayList<>();
		ChunkRect rect = new ChunkRect(0, 0, 9, 9);
		TrailLinePlanner.Plan empty = new TrailLinePlanner.Plan(List.of(), 0, 0, 0, 0, 0);
		assertEquals("teoe_map.nav.trails.none", key(TrailScanJob.result(empty, queues, rect, queued::add)));
		List<BlockXZ> many = new ArrayList<>();
		for (int i = 0; i <= TrailScanJob.MAX_WAYPOINTS; i++) {
			many.add(new BlockXZ(i, 0));
		}
		TrailLinePlanner.Plan huge = new TrailLinePlanner.Plan(many, 1, many.size() / 2, many.size(), 0, 0);
		assertEquals("teoe_map.nav.trails.too_many", key(TrailScanJob.result(huge, queues, rect, queued::add)));
		TrailLinePlanner.Plan one = new TrailLinePlanner.Plan(List.of(new BlockXZ(8, 8)), 1, 1, 1, 0, 0);
		assertEquals("teoe_map.nav.no_session", key(TrailScanJob.result(one, null, rect, queued::add)));
		assertTrue(queued.isEmpty());
		assertEquals(0, queues.taskCount());
	}

	@Test
	void pluginRegistersTheTrailAction() {
		ActionRegistry registry = new ActionRegistry();
		NavActions.register(registry);
		List<MapAction<AreaContext>> area = registry.areaActions();
		assertEquals(List.of(NavActions.SCAN_AREA_ID, NavActions.SCAN_NETHER_TRAILS_ID),
				area.stream().map(MapAction::id).toList());
		assertEquals(21, area.get(1).order());
	}

	private static String key(Component c) {
		assertNotNull(c);
		return ((net.minecraft.network.chat.contents.TranslatableContents) c.getContents()).getKey();
	}

	/** I dati dell'Overworld di una prova del WP-66: {@code states} per i chunk, con tile solo dove {@code present}. */
	private static DimensionStore overworld(StateFn states, java.util.function.Predicate<TileKey> present) {
		return TestSnapshots.readOnlyStore(DimKey.OVERWORLD, k -> tile(k, states), present);
	}

	/** Una riga di {@code cells} celle del Nether, la linea orizzontale a Z 64, senza filtro: i tratti e il piano. */
	private static TrailGrid row(int cells) {
		TrailGrid grid = new TrailGrid(0, 0, 0, cells, 1);
		for (int x = 0; x < cells; x++) {
			grid.set(x, 0);
		}
		return grid;
	}

	/** I tratti di {@link #row} con le linee orizzontali: su una riga senza celle NEW la stima darebbe 0°. */
	private static TrailLinePlanner.Stretches horizontal(int cells) {
		return TrailLinePlanner.stretches(row(cells), 12, TrailScanJob.MAX_CUT_GOALS, TrailLinePlanner.HORIZONTAL);
	}

	/** Legge i tile che il filtro chiede e restituisce i chunk caricati. */
	private static TrailLoadedFilter.Chunks loaded(TrailLinePlanner.Stretches s, DimensionStore store, int radius) {
		TrailLoadedReader reader = new TrailLoadedReader(store, TrailLoadedFilter.tiles(s, radius, store::hasTile));
		while (!reader.done()) {
			reader.readNext();
		}
		return reader.chunks();
	}

	@ParameterizedTest
	@CsvSource({"NEW", "OLD", "OLD_GEN"})
	void everyStateCountsAsLoadedInTheOverworld(CellState state) {
		TrailLinePlanner.Stretches s = horizontal(20);
		DimensionStore store = overworld((cx, cz) -> state, k -> true);
		TrailLoadedFilter.Chunks chunks = loaded(s, store, 6);
		TrailScanJob.Scan scan = TrailScanJob.cut(s, chunks, 12, new BlockXZ(0, 0), null, 3, 0);
		assertTrue(scan.cut().allLoaded());
		assertTrue(scan.plan().isEmpty());
	}

	@Test
	void anEmptyOrReservedChunkIsNotLoaded() {
		TrailLinePlanner.Stretches s = horizontal(20);
		TrailLoadedFilter.Chunks none = loaded(s, overworld((cx, cz) -> CellState.EMPTY, k -> true), 6);
		assertEquals(0, none.tiles(), "un tile vuoto non occupa memoria");
		byte[] reserved = new byte[Lod.TILE_SIZE * Lod.TILE_SIZE / 2];
		java.util.Arrays.fill(reserved, (byte) 0x55);
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.OVERWORLD, k -> reserved.clone(), k -> true);
		assertEquals(0, loaded(s, store, 6).tiles(), "un id riservato vale EMPTY");
	}

	/** Solo i tile con {@code hasTile} si leggono: quelli assenti non contano come caricati. */
	@Test
	void onlyTheTilesInTheIndexAreRead() {
		TrailLinePlanner.Stretches s = horizontal(60);
		List<TileKey> read = new ArrayList<>();
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.OVERWORLD, k -> {
			read.add(k);
			return tile(k, (cx, cz) -> CellState.OLD);
		}, k -> k.x() == 0 && k.z() == 0);
		TrailLoadedFilter.Chunks chunks = loaded(s, store, 6);
		assertEquals(List.of(new TileKey(0, 0, 0)), read);
		TrailScanJob.Scan scan = TrailScanJob.cut(s, chunks, 12, new BlockXZ(0, 0), null, 1, 0);
		assertFalse(scan.plan().isEmpty());
		assertEquals(2, scan.plan().goals(), "resta la coppia dal bordo del tile in poi");
		assertTrue(scan.plan().waypoints().stream().allMatch(w -> w.x() > 255 * 16));
	}

	/** Il filtro letto dai tile: la parte caricata esce dal piano, che si calcola sul resto. */
	@Test
	void theFilterCutsThePlanAndTheLogCountsTheCut() {
		BlockXZ start = new BlockXZ(0, 0);
		TrailLinePlanner.Stretches s = horizontal(40);
		DimensionStore store = overworld((cx, cz) -> cx < 100 ? CellState.OLD : CellState.EMPTY, k -> true);
		TrailLoadedFilter.Chunks chunks = loaded(s, store, 6);
		TrailScanJob.Scan scan = TrailScanJob.cut(s, chunks, 12, start, null, 4, 7_000_000);
		TrailLinePlanner.Plan plan = scan.plan();
		assertEquals(2, plan.goals());
		assertEquals(1, plan.segments());
		TrailScanJob.Cut cut = scan.cut();
		assertFalse(cut.allLoaded());
		assertEquals(1, cut.segmentsBefore());
		assertEquals(1, cut.segmentsAfter());
		assertEquals(2, cut.goalsBefore());
		assertEquals(2, cut.goalsAfter());
		assertEquals(1600, cut.removedBlocks(), 16, "la linea parte dal chunk 4, la zona finisce al chunk 99, +4 di raggio");
		assertEquals("zone già caricate in Overworld (raggio 6 chunk): 4 tile letti in 7 ms, tratti da 1 a 1, goal da 2 "
				+ "a 2 (-0), -1.5 km, taglio in 0 ms", TrailScanJob.cutSummary(new TrailScanJob.Cut(6, 4, 1, 1, 2, 2,
				1536, 7_000_000, 0)));

		NavQueues queues = new NavQueues();
		List<Queued> queued = new ArrayList<>();
		ChunkRect rect = new ChunkRect(0, 0, 39, 0);
		assertNull(TrailScanJob.result(scan, queues, rect, queued::add));
		NavTask task = queued.getFirst().task();
		assertEquals(plan.waypoints(), task.waypoints());
		assertEquals(TrailScanAction.label(rect, plan).getString(), task.label(), "etichetta e km dopo il taglio");
	}

	/** Filtro acceso ma nulla di caricato: stesso piano del filtro spento. */
	@Test
	void withNothingLoadedThePlanIsTheOneWithoutTheFilter() {
		BlockXZ start = new BlockXZ(300, -200);
		TrailLinePlanner.Plan off = TrailScanJob.plan(synthetic(), 0, 12, start);
		TrailLinePlanner.Stretches s = TrailScanJob.stretches(synthetic(), 0, 12, TrailScanJob.MAX_CUT_GOALS);
		TrailScanJob.Scan scan = TrailScanJob.cut(s, new TrailLoadedFilter.Chunks(), 12, start, null, 0, 0);
		assertEquals(off, scan.plan());
		assertEquals(off.goals(), scan.cut().goalsAfter());
		assertEquals(0, scan.cut().removedBlocks());
	}

	@Test
	void allTheStretchesLoadedGiveTheMessageAndNothingInTheQueue() {
		TrailLinePlanner.Stretches s = horizontal(10);
		DimensionStore store = overworld((cx, cz) -> CellState.NEW, k -> true);
		TrailScanJob.Scan scan = TrailScanJob.cut(s, loaded(s, store, 6), 12, new BlockXZ(0, 0), null, 1, 0);
		NavQueues queues = new NavQueues();
		List<Queued> queued = new ArrayList<>();
		assertEquals("teoe_map.nav.trails.all_loaded",
				key(TrailScanJob.result(scan, queues, new ChunkRect(0, 0, 9, 0), queued::add)));
		assertTrue(queued.isEmpty());
		assertTrue(queues.get(DimKey.OVERWORLD).tasks().isEmpty());

		TrailLinePlanner.Plan empty = new TrailLinePlanner.Plan(List.of(), 0, 0, 0, 0, 0);
		assertEquals("teoe_map.nav.trails.none", key(TrailScanJob.result(new TrailScanJob.Scan(empty, null, null), queues,
				new ChunkRect(0, 0, 9, 0), queued::add)), "senza trail il messaggio resta quello di prima");
	}

	/** {@code MAX_WAYPOINTS} vale dopo il taglio: un'area oltre il limite quasi tutta caricata si accoda. */
	@Test
	void theGoalLimitHoldsAfterTheCutNotBefore() {
		BlockXZ start = new BlockXZ(0, 0);
		int width = 4 * (TrailScanJob.MAX_WAYPOINTS + 5);
		TrailGrid grid = new TrailGrid(0, 0, 0, width, 1);
		for (int x = 0; x < width; x += 2) {
			grid.set(x, 0);
		}
		assertTrue(TrailScanJob.plan(grid, 0, 12, start).tooMany(), "senza filtro si rifiuta");
		TrailLinePlanner.Stretches s = TrailScanJob.stretches(grid, 0, 12, TrailScanJob.MAX_CUT_GOALS);
		assertFalse(s.tooMany());
		assertTrue(s.goals() > TrailScanJob.MAX_WAYPOINTS);

		// tutto caricato tranne il principio della linea
		TrailLoadedFilter.Chunks most = new TrailLoadedFilter.Chunks();
		long[] full = new long[TrailLoadedFilter.Chunks.TILE_WORDS];
		java.util.Arrays.fill(full, -1L);
		for (int tx = 1; tx <= (width * 8 >> Lod.TILE_SHIFT) + 1; tx++) {
			most.put(tx, 0, full);
			most.put(tx, -1, full);
		}
		TrailScanJob.Scan scan = TrailScanJob.cut(s, most, 12, start, null, 1, 0);
		assertFalse(scan.plan().tooMany());
		assertTrue(scan.plan().goals() > 0 && scan.plan().goals() <= TrailScanJob.MAX_WAYPOINTS);
		NavQueues queues = new NavQueues();
		List<Queued> queued = new ArrayList<>();
		assertNull(TrailScanJob.result(scan, queues, new ChunkRect(0, 0, width - 1, 0), queued::add));
		assertEquals(1, queued.size());

		TrailScanJob.Scan same = TrailScanJob.cut(s, new TrailLoadedFilter.Chunks(), 12, start, null, 0, 0);
		assertTrue(same.plan().tooMany(), "senza zone caricate il limite resta");
		assertEquals("teoe_map.nav.trails.too_many",
				key(TrailScanJob.result(same, queues, new ChunkRect(0, 0, width - 1, 0), queued::add)));
		assertEquals(1, queued.size());
		assertFalse(same.cut().allLoaded());
	}
}
