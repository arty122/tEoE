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
import com.teoe.map.pin.Pin;
import com.teoe.map.pin.PinActions;
import com.teoe.map.pin.PinStore;
import com.teoe.map.storage.IoExecutor;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Il click della rotellina sulla mappa (WP-31): scelta dai modificatori e azioni del menu eseguite, senza Minecraft.
 * WP-79: Ctrl aggiunge un pin, la rotellina su un pin lo toglie, il goal sopra il pin vince.
 */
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

	@TempDir
	Path dir;
	private @Nullable IoExecutor io;

	@AfterEach
	void closeIo() {
		if (io != null) {
			io.close();
		}
	}

	/** Uno store dei pin caricato (file assente), con il "main thread" sincrono. */
	private PinStore pins() throws Exception {
		io = io == null ? new IoExecutor() : io;
		PinStore s = PinStore.open(WORLD, dir, io, Runnable::run);
		s.loaded().get(5, TimeUnit.SECONDS);
		return s;
	}

	/** Un punto con il blocco esatto sotto il cursore ({@code cx}, {@code cz}) e un marker facoltativo. */
	private static PointContext at(DimKey viewDim, Set<DimKey> dataDims, int cx, int cz, @Nullable Checkpoint marker,
			@Nullable Pin pin) {
		return new PointContext(WORLD, viewDim, dataDims, Math.floorDiv(cx, 16) * 16 + 8, Math.floorDiv(cz, 16) * 16 + 8,
				CellState.OLD, marker, pin, cx, cz);
	}

	private static Choice click(PointContext ctx, int modifiers, @Nullable NavQueues queues, @Nullable PinStore pins,
			@Nullable DimKey player, Recorder r) {
		return NavQuickClick.run(ctx, modifiers, queues, pins, player, 3, 12, 1_000L, r);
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
		final List<PinActions.Result> pins = new ArrayList<>();
		int noNavigation;

		@Override
		public void queued(Queued q) {
			queued.add(q);
		}

		@Override
		public void rejected(Destination d) {
			rejected.add(d);
		}

		@Override
		public void noNavigation() {
			noNavigation++;
		}

		@Override
		public void pin(PinActions.Result result) {
			pins.add(result);
		}
	}

	private static Choice click(PointContext ctx, int modifiers, NavQueues queues, @Nullable DimKey player,
			Recorder r) {
		return NavQuickClick.run(ctx, modifiers, queues, null, player, 3, 12, 1_000L, r);
	}

	@Test
	void shiftAndCtrlDecideAltIsIgnored() {
		for (int other : new int[] {0, ALT}) {
			// Senza Ctrl: come il WP-31; su un pin (nessun goal sopra) lo toglie, con o senza Shift.
			assertEquals(Choice.GOTO, NavQuickClick.choose(false, false, other));
			assertEquals(Choice.SPIRAL, NavQuickClick.choose(false, false, SHIFT | other));
			assertEquals(Choice.SKIP_GOAL, NavQuickClick.choose(true, false, other));
			assertEquals(Choice.CANCEL_TASK, NavQuickClick.choose(true, false, SHIFT | other));
			assertEquals(Choice.REMOVE_PIN, NavQuickClick.choose(false, true, other));
			assertEquals(Choice.REMOVE_PIN, NavQuickClick.choose(false, true, SHIFT | other));
			// Con Ctrl (anche con Shift): un pin nuovo, anche sopra un goal; sopra un pin nulla.
			for (int ctrl : new int[] {CTRL, CTRL | SHIFT}) {
				assertEquals(Choice.ADD_PIN, NavQuickClick.choose(false, false, ctrl | other));
				assertEquals(Choice.ADD_PIN, NavQuickClick.choose(true, false, ctrl | other));
				assertEquals(Choice.NONE, NavQuickClick.choose(false, true, ctrl | other));
			}
		}
	}

	@Test
	void ctrlAddsAPinOnTheBlockUnderTheCursorInTheDimensionOfTheView() throws Exception {
		PinStore pins = pins();
		record Case(DimKey view, int x, int z) {
		}
		for (Case c : List.of(new Case(DimKey.OVERWORLD, 1611, -37), new Case(DimKey.NETHER, -1, -17),
				new Case(DimKey.END, 1000, 3), new Case(MOON, 5, 6))) {
			Recorder r = new Recorder();
			// Il giocatore altrove: conta la vista.
			assertEquals(Choice.ADD_PIN, click(at(c.view(), Set.of(c.view()), c.x(), c.z(), null, null), CTRL, null,
					pins, DimKey.OVERWORLD, r));
			assertEquals(List.of(PinActions.Result.ADDED), r.pins);
			Pin p = pins.all().getLast();
			assertEquals(c.view(), p.dim());
			assertEquals(c.x(), p.blockX(), "il blocco esatto, non il centro del chunk");
			assertEquals(c.z(), p.blockZ());
			assertEquals(1_000L, p.createdAt());
			assertEquals(null, p.source());
			assertEquals(0, r.noNavigation, "i pin non vogliono le code");
		}
		assertEquals(4, pins.all().size());
	}

	@Test
	void inTheOverlayThePinGoesInTheDimensionOfThePlayer() throws Exception {
		PinStore pins = pins();
		PointContext overlay = at(DimKey.OVERWORLD, OVERLAY, -1611, 37, null, null);
		Recorder r = new Recorder();
		click(overlay, CTRL, null, pins, DimKey.OVERWORLD, r);
		assertEquals(new Pin(pins.all().getFirst().id(), DimKey.OVERWORLD, -1611, 37, 1_000L, null, null, null),
				pins.all().getFirst());
		// Nel Nether: ÷8 con floorDiv (anche sui negativi).
		click(overlay, CTRL | SHIFT, null, pins, DimKey.NETHER, r);
		Pin n = pins.all().getLast();
		assertEquals(DimKey.NETHER, n.dim());
		assertEquals(-202, n.blockX());
		assertEquals(4, n.blockZ());
		// End o dimensione custom: rifiuto, niente aggiunto.
		for (DimKey player : new DimKey[] {DimKey.END, MOON, null}) {
			Recorder rr = new Recorder();
			assertEquals(Choice.ADD_PIN, click(overlay, CTRL, null, pins, player, rr));
			assertEquals(List.of(PinActions.Result.NO_DIMENSION), rr.pins);
		}
		assertEquals(2, pins.all().size());
		assertEquals(List.of(PinActions.Result.ADDED, PinActions.Result.ADDED), r.pins);
	}

	@Test
	void theWheelOnAPinRemovesItAndCtrlDoesNotAddAnother() throws Exception {
		PinStore pins = pins();
		Pin a = Pin.ofPlayer(DimKey.OVERWORLD, 10, 20, 1);
		Pin b = Pin.ofPlayer(DimKey.OVERWORLD, 30, 40, 2);
		pins.add(a);
		pins.add(b);
		NavQueues queues = new NavQueues();

		// Ctrl su un pin: nessun effetto, nessun messaggio.
		Recorder r = new Recorder();
		assertEquals(Choice.NONE, click(at(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 10, 20, null, a), CTRL, queues,
				pins, DimKey.OVERWORLD, r));
		assertEquals(List.of(), r.pins);
		assertEquals(List.of(a, b), pins.all());

		// Rotellina (e Shift + rotellina) su un pin: lo toglie, niente accodato.
		assertEquals(Choice.REMOVE_PIN, click(at(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 10, 20, null, a), 0,
				queues, pins, DimKey.OVERWORLD, r));
		assertEquals(Choice.REMOVE_PIN, click(at(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 30, 40, null, b), SHIFT,
				queues, pins, DimKey.OVERWORLD, r));
		assertEquals(List.of(PinActions.Result.REMOVED, PinActions.Result.REMOVED), r.pins);
		assertEquals(List.of(), pins.all());
		assertTrue(r.queued.isEmpty());
		queues.all().forEach(q -> assertTrue(q.isEmpty()));
		// Già tolto (dal menu, per esempio): nessun messaggio.
		Recorder again = new Recorder();
		click(at(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 10, 20, null, a), 0, queues, pins, DimKey.OVERWORLD,
				again);
		assertEquals(List.of(PinActions.Result.GONE), again.pins);
	}

	@Test
	void aGoalAboveAPinWins() throws Exception {
		// Con un goal sopra il pin il contesto ha il goal e non il pin (ordine dei layer, MapActions.pointContextAt).
		PinStore pins = pins();
		Pin under = Pin.ofPlayer(DimKey.OVERWORLD, 0, 0, 1);
		pins.add(under);
		NavQueues queues = new NavQueues();
		NavQueue q = queues.get(DimKey.OVERWORLD);
		NavTask a = scan("A", new BlockXZ(0, 0), new BlockXZ(10, 0));
		q.enqueue(a);
		PointContext onGoal = at(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 0, 0, goal(q, a, 0), null);
		Recorder r = new Recorder();
		assertEquals(Choice.SKIP_GOAL, click(onGoal, 0, queues, pins, DimKey.OVERWORLD, r));
		assertEquals(new BlockXZ(10, 0), q.currentGoal());
		assertEquals(List.of(under), pins.all(), "il pin sotto resta");
		// Ctrl su un goal (o su un checkpoint): aggiunge il pin, sono marker d'altro tipo.
		assertEquals(Choice.ADD_PIN, click(onGoal, CTRL, queues, pins, DimKey.OVERWORLD, r));
		assertEquals(2, pins.all().size());
		Checkpoint cp = new Checkpoint(UUID.randomUUID(), "Base", 0xFFFF0000, DimKey.OVERWORLD, 5, 5, 1);
		assertEquals(Choice.ADD_PIN, click(at(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 5, 5, cp, null), CTRL, queues,
				pins, DimKey.OVERWORLD, r));
		assertEquals(3, pins.all().size());
	}

	@Test
	void withoutSessionOrBeforeLoadingTheClickReportsAnError() throws Exception {
		PointContext ow = at(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 1, 2, null, null);
		Recorder r = new Recorder();
		click(ow, CTRL, null, null, DimKey.OVERWORLD, r);
		click(ow, 0, null, null, DimKey.OVERWORLD, r);
		assertEquals(List.of(PinActions.Result.NO_SESSION), r.pins);
		assertEquals(1, r.noNavigation, "Vai qui senza code");

		// Store aperto ma non ancora caricato: il "main thread" non esegue il caricamento.
		io = new IoExecutor();
		PinStore loading = PinStore.open(WORLD, dir, io, task -> {
		});
		Recorder r2 = new Recorder();
		click(ow, CTRL, null, loading, DimKey.OVERWORLD, r2);
		assertEquals(List.of(PinActions.Result.NOT_LOADED), r2.pins);
		assertEquals(List.of(), loading.all());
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
			assertEquals(Choice.GOTO, click(c.ctx(), ALT, queues, c.player(), r));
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
		assertEquals(Choice.SPIRAL, click(ow, SHIFT | ALT, queues, DimKey.NETHER, r));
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

		// Un goal di un'azione non in testa (Alt non cambia nulla).
		assertEquals(Choice.SKIP_GOAL, click(on(goal(q, b, 1)), ALT, queues, DimKey.OVERWORLD, r));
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
		click(on(goal(q, a, 1)), SHIFT | ALT, queues, DimKey.OVERWORLD, r);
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
