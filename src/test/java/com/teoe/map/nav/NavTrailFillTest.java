package com.teoe.map.nav;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.plan.TrailGapFiller;
import com.teoe.map.nav.plan.TrailGrid;
import com.teoe.map.nav.plan.TrailLinePlanner;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.TestSnapshots;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Il riempimento dei buchi nella scansione delle trail (WP-27): ingresso dal lettore, passo prima dell'esclusione del
 * bordo, regole di {@code SOFT_OLD}, limite d'area.
 */
class NavTrailFillTest {
	private static final List<CellState> TRAIL_STATES = List.of(CellState.OLD, CellState.OLD_GEN);
	private static final BlockXZ START = new BlockXZ(0, 0);
	private static final ChunkRect RECT = new ChunkRect(0, 0, 49, 99);

	/** Una trail verticale dello stato {@code trail} nelle colonne 20..25 tra due fasce NEW, con un buco nelle righe 40..49. */
	private static DimensionStore trailWithHole(CellState trail) {
		return TestSnapshots.readOnlyStore(DimKey.NETHER, key -> NavTrailScanTest.tile(key, (cx, cz) -> {
			if (cx < 0 || cx > 49 || cz < 0 || cz > 99 || (cz >= 40 && cz < 50)) {
				return CellState.EMPTY;
			}
			return cx >= 20 && cx <= 25 ? trail : CellState.NEW;
		}));
	}

	private static TrailGridReader read(DimensionStore store, int edgeChunks, boolean fill) {
		return read(store, TRAIL_STATES, edgeChunks, fill);
	}

	private static TrailGridReader read(DimensionStore store, List<CellState> states, int edgeChunks, boolean fill) {
		TrailGridReader reader = new TrailGridReader(store, RECT, 0, states, edgeChunks, fill);
		while (!reader.done()) {
			reader.readNext();
		}
		return reader;
	}

	@Test
	void theReaderClassifiesTheSourcesIndependentlyOfTheTrailStates() {
		CellState[] columns = {CellState.OLD, CellState.OLD_GEN, CellState.SOFT_OLD, CellState.NEW, CellState.EMPTY};
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.NETHER,
				key -> NavTrailScanTest.tile(key, (cx, cz) -> columns[Math.floorMod(cx, columns.length)]));
		TrailGridReader reader = read(store, 0, true);
		TrailGapFiller.Cells cells = reader.fillCells();
		assertNotNull(cells);
		assertEquals(RECT.width(), cells.width());
		assertEquals(RECT.height(), cells.height());
		byte[] expected = {TrailGapFiller.OLD, TrailGapFiller.OLD_GEN, TrailGapFiller.OLD, TrailGapFiller.NEW,
				TrailGapFiller.EMPTY};
		for (int x = 0; x < 10; x++) {
			assertEquals(expected[x % 5], cells.get(x, 7), "colonna " + x);
		}
		assertNull(read(store, 0, false).fillCells(), "senza navTrailFill niente ingresso");
		assertThrows(IllegalArgumentException.class,
				() -> new TrailGridReader(store, RECT, 1, TRAIL_STATES, 0, true), "solo al livello 0");
	}

	@Test
	void presumedOldCellsBecomeTargetsAndPresumedNewCellsExcludeTheEdge() {
		TrailGridReader reader = read(trailWithHole(CellState.OLD), 1, true);
		TrailGrid grid = reader.grid();
		assertFalse(grid.get(22, 45), "prima del riempimento il buco non è bersaglio");
		TrailScanJob.Scan scan = TrailScanJob.plan(grid, reader.fillCells(), TrailGapFiller.DEFAULT_RADIUS,
				reader.edgeCells(), 12, START);
		TrailGapFiller.Result fill = scan.fill();
		assertNotNull(fill);
		assertNotNull(fill.angle());
		assertEquals(90, fill.angle().degrees());
		for (int z = 40; z < 50; z++) {
			for (int x = 20; x <= 25; x++) {
				assertTrue(fill.isOld(x, z), "OLD presunta " + x + "," + z);
			}
			assertTrue(fill.isNew(30, z), "NEW presunta 30," + z);
			// le NEW presunte escludono il bordo come i NEW veri: tolte le colonne 20 e 25, il centro resta
			assertTrue(grid.get(22, z), "bersaglio 22," + z);
			assertFalse(grid.get(20, z), "escluso 20," + z);
			assertFalse(grid.get(25, z), "escluso 25," + z);
			assertFalse(grid.get(30, z), "una NEW presunta non è un bersaglio");
		}
		assertFalse(scan.plan().isEmpty());
	}

	@Test
	void softOldIsAnOldSourceButKeepsItsOwnBehaviour() {
		TrailGridReader reader = read(trailWithHole(CellState.SOFT_OLD), 1, true);
		TrailGrid grid = reader.grid();
		assertFalse(grid.get(22, 10), "SOFT_OLD non è uno stato delle trail");
		assertTrue(grid.isNew(22, 10), "e conta come NEW per l'esclusione (WP-26)");
		TrailScanJob.Scan scan = TrailScanJob.plan(grid, reader.fillCells(), TrailGapFiller.DEFAULT_RADIUS,
				reader.edgeCells(), 12, START);
		TrailGapFiller.Result fill = scan.fill();
		assertNotNull(fill);
		assertTrue(fill.isOld(22, 45), "il buco tra due SOFT_OLD diventa OLD presunta");
		assertFalse(grid.get(22, 10), "gli SOFT_OLD originali restano fuori dai bersagli");
		assertFalse(grid.get(22, 40), "la riga accanto agli SOFT_OLD si esclude");
		assertTrue(grid.get(22, 45), "il centro del buco è un bersaglio");
	}

	/**
	 * WP-104: con gli stati di default (OLD e OLD_GEN) una trail pre-1.12 dà lo stesso piano di una trail OLD, e il buco
	 * è fatto di OLD presunte pre-1.12.
	 */
	@Test
	void withTheDefaultStatesAnOldGenTrailPlansLikeAnOldTrail() {
		TrailGridReader gen = read(trailWithHole(CellState.OLD_GEN), 1, true);
		TrailGridReader old = read(trailWithHole(CellState.OLD), 1, true);
		TrailScanJob.Scan a = TrailScanJob.plan(gen, TrailGapFiller.DEFAULT_RADIUS, TrailGapFiller.Mode.PER_HOLE, 12,
				START);
		TrailScanJob.Scan b = TrailScanJob.plan(old, TrailGapFiller.DEFAULT_RADIUS, TrailGapFiller.Mode.PER_HOLE, 12,
				START);
		assertEquals(b.plan(), a.plan());
		assertFalse(a.plan().isEmpty());
		TrailGapFiller.Result fill = a.fill();
		assertNotNull(fill);
		assertTrue(fill.isOldGen(22, 45), "il buco di una trail pre-1.12 è pre-1.12");
		assertFalse(b.fill().isOldGen(22, 45));
		assertEquals(fill.oldCount(), fill.genCount());
		assertTrue(gen.grid().get(22, 45), "e diventa bersaglio");
		assertTrue(TrailScanJob.fillSummary(fill).contains("(" + fill.genCount() + " pre-1.12)"),
				TrailScanJob.fillSummary(fill));
	}

	/** WP-104: senza OLD_GEN tra gli stati le OLD presunte pre-1.12 non sono bersagli (né celle NEW). */
	@Test
	void presumedOldGenCellsFollowTheTrailStates() {
		TrailGridReader reader = read(trailWithHole(CellState.OLD_GEN), List.of(CellState.OLD), 1, true);
		assertTrue(reader.fillOldTargets());
		assertFalse(reader.fillGenTargets());
		// prima dell'esclusione del bordo, per leggere anche le celle NEW
		TrailGapFiller.Result fill = TrailGapFiller.fill(reader.fillCells(), TrailGapFiller.DEFAULT_RADIUS,
				TrailGapFiller.Mode.PER_HOLE);
		assertTrue(fill.isOldGen(22, 45), "il riempimento resta lo stesso");
		TrailGrid grid = reader.grid();
		grid.addFilled(fill, reader.fillOldTargets(), reader.fillGenTargets());
		for (int z = 40; z < 50; z++) {
			assertFalse(grid.get(22, z), "non bersaglio 22," + z);
			assertFalse(grid.isNew(22, z), "non NEW 22," + z);
			assertTrue(grid.isNew(30, z), "le NEW presunte restano NEW 30," + z);
		}
		TrailScanJob.Scan scan = TrailScanJob.plan(read(trailWithHole(CellState.OLD_GEN), List.of(CellState.OLD), 1,
				true), TrailGapFiller.DEFAULT_RADIUS, TrailGapFiller.Mode.PER_HOLE, 12, START);
		assertTrue(scan.plan().isEmpty(), "niente stati delle trail: niente piano");

		// e al contrario: solo OLD_GEN, una trail OLD non dà bersagli nel buco
		TrailGridReader onlyGen = read(trailWithHole(CellState.OLD), List.of(CellState.OLD_GEN), 1, true);
		assertFalse(onlyGen.fillOldTargets());
		assertTrue(onlyGen.fillGenTargets());
		TrailScanJob.plan(onlyGen, TrailGapFiller.DEFAULT_RADIUS, TrailGapFiller.Mode.PER_HOLE, 12, START);
		assertFalse(onlyGen.grid().get(22, 45));
		// SOFT_OLD tra gli stati: le OLD presunte non pre-1.12 sono bersagli (SOFT_OLD è una loro sorgente)
		assertTrue(read(trailWithHole(CellState.OLD), List.of(CellState.SOFT_OLD), 1, true).fillOldTargets());
	}

	@Test
	void withoutFillThePlanIsTheSameAsBefore() {
		TrailGridReader a = read(trailWithHole(CellState.OLD), 1, false);
		TrailGridReader b = read(trailWithHole(CellState.OLD), 1, false);
		TrailScanJob.Scan scan = TrailScanJob.plan(a.grid(), null, TrailGapFiller.DEFAULT_RADIUS, a.edgeCells(), 12,
				START);
		assertNull(scan.fill());
		assertEquals(TrailScanJob.plan(b.grid(), b.edgeCells(), 12, START), scan.plan());
		assertFalse(a.grid().get(22, 45));
	}

	/** WP-64: con riempimento ed esclusione il piano è quello di {@link TrailLinePlanner} sulla stessa griglia. */
	@Test
	void withFillThePlanIsTheLinePlannerOnTheSameGrid() {
		TrailGridReader a = read(trailWithHole(CellState.OLD), 1, true);
		TrailGridReader b = read(trailWithHole(CellState.OLD), 1, true);
		TrailScanJob.Scan scan = TrailScanJob.plan(a.grid(), a.fillCells(), TrailGapFiller.DEFAULT_RADIUS, a.edgeCells(),
				12, START);
		TrailGrid grid = b.grid();
		grid.addFilled(TrailGapFiller.fill(b.fillCells(), TrailGapFiller.DEFAULT_RADIUS));
		grid.excludeNearNew(b.edgeCells());
		assertEquals(TrailLinePlanner.plan(grid, 12, START, TrailScanJob.MAX_WAYPOINTS,
				TrailScanJob.estimateAngle(grid).degrees()), scan.plan());
		assertFalse(scan.plan().isEmpty());
	}

	@Test
	void selectionsBeyondTheLimitAreRefused() {
		int side = TrailScanJob.FILL_LIMIT_SIDE;
		assertEquals(TrailGapFiller.MAX_FILL_CELLS, (long) side * side);
		assertFalse(TrailScanJob.fillTooLarge(new ChunkRect(0, 0, side - 1, side - 1), 0));
		assertTrue(TrailScanJob.fillTooLarge(new ChunkRect(0, 0, side, side - 1), 0));
		assertTrue(TrailScanJob.fillTooLarge(new ChunkRect(0, 0, 9, 9), 1), "solo al livello 0");
		assertTrue(TrailScanJob.fillTooLarge(new ChunkRect(0, 0, 9, 9), -1));
	}

	@Test
	void theLogLineSaysTheAngle() {
		TrailGridReader reader = read(trailWithHole(CellState.OLD), 0, true);
		TrailGapFiller.Result fill = TrailGapFiller.fill(reader.fillCells());
		assertTrue(TrailScanJob.fillSummary(fill).contains("angolo 90°"), TrailScanJob.fillSummary(fill));
		TrailGapFiller.Result none = TrailGapFiller.fill(new TrailGapFiller.Cells(5, 5));
		assertTrue(TrailScanJob.fillSummary(none).contains("niente riempimento"));
	}
}
