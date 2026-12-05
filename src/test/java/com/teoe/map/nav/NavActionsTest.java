package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.action.ActionRegistry;
import com.teoe.map.action.PointContext;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.NavActions.Destination;
import com.teoe.map.nav.NavActions.GotoAction;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** <i>Vai qui</i> (SPEC §15.4, WP-20): disponibilità, coda di destinazione, modalità e coordinate, senza Minecraft. */
class NavActionsTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");
	private static final Set<DimKey> OVERLAY = Set.of(DimKey.OVERWORLD, DimKey.NETHER);
	private static final DimKey MOON = new DimKey("mymod:moon");

	private static PointContext point(DimKey viewDim, Set<DimKey> dataDims, int x, int z) {
		return new PointContext(WORLD, viewDim, dataDims, x, z, CellState.OLD, null);
	}

	private static final PointContext OW = point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 1608, -40);
	private static final PointContext NETHER = point(DimKey.NETHER, Set.of(DimKey.NETHER), 200, 8);
	private static final PointContext END = point(DimKey.END, Set.of(DimKey.END), 1000, -8);
	private static final PointContext CUSTOM = point(MOON, Set.of(MOON), 0, 0);
	private static final PointContext OVERLAY_POINT = point(DimKey.OVERWORLD, OVERLAY, 1608, -40);

	@Test
	void confirmSaysWhenTheActionStarts() {
		assertEquals(NavActions.Start.NOW, NavActions.startOf(true, DimKey.NETHER, DimKey.NETHER));
		assertEquals(NavActions.Start.ON_ENTER, NavActions.startOf(true, DimKey.OVERWORLD, DimKey.NETHER));
		assertEquals(NavActions.Start.ON_ENTER, NavActions.startOf(true, DimKey.OVERWORLD, null));
		assertEquals(NavActions.Start.ON_KEY, NavActions.startOf(false, DimKey.NETHER, DimKey.NETHER));
		assertEquals(NavActions.Start.ON_KEY, NavActions.startOf(false, DimKey.OVERWORLD, DimKey.NETHER));
	}

	@Test
	void availability() {
		assertTrue(GotoAction.isAvailable(OW, true));
		assertTrue(GotoAction.isAvailable(END, true));
		assertTrue(GotoAction.isAvailable(NETHER, true));
		assertFalse(GotoAction.isAvailable(CUSTOM, true), "dimensione custom: nessuna coda");
		// Overlay: sempre (l'errore arriva all'esecuzione, a seconda della dimensione del giocatore).
		assertTrue(GotoAction.isAvailable(OVERLAY_POINT, true));
		assertFalse(GotoAction.isAvailable(OW, false), "senza sessione");
		assertFalse(GotoAction.isAvailable(OVERLAY_POINT, false), "senza sessione");
	}

	@Test
	void theViewDecidesTheQueueWhateverThePlayerDimension() {
		for (DimKey player : new DimKey[] {DimKey.OVERWORLD, DimKey.NETHER, DimKey.END, MOON, null}) {
			assertEquals(new Destination(DimKey.OVERWORLD, null), NavActions.destination(OW, player));
			assertEquals(new Destination(DimKey.NETHER, null), NavActions.destination(NETHER, player));
			assertEquals(new Destination(DimKey.END, null), NavActions.destination(END, player));
			assertEquals(new Destination(null, Destination.NO_QUEUE),
					NavActions.destination(CUSTOM, player));
		}
	}

	@Test
	void theOverlayUsesTheQueueOfThePlayerDimension() {
		assertEquals(new Destination(DimKey.OVERWORLD, null),
				NavActions.destination(OVERLAY_POINT, DimKey.OVERWORLD));
		assertEquals(new Destination(DimKey.NETHER, null),
				NavActions.destination(OVERLAY_POINT, DimKey.NETHER));
		for (DimKey player : new DimKey[] {DimKey.END, MOON, null}) {
			assertEquals(new Destination(null, Destination.OVERLAY_WRONG_DIM),
					NavActions.destination(OVERLAY_POINT, player));
		}
	}

	/** {@link GotoAction#run}: le azioni accodate e il risultato. */
	private static Destination run(NavQueues queues, PointContext ctx, @Nullable DimKey player,
			List<NavActions.Queued> out) {
		return GotoAction.run(ctx, queues, player, out::add);
	}

	@Test
	void goalsLandInTheRightQueueWithModeAndCoordinates() {
		NavQueues queues = new NavQueues();
		List<NavActions.Queued> out = new ArrayList<>();

		// Vista Nether stando in Overworld: coda del Nether, elytra, coordinate del Nether.
		assertTrue(run(queues, NETHER, DimKey.OVERWORLD, out).ok());
		NavActions.Queued q = out.getLast();
		assertSame(queues.get(DimKey.NETHER), q.queue());
		assertEquals(1, q.position());
		NavTask t = q.task();
		assertEquals(NavTask.Kind.GOTO, t.kind());
		assertEquals(DimKey.NETHER, t.dim());
		assertEquals(NavTask.Mode.ELYTRA, t.mode());
		assertEquals(List.of(new BlockXZ(200, 8)), t.waypoints());
		assertEquals(0, t.index());
		assertFalse(queues.isRunning(), "accodare non fa partire la navigazione");

		// Overlay con il giocatore nel Nether: coda del Nether, coordinate ÷8 con floorDiv (1608 -40 → 201 -5).
		assertTrue(run(queues, OVERLAY_POINT, DimKey.NETHER, out).ok());
		assertSame(queues.get(DimKey.NETHER), out.getLast().queue());
		assertEquals(2, out.getLast().position());
		assertEquals(List.of(new BlockXZ(201, -5)), out.getLast().task().waypoints());

		// Overlay con il giocatore in Overworld: coda OW, LOOK, coordinate OW.
		assertTrue(run(queues, OVERLAY_POINT, DimKey.OVERWORLD, out).ok());
		assertSame(queues.get(DimKey.OVERWORLD), out.getLast().queue());
		assertEquals(NavTask.Mode.LOOK, out.getLast().task().mode());
		assertEquals(List.of(new BlockXZ(1608, -40)), out.getLast().task().waypoints());

		// Vista Overworld stando nell'End, vista End stando nel Nether.
		assertTrue(run(queues, OW, DimKey.END, out).ok());
		assertSame(queues.get(DimKey.OVERWORLD), out.getLast().queue());
		assertEquals(2, out.getLast().position());
		assertTrue(run(queues, END, DimKey.NETHER, out).ok());
		assertSame(queues.get(DimKey.END), out.getLast().queue());
		assertEquals(NavTask.Mode.LOOK, out.getLast().task().mode());
		assertEquals(List.of(new BlockXZ(1000, -8)), out.getLast().task().waypoints());

		assertEquals(5, out.size());
		assertEquals(5, queues.taskCount());
		assertFalse(queues.isRunning());
	}

	@Test
	void errorsQueueNothing() {
		NavQueues queues = new NavQueues();
		List<NavActions.Queued> out = new ArrayList<>();
		// Overlay con il giocatore nell'End (o in una dimensione custom): errore e nessun goal.
		Destination d = run(queues, OVERLAY_POINT, DimKey.END, out);
		assertEquals(Destination.OVERLAY_WRONG_DIM, d.error());
		assertNull(d.dim());
		assertEquals(Destination.OVERLAY_WRONG_DIM, run(queues, OVERLAY_POINT, MOON, out).error());
		assertTrue(out.isEmpty());
		assertEquals(0, queues.taskCount());
	}

	@Test
	void modeFollowsTheQueueDimension() {
		assertEquals(NavTask.Mode.ELYTRA, NavActions.modeFor(DimKey.NETHER));
		assertEquals(NavTask.Mode.LOOK, NavActions.modeFor(DimKey.OVERWORLD));
		assertEquals(NavTask.Mode.LOOK, NavActions.modeFor(DimKey.END));
	}

	@Test
	void pluginRegistersGotoAfterTheCheckpointActions() {
		ActionRegistry registry = new ActionRegistry();
		NavActions.register(registry);
		// + Finisci qui del WP-22 (stesso order, subito prima per id), le tre azioni sui goal del WP-16, la spirale e
		// Segui la trail del WP-47
		assertEquals(7, registry.pointActions().size());
		assertEquals(NavActions.FINISH_ID, registry.pointActions().get(0).id());
		assertEquals(NavActions.GOTO_ID, registry.pointActions().get(1).id());
		assertEquals(20, registry.pointActions().get(1).order());
		assertEquals(NavActions.SPIRAL_ID, registry.pointActions().get(5).id());
		assertEquals(24, registry.pointActions().get(5).order());
		assertEquals(NavActions.FOLLOW_ID, registry.pointActions().getLast().id());
		assertEquals(25, registry.pointActions().getLast().order());
	}

	/**
	 * <i>Segui la trail</i> (WP-47): viste di Overworld, Nether, End (WP-92) e overlay, con una sessione; mai le viste
	 * custom.
	 */
	@Test
	void followTheTrailAvailability() {
		assertTrue(NavActions.FollowAction.isAvailable(OW, true));
		assertTrue(NavActions.FollowAction.isAvailable(NETHER, true));
		assertTrue(NavActions.FollowAction.isAvailable(OVERLAY_POINT, true));
		assertTrue(NavActions.FollowAction.isAvailable(END, true), "WP-92");
		assertFalse(NavActions.FollowAction.isAvailable(CUSTOM, true));
		assertFalse(NavActions.FollowAction.isAvailable(OW, false), "senza sessione");
		assertFalse(NavActions.FollowAction.isAvailable(END, false), "senza sessione");
	}
}
