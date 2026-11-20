package com.teoe.map.nav;

import static com.teoe.map.nav.NavTestTasks.uncolored;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.action.ActionRegistry;
import com.teoe.map.action.MapAction;
import com.teoe.map.action.PointContext;
import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Le azioni sui goal (WP-16, WP-20): disponibili solo su un goal in coda, e cosa tolgono. Senza Minecraft. */
class NavGoalActionsTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");

	private static PointContext on(Checkpoint c) {
		return new PointContext(WORLD, DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), c.blockX(), c.blockZ(),
				CellState.OLD, c);
	}

	private static NavTask task(String label, BlockXZ... goals) {
		return NavTask.create(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, NavTask.Mode.LOOK, label, List.of(goals));
	}

	private static Checkpoint goal(NavQueue q, NavTask t, int index) {
		return NavLayer.checkpointOf(new NavQueue.GoalRef(q.get(t.id()), index));
	}

	private static MapAction<PointContext> action(List<MapAction<PointContext>> all, String id) {
		return all.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
	}

	@Test
	void availableOnlyOnASyntheticCheckpointOfAGoalInTheQueue() {
		NavQueues queues = new NavQueues();
		NavQueue q = queues.get(DimKey.OVERWORLD);
		NavTask t = task("A", new BlockXZ(0, 0), new BlockXZ(100, 0));
		q.enqueue(t);
		List<MapAction<PointContext>> actions = NavGoalActions.all(() -> queues);
		Checkpoint synthetic = goal(q, t, 1);
		Checkpoint real = new Checkpoint(UUID.randomUUID(), "Base", 0xFFFF0000, DimKey.OVERWORLD, 100, 0, 1);
		PointContext empty = new PointContext(WORLD, DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 0, 0, CellState.OLD,
				null);
		for (MapAction<PointContext> a : actions) {
			assertTrue(a.isAvailable(on(synthetic)), a.id());
			assertFalse(a.isAvailable(on(real)), a.id());
			assertFalse(a.isAvailable(empty), a.id());
			assertFalse(NavGoalActions.all(() -> null).get(0).isAvailable(on(synthetic)), "senza sessione");
		}
		// Raggiunto il goal 0 il goal 1 resta; raggiunto anche quello il marker non vale più.
		q.advance();
		assertTrue(actions.getFirst().isAvailable(on(synthetic)));
		q.advance();
		assertFalse(actions.getFirst().isAvailable(on(synthetic)));
	}

	@Test
	void skipRemovesOnlyThatGoal() {
		NavQueues queues = new NavQueues();
		NavQueue q = queues.get(DimKey.OVERWORLD);
		NavTask a = task("A", new BlockXZ(0, 0), new BlockXZ(10, 0), new BlockXZ(20, 0));
		NavTask b = task("B", new BlockXZ(30, 0), new BlockXZ(40, 0));
		q.enqueue(a);
		q.enqueue(b);
		MapAction<PointContext> skip = action(NavGoalActions.all(() -> queues), NavGoalActions.SKIP_ID);

		// Un goal non corrente di un'azione non in testa: tolto dai waypoint.
		skip.execute(on(goal(q, b, 1)));
		assertEquals(List.of(new BlockXZ(30, 0)), q.get(b.id()).waypoints());
		// Un goal non corrente della testa: il corrente resta.
		skip.execute(on(goal(q, a, 2)));
		assertEquals(List.of(new BlockXZ(0, 0), new BlockXZ(10, 0)), q.get(a.id()).waypoints());
		assertEquals(new BlockXZ(0, 0), q.currentGoal());
		// Il goal corrente della testa: come il keybind, si passa al successivo.
		skip.execute(on(goal(q, a, 0)));
		assertEquals(new BlockXZ(10, 0), q.currentGoal());
		assertEquals(1, q.head().index());
		// L'ultimo goal della testa: l'azione finisce e parte la successiva.
		skip.execute(on(goal(q, a, 1)));
		assertEquals(b.id(), q.head().id());
	}

	@Test
	void cancelTaskRemovesTheGoalsActionAndClearEmptiesTheQueue() {
		NavQueues queues = new NavQueues();
		NavQueue q = queues.get(DimKey.OVERWORLD);
		NavTask a = task("A", new BlockXZ(0, 0));
		NavTask b = task("B", new BlockXZ(30, 0), new BlockXZ(40, 0));
		NavTask c = task("C", new BlockXZ(50, 0));
		q.enqueue(a);
		q.enqueue(b);
		q.enqueue(c);
		List<MapAction<PointContext>> actions = NavGoalActions.all(() -> queues);

		action(actions, NavGoalActions.CANCEL_TASK_ID).execute(on(goal(q, b, 1)));
		assertEquals(List.of(a.id(), c.id()), q.tasks().stream().map(NavTask::id).toList());

		Checkpoint stale = goal(q, c, 0);
		action(actions, NavGoalActions.CLEAR_ID).execute(on(goal(q, a, 0)));
		assertTrue(q.isEmpty());
		// Un marker non più in coda: nessun effetto.
		action(actions, NavGoalActions.CANCEL_TASK_ID).execute(on(stale));
		assertNull(q.head());
	}

	@Test
	void actionsWorkOnTheQueueOfTheGoal() {
		NavQueues queues = new NavQueues();
		NavQueue ow = queues.get(DimKey.OVERWORLD);
		NavQueue nether = queues.get(DimKey.NETHER);
		NavTask o = task("O", new BlockXZ(0, 0), new BlockXZ(10, 0));
		NavTask n1 = NavTask.create(NavTask.Kind.GOTO, DimKey.NETHER, NavTask.Mode.ELYTRA, "N1",
				List.of(new BlockXZ(1, 1), new BlockXZ(2, 2)));
		NavTask n2 = NavTask.create(NavTask.Kind.GOTO, DimKey.NETHER, NavTask.Mode.ELYTRA, "N2",
				List.of(new BlockXZ(3, 3)));
		ow.enqueue(o);
		nether.enqueue(n1);
		nether.enqueue(n2);
		List<MapAction<PointContext>> actions = NavGoalActions.all(() -> queues);

		// Salta il goal corrente della testa del Nether: il goal corrente dell'Overworld resta.
		action(actions, NavGoalActions.SKIP_ID).execute(on(goal(nether, n1, 0)));
		assertEquals(new BlockXZ(2, 2), nether.currentGoal());
		assertEquals(new BlockXZ(0, 0), ow.currentGoal());
		// Annulla un'azione del Nether.
		action(actions, NavGoalActions.CANCEL_TASK_ID).execute(on(goal(nether, n2, 0)));
		assertEquals(1, nether.tasks().size());
		// Svuota la coda del goal: solo quella del Nether.
		action(actions, NavGoalActions.CLEAR_ID).execute(on(goal(nether, n1, 1)));
		assertTrue(nether.isEmpty());
		assertEquals(List.of(o), uncolored(ow.tasks()));
	}

	@Test
	void pluginRegistersTheGoalActionsAfterGoto() {
		ActionRegistry registry = new ActionRegistry();
		NavActions.register(registry);
		List<MapAction<PointContext>> point = registry.pointActions();
		assertEquals(List.of(NavActions.FINISH_ID, NavActions.GOTO_ID, NavGoalActions.SKIP_ID,
				NavGoalActions.CANCEL_TASK_ID, NavGoalActions.CLEAR_ID, NavActions.SPIRAL_ID,
				NavActions.FOLLOW_ID),
				point.stream().map(MapAction::id).toList());
		// Finisci qui: WP-22 (stesso order di Vai qui); spirale: WP-17; Segui la trail: WP-47
		assertEquals(List.of(20, 20, 21, 22, 23, 24, 25), point.stream().map(MapAction::order).toList());
	}
}
