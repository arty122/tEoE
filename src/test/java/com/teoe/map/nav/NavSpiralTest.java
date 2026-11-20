package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.action.PointContext;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.NavActions.Destination;
import com.teoe.map.nav.NavActions.GotoAction;
import com.teoe.map.nav.NavActions.Queued;
import com.teoe.map.nav.NavActions.SpiralAction;
import com.teoe.map.nav.plan.SpiralPlanner;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;

/**
 * <i>Spirale da qui</i> (SPEC §15.4, WP-17, con la modifica dell'operatore del 2026-10-11; End dal WP-73):
 * disponibilità, coda di destinazione come <i>Vai qui</i>, centro, modalità e avvio esplicito.
 */
class NavSpiralTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");
	private static final DimKey MOON = new DimKey("mymod:moon");

	private static PointContext point(DimKey viewDim, Set<DimKey> dataDims, int x, int z) {
		return new PointContext(WORLD, viewDim, dataDims, x, z, CellState.OLD, null);
	}

	private static final PointContext OW = point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 1608, -40);
	private static final PointContext NETHER = point(DimKey.NETHER, Set.of(DimKey.NETHER), 200, 8);
	private static final PointContext END = point(DimKey.END, Set.of(DimKey.END), 0, 0);
	private static final PointContext CUSTOM = point(MOON, Set.of(MOON), 0, 0);
	private static final PointContext OVERLAY = point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD, DimKey.NETHER),
			1608, -40);

	private static Destination ok(DimKey dim) {
		return new Destination(dim, null);
	}

	private static Destination error(String key) {
		return new Destination(null, key);
	}

	@Test
	void availableInOverworldNetherAndEndViewsAndInTheOverlay() {
		assertTrue(SpiralAction.isAvailable(OW, true), "vista Overworld: \"guarda lì\"");
		assertTrue(SpiralAction.isAvailable(NETHER, true));
		assertTrue(SpiralAction.isAvailable(OVERLAY, true), "overlay: gli errori arrivano all'esecuzione");
		assertTrue(SpiralAction.isAvailable(END, true), "vista End: \"guarda lì\" (WP-73)");
		assertFalse(SpiralAction.isAvailable(CUSTOM, true), "dimensione custom: nessuna coda");
		assertFalse(SpiralAction.isAvailable(OW, false), "senza sessione");
		assertFalse(SpiralAction.isAvailable(OVERLAY, false), "senza sessione");
	}

	@Test
	void theViewDecidesTheQueueWhateverThePlayerDimension() {
		for (DimKey player : Arrays.asList(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END, MOON, null)) {
			assertEquals(ok(DimKey.OVERWORLD), NavActions.destination(OW, player), "vista OW, giocatore " + player);
			assertEquals(ok(DimKey.NETHER), NavActions.destination(NETHER, player));
			assertEquals(ok(DimKey.END), NavActions.destination(END, player), "vista End");
			assertEquals(error(Destination.NO_QUEUE), NavActions.destination(CUSTOM, player));
		}
	}

	@Test
	void inTheOverlayTheQueueIsThePlayerOne() {
		assertEquals(ok(DimKey.OVERWORLD), NavActions.destination(OVERLAY, DimKey.OVERWORLD));
		assertEquals(ok(DimKey.NETHER), NavActions.destination(OVERLAY, DimKey.NETHER));
		assertEquals(error(Destination.OVERLAY_WRONG_DIM), NavActions.destination(OVERLAY, DimKey.END),
				"overlay con il giocatore nell'End");
		assertEquals(error(Destination.OVERLAY_WRONG_DIM), NavActions.destination(OVERLAY, MOON));
		assertEquals(error(Destination.OVERLAY_WRONG_DIM), NavActions.destination(OVERLAY, null));
	}

	@Test
	void theCenterIsInTheCoordinatesOfTheQueue() {
		assertEquals(new BlockXZ(1608, -40), SpiralAction.center(OW, DimKey.OVERWORLD));
		assertEquals(new BlockXZ(200, 8), SpiralAction.center(NETHER, DimKey.NETHER));
		assertEquals(new BlockXZ(0, 0), SpiralAction.center(END, DimKey.END));
		assertEquals(new BlockXZ(1608, -40), SpiralAction.center(OVERLAY, DimKey.OVERWORLD), "overlay da OW");
		assertEquals(new BlockXZ(201, -5), SpiralAction.center(OVERLAY, DimKey.NETHER), "overlay dal Nether: ÷8");
	}

	@Test
	void anOverworldSpiralLandsInTheOverworldQueueWithLookAndDoesNotStartIt() {
		NavQueues queues = new NavQueues();
		BlockXZ center = SpiralAction.center(OW, DimKey.OVERWORLD);
		Queued q = SpiralAction.enqueue(queues, DimKey.OVERWORLD, center, 2, 12);
		assertSame(queues.get(DimKey.OVERWORLD), q.queue());
		assertEquals(1, q.position());
		NavTask t = q.task();
		assertEquals(NavTask.Kind.SPIRAL, t.kind());
		assertEquals(DimKey.OVERWORLD, t.dim());
		assertEquals(NavTask.Mode.LOOK, t.mode(), "Overworld: \"guarda lì\"");
		assertEquals(SpiralPlanner.plan(center, 2, 12), t.waypoints());
		assertEquals(center, t.currentGoal(), "prima si va al centro");
		assertFalse(queues.isRunning(), "accodare una spirale non fa partire la navigazione");
		assertEquals(1, queues.taskCount(), "niente nelle altre code");
		assertTrue(queues.get(DimKey.NETHER).isEmpty());
	}

	@Test
	void aNetherSpiralLandsInTheNetherQueueWithElytraAndDoesNotStartIt() {
		NavQueues queues = new NavQueues();
		BlockXZ center = SpiralAction.center(OVERLAY, DimKey.NETHER);
		Queued q = SpiralAction.enqueue(queues, DimKey.NETHER, center, 2, 12);
		assertSame(queues.get(DimKey.NETHER), q.queue());
		assertEquals(1, q.position());
		NavTask t = q.task();
		assertEquals(NavTask.Kind.SPIRAL, t.kind());
		assertEquals(DimKey.NETHER, t.dim());
		assertEquals(NavTask.Mode.ELYTRA, t.mode());
		assertEquals(SpiralPlanner.plan(center, 2, 12), t.waypoints());
		assertEquals(9, t.waypoints().size());
		assertEquals(center, t.currentGoal(), "prima si va al centro");
		assertEquals(0, t.index());
		assertFalse(queues.isRunning(), "accodare una spirale non fa partire la navigazione");
		assertEquals(1, queues.taskCount(), "niente nelle altre code");
		assertTrue(queues.get(DimKey.OVERWORLD).isEmpty());
	}

	@Test
	void anEndSpiralLandsInTheEndQueueWithLookAndDoesNotStartIt() {
		NavQueues queues = new NavQueues();
		BlockXZ center = new BlockXZ(-1200, 340);
		Queued q = SpiralAction.enqueue(queues, DimKey.END, center, 3, 8);
		assertSame(queues.get(DimKey.END), q.queue());
		assertEquals(1, q.position());
		NavTask t = q.task();
		assertEquals(NavTask.Kind.SPIRAL, t.kind());
		assertEquals(DimKey.END, t.dim());
		assertEquals(NavTask.Mode.LOOK, t.mode(), "End: \"guarda lì\"");
		assertEquals(SpiralPlanner.plan(center, 3, 8), t.waypoints());
		assertEquals(center, t.currentGoal(), "prima si va al centro");
		assertFalse(queues.isRunning(), "accodare una spirale non fa partire la navigazione");
		assertEquals(1, queues.taskCount(), "niente nelle altre code");
	}

	@Test
	void theModeOfTheTaskIsTheModeOfTheQueue() {
		for (DimKey dim : new DimKey[] {DimKey.OVERWORLD, DimKey.NETHER, DimKey.END}) {
			Queued q = SpiralAction.enqueue(new NavQueues(), dim, new BlockXZ(0, 0), 1, 1);
			assertEquals(NavActions.modeFor(dim), q.task().mode(), dim.id());
			assertEquals(dim, q.task().dim());
		}
	}

	@Test
	void aSpiralAfterAGotoWaitsForIt() {
		NavQueues queues = new NavQueues();
		GotoAction.enqueue(NETHER, queues, DimKey.NETHER);
		Queued spiral = SpiralAction.enqueue(queues, DimKey.NETHER, new BlockXZ(0, 0), 1, 1);
		assertEquals(2, spiral.position());
		assertEquals(NavTask.Kind.GOTO, queues.get(DimKey.NETHER).head().kind());

		// Anche con la navigazione attiva la spirale va in fondo e non cambia il goal corrente.
		NavQueue nether = queues.get(DimKey.NETHER);
		assertEquals(NavQueues.ResumeResult.STARTED, queues.resume(DimKey.NETHER));
		BlockXZ current = nether.head().currentGoal();
		Queued another = SpiralAction.enqueue(queues, DimKey.NETHER, new BlockXZ(50, 50), 1, 1);
		assertEquals(3, another.position());
		assertTrue(queues.isRunning());
		assertEquals(current, nether.head().currentGoal());

		// Lo stesso nella coda Overworld, con un Vai qui davanti.
		GotoAction.enqueue(OW, queues, DimKey.OVERWORLD);
		Queued ow = SpiralAction.enqueue(queues, DimKey.OVERWORLD, new BlockXZ(1608, -40), 1, 1);
		assertEquals(2, ow.position());
		assertEquals(NavTask.Kind.GOTO, ow.queue().head().kind());
	}

	@Test
	void screenFieldsAcceptOnlyIntegersInRange() {
		assertEquals(5, SpiralScreen.parse("5", 1, 100));
		assertEquals(100, SpiralScreen.parse(" 100 ", 1, 100));
		assertNull(SpiralScreen.parse("0", 1, 100));
		assertNull(SpiralScreen.parse("101", 1, 100));
		assertNull(SpiralScreen.parse("", 1, 100));
		assertNull(SpiralScreen.parse("abc", 1, 64));
	}
}
