package com.teoe.map.nav;

import static com.teoe.map.nav.NavTestTasks.uncolored;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.follow.FollowNavigatorType;
import com.teoe.map.nav.follow.GoalSelector;
import com.teoe.map.nav.follow.TrailChunkLog;
import com.teoe.map.nav.follow.TrailFollower;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link NavQueue}, {@link NavQueues} (con lo stato globale della navigazione, WP-28) e {@link NavRunner} con driver
 * finti e una posizione simulata.
 */
class NavQueueTest {
	private static final int ELYTRA_RADIUS = 80;
	private static final int LOOK_RADIUS = 64;

	/** Un driver che registra le chiamate. */
	static final class FakeDriver implements NavDriver {
		final List<String> calls = new ArrayList<>();
		@Nullable BlockXZ goal;
		Status next = Status.OK;

		@Override
		public void start(BlockXZ goal) {
			this.goal = goal;
			calls.add("start " + goal.x() + " " + goal.z());
		}

		@Override
		public Status tick() {
			calls.add("tick");
			return next;
		}

		@Override
		public void cancel() {
			goal = null;
			calls.add("cancel");
		}

		@Override
		public void finish() {
			goal = null;
			calls.add("finish");
		}

		long count(String prefix) {
			return calls.stream().filter(c -> c.startsWith(prefix)).count();
		}
	}

	/** I messaggi del runner. */
	static final class Messages implements NavFeedback {
		final List<String> list = new ArrayList<>();

		@Override
		public void wrongDimension(NavTask head, DimKey playerDim) {
			list.add("wrong_dim " + head.dim().id() + " " + playerDim.id());
		}

		@Override
		public void driverUnavailable(NavTask head) {
			list.add("unavailable " + head.label());
		}

		@Override
		public void driverFailed(NavTask head, BlockXZ goal) {
			list.add("failed " + goal.x() + " " + goal.z());
		}

		@Override
		public void stillRunning(@Nullable NavQueue queue, DimKey playerDim) {
			list.add("still_running " + playerDim.id() + " " + (queue == null ? "-" : queue.tasks().size()));
		}

		@Override
		public void queueFinished(NavQueue queue) {
			list.add("queue_finished " + queue.dim().id());
		}

		@Override
		public void queueEmptied(NavQueue queue) {
			list.add("queue_emptied " + queue.dim().id());
		}

		@Override
		public void taskCompleted(NavTask task) {
			list.add("completed " + task.label());
		}

		@Override
		public void finishReached(NavTask task, BlockXZ goal) {
			list.add("finish " + task.label() + " " + goal.x() + " " + goal.z());
		}
	}

	private NavQueues queues;
	/** La coda dell'Overworld. */
	private NavQueue queue;
	/** La coda del Nether. */
	private NavQueue nether;
	private FakeDriver look;
	private FakeDriver elytra;
	private boolean elytraAvailable;
	private Messages messages;
	private NavRunner runner;

	@BeforeEach
	void setUp() {
		queues = new NavQueues();
		queue = queues.get(DimKey.OVERWORLD);
		nether = queues.get(DimKey.NETHER);
		look = new FakeDriver();
		elytra = new FakeDriver();
		elytraAvailable = true;
		messages = new Messages();
		runner = runner(new NavReadyGate(0));
	}

	private NavRunner runner(NavReadyGate gate) {
		return new NavRunner(queues, mode -> switch (mode) {
			case LOOK -> look;
			case ELYTRA -> elytraAvailable ? elytra : null;
		}, t -> t.mode() == NavTask.Mode.LOOK ? LOOK_RADIUS : ELYTRA_RADIUS, messages, gate);
	}

	private static NavTask look(String label, int... xz) {
		return NavTask.create(NavTask.Kind.GOTO, DimKey.OVERWORLD, NavTask.Mode.LOOK, label, points(xz));
	}

	private static NavTask end(String label, int... xz) {
		return NavTask.create(NavTask.Kind.GOTO, DimKey.END, NavTask.Mode.LOOK, label, points(xz));
	}

	private static NavTask nether(String label, int... xz) {
		return NavTask.create(NavTask.Kind.GOTO, DimKey.NETHER, NavTask.Mode.ELYTRA, label, points(xz));
	}

	private static List<BlockXZ> points(int... xz) {
		List<BlockXZ> out = new ArrayList<>();
		for (int i = 0; i < xz.length; i += 2) {
			out.add(new BlockXZ(xz[i], xz[i + 1]));
		}
		return out;
	}

	private void tickOw(double x, double z) {
		runner.tick(DimKey.OVERWORLD, x, z);
	}

	@Test
	void tasksRunInFifoOrder() {
		NavTask a = look("A", 1000, 0);
		NavTask b = look("B", 0, 1000);
		NavTask c = look("C", -1000, 0);
		assertEquals(1, queue.enqueue(a));
		assertEquals(2, queue.enqueue(b));
		assertEquals(3, queue.enqueue(c));
		assertEquals(List.of(a, b, c), uncolored(queue.tasks()));
		assertFalse(queues.isRunning());
		assertEquals(NavQueues.ResumeResult.STARTED, queues.resume(DimKey.OVERWORLD));
		assertTrue(queues.isRunning());

		tickOw(0, 0);
		assertEquals(new BlockXZ(1000, 0), look.goal);
		tickOw(1000, 0); // A raggiunta
		assertEquals(List.of(b, c), uncolored(queue.tasks()));
		tickOw(1000, 0);
		assertEquals(new BlockXZ(0, 1000), look.goal);
		tickOw(0, 1000); // B raggiunta
		tickOw(0, 1000);
		assertEquals(new BlockXZ(-1000, 0), look.goal);
		assertEquals(List.of("completed A", "completed B"), messages.list);
		assertEquals(0, look.count("cancel"), "tra due azioni della stessa modalità il driver non si ferma");
		assertTrue(queues.isRunning());
	}

	@Test
	void resumeIsRefusedWithoutTasksInThePlayerQueue() {
		AtomicInteger notified = new AtomicInteger();
		queues.addListener(notified::incrementAndGet);
		assertEquals(NavQueues.ResumeResult.EMPTY, queues.resume(DimKey.OVERWORLD));
		assertEquals(NavQueues.ResumeResult.NO_QUEUE, queues.resume(new DimKey("mymod:moon")));
		assertEquals(NavQueues.ResumeResult.NO_QUEUE, queues.resume(null));
		nether.enqueue(nether("N", 0, 1000)); // 1
		assertEquals(NavQueues.ResumeResult.EMPTY, queues.resume(DimKey.OVERWORLD),
				"conta solo la coda della dimensione del giocatore");
		assertFalse(queues.isRunning());
		assertFalse(queues.pause(), "già in pausa: niente");
		assertEquals(1, notified.get());

		assertEquals(NavQueues.ResumeResult.STARTED, queues.resume(DimKey.NETHER)); // 2
		assertEquals(NavQueues.ResumeResult.ALREADY_RUNNING, queues.resume(DimKey.NETHER));
		assertTrue(queues.isRunning());
		assertEquals(2, notified.get());
	}

	@Test
	void pauseIsAlwaysPossibleEvenWithAnEmptyQueue() {
		nether.enqueue(nether("N", 0, 1000));
		queues.resume(DimKey.NETHER);
		tickOw(0, 0); // in Overworld, coda vuota: resta attiva
		assertTrue(queues.isRunning());
		assertTrue(queues.pause());
		assertFalse(queues.isRunning());
		assertFalse(queues.pause());
	}

	@Test
	void enqueueingWhilePausedStartsNothing() {
		queue.enqueue(look("A", 1000, 0));
		tickOw(0, 0);
		tickOw(0, 0);
		assertTrue(look.calls.isEmpty(), "il runner non parte da solo");
		assertEquals(0, queue.head().index());

		queues.resume(DimKey.OVERWORLD);
		tickOw(0, 0);
		assertEquals(new BlockXZ(1000, 0), look.goal);
	}

	@Test
	void enqueueingWhileRunningAddsAtTheEnd() {
		queue.enqueue(look("A", 1000, 0));
		queues.resume(DimKey.OVERWORLD);
		tickOw(0, 0);
		AtomicInteger notified = new AtomicInteger();
		queues.addListener(notified::incrementAndGet);

		assertEquals(2, queue.enqueue(look("B", 0, 1000)));
		tickOw(0, 0);
		assertEquals(List.of("start 1000 0", "tick", "tick"), look.calls, "il goal corrente non cambia");
		assertEquals(1, notified.get(), "solo l'accodamento");
	}

	@Test
	void lastGoalOfTheQueuePausesAndFinishesTheDriver() {
		nether.enqueue(nether("N", 0, 1000));
		queues.resume(DimKey.NETHER);
		runner.tick(DimKey.NETHER, 0, 0);
		assertEquals(List.of("start 0 1000", "tick"), elytra.calls);
		runner.tick(DimKey.NETHER, 0, 990);
		assertTrue(nether.isEmpty());
		assertFalse(queues.isRunning(), "coda corrente finita: navigazione in pausa");
		assertEquals(List.of("completed N", "queue_finished minecraft:the_nether"), messages.list);
		assertEquals(1, elytra.count("finish"), "il pilota elytra completa l'atterraggio");
		assertEquals(0, elytra.count("cancel"));
		runner.tick(DimKey.NETHER, 0, 990);
		assertEquals(0, elytra.count("cancel"));
		assertEquals(2, messages.list.size(), "una volta sola");

		// Accodare dopo la fine non fa ripartire nulla.
		nether.enqueue(nether("N2", 0, 5000));
		runner.tick(DimKey.NETHER, 0, 990);
		assertEquals(1, elytra.count("start"));
	}

	@Test
	void emptyingThePlayerQueuePauses() {
		// Svuota.
		queue.enqueue(look("A", 1000, 0));
		queues.resume(DimKey.OVERWORLD);
		tickOw(0, 0);
		queue.clear();
		tickOw(0, 0);
		assertFalse(queues.isRunning());
		assertEquals(1, look.count("cancel"));
		assertEquals(List.of("queue_emptied minecraft:overworld"), messages.list);
		queue.enqueue(look("B", 1000, 0));
		tickOw(0, 0);
		assertEquals(1, look.count("start"), "in pausa non riparte");

		// Salta l'ultimo goal.
		queues.resume(DimKey.OVERWORLD);
		tickOw(0, 0);
		queue.skipGoal();
		tickOw(0, 0);
		assertFalse(queues.isRunning());

		// Annulla l'ultima azione.
		queue.enqueue(look("C", 1000, 0));
		queues.resume(DimKey.OVERWORLD);
		tickOw(0, 0);
		queue.cancelHead();
		tickOw(0, 0);
		assertFalse(queues.isRunning());

		// Rimuovi l'ultimo goal.
		NavTask d = look("D", 1000, 0);
		queue.enqueue(d);
		queues.resume(DimKey.OVERWORLD);
		tickOw(0, 0);
		queue.removeGoal(d.id(), 0);
		tickOw(0, 0);
		assertFalse(queues.isRunning());
		assertEquals(4, messages.list.size());
		assertNull(look.goal);
	}

	@Test
	void emptyingAnotherQueueChangesNothing() {
		queue.enqueue(look("A", 1000, 0));
		nether.enqueue(nether("N", 0, 1000));
		queues.resume(DimKey.OVERWORLD);
		tickOw(0, 0);
		nether.clear();
		tickOw(0, 0);
		assertTrue(queues.isRunning());
		assertTrue(messages.list.isEmpty());
		assertEquals(0, look.count("cancel"));
	}

	@Test
	void onlyTheQueueOfThePlayerDimensionRuns() {
		queue.enqueue(look("OW", 1000, 0));
		queue.enqueue(look("OW2", 2000, 0));
		nether.enqueue(nether("N", 0, 1000));
		queues.get(DimKey.END).enqueue(end("E", 5, 5));
		queues.resume(DimKey.OVERWORLD);

		tickOw(0, 0);
		assertEquals(new BlockXZ(1000, 0), look.goal);
		assertTrue(elytra.calls.isEmpty(), "la coda del Nether resta ferma in Overworld");
		assertEquals(1, nether.tasks().size());

		// Una dimensione custom non ha coda: nulla parte, la navigazione resta attiva.
		runner.tick(new DimKey("mymod:moon"), 0, 0);
		assertTrue(elytra.calls.isEmpty());
		assertNull(queues.get(new DimKey("mymod:moon")));
		assertTrue(queues.isRunning());
		assertEquals(List.of("still_running mymod:moon -"), messages.list);
	}

	@Test
	void dimensionChangeKeepsTheNavigationRunning() {
		queue.enqueue(look("OW", 1000, 0));
		nether.enqueue(nether("N", 0, 1000));
		queues.resume(DimKey.OVERWORLD);
		tickOw(0, 0);
		assertEquals(1, look.count("start"));

		// Entrando nel Nether: driver OW fermo, parte la coda del Nether.
		runner.tick(DimKey.NETHER, 0, 0);
		assertTrue(queues.isRunning());
		assertEquals(1, look.count("cancel"));
		assertEquals(1, elytra.count("start"));
		assertEquals(List.of("still_running minecraft:the_nether 1"), messages.list);

		// Tornando in Overworld riparte la coda OW.
		tickOw(0, 0);
		assertEquals(1, elytra.count("cancel"));
		assertEquals(2, look.count("start"));

		// Nuovo ClientLevel della stessa dimensione (respawn, segnalato da Navigation): il driver riparte.
		runner.levelChanged();
		assertEquals(2, look.count("cancel"));
		assertNull(runner.activeDriver());
		tickOw(0, 0);
		assertEquals(3, look.count("start"));
		assertTrue(queues.isRunning());
		assertEquals(3, messages.list.size());

		// In pausa il cambio di dimensione non dice nulla e non fa partire nulla.
		queues.pause();
		runner.tick(DimKey.NETHER, 0, 0);
		assertEquals(3, messages.list.size());
		assertEquals(1, elytra.count("start"));
	}

	@Test
	void enteringADimensionWithAnEmptyQueueKeepsRunningAndEnqueueingThereStarts() {
		queue.enqueue(look("OW", 1000, 0));
		queues.resume(DimKey.OVERWORLD);
		tickOw(0, 0);
		runner.tick(DimKey.NETHER, 0, 0);
		runner.tick(DimKey.NETHER, 0, 0);
		assertTrue(queues.isRunning(), "entrare con la coda vuota non mette in pausa");
		assertEquals(List.of("still_running minecraft:the_nether 0"), messages.list);
		assertTrue(elytra.calls.isEmpty());

		nether.enqueue(nether("N", 0, 1000));
		runner.tick(DimKey.NETHER, 0, 0);
		assertEquals(List.of("start 0 1000", "tick"), elytra.calls, "accodata nella coda corrente: parte subito");
	}

	@Test
	void theDriverWaitsForTheWorldToBeReadyAfterAChange() {
		runner = runner(new NavReadyGate(NavReadyGate.WAIT_TICKS));
		queue.enqueue(look("OW", 1000, 0));
		nether.enqueue(nether("N", 0, 1000));
		queues.resume(DimKey.OVERWORLD);
		// Dopo il JOIN: 40 tick pronti.
		for (int i = 0; i < NavReadyGate.WAIT_TICKS - 1; i++) {
			tickOw(0, 0);
		}
		assertTrue(look.calls.isEmpty());
		tickOw(0, 0);
		assertEquals(1, look.count("start"));

		// Cambio di dimensione: driver fermo e altri 40 tick pronti; un tick non pronto azzera.
		for (int i = 0; i < NavReadyGate.WAIT_TICKS - 1; i++) {
			runner.tick(DimKey.NETHER, 0, 0);
		}
		runner.tick(DimKey.NETHER, false, 0, 0);
		for (int i = 0; i < NavReadyGate.WAIT_TICKS - 1; i++) {
			runner.tick(DimKey.NETHER, 0, 0);
		}
		assertTrue(elytra.calls.isEmpty());
		assertEquals(1, look.count("cancel"));
		runner.tick(DimKey.NETHER, 0, 0);
		assertEquals(1, elytra.count("start"));
		assertTrue(queues.isRunning());

		// Mondo non pronto (store o level mancanti): driver fermo, l'attesa ricomincia.
		runner.worldNotReady();
		assertEquals(1, elytra.count("cancel"));
		runner.tick(DimKey.NETHER, 0, 0);
		assertEquals(1, elytra.count("start"));
	}

	@Test
	void goalIsReachedOnlyInsideTheRadius() {
		queue.enqueue(look("L", 0, 0, 1000, 0));
		queues.resume(DimKey.OVERWORLD);
		// Distanza dal centro del blocco (0.5, 0.5): 64 non basta, 63 sì.
		tickOw(0.5 + LOOK_RADIUS, 0.5);
		assertEquals(0, queue.head().index());
		assertEquals(new BlockXZ(0, 0), look.goal);
		tickOw(0.5, 0.5 + LOOK_RADIUS - 1);
		assertEquals(1, queue.head().index());
		tickOw(0, 0);
		assertEquals(new BlockXZ(1000, 0), look.goal);

		// L'elytra ha il suo raggio.
		runner.tick(DimKey.NETHER, 0, 0);
		nether.enqueue(nether("N", 0, 0, 5000, 0));
		runner.tick(DimKey.NETHER, 0.5 + 70, 0.5);
		assertEquals(1, nether.head().index(), "70 < 80: raggiunto con l'elytra");
	}

	@Test
	void finishedTaskIsRemovedAndCompleted() {
		NavTask a = look("A", 100, 0, 200, 0);
		queue.enqueue(a);
		queues.resume(DimKey.OVERWORLD);
		tickOw(100, 0);
		assertEquals(1, queue.head().index());
		assertTrue(messages.list.isEmpty());
		tickOw(200, 0);
		assertTrue(queue.isEmpty());
		assertEquals(List.of("completed A", "queue_finished minecraft:overworld"), messages.list);
		assertNull(queue.head());
		assertNull(queue.currentGoal());
	}

	@Test
	void skipCancelAndClear() {
		NavTask a = look("A", 100, 0, 200, 0, 300, 0);
		NavTask b = look("B", 0, 500);
		NavTask c = look("C", 0, -500);
		queue.enqueue(a);
		queue.enqueue(b);
		queue.enqueue(c);
		queues.resume(DimKey.OVERWORLD);
		tickOw(0, 0);

		queue.skipGoal();
		assertEquals(new BlockXZ(200, 0), queue.currentGoal());
		tickOw(0, 0);
		assertEquals(new BlockXZ(200, 0), look.goal);

		queue.cancelHead();
		assertEquals(List.of(b, c), uncolored(queue.tasks()));
		tickOw(0, 0);
		assertEquals(new BlockXZ(0, 500), look.goal);

		queue.cancelTask(c.id());
		assertEquals(List.of(b), uncolored(queue.tasks()));
		assertTrue(queues.isRunning(), "la coda non è vuota");

		// Salta l'ultimo goal di un'azione → passa alla successiva.
		NavTask d = look("D", 1, 1);
		NavTask e = look("E", 2, 2);
		queue.enqueue(d);
		queue.enqueue(e);
		queue.cancelHead();
		queue.skipGoal();
		assertEquals(List.of(e), uncolored(queue.tasks()));
	}

	@Test
	void removeGoalKeepsTheCurrentGoal() {
		NavTask a = look("A", 1, 0, 2, 0, 3, 0, 4, 0);
		queue.enqueue(a);
		queue.advance();
		queue.advance(); // goal corrente (3, 0), indice 2
		queue.removeGoal(a.id(), 0);
		assertEquals(new BlockXZ(3, 0), queue.currentGoal());
		assertEquals(1, queue.head().index());
		queue.removeGoal(a.id(), 1); // il goal corrente → il successivo
		assertEquals(new BlockXZ(4, 0), queue.currentGoal());
		queue.removeGoal(a.id(), 99); // indice non valido: niente
		assertEquals(List.of(new BlockXZ(2, 0), new BlockXZ(4, 0)), queue.head().waypoints());
		queue.removeGoal(a.id(), 1); // era l'ultimo da raggiungere: l'azione si toglie
		assertTrue(queue.isEmpty());
	}

	@Test
	void pauseStopsTheDriverAndResumeRestartsIt() {
		nether.enqueue(nether("N", 0, 5000, 0, 10000));
		queues.resume(DimKey.NETHER);
		runner.tick(DimKey.NETHER, 0, 0);
		assertEquals(1, elytra.count("start"));

		queues.pause();
		runner.tick(DimKey.NETHER, 0, 4990); // in pausa non si avanza
		assertEquals(1, elytra.count("cancel"));
		assertEquals(0, nether.head().index());
		runner.tick(DimKey.NETHER, 0, 0);
		assertEquals(1, elytra.count("cancel"));

		queues.resume(DimKey.NETHER);
		runner.tick(DimKey.NETHER, 0, 0);
		assertEquals(2, elytra.count("start"), "alla ripresa il goal riparte");
		assertEquals(new BlockXZ(0, 5000), elytra.goal);
	}

	@Test
	void onlyChangesWithAnEffectNotify() {
		AtomicInteger notified = new AtomicInteger();
		queue.addListener(notified::incrementAndGet);
		queue.enqueue(look("A", 1, 1)); // 1
		queue.clear(); // 2
		queue.clear(); // vuota: niente
		queue.cancelTask(UUID.randomUUID()); // non c'è: niente
		queue.removeGoal(UUID.randomUUID(), 0); // non c'è: niente
		queue.advance(); // vuota: niente
		assertEquals(2, notified.get());

		AtomicInteger state = new AtomicInteger();
		queues.addListener(state::incrementAndGet);
		queue.enqueue(look("B", 1, 1)); // 1
		queues.pause(); // già in pausa: niente
		queues.resume(DimKey.OVERWORLD); // 2
		queues.resume(DimKey.OVERWORLD); // già attiva: niente
		queues.pause(); // 3
		assertEquals(3, state.get());
	}

	@Test
	void nothingHappensWithoutALevel() {
		queue.enqueue(look("A", 0, 0));
		queues.resume(DimKey.OVERWORLD);
		runner.tick(null, 0, 0);
		assertEquals(1, queue.tasks().size());
		assertTrue(look.calls.isEmpty());
		assertTrue(queues.isRunning());
	}

	@Test
	void missingOrFailingDriverPauses() {
		elytraAvailable = false;
		nether.enqueue(nether("N", 0, 5000));
		queues.resume(DimKey.NETHER);
		runner.tick(DimKey.NETHER, 0, 0);
		assertFalse(queues.isRunning());
		assertEquals(List.of("unavailable N"), messages.list);

		setUp();
		nether.enqueue(nether("N", 0, 5000));
		queues.resume(DimKey.NETHER);
		runner.tick(DimKey.NETHER, 0, 0);
		elytra.next = NavDriver.Status.FAILED;
		runner.tick(DimKey.NETHER, 0, 0);
		assertFalse(queues.isRunning());
		assertEquals(List.of("failed 0 5000"), messages.list);
		assertEquals(1, elytra.count("cancel"));
		assertEquals(1, nether.tasks().size(), "la coda resta");
	}

	@Test
	void onlyTheLastGoalOfTheQueueFinishesTheDriver() {
		nether.enqueue(nether("N", 0, 0));
		nether.enqueue(nether("N2", 0, 5000));
		queues.resume(DimKey.NETHER);
		runner.tick(DimKey.NETHER, 0, 0); // N raggiunta subito
		assertEquals(0, elytra.count("finish"), "non era l'ultima azione della coda");
		assertTrue(queues.isRunning());
		runner.tick(DimKey.NETHER, 0, 0);
		assertSame(elytra, runner.activeDriver());
		assertEquals(new BlockXZ(0, 5000), elytra.goal);
	}

	@Test
	void invalidTasksAreRejected() {
		assertThrows(IllegalArgumentException.class, () -> look("vuota"));
		NavTask a = look("A", 1, 1);
		assertThrows(IllegalArgumentException.class, () -> a.withIndex(2));
		assertThrows(IllegalArgumentException.class, () -> queue.enqueue(a.withIndex(1)));
		queue.enqueue(a);
		assertThrows(IllegalArgumentException.class, () -> queue.enqueue(a));
		assertEquals(NavTask.MAX_LABEL_LENGTH, look("x".repeat(500), 1, 1).label().length());
		assertFalse(queue.isEmpty());
		// Ogni coda accetta solo azioni della sua dimensione.
		assertThrows(IllegalArgumentException.class, () -> queue.enqueue(nether("N", 1, 1)));
		assertThrows(IllegalArgumentException.class, () -> nether.enqueue(look("L", 1, 1)));
		assertTrue(nether.isEmpty());
	}

	@Test
	void queuesExistOnlyForTheThreeVanillaDimensions() {
		assertEquals(List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END),
				queues.all().stream().map(NavQueue::dim).toList());
		assertTrue(NavQueues.hasQueue(DimKey.END));
		assertFalse(NavQueues.hasQueue(new DimKey("mymod:moon")));
		assertFalse(NavQueues.hasQueue(null));

		// goalFor cerca in tutte le code.
		NavTask n = nether("N", 7, 7);
		nether.enqueue(n);
		queue.enqueue(look("L", 1, 1));
		NavQueue.GoalRef ref = queues.goalFor(NavQueue.goalId(n, 0));
		assertEquals(n.id(), ref.task().id());
		assertSame(nether, queues.queueOf(ref));
		assertNull(queues.goalFor(UUID.randomUUID()));
		assertEquals(2, queues.taskCount());
	}

	@Test
	void lookYawPointsAtTheGoal() {
		// Yaw di Minecraft: 0 = sud (+Z), 90 = ovest (−X), −90/270 = est (+X), 180 = nord (−Z).
		assertEquals(0f, LookDriver.yawTowards(0.5, 0.5, new BlockXZ(0, 100)), 1e-3);
		assertEquals(90f, LookDriver.yawTowards(0.5, 0.5, new BlockXZ(-100, 0)), 1e-3);
		assertEquals(-90f, LookDriver.yawTowards(0.5, 0.5, new BlockXZ(100, 0)), 1e-3);
		assertEquals(180f, Math.abs(LookDriver.yawTowards(0.5, 0.5, new BlockXZ(0, -100))), 1e-3);
		assertEquals(-45f, LookDriver.yawTowards(0.5, 0.5, new BlockXZ(100, 100)), 1e-3);
	}

	/**
	 * WP-47: il trail follower lavora prima del runner nello stesso tick. Arrivato al goal, il follower accoda il goal
	 * nuovo e toglie il vecchio; il runner vede subito la testa nuova e riparte (nessun {@code cancel}, nessun
	 * {@code finish}, nessuna pausa da ultimo goal).
	 */
	@Test
	void theTrailFollowerReplacesTheGoalBeforeTheRunnerInTheSameTick() {
		TrailChunkLog log = new TrailChunkLog(4096);
		for (int x = 0; x <= 200; x++) {
			for (int z = -3; z <= 3; z++) {
				log.add(z == 0 ? CellState.OLD : CellState.NEW, x, z);
			}
		}
		TrailFollower.Settings s = new TrailFollower.Settings(FollowNavigatorType.FRONTIER, GoalSelector.TrailType.OLD,
				64, 300, 0.5, 1.0, 1.5, 0.5, ELYTRA_RADIUS, LOOK_RADIUS);
		TrailFollower follower = new TrailFollower(new TrailFollower.Feedback() {
			@Override
			public void newGoal(NavTask task, GoalSelector.Goal goal, String navigatorStatus) {
				messages.list.add("goal " + goal);
			}

			@Override
			public void stopped(TrailFollower.Stop reason) {
				messages.list.add("stopped");
			}

			@Override
			public void goalAbandoned(GoalSelector.Goal goal, int ticks) {
			}

			@Override
			public void trailEnded(NavTask task) {
				messages.list.add("ended");
			}

			@Override
			public void warmupLost(NavTask task, int needed, int have) {
				messages.list.add("warmup");
			}
		}, name -> name);
		NavReadyGate gate = new NavReadyGate(0);
		runner = runner(gate);
		NavTask first = follower.start(queues, DimKey.NETHER, 150 * 16 + 8, 8, log, s).task();
		assertEquals(new BlockXZ(200 * 16 + 8, 8), first.currentGoal());
		assertEquals(NavQueues.ResumeResult.STARTED, queues.resume(DimKey.NETHER));
		runner.tick(DimKey.NETHER, 150 * 16 + 8, 8);
		assertEquals(List.of("start 3208 8", "tick"), elytra.calls);
		// La trail continua: nel raggio del goal il follower lo sostituisce prima del runner.
		for (int x = 201; x <= 230; x++) {
			for (int z = -3; z <= 3; z++) {
				log.add(z == 0 ? CellState.OLD : CellState.NEW, x, z);
			}
		}
		double px = 3208 - 70;
		follower.tick(queues, DimKey.NETHER, gate.wouldOpen(true, DimKey.NETHER, false), px, 8, log, s);
		runner.tick(DimKey.NETHER, px, 8);
		NavTask head = nether.head();
		assertEquals(1, nether.tasks().size());
		assertEquals(NavTask.Kind.TRAIL_FOLLOW, head.kind());
		assertEquals(new BlockXZ(230 * 16 + 8, 8), head.currentGoal());
		assertEquals(List.of("start 3208 8", "tick", "start 3688 8", "tick"), elytra.calls);
		assertTrue(queues.isRunning());
		assertEquals(List.of("goal 200, 0", "goal 230, 0"), messages.list);
	}

	/** WP-58: il raggio di arrivo del runner è per azione (il trail follower lo riduce per la sua), non per modalità. */
	@Test
	void theReachRadiusIsAskedPerTask() {
		NavTask wide = nether("largo", 1000, 0);
		NavTask narrow = nether("stretto", 2000, 0, 3000, 0);
		runner = new NavRunner(queues, mode -> elytra, t -> t.id().equals(narrow.id()) ? 40 : 80, messages);
		nether.enqueue(wide);
		nether.enqueue(narrow);
		queues.resume(DimKey.NETHER);
		runner.tick(DimKey.NETHER, 1000 + 0.5 - 60, 0.5); // dentro 80
		assertEquals(narrow.id(), nether.head().id());
		runner.tick(DimKey.NETHER, 2000 + 0.5 - 60, 0.5); // fuori da 40, stessa modalità
		assertEquals(0, nether.head().index());
		runner.tick(DimKey.NETHER, 2000 + 0.5 - 39, 0.5);
		assertEquals(1, nether.head().index());
		assertTrue(queues.isRunning());
	}

	// ------------------------------------------------------------------ colori (WP-74)

	private List<Integer> colors() {
		return queue.tasks().stream().map(NavTask::color).toList();
	}

	@Test
	void colorsAreAssignedOnEnqueueAndNeverChange() {
		NavTask a = look("A", 100, 0);
		NavTask b = look("B", 200, 0);
		NavTask c = look("C", 300, 0);
		queue.enqueue(a);
		queue.enqueue(b);
		queue.enqueue(c);
		assertEquals(List.of(0, 1, 2), colors(), "coda vuota → 0, poi in ordine");
		// La testa finisce: i numeri scalano, i colori no.
		queue.advance();
		assertEquals(List.of(1, 2), colors());
		// Il colore 0 liberato si riusa solo dopo il giro: la nuova azione prende quello dopo l'ultima.
		queue.enqueue(look("D", 400, 0));
		assertEquals(List.of(1, 2, 3), colors());
		queue.cancelTask(b.id());
		queue.skipGoal(); // testa C finita
		assertEquals(List.of(3), colors());
		queue.enqueue(look("E", 500, 0));
		assertEquals(List.of(3, 4), colors());
		queue.clear();
		queue.enqueue(look("F", 600, 0));
		assertEquals(List.of(0), colors(), "coda svuotata: si riparte dal primo");
	}

	@Test
	void pickColorTakesTheFirstFreeAfterTheLastAndWrapsAround() {
		NavTask t = look("T", 1, 1);
		assertEquals(0, NavQueue.pickColor(List.of()));
		assertEquals(0, NavQueue.pickColor(List.of(t.withColor(15))), "dopo il 15 si riparte dallo 0");
		assertEquals(1, NavQueue.pickColor(List.of(t.withColor(0), t.withColor(15))));
		assertEquals(7, NavQueue.pickColor(List.of(t.withColor(6), t.withColor(3), t.withColor(5))),
				"dopo il 5 il 6 è usato: il primo libero dopo");
		assertEquals(0, NavQueue.pickColor(List.of(t)), "le azioni senza colore non contano");
		List<NavTask> all = new ArrayList<>();
		for (int i = 0; i < NavTask.COLORS; i++) {
			all.add(t.withColor((i + 4) % NavTask.COLORS)); // 4, 5, … 15, 0, … 3
		}
		assertEquals(4, NavQueue.pickColor(all), "tutti usati: il successivo dell'ultima");
	}

	@Test
	void sixteenActionsHaveDifferentColorsAndTheSeventeenthRepeats() {
		for (int i = 0; i < NavTask.COLORS; i++) {
			queue.enqueue(look("A" + i, i * 10, 0));
		}
		assertEquals(NavTask.COLORS, colors().stream().distinct().count());
		queue.enqueue(look("X", 0, 10));
		assertEquals(0, colors().getLast(), "dopo il 15");
	}

	@Test
	void aTaskThatAlreadyHasAColorKeepsIt() {
		queue.enqueue(look("A", 100, 0));
		queue.enqueue(look("B", 200, 0).withColor(0));
		assertEquals(List.of(0, 0), colors(), "il goal nuovo del trail follower tiene il colore");
	}

	@Test
	void withMissingColorsAssignsInQueueOrder() {
		NavTask t = look("T", 1, 1);
		List<NavTask> out = NavQueue.withMissingColors(List.of(t, t.withColor(7), t, t.withColor(7)));
		assertEquals(List.of(0, 7, 8, 7), out.stream().map(NavTask::color).toList());
	}
}
