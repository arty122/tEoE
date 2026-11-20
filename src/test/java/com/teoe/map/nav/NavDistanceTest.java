package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/** {@link NavDistance} (WP-67): resto dei goal di azioni e code, tratto dal giocatore, arrotondamento, cache. */
class NavDistanceTest {
	private static NavTask task(NavTask.Kind kind, DimKey dim, BlockXZ... goals) {
		return NavTask.create(kind, dim, NavActions.modeFor(dim), "T", List.of(goals));
	}

	private static NavTask spiral(BlockXZ... goals) {
		return task(NavTask.Kind.SPIRAL, DimKey.NETHER, goals);
	}

	@Test
	void aSingleGoalLeavesNothing() {
		assertEquals(0, NavDistance.taskRemaining(spiral(new BlockXZ(1200, -340))));
		assertEquals(NavDistance.Remaining.NONE, NavDistance.queueRemaining(List.of(spiral(new BlockXZ(5, 5)))));
		assertEquals(NavDistance.Remaining.NONE, NavDistance.queueRemaining(List.of()));
	}

	@Test
	void theRestOfAnActionSumsTheLegsFromTheCurrentGoal() {
		// 3-4-5 e poi 6 in Z: 11 blocchi in linea retta.
		NavTask t = spiral(new BlockXZ(0, 0), new BlockXZ(3, 4), new BlockXZ(3, 10));
		assertEquals(11, NavDistance.taskRemaining(t), 1e-9);
		// Goal corrente a metà: solo dal secondo goal in poi.
		assertEquals(6, NavDistance.taskRemaining(t.withIndex(1)), 1e-9);
		assertEquals(0, NavDistance.taskRemaining(t.withIndex(2)), 1e-9, "sull'ultimo goal");
		// Coordinate grandi senza overflow degli int.
		NavTask far = spiral(new BlockXZ(-29_000_000, 0), new BlockXZ(29_000_000, 0));
		assertEquals(58_000_000, NavDistance.taskRemaining(far), 1e-6);
	}

	@Test
	void theQueueAddsTheLegsBetweenActions() {
		NavTask a = task(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, new BlockXZ(0, 0), new BlockXZ(100, 0));
		NavTask b = task(NavTask.Kind.SPIRAL, DimKey.OVERWORLD, new BlockXZ(100, 50), new BlockXZ(100, 150));
		// 100 di a, 50 da a a b, 100 di b.
		NavDistance.Remaining r = NavDistance.queueRemaining(List.of(a, b));
		assertEquals(250, r.blocks(), 1e-9);
		assertFalse(r.minimum());
		// Il tratto verso l'azione successiva arriva al suo goal corrente, non al primo.
		assertEquals(100 + 150, NavDistance.queueRemaining(List.of(a, b.withIndex(1))).blocks(), 1e-9);
		// Testa a metà: il suo resto parte dal goal corrente, il tratto verso b dall'ultimo goal di a.
		assertEquals(0 + 50 + 100, NavDistance.queueRemaining(List.of(a.withIndex(1), b)).blocks(), 1e-9);
	}

	@Test
	void theLegFromThePlayerGoesToTheCenterOfTheGoalBlock() {
		// Come il raggiungimento del runner: centro del blocco del goal.
		assertEquals(10, NavDistance.fromPlayer(new NavDistance.Pos(0.5, 10.5), new BlockXZ(0, 0)), 1e-9);
		assertEquals(5, NavDistance.fromPlayer(new NavDistance.Pos(-2.5, -3.5), new BlockXZ(0, 0)), 1e-9);
		assertEquals(NavRunner.horizontalDistance(new BlockXZ(7, -9), 120.25, 33.75),
				NavDistance.fromPlayer(new NavDistance.Pos(120.25, 33.75), new BlockXZ(7, -9)));
	}

	@Test
	void aNetherQueueIsInNetherBlocks() {
		// Nessuna scala ×8: 1000 blocchi del Nether restano 1000.
		NavTask nether = spiral(new BlockXZ(0, 0), new BlockXZ(1000, 0));
		assertEquals(1000, NavDistance.queueRemaining(List.of(nether)).blocks(), 1e-9);
	}

	@Test
	void theFollowerCountsOnlyItsCurrentGoalAndMakesAMinimum() {
		NavTask s = spiral(new BlockXZ(0, 0), new BlockXZ(1000, 0));
		NavTask follow = task(NavTask.Kind.TRAIL_FOLLOW, DimKey.NETHER, new BlockXZ(1000, 2000));
		NavDistance.Remaining r = NavDistance.queueRemaining(List.of(s, follow));
		assertEquals(3000, r.blocks(), 1e-9);
		assertTrue(r.minimum());
		// Da solo: il numero è il tratto dal giocatore, ma resta un minimo.
		NavDistance.Remaining alone = NavDistance.queueRemaining(List.of(follow));
		assertEquals(0, alone.blocks(), 1e-9);
		assertTrue(alone.minimum());
		// Un follower con più goal (file scritto a mano) conta solo il goal corrente.
		NavTask many = task(NavTask.Kind.TRAIL_FOLLOW, DimKey.NETHER, new BlockXZ(0, 0), new BlockXZ(0, 5000));
		assertEquals(0, NavDistance.taskRemaining(many), 1e-9);
		NavTask after = spiral(new BlockXZ(0, 100));
		assertEquals(100, NavDistance.queueRemaining(List.of(many, after)).blocks(), 1e-9,
				"dopo il follower si parte dal suo goal corrente");
	}

	@Test
	void distancesRoundToTenthsOfAKilometreBeforeSplitting() {
		assertEquals(0, NavDistance.tenths(0));
		assertEquals(0, NavDistance.tenths(49.9));
		assertEquals(8, NavDistance.tenths(800));
		assertEquals(8, NavDistance.tenths(750), "metà per eccesso");
		assertEquals(7, NavDistance.tenths(749));
		assertEquals(123, NavDistance.tenths(12_340));
		assertEquals(12_345, NavDistance.tenths(1_234_500));
		// 999,96 km: 10000 decimi, cioè 1000,0 e non 999,10.
		long t = NavDistance.tenths(999_960);
		assertEquals(10_000, t);
		assertEquals(1000, t / 10);
		assertEquals(0, t % 10);
		assertEquals(0, NavDistance.tenths(-5), "mai negativo");
	}

	@Test
	void onlySpiralsAndScansHaveTheTooltipLine() {
		for (NavTask.Kind kind : NavTask.Kind.values()) {
			boolean expected = kind == NavTask.Kind.SPIRAL || kind == NavTask.Kind.AREA_SCAN
					|| kind == NavTask.Kind.TRAIL_SCAN;
			assertEquals(expected, NavDistance.hasTooltipLine(kind), kind.name());
		}
	}

	@Test
	void theQueueMemoRecomputesOnlyWhenTheListChanges() {
		List<BlockXZ> goals = new ArrayList<>();
		for (int i = 0; i <= 20_000; i++) {
			goals.add(new BlockXZ(i * 10, 0));
		}
		NavQueue q = new NavQueue(DimKey.OVERWORLD);
		q.enqueue(task(NavTask.Kind.TRAIL_SCAN, DimKey.OVERWORLD, goals.toArray(BlockXZ[]::new)));
		NavDistance.QueueMemo memo = new NavDistance.QueueMemo();
		NavDistance.Remaining first = memo.get(q.tasks());
		assertEquals(200_000, first.blocks(), 1e-6);
		assertSame(first, memo.get(q.tasks()), "stessa lista: dalla cache");

		q.advance();
		NavDistance.Remaining next = memo.get(q.tasks());
		assertNotSame(first, next);
		assertEquals(199_990, next.blocks(), 1e-6, "dopo un advance si ricalcola");
		assertSame(next, memo.get(q.tasks()));

		// Una lista uguale ma non la stessa si ricalcola (identità, non equals): stesso valore.
		NavDistance.Remaining copy = memo.get(List.copyOf(new ArrayList<>(q.tasks())));
		assertEquals(next, copy);
	}

	@Test
	void theTaskMemoFollowsTheAction() {
		NavTask t = spiral(new BlockXZ(0, 0), new BlockXZ(3, 4), new BlockXZ(3, 10));
		NavDistance.TaskMemo memo = new NavDistance.TaskMemo();
		assertEquals(11, memo.get(t), 1e-9);
		assertEquals(11, memo.get(t), 1e-9);
		assertEquals(6, memo.get(t.withIndex(1)), 1e-9, "l'avanzamento crea un'altra azione");
		assertEquals(0, memo.get(spiral(new BlockXZ(9, 9))), 1e-9);
	}
}
