package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavActions.AreaScanAction;
import com.teoe.map.nav.NavActions.TrailScanAction;
import com.teoe.map.nav.plan.RowSweepPlanner;
import com.teoe.map.nav.plan.TrailGrid;
import com.teoe.map.nav.plan.TrailLinePlanner;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * WP-91: la partenza dei piani d'area ({@link NavActions#planStart}) è l'ultimo goal della coda, saltando i
 * {@code TRAIL_FOLLOW}; con la coda vuota (o solo un follower, o {@code null}) la regola di prima. Vale per
 * <i>Carica l'area</i> (rettangolo e poligono) e <i>Carica in OW le trail del Nether</i>; l'API in
 * {@code bridge.NavigationApiTest}.
 */
class NavPlanStartTest {
	private static final BlockXZ FALLBACK = new BlockXZ(-7, 13);
	private static final ChunkRect RECT = new ChunkRect(100, -20, 159, 9); // 60 × 30 chunk dell'Overworld

	private static NavTask task(NavTask.Kind kind, DimKey dim, int... xz) {
		List<BlockXZ> points = new ArrayList<>();
		for (int i = 0; i < xz.length; i += 2) {
			points.add(new BlockXZ(xz[i], xz[i + 1]));
		}
		return NavTask.create(kind, dim, NavActions.modeFor(dim), kind.name(), points);
	}

	private static NavQueue queue(DimKey dim, NavTask... tasks) {
		NavQueue q = new NavQueue(dim);
		for (NavTask t : tasks) {
			q.enqueue(t);
		}
		return q;
	}

	private static double dist(BlockXZ a, BlockXZ b) {
		return Math.hypot((double) a.x() - b.x(), (double) a.z() - b.z());
	}

	// ------------------------------------------------------------------ regola

	@Test
	void withoutActionsTheStartIsTheFallback() {
		assertSame(FALLBACK, NavActions.planStart(null, FALLBACK), "coda null (API)");
		assertSame(FALLBACK, NavActions.planStart(new NavQueue(DimKey.OVERWORLD), FALLBACK), "coda vuota");
		NavQueue onlyFollower = queue(DimKey.OVERWORLD, task(NavTask.Kind.TRAIL_FOLLOW, DimKey.OVERWORLD, 500, 500));
		assertSame(FALLBACK, NavActions.planStart(onlyFollower, FALLBACK), "solo un follower: verrà tolto");
	}

	@Test
	void theStartIsTheLastWaypointOfTheLastAction() {
		NavQueue q = queue(DimKey.OVERWORLD,
				task(NavTask.Kind.GOTO, DimKey.OVERWORLD, 10, 20),
				task(NavTask.Kind.SPIRAL, DimKey.OVERWORLD, 0, 0, 100, 0, 100, 100, -300, 400));
		assertEquals(new BlockXZ(-300, 400), NavActions.planStart(q, FALLBACK));
	}

	@Test
	void anAdvancedActionStillGivesItsLastWaypoint() {
		NavQueue q = queue(DimKey.OVERWORLD, task(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, 0, 0, 50, 0, 50, 70));
		q.advance();
		q.advance();
		assertEquals(2, q.head().index(), "index > 0: resta solo l'ultimo goal");
		assertEquals(new BlockXZ(50, 70), NavActions.planStart(q, FALLBACK));
	}

	@Test
	void aTrailFollowerAtTheEndIsSkipped() {
		NavQueue q = queue(DimKey.OVERWORLD,
				task(NavTask.Kind.GOTO, DimKey.OVERWORLD, 1000, -2000),
				task(NavTask.Kind.TRAIL_FOLLOW, DimKey.OVERWORLD, 9000, 9000));
		assertEquals(new BlockXZ(1000, -2000), NavActions.planStart(q, FALLBACK), "l'azione prima del follower");
	}

	@Test
	void aFinishAtTheEndCountsLikeTheOthers() {
		NavQueue q = queue(DimKey.END,
				task(NavTask.Kind.GOTO, DimKey.END, 1, 1),
				task(NavTask.Kind.FINISH, DimKey.END, 640, -128));
		assertEquals(new BlockXZ(640, -128), NavActions.planStart(q, FALLBACK), "dopo il rientro si riparte da lì");
	}

	@Test
	void withAnEmptyQueueTheStartsAreTheOnesOfBefore() {
		BlockXZ pos = new BlockXZ(1000, -500);
		NavQueue empty = new NavQueue(DimKey.OVERWORLD);
		// Carica l'area: giocatore, ×8 dal Nether, centro dell'area.
		assertEquals(pos, NavActions.areaScanStart(RECT, DimKey.OVERWORLD, empty, DimKey.OVERWORLD, pos));
		assertEquals(new BlockXZ(8000, -4000),
				NavActions.areaScanStart(RECT, DimKey.OVERWORLD, empty, DimKey.NETHER, pos));
		assertEquals(AreaScanAction.start(RECT, DimKey.OVERWORLD, DimKey.END, pos),
				NavActions.areaScanStart(RECT, DimKey.OVERWORLD, empty, DimKey.END, pos));
		assertEquals(new BlockXZ(RowSweepPlanner.center(129), RowSweepPlanner.center(-6)),
				NavActions.areaScanStart(RECT, DimKey.OVERWORLD, null, null, null), "senza giocatore: centro");
		// Trail: in Overworld il giocatore, dal Nether ×8, dall'End il centro dell'area ×8.
		ChunkRect nether = new ChunkRect(10, 20, 29, 39);
		assertEquals(pos, NavActions.trailScanStart(nether, empty, DimKey.OVERWORLD, pos));
		assertEquals(new BlockXZ(8000, -4000), NavActions.trailScanStart(nether, empty, DimKey.NETHER, pos));
		assertEquals(TrailScanAction.start(nether, DimKey.END, pos),
				NavActions.trailScanStart(nether, empty, DimKey.END, pos));
		assertEquals(new BlockXZ(RowSweepPlanner.center(159), RowSweepPlanner.center(239)),
				NavActions.trailScanStart(nether, null, DimKey.END, pos));
	}

	@Test
	void withActionsTheStartIgnoresThePlayerAndHasNoConversion() {
		NavQueue ow = queue(DimKey.OVERWORLD, task(NavTask.Kind.GOTO, DimKey.OVERWORLD, 3000, 4000));
		BlockXZ pos = new BlockXZ(10, 10);
		for (DimKey player : new DimKey[] {DimKey.OVERWORLD, DimKey.NETHER, DimKey.END, null}) {
			assertEquals(new BlockXZ(3000, 4000), NavActions.areaScanStart(RECT, DimKey.OVERWORLD, ow, player, pos));
			assertEquals(new BlockXZ(3000, 4000),
					NavActions.trailScanStart(new ChunkRect(0, 0, 9, 9), ow, player, pos), "niente ×8");
		}
	}

	// ------------------------------------------------------------------ piani

	@Test
	void theAreaSnakeStartsFromTheCornerNearestToTheLastGoal() {
		BlockXZ player = new BlockXZ(-5000, -5000);
		BlockXZ last = new BlockXZ(5000, 5000);
		NavQueue ow = queue(DimKey.OVERWORLD, task(NavTask.Kind.GOTO, DimKey.OVERWORLD, last.x(), last.z()));
		NavQueues queues = new NavQueues();

		BlockXZ start = NavActions.areaScanStart(RECT, DimKey.OVERWORLD, ow, DimKey.OVERWORLD, player);
		NavTask task = AreaScanAction.enqueue(queues, DimKey.OVERWORLD, RECT, 12, start).task();
		assertEquals(new BlockXZ(RowSweepPlanner.center(159), RowSweepPlanner.center(3)), task.currentGoal(),
				"angolo verso l'ultimo goal (+X, +Z)");
		NavTask before = NavActions.areaScanTask(DimKey.OVERWORLD, RECT, 12,
				NavActions.areaScanStart(RECT, DimKey.OVERWORLD, new NavQueue(DimKey.OVERWORLD), DimKey.OVERWORLD,
						player));
		assertEquals(RowSweepPlanner.center(100), before.currentGoal().x(), "coda vuota: angolo verso il giocatore");
		assertTrue(before.currentGoal().z() < task.currentGoal().z());
	}

	/** WP-93: nella coda del Nether la partenza è l'ultimo goal, senza ÷8; coda vuota → giocatore in OW ÷8. */
	@Test
	void theNetherAreaStartsFromTheLastGoalOfTheNetherQueue() {
		BlockXZ last = new BlockXZ(700, -300);
		NavQueue nether = queue(DimKey.NETHER, task(NavTask.Kind.GOTO, DimKey.NETHER, last.x(), last.z()),
				task(NavTask.Kind.TRAIL_FOLLOW, DimKey.NETHER, 9000, 9000));
		BlockXZ player = new BlockXZ(800, 800);
		assertEquals(last, NavActions.areaScanStart(RECT, DimKey.NETHER, nether, DimKey.OVERWORLD, player));
		assertEquals(new BlockXZ(100, 100),
				NavActions.areaScanStart(RECT, DimKey.NETHER, new NavQueue(DimKey.NETHER), DimKey.OVERWORLD, player));
	}

	@Test
	void aPolygonStartsLikeTheRectangle() {
		// Una "L" di chunk: il rettangolo che la contiene è 0..59 × 0..59; partenza dal centro del rettangolo come oggi.
		ChunkShape.Polygon l = ChunkShape.polygon(new int[] {0, 60, 60, 30, 30, 0}, new int[] {0, 0, 30, 30, 60, 60});
		BlockXZ player = new BlockXZ(10_000, -10_000);
		BlockXZ last = new BlockXZ(-10_000, 10_000);
		NavQueue ow = queue(DimKey.OVERWORLD, task(NavTask.Kind.GOTO, DimKey.OVERWORLD, last.x(), last.z()));

		BlockXZ start = NavActions.areaScanStart(l.bounds(), DimKey.OVERWORLD, ow, DimKey.OVERWORLD, player);
		assertEquals(last, start);
		List<BlockXZ> plan = NavActions.areaScanTask(DimKey.OVERWORLD, l, 8, start).waypoints();
		assertEquals(RowSweepPlanner.plan(l, 8, last), plan);
		BlockXZ first = plan.getFirst();
		assertTrue(dist(first, last) < dist(first, player), "comincia vicino all'ultimo goal: " + first);
		for (BlockXZ end : List.of(plan.getFirst(), plan.getLast())) {
			assertTrue(dist(first, last) <= dist(end, last), "il primo goal è l'estremo più vicino");
		}

		List<BlockXZ> before = NavActions.areaScanTask(DimKey.OVERWORLD, l, 8,
				NavActions.areaScanStart(l.bounds(), DimKey.OVERWORLD, null, DimKey.OVERWORLD, player)).waypoints();
		assertTrue(dist(before.getFirst(), player) < dist(before.getFirst(), last), "coda vuota: dal giocatore");
	}

	/**
	 * Una trail OLD orizzontale lunga 200 celle del Nether (riga 25): a parità di area il piano comincia dall'estremo
	 * più vicino all'ultimo goal della coda Overworld, non dal giocatore che sta all'altro capo.
	 */
	@Test
	void theTrailPlanStartsFromTheEndNearestToTheLastGoal() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 200, 50);
		for (int x = 0; x < 200; x++) {
			grid.set(x, 25);
		}
		ChunkRect nether = new ChunkRect(0, 0, 199, 49);
		BlockXZ player = new BlockXZ(0, 25 * 128 + 64); // capo ovest della trail ×8
		BlockXZ last = new BlockXZ(30_000, 25 * 128 + 64); // oltre il capo est (x 25.536)
		NavQueue ow = queue(DimKey.OVERWORLD,
				task(NavTask.Kind.GOTO, DimKey.OVERWORLD, last.x(), last.z()),
				task(NavTask.Kind.TRAIL_FOLLOW, DimKey.OVERWORLD, -9000, -9000));

		BlockXZ start = NavActions.trailScanStart(nether, ow, DimKey.OVERWORLD, player);
		assertEquals(last, start, "il follower in fondo non conta");
		TrailLinePlanner.Plan plan = TrailScanJob.plan(grid, 0, 12, start);
		BlockXZ first = plan.waypoints().getFirst();
		assertTrue(dist(first, last) < dist(first, player), "primo goal più vicino all'ultimo goal: " + first);

		TrailLinePlanner.Plan before = TrailScanJob.plan(grid, 0, 12,
				NavActions.trailScanStart(nether, new NavQueue(DimKey.OVERWORLD), DimKey.OVERWORLD, player));
		BlockXZ firstBefore = before.waypoints().getFirst();
		assertTrue(dist(firstBefore, player) < dist(firstBefore, last), "coda vuota: dal giocatore");
		assertNotEquals(first, firstBefore);
	}
}
