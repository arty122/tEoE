package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.plan.SpiralPlanner;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * {@link NavDrawPlan} e {@link NavGeometryCache} (WP-77): goal tenuti come prima del WP-77 a zoom fisso dentro un
 * livello, goal sempre tenuti, scarto di quello che non si vede, tratti che attraversano lo schermo, modalità compatta,
 * hit-test, overlay ×8, avanzamento senza ricalcolo della geometria.
 */
class NavDrawPlanTest {
	private static final MapView OVERWORLD = new MapView("ow", Component.literal("OW"), DimKey.OVERWORLD, List.of());
	private static final MapView NETHER = new MapView("nether", Component.literal("N"), DimKey.NETHER, List.of());
	private static final MapView OVERLAY = new MapView("overlay", Component.literal("O"), DimKey.OVERWORLD,
			List.of());
	private static final Set<DimKey> OW_ONLY = Set.of(DimKey.OVERWORLD);
	private static final Set<DimKey> NETHER_ONLY = Set.of(DimKey.NETHER);
	private static final Set<DimKey> BOTH = Set.of(DimKey.OVERWORLD, DimKey.NETHER);

	/**
	 * 200×200 px con la GUI ×1, {@code ppc} px per chunk, centro (0, 0): il chunk c sta in 100 + ppc·c. Sopra 0,5 px per
	 * chunk la camera è a L0 della piramide (tutti i goal), da 0,5 in giù oltre (goal diradati).
	 */
	private static Camera camera(double ppc) {
		Camera cam = new Camera();
		cam.setViewport(200, 200, 1);
		cam.setPixelsPerChunk(ppc);
		cam.centerOn(0, 0);
		return cam;
	}

	private static NavTask task(NavTask.Kind kind, DimKey dim, List<BlockXZ> goals) {
		return NavTask.create(kind, dim, NavActions.modeFor(dim), "T", goals);
	}

	private static NavQueues queues(NavTask... tasks) {
		NavQueues q = new NavQueues();
		for (NavTask t : tasks) {
			q.get(t.dim()).enqueue(t);
		}
		return q;
	}

	private static NavDrawPlan compute(NavQueues q, Set<DimKey> dims, MapView view, Camera cam,
			NavGeometryCache cache) {
		NavDrawPlan plan = new NavDrawPlan();
		plan.compute(q, dims, view, cam, null, Double.NaN, Double.NaN, cache);
		return plan;
	}

	/** Una trail casuale di {@code n} goal attorno all'origine, passi di {@code step} blocchi. */
	private static List<BlockXZ> trail(int n, double step, long seed) {
		Random r = new Random(seed);
		List<BlockXZ> out = new ArrayList<>(n);
		double x = 0;
		double z = 0;
		double a = 0;
		for (int i = 0; i < n; i++) {
			out.add(new BlockXZ((int) Math.round(x), (int) Math.round(z)));
			a += r.nextGaussian() * 0.6;
			x += Math.cos(a) * step * (0.2 + r.nextDouble());
			z += Math.sin(a) * step * (0.2 + r.nextDouble());
		}
		return out;
	}

	/** La regola di prima del WP-77 ({@code NavLayer.place}): gli indici dei goal tenuti di un'azione dal goal 0. */
	private static List<Integer> legacyKept(List<BlockXZ> goals, Camera cam) {
		List<Integer> out = new ArrayList<>();
		double lastX = Double.NaN;
		double lastY = Double.NaN;
		for (int i = 0; i < goals.size(); i++) {
			double x = cam.chunkToScreenX(goals.get(i).x() / 16.0);
			double y = cam.chunkToScreenZ(goals.get(i).z() / 16.0);
			if (i > 0) {
				double dx = x - lastX;
				double dy = y - lastY;
				if (dx * dx + dy * dy < NavLayer.MIN_SPACING * NavLayer.MIN_SPACING) {
					continue;
				}
			}
			out.add(i);
			lastX = x;
			lastY = y;
		}
		return out;
	}

	@Test
	void theLevelIsTheSmallestPowerOfTwoNotBelowTheZoom() {
		assertEquals(2, NavGeometryCache.levelFor(4));
		assertEquals(2, NavGeometryCache.levelFor(3));
		assertEquals(2, NavGeometryCache.levelFor(2.0001));
		assertEquals(1, NavGeometryCache.levelFor(2));
		assertEquals(-9, NavGeometryCache.levelFor(1 / 512.0));
		assertEquals(-8, NavGeometryCache.levelFor(1 / 300.0));
		assertEquals(NavGeometryCache.MAX_LEVEL, NavGeometryCache.levelFor(1e6));
		assertEquals(NavGeometryCache.MIN_LEVEL, NavGeometryCache.levelFor(1e-12));
		// A L0 della piramide il livello con tutti i goal, oltre quello dello zoom.
		assertEquals(NavGeometryCache.ALL, NavGeometryCache.levelFor(camera(32)));
		assertEquals(NavGeometryCache.ALL, NavGeometryCache.levelFor(camera(0.51)));
		assertEquals(-1, NavGeometryCache.levelFor(camera(0.5)));
	}

	@Test
	void keptGoalsAreAllAtL0AndTheOldRuleFurtherPlusTheLast() {
		List<BlockXZ> goals = trail(3000, 40, 7);
		NavQueues q = queues(task(NavTask.Kind.TRAIL_SCAN, DimKey.OVERWORLD, goals));
		for (double ppc : new double[] {32, 4, 1, 0.6}) { // L0: tutti
			assertEquals(goals.size(), NavLayer.place(q, OW_ONLY, OVERWORLD, camera(ppc)).size(), "ppc " + ppc);
		}
		for (double ppc : new double[] {0.5, 0.25, 1 / 32.0}) { // potenze di 2: proprio la soglia di un livello
			Camera cam = camera(ppc);
			List<Integer> expected = new ArrayList<>(legacyKept(goals, cam));
			if (expected.getLast() != goals.size() - 1) {
				expected.add(goals.size() - 1); // WP-77: l'ultimo goal è sempre tenuto
			}
			List<Integer> got = NavLayer.place(q, OW_ONLY, OVERWORLD, cam).stream().map(m -> m.ref().index()).toList();
			assertEquals(expected, got, "ppc " + ppc);
		}
		// Dentro il livello (0,3 px per chunk usa il livello di 0,5): stessi goal tenuti, la scelta non cambia con lo zoom.
		assertEquals(NavLayer.place(q, OW_ONLY, OVERWORLD, camera(0.5)).stream().map(m -> m.ref().index()).toList(),
				NavLayer.place(q, OW_ONLY, OVERWORLD, camera(0.3)).stream().map(m -> m.ref().index()).toList());
	}

	@Test
	void currentFirstLastAndFinishAreAlwaysKept() {
		List<BlockXZ> dense = new ArrayList<>();
		for (int i = 0; i < 200; i++) {
			dense.add(new BlockXZ(i * 4, 0)); // 1/4 di chunk l'uno dall'altro: 0,125 px a 0,5 px per chunk
		}
		NavTask scan = task(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, dense);
		NavTask finish = task(NavTask.Kind.FINISH, DimKey.OVERWORLD, List.of(new BlockXZ(797, 0)));
		NavQueues q = queues(scan, finish);
		q.get(DimKey.OVERWORLD).advance(); // goal corrente 1, che il livello non tiene
		// A L0 tutti: 199 goal rimasti più il "Finisci qui".
		assertEquals(200, NavLayer.place(q, OW_ONLY, OVERWORLD, camera(4)).size());
		Camera cam = camera(0.5);
		List<NavLayer.Marker> kept = NavLayer.place(q, OW_ONLY, OVERWORLD, cam);
		assertEquals(1, kept.getFirst().ref().index(), "il goal corrente");
		assertTrue(kept.getFirst().isHeadGoal());
		assertTrue(kept.stream().anyMatch(m -> m.ref().index() == 199 && m.number() == 1), "l'ultimo goal");
		// Il goal tenuto dopo il corrente dista almeno MIN_SPACING px da lui.
		assertTrue(kept.get(1).x() - kept.get(0).x() >= NavLayer.MIN_SPACING, "" + kept.get(1));
		// Il "Finisci qui" a 0,03 px dall'ultimo goal dell'altra azione resta.
		assertTrue(kept.getLast().isFinish());

		NavDrawPlan plan = compute(q, OW_ONLY, OVERWORLD, cam, new NavGeometryCache());
		List<NavLayer.Marker> drawn = plan.markers();
		assertTrue(drawn.getFirst().isHeadGoal());
		assertTrue(drawn.getLast().isFinish());
	}

	@Test
	void aTaskOffScreenHasNoPrimitives() {
		NavTask far = task(NavTask.Kind.SPIRAL, DimKey.OVERWORLD,
				SpiralPlanner.plan(new BlockXZ(100_000, 100_000), 50, 2));
		NavQueues q = queues(far);
		NavDrawPlan plan = compute(q, OW_ONLY, OVERWORLD, camera(4), new NavGeometryCache());
		assertEquals(0, plan.segmentCount());
		assertTrue(plan.markers().isEmpty());
		// Il giocatore sullo schermo nella dimensione della coda: resta solo la linea verso il goal corrente.
		plan.compute(q, OW_ONLY, OVERWORLD, camera(4), DimKey.OVERWORLD, 100, 100, new NavGeometryCache());
		assertEquals(1, plan.segmentCount());
		assertTrue(plan.markers().isEmpty());
		// La vista del Nether non mostra la coda dell'Overworld.
		plan.compute(q, NETHER_ONLY, NETHER, camera(4), DimKey.OVERWORLD, 100, 100, new NavGeometryCache());
		assertEquals(0, plan.segmentCount());
	}

	@Test
	void aSegmentCrossingTheScreenFromTwoGoalsOffScreenIsDrawn() {
		// (-1000, 100) → (1100, 100) px: entrambi fuori, il tratto attraversa lo schermo.
		NavTask t = task(NavTask.Kind.GOTO, DimKey.OVERWORLD, List.of(new BlockXZ(-4400, 0), new BlockXZ(4000, 0)));
		NavDrawPlan plan = compute(queues(t), OW_ONLY, OVERWORLD, camera(4), new NavGeometryCache());
		assertTrue(plan.markers().isEmpty());
		assertEquals(1, plan.segmentCount());
		double[] s = plan.segments();
		assertEquals(-NavDrawPlan.MARGIN, s[0], 1e-9);
		assertEquals(200 + NavDrawPlan.MARGIN, s[2], 1e-9);
		assertEquals(100, s[1], 1e-9);
		assertEquals(NavDrawPlan.LINE_ALPHA, plan.segmentColor(0) >>> 24);

		// Un tratto tra due blocchi lontani che passa sullo schermo: goal a sinistra e a destra, molti goal fuori.
		List<BlockXZ> goals = new ArrayList<>();
		for (int i = 0; i < 300; i++) {
			goals.add(new BlockXZ(-100_000 - (299 - i) * 200, 30_000)); // tutti lontani a sinistra, sotto
		}
		for (int i = 0; i < 300; i++) {
			goals.add(new BlockXZ(100_000 + i * 200, -30_000)); // tutti lontani a destra, sopra: passa dal centro
		}
		plan = compute(queues(task(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, goals)), OW_ONLY, OVERWORLD, camera(4),
				new NavGeometryCache());
		assertTrue(plan.markers().isEmpty());
		assertEquals(1, plan.segmentCount(), "solo il tratto che attraversa lo schermo");
	}

	@Test
	void aBigTaskOnScreenAtL0HasAllItsGoalsAsMarkers() {
		// Griglia di 40 × 40 goal a 2 chunk (8 px a 4 px per chunk), percorsa a serpentina: righe dritte di 40 goal,
		// tutte nello schermo di 400 × 400 px.
		int side = 40;
		List<BlockXZ> rows = new ArrayList<>();
		for (int r = 0; r < side; r++) {
			for (int c = 0; c < side; c++) {
				int cc = r % 2 == 0 ? c : side - 1 - c;
				rows.add(new BlockXZ((cc * 2 - (side - 1)) * 16, (r * 2 - (side - 1)) * 16));
			}
		}
		NavTask scan = task(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, rows);
		NavTask small = task(NavTask.Kind.GOTO, DimKey.OVERWORLD, List.of(new BlockXZ(300, 300)));
		NavQueues q = queues(scan, small);
		Camera cam = camera(4);
		cam.setViewport(400, 400, 1);
		cam.centerOn(0, 0);

		NavGeometryCache cache = new NavGeometryCache();
		NavDrawPlan plan = compute(q, OW_ONLY, OVERWORLD, cam, cache);
		// Ogni goal è un marker (la testa il goal corrente grande), più il goal dell'azione dopo.
		List<NavLayer.Marker> m = plan.markers();
		assertEquals(rows.size() + 1, m.size());
		assertTrue(m.get(0).isHeadGoal());
		assertEquals(0, m.get(0).ref().index());
		assertEquals(rows.size() - 1, m.get(rows.size() - 1).ref().index());
		assertEquals(2, m.getLast().number());
		// Linea tutta semitrasparente; righe unite: un tratto per riga e uno per ogni cambio di riga, più quello verso
		// l'azione dopo.
		for (int i = 0; i < plan.segmentCount(); i++) {
			assertEquals(NavDrawPlan.LINE_ALPHA, plan.segmentColor(i) >>> 24);
		}
		assertEquals(2 * side - 1 + 1, plan.segmentCount());

		// Tooltip su un goal in mezzo a una riga.
		NavLayer.Marker goal = NavDrawPlan.kept(q, OW_ONLY, OVERWORLD, cam, cache).get(3);
		NavLayer.Marker hit = NavDrawPlan.hitTest(q, OW_ONLY, OVERWORLD, cam, goal.x() + 1, goal.y(), cache);
		assertNotNull(hit);
		assertEquals(goal.ref(), hit.ref());
		assertNull(NavDrawPlan.hitTest(q, OW_ONLY, OVERWORLD, cam, 5, 5, cache));

		// Oltre L0 i goal si diradano: a 0,5 px per chunk (1 px tra due goal) uno ogni MIN_SPACING px.
		plan = compute(q, OW_ONLY, OVERWORLD, camera(0.5), cache);
		assertTrue(plan.markers().size() < rows.size() / 5, "" + plan.markers().size());
	}

	@Test
	void theOverlayHasTheNetherTimesEightInItsOwnGeometry() {
		NavTask n = task(NavTask.Kind.GOTO, DimKey.NETHER, List.of(new BlockXZ(16, 16), new BlockXZ(32, -16)));
		NavQueues q = queues(n);
		NavGeometryCache cache = new NavGeometryCache();
		Camera cam = camera(4);
		NavDrawPlan plan = compute(q, BOTH, OVERLAY, cam, cache);
		assertEquals(132, plan.markers().get(0).x(), 1e-9); // chunk OW (8, 8)
		assertEquals(164, plan.markers().get(1).x(), 1e-9);
		assertEquals(68, plan.markers().get(1).y(), 1e-9);
		NavGeometryCache.Geometry overlay = cache.get(q.get(DimKey.NETHER).head(), OVERLAY);
		// Nella vista del Nether le stesse coordinate ×1: la geometria si rifà per lo spazio della vista.
		plan = compute(q, NETHER_ONLY, NETHER, cam, cache);
		assertEquals(104, plan.markers().get(0).x(), 1e-9);
		assertNotSame(overlay, cache.get(q.get(DimKey.NETHER).head(), NETHER));
		assertEquals(1, cache.size());
	}

	@Test
	void advancingReusesTheGeometryAndTheLevels() {
		List<BlockXZ> goals = trail(5000, 60, 3);
		NavQueues q = queues(task(NavTask.Kind.TRAIL_SCAN, DimKey.OVERWORLD, goals));
		NavGeometryCache cache = new NavGeometryCache();
		Camera cam = camera(1);
		compute(q, OW_ONLY, OVERWORLD, cam, cache);
		NavGeometryCache.Geometry g = cache.get(q.get(DimKey.OVERWORLD).head(), OVERWORLD);
		int builds = g.levelBuilds;
		for (int i = 0; i < 100; i++) {
			q.get(DimKey.OVERWORLD).advance();
		}
		NavTask head = q.get(DimKey.OVERWORLD).head();
		assertEquals(100, head.index());
		NavDrawPlan plan = compute(q, OW_ONLY, OVERWORLD, cam, cache);
		assertSame(g, cache.get(head, OVERWORLD), "stessa lista di waypoint: stessa geometria");
		assertEquals(builds, g.levelBuilds, "livello non ricalcolato");
		assertEquals(1, cache.size());
		assertEquals(100, NavDrawPlan.kept(q, OW_ONLY, OVERWORLD, cam, cache).getFirst().ref().index());
		assertEquals(builds, g.levelBuilds);
		// nessun goal prima del corrente tra i marker (compatta o no)
		assertTrue(plan.markers().stream().allMatch(m -> m.ref().index() >= 100));
		// Togliere un goal crea una lista nuova: geometria nuova, e la vecchia esce dalla cache se non si usa più.
		q.get(DimKey.OVERWORLD).removeGoal(head.id(), 4000);
		compute(q, OW_ONLY, OVERWORLD, cam, cache);
		assertNotSame(g, cache.get(q.get(DimKey.OVERWORLD).head(), OVERWORLD));
		for (int i = 0; i < 2000; i++) {
			cache.sweep();
			cache.get(q.get(DimKey.OVERWORLD).head(), OVERWORLD);
		}
		assertEquals(1, cache.size());
	}

	@Test
	void aZoomChangeBuildsTheNewLevelsOverMoreFrames() {
		NavTask[] tasks = new NavTask[3];
		for (int t = 0; t < 3; t++) {
			List<BlockXZ> goals = new ArrayList<>();
			for (int i = 0; i < NavDrawPlan.LEVEL_BUILD_BUDGET / 2; i++) { // due azioni esauriscono il budget
				goals.add(new BlockXZ(i % 200 * 8 - 800, t * 100 + i / 200));
			}
			tasks[t] = task(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, goals);
		}
		NavQueues q = queues(tasks);
		NavGeometryCache cache = new NavGeometryCache();
		NavDrawPlan plan = new NavDrawPlan();
		plan.compute(q, OW_ONLY, OVERWORLD, camera(0.5), null, Double.NaN, Double.NaN, cache);
		List<NavGeometryCache.Geometry> g = q.get(DimKey.OVERWORLD).tasks().stream()
				.map(t -> cache.get(t, OVERWORLD)).toList();
		assertEquals(List.of(1, 1, 1), g.stream().map(x -> x.levelBuilds).toList(), "nessun livello pronto: tutti");
		plan.compute(q, OW_ONLY, OVERWORLD, camera(0.25), null, Double.NaN, Double.NaN, cache);
		assertEquals(List.of(2, 2, 1), g.stream().map(x -> x.levelBuilds).toList(), "oltre il budget: il livello vecchio");
		plan.compute(q, OW_ONLY, OVERWORLD, camera(0.25), null, Double.NaN, Double.NaN, cache);
		assertEquals(List.of(2, 2, 2), g.stream().map(x -> x.levelBuilds).toList());
		// Senza budget al posto di un livello diradato si usa il diradato pronto più vicino, mai quello con tutti i goal
		// (L0), anche se è pronto; senza diradati pronti si calcola.
		NavGeometryCache.Geometry first = g.getFirst();
		first.level(NavGeometryCache.ALL, cache.now());
		int builds = first.levelBuilds;
		assertEquals(-2, first.level(-3, cache.now(), false).level);
		assertEquals(builds, first.levelBuilds);
		NavGeometryCache.Geometry only = new NavGeometryCache.Geometry(List.of(new BlockXZ(0, 0), new BlockXZ(16, 0)),
				0, 0, 1, 1);
		only.level(NavGeometryCache.ALL, 0);
		assertEquals(-3, only.level(-3, 0, false).level);
	}

	@Test
	void duplicateSegmentsAreDrawnOnceAndTheLineStartsAtTheCurrentGoal() {
		// Spirale fitta vista da lontano: le spire si sovrappongono nello stesso pixel.
		NavTask spiral = task(NavTask.Kind.SPIRAL, DimKey.OVERWORLD, SpiralPlanner.plan(new BlockXZ(0, 0), 2000, 1));
		NavQueues q = queues(spiral);
		Camera cam = camera(1 / 64.0); // 4000 chunk di lato: 62 px
		NavDrawPlan plan = compute(q, OW_ONLY, OVERWORLD, cam, new NavGeometryCache());
		int kept = NavLayer.place(q, OW_ONLY, OVERWORLD, cam).size();
		assertTrue(plan.segmentCount() < kept / 4, plan.segmentCount() + " tratti, " + kept + " goal tenuti");

		// Goal corrente a metà di un tratto unito (una riga dritta): la linea parte da lui.
		List<BlockXZ> line = new ArrayList<>();
		for (int i = 0; i < 50; i++) {
			line.add(new BlockXZ(i * 16, 0)); // 4 px a 4 px per chunk, tutti in riga
		}
		NavQueues lq = queues(task(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, line));
		plan = compute(lq, OW_ONLY, OVERWORLD, camera(4), new NavGeometryCache());
		assertEquals(1, plan.segmentCount(), "una riga: un tratto");
		for (int i = 0; i < 10; i++) {
			lq.get(DimKey.OVERWORLD).advance();
		}
		plan = compute(lq, OW_ONLY, OVERWORLD, camera(4), new NavGeometryCache());
		assertEquals(1, plan.segmentCount());
		assertEquals(140, plan.segments()[0], 1e-9, "dal goal corrente (10 chunk → 140 px)");
	}
}
