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
 * bordo, regole di {@code OLD_RECENT}, limite d'area.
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
		TrailGridReader reader = new TrailGridReader(store, RECT, 0, TRAIL_STATES, edgeChunks, fill);
		while (!reader.done()) {
			reader.readNext();
		}
		return reader;
	}

	@Test
	void theReaderClassifiesTheSourcesIndependentlyOfTheTrailStates() {
		CellState[] columns = {CellState.OLD, CellState.OLD_GEN, CellState.OLD_RECENT, CellState.NEW, CellState.EMPTY};
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.NETHER,
				key -> NavTrailScanTest.tile(key, (cx, cz) -> columns[Math.floorMod(cx, columns.length)]));
		TrailGridReader reader = read(store, 0, true);
		TrailGapFiller.Cells cells = reader.fillCells();
		assertNotNull(cells);
		assertEquals(RECT.width(), cells.width());
		assertEquals(RECT.height(), cells.height());
		byte[] expected = {TrailGapFiller.OLD, TrailGapFiller.OLD, TrailGapFiller.OLD, TrailGapFiller.NEW,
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
	void recentOldIsAnOldSourceButKeepsItsOwnBehaviour() {
		TrailGridReader reader = read(trailWithHole(CellState.OLD_RECENT), 1, true);
		TrailGrid grid = reader.grid();
		assertFalse(grid.get(22, 10), "OLD_RECENT non è uno stato delle trail");
		assertTrue(grid.isNew(22, 10), "e conta come NEW per l'esclusione (WP-26)");
		TrailScanJob.Scan scan = TrailScanJob.plan(grid, reader.fillCells(), TrailGapFiller.DEFAULT_RADIUS,
				reader.edgeCells(), 12, START);
		TrailGapFiller.Result fill = scan.fill();
		assertNotNull(fill);
		assertTrue(fill.isOld(22, 45), "il buco tra due OLD_RECENT diventa OLD presunta");
		assertFalse(grid.get(22, 10), "gli OLD_RECENT originali restano fuori dai bersagli");
		assertFalse(grid.get(22, 40), "la riga accanto agli OLD_RECENT si esclude");
		assertTrue(grid.get(22, 45), "il centro del buco è un bersaglio");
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
