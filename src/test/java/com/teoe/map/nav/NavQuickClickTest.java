package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.action.PointContext;
import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.NavActions.Destination;
import com.teoe.map.nav.NavActions.Queued;
import com.teoe.map.nav.NavQuickClick.Choice;
import com.teoe.map.nav.plan.SpiralPlanner;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Il click della rotellina sulla mappa (WP-31): scelta dai modificatori e azioni del menu eseguite, senza Minecraft. */
class NavQuickClickTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");
	private static final Set<DimKey> OVERLAY = Set.of(DimKey.OVERWORLD, DimKey.NETHER);
	private static final DimKey MOON = new DimKey("mymod:moon");
	private static final int SHIFT = GLFW.GLFW_MOD_SHIFT;
	private static final int CTRL = GLFW.GLFW_MOD_CONTROL;
	private static final int ALT = GLFW.GLFW_MOD_ALT;

	private static PointContext point(DimKey viewDim, Set<DimKey> dataDims, int x, int z) {
		return new PointContext(WORLD, viewDim, dataDims, x, z, CellState.OLD, null);
	}

	private static PointContext on(Checkpoint c) {
		return new PointContext(WORLD, c.dim(), Set.of(c.dim()), c.blockX(), c.blockZ(), CellState.OLD, c);
	}

	private static Checkpoint goal(NavQueue q, NavTask t, int index) {
		return NavLayer.checkpointOf(new NavQueue.GoalRef(q.get(t.id()), index));
	}

	private static NavTask scan(String label, BlockXZ... goals) {
		return NavTask.create(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, NavTask.Mode.LOOK, label, List.of(goals));
	}

	/** Raccoglie gli esiti di {@link NavQuickClick#run}. */
	private static final class Recorder implements NavQuickClick.Feedback {
		final List<Queued> queued = new ArrayList<>();
		final List<Destination> rejected = new ArrayList<>();

		@Override
		public void queued(Queued q) {
			queued.add(q);
		}

		@Override
		public void rejected(Destination d) {
			rejected.add(d);
		}
	}

	private static Choice click(PointContext ctx, int modifiers, NavQueues queues, @Nullable DimKey player,
			Recorder r) {
		return NavQuickClick.run(ctx, modifiers, queues, player, 3, 12, r);
	}

	@Test
	void onlyShiftDecides() {
		for (int other : new int[] {0, CTRL, ALT, CTRL | ALT}) {
			assertEquals(Choice.GOTO, NavQuickClick.choose(false, other));
			assertEquals(Choice.SPIRAL, NavQuickClick.choose(false, SHIFT | other));
			assertEquals(Choice.SKIP_GOAL, NavQuickClick.choose(true, other));
			assertEquals(Choice.CANCEL_TASK, NavQuickClick.choose(true, SHIFT | other));
		}
	}

	@Test
	void aClickOnAPointQueuesAGotoInTheQueueOfGoto() {
		PointContext ow = point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 1608, -40);
		PointContext nether = point(DimKey.NETHER, Set.of(DimKey.NETHER), 200, 8);
		PointContext end = point(DimKey.END, Set.of(DimKey.END), 1000, -8);
		PointContext overlay = point(DimKey.OVERWORLD, OVERLAY, 1608, -40);
		record Case(PointContext ctx, @Nullable DimKey player) {
		}
		for (Case c : List.of(new Case(ow, DimKey.NETHER), new Case(nether, DimKey.OVERWORLD), new Case(end, null),
				new Case(overlay, DimKey.OVERWORLD), new Case(overlay, DimKey.NETHER))) {
			NavQueues queues = new NavQueues();
			Recorder r = new Recorder();
			assertEquals(Choice.GOTO, click(c.ctx(), CTRL, queues, c.player(), r));
			Destination d = NavActions.destination(c.ctx(), c.player());
			assertEquals(1, r.queued.size(), c.toString());
			Queued q = r.queued.getFirst();
			assertEquals(d.dim(), q.queue().dim());
			assertEquals(NavTask.Kind.GOTO, q.task().kind());
			assertEquals(List.of(c.ctx().in(d.dim())), q.task().waypoints(), "stesse coordinate di Vai qui");
			assertEquals(NavActions.modeFor(d.dim()), q.task().mode());
		}
		// Overlay con il giocatore nel Nether: coordinate ÷8.
		NavQueues queues = new NavQueues();
		Recorder r = new Recorder();
		click(overlay, 0, queues, DimKey.NETHER, r);
		assertEquals(List.of(new BlockXZ(201, -5)), queues.get(DimKey.NETHER).head().waypoints());
	}

	@Test
	void destinationErrorsAreRejectedWithoutChanges() {
		record Case(PointContext ctx, @Nullable DimKey player, String error) {
		}
		for (Case c : List.of(new Case(point(MOON, Set.of(MOON), 0, 0), MOON, Destination.NO_QUEUE),
				new Case(point(DimKey.OVERWORLD, OVERLAY, 0, 0), DimKey.END, Destination.OVERLAY_WRONG_DIM))) {
			for (int mods : new int[] {0, SHIFT}) {
				NavQueues queues = new NavQueues();
				Recorder r = new Recorder();
				click(c.ctx(), mods, queues, c.player(), r);
				assertEquals(List.of(new Destination(null, c.error())), r.rejected, c.toString());
				assertTrue(r.queued.isEmpty());
				queues.all().forEach(q -> assertTrue(q.isEmpty()));
			}
		}
	}

	@Test
	void shiftOnAPointQueuesASpiralWithTheGivenTurnsAndGap() {
		NavQueues queues = new NavQueues();
		Recorder r = new Recorder();
		PointContext ow = point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 1608, -40);
		assertEquals(Choice.SPIRAL, click(ow, SHIFT | CTRL, queues, DimKey.NETHER, r));
		NavTask t = r.queued.getFirst().task();
		assertEquals(NavTask.Kind.SPIRAL, t.kind());
		assertEquals(1 + 4 * 3, t.waypoints().size());
		assertEquals(SpiralPlanner.plan(new BlockXZ(1608, -40), 3, 12), t.waypoints());
		assertEquals(DimKey.OVERWORLD, r.queued.getFirst().queue().dim());

		// Overlay con il giocatore nel Nether: coda del Nether, centro ÷8.
		NavQueues q2 = new NavQueues();
		Recorder r2 = new Recorder();
		click(point(DimKey.OVERWORLD, OVERLAY, 1608, -40), SHIFT, q2, DimKey.NETHER, r2);
		assertEquals(SpiralPlanner.plan(new BlockXZ(201, -5), 3, 12), q2.get(DimKey.NETHER).head().waypoints());
		assertEquals(NavTask.Mode.ELYTRA, q2.get(DimKey.NETHER).head().mode());

		// Vista End (WP-73): spirale nella coda dell'End, "guarda lì", qualunque sia la dimensione del giocatore.
		NavQueues q3 = new NavQueues();
		Recorder r3 = new Recorder();
		click(point(DimKey.END, Set.of(DimKey.END), 100, -50), SHIFT, q3, DimKey.OVERWORLD, r3);
		assertEquals(List.of(), r3.rejected);
		assertEquals(SpiralPlanner.plan(new BlockXZ(100, -50), 3, 12), q3.get(DimKey.END).head().waypoints());
		assertEquals(NavTask.Mode.LOOK, q3.get(DimKey.END).head().mode());
	}

	@Test
	void aClickOnAGoalRemovesOnlyThatGoal() {
		NavQueues queues = new NavQueues();
		NavQueue q = queues.get(DimKey.OVERWORLD);
		NavTask a = scan("A", new BlockXZ(0, 0), new BlockXZ(10, 0), new BlockXZ(20, 0));
		NavTask b = scan("B", new BlockXZ(30, 0), new BlockXZ(40, 0));
		NavTask single = NavTask.create(NavTask.Kind.GOTO, DimKey.OVERWORLD, NavTask.Mode.LOOK, "C",
				List.of(new BlockXZ(50, 0)));
		q.enqueue(a);
		q.enqueue(b);
		q.enqueue(single);
		Recorder r = new Recorder();

		// Un goal di un'azione non in testa (Ctrl non cambia nulla).
		assertEquals(Choice.SKIP_GOAL, click(on(goal(q, b, 1)), CTRL, queues, DimKey.OVERWORLD, r));
		assertEquals(List.of(new BlockXZ(30, 0)), q.get(b.id()).waypoints());
		// Il goal corrente della testa: come il keybind, si passa al successivo.
		click(on(goal(q, a, 0)), 0, queues, DimKey.OVERWORLD, r);
		assertEquals(new BlockXZ(10, 0), q.currentGoal());
		// Un'azione con un solo goal: sparisce l'azione.
		click(on(goal(q, single, 0)), 0, queues, DimKey.OVERWORLD, r);
		assertEquals(List.of(a.id(), b.id()), q.tasks().stream().map(NavTask::id).toList());
		assertTrue(r.queued.isEmpty(), "niente accodato cliccando un goal");
	}

	@Test
	void shiftOnAGoalCancelsTheWholeAction() {
		NavQueues queues = new NavQueues();
		NavQueue q = queues.get(DimKey.OVERWORLD);
		NavTask a = scan("A", new BlockXZ(0, 0), new BlockXZ(10, 0));
		NavTask b = scan("B", new BlockXZ(30, 0), new BlockXZ(40, 0), new BlockXZ(50, 0));
		NavTask c = scan("C", new BlockXZ(60, 0));
		q.enqueue(a);
		q.enqueue(b);
		q.enqueue(c);
		Recorder r = new Recorder();

		assertEquals(Choice.CANCEL_TASK, click(on(goal(q, b, 2)), SHIFT, queues, DimKey.OVERWORLD, r));
		assertEquals(List.of(a.id(), c.id()), q.tasks().stream().map(NavTask::id).toList());
		click(on(goal(q, a, 1)), SHIFT | CTRL, queues, DimKey.OVERWORLD, r);
		assertEquals(List.of(c.id()), q.tasks().stream().map(NavTask::id).toList());
		assertTrue(r.queued.isEmpty());
	}

	@Test
	void aGoalOfAnotherDimensionIsRemovedFromItsQueue() {
		NavQueues queues = new NavQueues();
		NavQueue nether = queues.get(DimKey.NETHER);
		NavTask n = NavTask.create(NavTask.Kind.SPIRAL, DimKey.NETHER, NavTask.Mode.ELYTRA, "N",
				List.of(new BlockXZ(1, 1), new BlockXZ(2, 2)));
		nether.enqueue(n);
		click(on(goal(nether, n, 1)), 0, queues, DimKey.OVERWORLD, new Recorder());
		assertEquals(List.of(new BlockXZ(1, 1)), nether.get(n.id()).waypoints());
	}

	@Test
	void aMarkerThatIsNotAGoalInTheQueueCountsAsAPoint() {
		NavQueues queues = new NavQueues();
		NavQueue q = queues.get(DimKey.OVERWORLD);
		NavTask a = scan("A", new BlockXZ(0, 0));
		q.enqueue(a);
		Checkpoint stale = goal(q, a, 0);
		q.clear();
		Checkpoint real = new Checkpoint(UUID.randomUUID(), "Base", 0xFFFF0000, DimKey.OVERWORLD, 100, 0, 1);
		for (Checkpoint c : List.of(stale, real)) {
			Recorder r = new Recorder();
			assertEquals(Choice.GOTO, click(on(c), 0, queues, DimKey.OVERWORLD, r));
			assertEquals(List.of(new BlockXZ(c.blockX(), c.blockZ())), r.queued.getFirst().task().waypoints());
			q.clear();
		}
	}
}
