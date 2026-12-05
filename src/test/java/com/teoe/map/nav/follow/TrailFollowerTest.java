package com.teoe.map.nav.follow;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavDriver;
import com.teoe.map.nav.NavFeedback;
import com.teoe.map.nav.NavQueue;
import com.teoe.map.nav.NavQueues;
import com.teoe.map.nav.NavReadyGate;
import com.teoe.map.nav.NavRunner;
import com.teoe.map.nav.NavTask;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.teoe.map.nav.NavTestTasks.uncolored;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TrailFollower} (WP-47) con il {@link NavRunner} vero e driver finti: rifiuti all'avvio, goal sostituito nello
 * stesso tick prima del runner (la coda non si svuota, nessun {@code finish()} né pausa da ultimo goal) in
 * {@code ELYTRA} e {@code LOOK}, arresti, pausa, watchdog, trail finita, ripresa dopo un riavvio, registro non caricato.
 */
class TrailFollowerTest {
	static final int ELYTRA_RADIUS = 80;
	static final int LOOK_RADIUS = 64;

	/** Un driver che registra le chiamate. */
	static final class FakeDriver implements NavDriver {
		final List<String> calls = new ArrayList<>();

		@Override
		public void start(BlockXZ goal) {
			calls.add("start " + goal.x() + " " + goal.z());
		}

		@Override
		public Status tick() {
			return Status.OK;
		}

		@Override
		public void cancel() {
			calls.add("cancel");
		}

		@Override
		public void finish() {
			calls.add("finish");
		}

		long count(String prefix) {
			return calls.stream().filter(c -> c.startsWith(prefix)).count();
		}
	}

	/** I messaggi del runner e del follower. */
	static final class Messages implements NavFeedback, TrailFollower.Feedback {
		final List<String> list = new ArrayList<>();

		@Override
		public void wrongDimension(NavTask head, DimKey playerDim) {
			list.add("wrong_dim");
		}

		@Override
		public void driverUnavailable(NavTask head) {
			list.add("unavailable");
		}

		@Override
		public void driverFailed(NavTask head, BlockXZ goal) {
			list.add("failed");
		}

		@Override
		public void stillRunning(@Nullable NavQueue queue, DimKey playerDim) {
			list.add("still_running");
		}

		@Override
		public void queueFinished(NavQueue queue) {
			list.add("queue_finished");
		}

		@Override
		public void queueEmptied(NavQueue queue) {
			list.add("queue_emptied");
		}

		@Override
		public void taskCompleted(NavTask task) {
			list.add("completed");
		}

		@Override
		public void finishReached(NavTask task, BlockXZ goal) {
			list.add("finish_reached");
		}

		@Override
		public void newGoal(NavTask task, GoalSelector.Goal goal, String navigatorStatus) {
			list.add("goal " + goal.chunkX() + " " + goal.chunkZ());
		}

		@Override
		public void stopped(TrailFollower.Stop reason) {
			list.add("stopped " + reason);
		}

		@Override
		public void goalAbandoned(GoalSelector.Goal goal, int ticks) {
			list.add("abandoned " + ticks);
		}

		@Override
		public void trailEnded(NavTask task) {
			list.add("trail_ended");
		}

		@Override
		public void warmupLost(NavTask task, int needed, int have) {
			list.add("warmup_lost " + needed + " " + have);
		}

		long count(String prefix) {
			return list.stream().filter(c -> c.startsWith(prefix)).count();
		}
	}

	private NavQueues queues;
	private FakeDriver look;
	private FakeDriver elytra;
	private Messages messages;
	private NavReadyGate gate;
	private NavRunner runner;
	private TrailFollower follower;

	@BeforeEach
	void setUp() {
		queues = new NavQueues();
		look = new FakeDriver();
		elytra = new FakeDriver();
		messages = new Messages();
		gate = new NavReadyGate(0);
		runner = new NavRunner(queues, mode -> mode == NavTask.Mode.LOOK ? look : elytra,
				this::reachRadius, messages, gate);
		follower = new TrailFollower(messages, name -> "Trail follower (" + name + ")");
	}

	/** Il raggio del runner come {@code Navigation.reachRadius(NavTask)} (WP-58): quello del follower per la sua azione. */
	private int reachRadius(NavTask t) {
		return follower.reachRadius(t, t.mode() == NavTask.Mode.LOOK ? LOOK_RADIUS : ELYTRA_RADIUS);
	}

	static TrailFollower.Settings settings(FollowNavigatorType type) {
		return settings(type, GoalSelector.TrailType.OLD);
	}

	static TrailFollower.Settings settings(FollowNavigatorType type, GoalSelector.TrailType trail) {
		return new TrailFollower.Settings(type, trail, 64, 300, 0.5, 1.0, 1.5, 0.5, ELYTRA_RADIUS, LOOK_RADIUS);
	}

	/** Un tick come {@code Navigation.tick}: prima il follower, poi il runner. */
	private void tick(DimKey dim, double x, double z, @Nullable TrailChunkLog log, TrailFollower.Settings s) {
		follower.tick(queues, dim, gate.wouldOpen(true, dim, false), x, z, log, s);
		runner.tick(dim, true, x, z);
	}

	/** Un volo lungo +X sulla trail: a ogni passo arrivano i chunk nel raggio visivo. */
	private static final class Flight {
		final TrailScenes.Walk walk;
		final TrailChunkLog log = new TrailChunkLog(8192);
		private int fed;
		double x;
		double z = 8;

		Flight() {
			this(TrailScenes.straightWalk(0, 3, 3000, 10, CellState.OLD));
		}

		Flight(TrailScenes.Walk walk) {
			this.walk = walk;
		}

		/** Gli arrivi fino alla posizione attuale del giocatore. */
		void feed() {
			int step = Math.max(0, Math.min(walk.positions().length - 1, (int) Math.floor(x / 16)));
			for (; fed < walk.arrivalsAt()[step]; fed++) {
				TrailScenes.Arrival a = walk.arrivals().get(fed);
				log.add(a.state(), a.cx(), a.cz());
			}
		}

		/** Il giocatore vola di {@code speed} blocchi verso {@code goal}. */
		void moveTowards(BlockXZ goal, double speed) {
			double dx = goal.x() + 0.5 - x;
			double dz = goal.z() + 0.5 - z;
			double d = Math.hypot(dx, dz);
			if (d <= speed) {
				x = goal.x() + 0.5;
				z = goal.z() + 0.5;
			} else {
				x += dx / d * speed;
				z += dz / d * speed;
			}
		}
	}

	private Flight warmedUp() {
		Flight f = new Flight();
		f.x = 200 * 16 + 8;
		f.feed();
		return f;
	}

	// ------------------------------------------------------------------ avvio

	@Test
	void startRefusals() {
		Flight f = warmedUp();
		TrailFollower.Settings s = settings(FollowNavigatorType.PREDICTIVE);
		// WP-92: l'End ha un registro (qui non ancora caricato); le dimensioni custom no.
		assertEquals(TrailFollower.StartError.NOT_LOADED, follower.start(queues, DimKey.END, 0, 0, null, s).error());
		assertEquals(TrailFollower.StartError.WRONG_DIM,
				follower.start(queues, new DimKey("x:y"), 0, 0, f.log, s).error());
		assertEquals(TrailFollower.StartError.WRONG_DIM, follower.start(queues, null, 0, 0, f.log, s).error());
		assertEquals(TrailFollower.StartError.NOT_LOADED,
				follower.start(queues, DimKey.NETHER, f.x, f.z, null, s).error());
		NavTask other = NavTask.create(NavTask.Kind.GOTO, DimKey.NETHER, NavTask.Mode.ELYTRA, "x",
				List.of(new BlockXZ(0, 0)));
		queues.get(DimKey.NETHER).enqueue(other);
		assertEquals(TrailFollower.StartError.QUEUE_NOT_EMPTY,
				follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s).error());
		queues.get(DimKey.NETHER).clear();

		TrailChunkLog small = new TrailChunkLog(1024);
		for (int x = 0; x < 10; x++) {
			small.add(CellState.OLD, x, 0);
		}
		TrailFollower.Start warm = follower.start(queues, DimKey.NETHER, 0, 0, small, s);
		assertEquals(TrailFollower.StartError.WARMUP, warm.error());
		assertEquals(64, warm.needed());
		assertEquals(10, warm.have());

		// Tanti chunk della trail ma nessuna frontiera: tutti i vicini noti.
		TrailChunkLog closed = new TrailChunkLog(8192);
		for (int x = -1; x <= 100; x++) {
			for (int z = -1; z <= 1; z++) {
				closed.add(z == 0 && x >= 0 && x < 100 ? CellState.OLD : CellState.NEW, x, z);
			}
		}
		assertEquals(TrailFollower.StartError.NO_TRAIL,
				follower.start(queues, DimKey.NETHER, 50 * 16, 8, closed, s).error());
		assertTrue(queues.get(DimKey.NETHER).isEmpty());
		assertNull(follower.trackedTask());
	}

	@Test
	void startQueuesOneFollowActionInTheModeOfTheDimension() {
		Flight f = warmedUp();
		TrailFollower.Start r = follower.start(queues, DimKey.NETHER, f.x, f.z, f.log,
				settings(FollowNavigatorType.PREDICTIVE));
		assertNull(r.error());
		NavTask t = r.task();
		assertNotNull(t);
		assertEquals(NavTask.Kind.TRAIL_FOLLOW, t.kind());
		assertEquals(NavTask.Mode.ELYTRA, t.mode());
		assertEquals("Trail follower (Predictive)", t.label());
		assertEquals(1, t.waypoints().size());
		BlockXZ g = t.currentGoal();
		assertEquals(8, Math.floorMod(g.x(), 16), "centro del chunk");
		assertEquals(8, Math.floorMod(g.z(), 16));
		assertEquals(1, r.position());
		assertSame(queues.get(DimKey.NETHER), r.queue());
		assertEquals(t.id(), follower.trackedTask());

		TrailFollower ow = new TrailFollower(messages, n -> n);
		TrailFollower.Start o = ow.start(queues, DimKey.OVERWORLD, f.x, f.z, f.log, settings(FollowNavigatorType.FRONTIER));
		assertEquals(NavTask.Mode.LOOK, o.task().mode());
		// WP-92: nell'End "guarda lì", nella coda dell'End.
		TrailFollower end = new TrailFollower(messages, n -> n);
		TrailFollower.Start e = end.start(queues, DimKey.END, f.x, f.z, f.log, settings(FollowNavigatorType.FRONTIER));
		assertNull(e.error());
		assertEquals(NavTask.Mode.LOOK, e.task().mode());
		assertEquals(DimKey.END, e.task().dim());
		assertSame(queues.get(DimKey.END), e.queue());
	}

	/**
	 * Dalla voce del menu il primo goal è il punto cliccato (centro del suo chunk), senza warm-up né calcoli; al suo
	 * arrivo il navigatore calcola il successivo, prima del runner.
	 */
	@Test
	void theFirstGoalIsTheClickedPointAndTheNextComesOnArrival() {
		Flight f = warmedUp();
		TrailFollower.Settings s = settings(FollowNavigatorType.PREDICTIVE);
		TrailChunkLog empty = new TrailChunkLog(1024); // niente warm-up: con un punto non serve all'avvio
		TrailFollower.Start r = follower.start(queues, DimKey.NETHER, f.x, f.z, empty, s, new BlockXZ(-1000, 517));
		assertNull(r.error());
		assertEquals(new BlockXZ(-1000 >> 4 << 4 | 8, 517 >> 4 << 4 | 8), r.task().currentGoal());
		assertEquals(NavTask.Kind.TRAIL_FOLLOW, r.task().kind());
		// Gli stessi rifiuti di prima per dimensione e registro non caricato; WP-58: un secondo follower nella coda.
		assertEquals(TrailFollower.StartError.ALREADY_FOLLOWING,
				follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s, new BlockXZ(0, 0)).error());
		assertEquals(TrailFollower.StartError.NOT_LOADED,
				follower.start(queues, DimKey.OVERWORLD, f.x, f.z, null, s, new BlockXZ(0, 0)).error());
		assertEquals(TrailFollower.StartError.WRONG_DIM,
				follower.start(queues, new DimKey("x:y"), f.x, f.z, f.log, s, new BlockXZ(0, 0)).error());

		// Sulla trail: punto cliccato davanti, arrivo, goal calcolato.
		setUp();
		f = warmedUp();
		BlockXZ clicked = new BlockXZ((int) f.x + 1000, 3);
		NavTask first = follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s, clicked).task();
		assertEquals(new BlockXZ(clicked.x() >> 4 << 4 | 8, 8), first.currentGoal());
		queues.resume(DimKey.NETHER);
		NavQueue q = queues.get(DimKey.NETHER);
		boolean replaced = false;
		for (int t = 0; t < 300 && !replaced; t++) {
			double before = com.teoe.map.nav.NavRunner.horizontalDistance(first.currentGoal(), f.x, f.z);
			tick(DimKey.NETHER, f.x, f.z, f.log, s);
			replaced = !q.head().id().equals(first.id());
			assertTrue(replaced ? before < ELYTRA_RADIUS : before >= ELYTRA_RADIUS, "tick " + t + ": " + before);
			f.moveTowards(q.head().currentGoal(), 12);
			f.feed();
		}
		assertTrue(replaced);
		assertEquals(0, elytra.count("finish"));
		assertTrue(queues.isRunning());
	}

	// ------------------------------------------------------------------ sostituzione dei goal

	@Test
	void goalsAreReplacedBeforeTheRunnerWithoutEmptyingTheQueue() {
		for (FollowNavigatorType type : FollowNavigatorType.values()) {
			for (DimKey dim : List.of(DimKey.NETHER, DimKey.OVERWORLD, DimKey.END)) { // End dal WP-92
				setUp();
				Flight f = warmedUp();
				TrailFollower.Settings s = settings(type);
				assertNull(follower.start(queues, dim, f.x, f.z, f.log, s).error());
				NavQueue q = queues.get(dim);
				assertEquals(NavQueues.ResumeResult.STARTED, queues.resume(dim));
				FakeDriver driver = dim.isNether() ? elytra : look;
				List<UUID> seen = new ArrayList<>();
				for (int t = 0; t < 2500; t++) {
					tick(dim, f.x, f.z, f.log, s);
					String what = type + " " + dim.id() + " tick " + t;
					assertEquals(1, q.tasks().size(), what);
					NavTask head = q.head();
					assertEquals(NavTask.Kind.TRAIL_FOLLOW, head.kind(), what);
					// WP-74: il goal nuovo tiene il colore della testa che sostituisce (senza, alternerebbe 0 e 1).
					assertEquals(0, head.color(), what);
					assertTrue(queues.isRunning(), what);
					if (seen.isEmpty() || !seen.getLast().equals(head.id())) {
						seen.add(head.id());
					}
					f.moveTowards(head.currentGoal(), 12);
					f.feed();
				}
				assertTrue(seen.size() >= 8, type + " " + dim.id() + ": goal " + seen.size());
				assertEquals(0, driver.count("finish"), type + " " + dim.id());
				assertEquals(0, driver.count("cancel"), type + " " + dim.id() + ": il pilota non si ferma mai");
				assertEquals(seen.size(), driver.count("start"), "una partenza per goal");
				assertEquals(0, messages.count("queue_finished") + messages.count("completed")
						+ messages.count("queue_emptied") + messages.count("stopped"), messages.list.toString());
				assertTrue(f.x > 1000 * 16, type + " " + dim.id() + ": il giocatore avanza lungo la trail, x = " + f.x);
				assertTrue(Math.abs(f.z) < 16 * 12, "resta vicino alla trail, z = " + f.z);
			}
		}
	}

	// ------------------------------------------------------------------ arresti

	private NavQueue started(Flight f, DimKey dim) {
		assertNull(follower.start(queues, dim, f.x, f.z, f.log, settings(FollowNavigatorType.PREDICTIVE)).error());
		queues.resume(dim);
		tick(dim, f.x, f.z, f.log, settings(FollowNavigatorType.PREDICTIVE));
		return queues.get(dim);
	}

	@Test
	void skipCancelClearAndRemoveStopTheFollower() {
		for (int way = 0; way < 4; way++) {
			setUp();
			Flight f = warmedUp();
			NavQueue q = started(f, DimKey.NETHER);
			NavTask head = q.head();
			switch (way) {
				case 0 -> q.skipGoal();
				case 1 -> q.cancelHead();
				case 2 -> q.clear();
				default -> q.removeGoal(head.id(), 0);
			}
			tick(DimKey.NETHER, f.x, f.z, f.log, settings(FollowNavigatorType.PREDICTIVE));
			assertEquals(1, messages.count("stopped REMOVED"), "modo " + way);
			assertNull(follower.trackedTask());
			assertTrue(q.isEmpty());
			assertFalse(queues.isRunning(), "il runner mette in pausa la coda svuotata");
		}
	}

	@Test
	void anotherQueuedActionStopsTheFollowerAndRuns() {
		Flight f = warmedUp();
		NavQueue q = started(f, DimKey.NETHER);
		NavTask go = NavTask.create(NavTask.Kind.GOTO, DimKey.NETHER, NavTask.Mode.ELYTRA, "vai",
				List.of(new BlockXZ(-5000, 0)));
		q.enqueue(go);
		tick(DimKey.NETHER, f.x, f.z, f.log, settings(FollowNavigatorType.PREDICTIVE));
		assertEquals(1, messages.count("stopped OTHER_ACTION"));
		assertEquals(List.of(go), uncolored(q.tasks()));
		assertTrue(queues.isRunning());
		assertEquals("start -5000 0", elytra.calls.getLast());
		assertNull(follower.trackedTask());
	}

	@Test
	void pauseMeansNoCalculation() {
		Flight f = warmedUp();
		NavQueue q = started(f, DimKey.NETHER);
		UUID id = q.head().id();
		queues.pause();
		BlockXZ g = q.head().currentGoal();
		for (int t = 0; t < 700; t++) {
			tick(DimKey.NETHER, g.x(), g.z(), f.log, settings(FollowNavigatorType.PREDICTIVE));
		}
		assertEquals(id, q.head().id(), "in pausa il goal resta");
		assertEquals(0, messages.count("abandoned"));
		queues.resume(DimKey.NETHER);
		tick(DimKey.NETHER, g.x(), g.z(), f.log, settings(FollowNavigatorType.PREDICTIVE));
		assertNotEquals(id, q.head().id(), "alla ripresa continua");
	}

	@Test
	void closedGateMeansNoCalculation() {
		Flight f = warmedUp();
		NavQueue q = started(f, DimKey.NETHER);
		UUID id = q.head().id();
		BlockXZ g = q.head().currentGoal();
		follower.tick(queues, DimKey.NETHER, false, g.x(), g.z(), f.log, settings(FollowNavigatorType.PREDICTIVE));
		assertEquals(id, q.head().id());
	}

	@Test
	void watchdogAbandonsOnlyWithTheElytra() {
		for (DimKey dim : List.of(DimKey.NETHER, DimKey.OVERWORLD)) {
			setUp();
			Flight f = warmedUp();
			NavQueue q = started(f, dim);
			UUID id = q.head().id();
			for (int t = 0; t < TrailFollower.ABANDON_TIMEOUT_TICKS + 5; t++) {
				tick(dim, f.x, f.z, f.log, settings(FollowNavigatorType.PREDICTIVE)); // fermo
			}
			if (dim.isNether()) {
				assertEquals(1, messages.count("abandoned " + TrailFollower.ABANDON_TIMEOUT_TICKS));
				assertNotEquals(id, q.head().id());
				assertEquals(1, follower.status().abandoned());
			} else {
				assertEquals(0, messages.count("abandoned"), "in LOOK vola il giocatore");
				assertEquals(id, q.head().id());
			}
		}
	}

	@Test
	void trailEndPausesRemovesTheActionAndAsksToDisconnect() {
		TrailChunkLog log = new TrailChunkLog(8192);
		for (int x = -1; x <= 100; x++) {
			for (int z = -5; z <= 5; z++) {
				log.add(z == 0 && x >= 0 ? CellState.OLD : CellState.NEW, x, z);
			}
		}
		TrailFollower.Settings s = settings(FollowNavigatorType.FRONTIER);
		NavTask t = follower.start(queues, DimKey.NETHER, 60 * 16, 8, log, s).task();
		assertEquals(100, t.currentGoal().x() >> 4, "la fine della trail");
		queues.resume(DimKey.NETHER);
		// Il giocatore arriva: intorno alla fine ora è tutto noto, nessuna frontiera.
		for (int z = -5; z <= 5; z++) {
			log.add(CellState.NEW, 101, z);
		}
		BlockXZ g = t.currentGoal();
		tick(DimKey.NETHER, g.x(), g.z(), log, s);
		assertEquals(1, messages.count("trail_ended"));
		assertFalse(queues.isRunning());
		assertTrue(queues.get(DimKey.NETHER).isEmpty());
		assertEquals(0, elytra.count("finish"), "nessun atterraggio: si disconnette");
		assertEquals(0, messages.count("queue_emptied") + messages.count("stopped"));
	}

	@Test
	void lostWarmupPausesAndRemovesTheAction() {
		Flight f = warmedUp();
		NavQueue q = started(f, DimKey.NETHER);
		BlockXZ g = q.head().currentGoal();
		TrailChunkLog empty = new TrailChunkLog(1024); // registro perso dopo un riavvio
		TrailFollower restarted = new TrailFollower(messages, n -> n);
		restarted.tick(queues, DimKey.NETHER, true, g.x(), g.z(), empty, settings(FollowNavigatorType.PREDICTIVE));
		assertEquals(1, messages.count("warmup_lost 64 0"));
		assertFalse(queues.isRunning());
		assertTrue(q.isEmpty());
	}

	// ------------------------------------------------------------------ BOTH (WP-63)

	/** Il warm-up con {@code BOTH} è sulla somma delle due code, all'avvio dall'API e al calcolo del goal. */
	@Test
	void bothWarmsUpOnTheSumOfTheTwoQueues() {
		TrailChunkLog log = new TrailChunkLog(1024);
		for (int x = 0; x < 30; x++) {
			log.add(CellState.OLD, x, 0);
			log.add(CellState.OLD_GEN, x, 1);
		}
		TrailFollower.Settings s = settings(FollowNavigatorType.PREDICTIVE, GoalSelector.TrailType.BOTH);
		TrailFollower.Start warm = follower.start(queues, DimKey.NETHER, 0, 0, log, s);
		assertEquals(TrailFollower.StartError.WARMUP, warm.error());
		assertEquals(64, warm.needed());
		assertEquals(60, warm.have(), "30 + 30");
		for (int x = 30; x < 32; x++) {
			log.add(CellState.OLD, x, 0);
			log.add(CellState.OLD_GEN, x, 1);
		}
		assertNull(follower.start(queues, DimKey.NETHER, 0, 0, log, s).error(), "32 + 32: nessuna coda basta da sola");

		// Al calcolo del goal: il registro perso conta allo stesso modo.
		NavQueue q = queues.get(DimKey.NETHER);
		BlockXZ g = q.head().currentGoal();
		queues.resume(DimKey.NETHER);
		TrailChunkLog half = new TrailChunkLog(1024);
		half.add(CellState.OLD, 0, 0);
		half.add(CellState.OLD_GEN, 1, 0);
		new TrailFollower(messages, n -> n).tick(queues, DimKey.NETHER, true, g.x(), g.z(), half, s);
		assertEquals(1, messages.count("warmup_lost 64 2"));
		assertTrue(q.isEmpty());
	}

	/**
	 * Una trail a tratti OLD e OLD_GEN: con {@code BOTH} il follower passa i cambi di tipo senza lasciare la trail e senza
	 * fermarsi; con {@code OLD} l'OLD_GEN gli è di ostacolo come un NEW, e non arriva dove arriva {@code BOTH}.
	 */
	@Test
	void bothCrossesTheSwitchesBetweenOldAndOldGen() {
		for (FollowNavigatorType type : FollowNavigatorType.values()) {
			setUp();
			double far = flyOnAlternatingTrail(settings(type, GoalSelector.TrailType.BOTH));
			assertEquals(0, messages.count("trail_ended"), type.toString());
			assertTrue(far >= 900 * 16, type + ": fermo a " + far);
			if (type == FollowNavigatorType.SKELETON) {
				continue; // WP-89: Skeleton non riconosce la fine della trail, prosegue anche oltre l'OLD_GEN
			}
			setUp();
			double alone = flyOnAlternatingTrail(settings(type, GoalSelector.TrailType.OLD));
			assertTrue(alone < 900 * 16, type + " con OLD: arrivato a " + alone);
		}
	}

	/** Il volo su tratti di 40 chunk dal chunk 170, in un tratto OLD, fino al chunk 900 o alla fine del follower. */
	private double flyOnAlternatingTrail(TrailFollower.Settings s) {
		Flight f = new Flight(TrailScenes.alternatingWalk(0, 3, 1200, 10, 40));
		f.x = 170 * 16 + 8;
		f.feed();
		NavQueue q = queues.get(DimKey.NETHER);
		assertNull(follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s).error());
		queues.resume(DimKey.NETHER);
		for (int i = 0; i < 20_000 && f.x < 900 * 16 && !q.isEmpty(); i++) {
			tick(DimKey.NETHER, f.x, f.z, f.log, s);
			NavTask head = q.head();
			if (head == null) {
				break;
			}
			if (s.trail() == GoalSelector.TrailType.BOTH && s.navigator() != FollowNavigatorType.SKELETON) {
				assertTrue(Math.abs(head.currentGoal().z() >> 4) <= 2, "goal fuori dalla trail: " + head.currentGoal());
			} else if (s.trail() == GoalSelector.TrailType.BOTH) {
				// WP-89: il goal di Skeleton è proiettato a ~550 blocchi, non su una cella: sulla trail resta il giocatore
				assertTrue(Math.abs((int) Math.floor(f.z) >> 4) <= 2, "giocatore fuori dalla trail: z = " + f.z);
			}
			f.moveTowards(head.currentGoal(), 12);
			f.feed();
		}
		return f.x;
	}

	/** Dopo un riavvio la direzione di {@code BOTH} è quella di prima: stesso ordine di arrivo tra le due code. */
	@Test
	void bothKeepsTheDirectionAcrossARestart() throws java.io.IOException {
		Flight f = new Flight(TrailScenes.alternatingWalk(0, 3, 1000, 10, 7));
		f.x = 400 * 16 + 8;
		f.feed();
		TrailChunkLog log = new TrailChunkLog(8192);
		log.restore(TrailLogFile.decode(TrailLogFile.encode(f.log.snapshot())));
		GoalSelector.TrailType both = GoalSelector.TrailType.BOTH;
		assertArrayEquals(f.log.lastEntries(both, 8192), log.lastEntries(both, 8192));
		double[] dir = GoalSelector.computeDirection(log, both, 64);
		assertArrayEquals(GoalSelector.computeDirection(f.log, both, 64), dir);
		assertTrue(dir[0] > 0.9, "trail lungo +X");
	}

	// ------------------------------------------------------------------ ripresa

	@Test
	void afterARestartTheSavedGoalStaysAndTheNextComesOnArrival() {
		Flight f = warmedUp();
		NavQueue q = started(f, DimKey.NETHER);
		NavTask saved = q.head();

		// "Riavvio": code e registro ricaricati, follower e runner nuovi (navigatore azzerato).
		NavQueues reloaded = new NavQueues();
		reloaded.get(DimKey.NETHER).enqueue(saved);
		reloaded.resume(DimKey.NETHER);
		TrailChunkLog log = new TrailChunkLog(8192);
		log.restore(f.log.snapshot());
		queues = reloaded;
		runner = new NavRunner(queues, mode -> mode == NavTask.Mode.LOOK ? look : elytra,
				this::reachRadius, messages, gate);
		follower = new TrailFollower(messages, n -> n);
		TrailFollower.Settings s = settings(FollowNavigatorType.PREDICTIVE);

		// Registro non ancora caricato: il follower aspetta, il goal resta.
		tick(DimKey.NETHER, f.x, f.z, null, s);
		assertEquals(saved.id(), reloaded.get(DimKey.NETHER).head().id());
		assertNull(follower.trackedTask());

		// Il giocatore vola verso il goal salvato (arrivano i chunk): resta finché non entra nel raggio del runner.
		BlockXZ g = saved.currentGoal();
		Flight resumed = new Flight();
		resumed.x = f.x;
		resumed.feed();
		boolean replaced = false;
		for (int t = 0; t < 400 && !replaced; t++) {
			double before = NavRunner.horizontalDistance(g, resumed.x, resumed.z);
			tick(DimKey.NETHER, resumed.x, resumed.z, resumed.log, s);
			NavTask head = reloaded.get(DimKey.NETHER).head();
			assertNotNull(head, "tick " + t);
			replaced = !head.id().equals(saved.id());
			if (!replaced) {
				assertTrue(before >= ELYTRA_RADIUS, "goal salvato tenuto fuori dal raggio");
				assertEquals(saved.id(), follower.trackedTask(), "azione adottata");
			} else {
				assertTrue(before < ELYTRA_RADIUS, "sostituito solo all'arrivo: " + before);
				assertEquals(NavTask.Kind.TRAIL_FOLLOW, head.kind());
			}
			resumed.moveTowards(g, 12);
			resumed.feed();
		}
		assertTrue(replaced);
		assertTrue(reloaded.isRunning());
		assertEquals(0, elytra.count("finish"));
	}

	@Test
	void withoutTheLoadedLogTheRunnerReachesTheLastGoalAsUsual() {
		Flight f = warmedUp();
		NavQueue q = started(f, DimKey.NETHER);
		BlockXZ g = q.head().currentGoal();
		tick(DimKey.NETHER, g.x(), g.z(), null, settings(FollowNavigatorType.PREDICTIVE));
		assertTrue(q.isEmpty(), "il runner ha raggiunto l'ultimo goal");
		assertEquals(1, elytra.count("finish"), "il pilota atterra");
		assertFalse(queues.isRunning());
		tick(DimKey.NETHER, g.x(), g.z(), null, settings(FollowNavigatorType.PREDICTIVE));
		assertEquals(1, messages.count("stopped REMOVED"));
	}

	@Test
	void theFollowActionOfAnotherDimensionWaits() {
		Flight f = warmedUp();
		NavQueue q = started(f, DimKey.NETHER);
		NavTask head = q.head();
		BlockXZ g = head.currentGoal();
		for (int t = 0; t < 5; t++) {
			tick(DimKey.OVERWORLD, g.x(), g.z(), f.log, settings(FollowNavigatorType.PREDICTIVE));
		}
		assertEquals(List.of(head), q.tasks(), "ferma nella coda del Nether");
		assertEquals(0, messages.count("stopped"));
		tick(DimKey.NETHER, g.x(), g.z(), f.log, settings(FollowNavigatorType.PREDICTIVE));
		assertNotEquals(head.id(), q.head().id(), "al ritorno continua");
	}

	// ------------------------------------------------------------------ WP-92: l'End

	/**
	 * Nell'End il punto cliccato è il primo goal (centro del chunk) nella coda dell'End in {@code LOOK}; al suo arrivo,
	 * nel raggio di "guarda lì", il navigatore calcola il successivo prima del runner; nessun watchdog.
	 */
	@Test
	void inTheEndTheClickedPointIsTheFirstGoalInLookAndTheTrailFollows() {
		for (FollowNavigatorType type : FollowNavigatorType.values()) {
			setUp();
			Flight f = warmedUp();
			TrailFollower.Settings s = settings(type);
			BlockXZ clicked = new BlockXZ((int) f.x + 1000, 3);
			TrailFollower.Start r = follower.start(queues, DimKey.END, f.x, f.z, f.log, s, clicked);
			assertNull(r.error(), type.toString());
			NavTask first = r.task();
			assertEquals(new BlockXZ(clicked.x() >> 4 << 4 | 8, 8), first.currentGoal(), "centro del chunk");
			assertEquals(NavTask.Kind.TRAIL_FOLLOW, first.kind());
			assertEquals(NavTask.Mode.LOOK, first.mode());
			assertEquals(DimKey.END, first.dim());
			NavQueue q = queues.get(DimKey.END);
			assertEquals(List.of(first), uncolored(q.tasks()));
			assertTrue(queues.get(DimKey.OVERWORLD).isEmpty());
			assertTrue(queues.get(DimKey.NETHER).isEmpty());
			assertEquals(NavQueues.ResumeResult.STARTED, queues.resume(DimKey.END));

			List<UUID> seen = new ArrayList<>(List.of(first.id()));
			for (int t = 0; t < 1500; t++) {
				NavTask head = q.head();
				double before = NavRunner.horizontalDistance(head.currentGoal(), f.x, f.z);
				tick(DimKey.END, f.x, f.z, f.log, s);
				NavTask now = q.head();
				assertNotNull(now, type + " tick " + t);
				assertEquals(1, q.tasks().size());
				assertEquals(NavTask.Kind.TRAIL_FOLLOW, now.kind());
				assertEquals(NavTask.Mode.LOOK, now.mode());
				if (!now.id().equals(head.id())) {
					if (head.id().equals(first.id())) {
						assertTrue(before < LOOK_RADIUS, "il punto cliccato si chiude nel raggio di LOOK: " + before);
					}
					seen.add(now.id());
				}
				f.moveTowards(now.currentGoal(), 12);
				f.feed();
			}
			assertTrue(seen.size() >= 8, type + ": goal " + seen.size());
			assertTrue(queues.isRunning());
			assertEquals(0, look.count("finish"), type.toString());
			assertEquals(0, look.count("cancel"), type.toString());
			assertTrue(elytra.calls.isEmpty(), "nell'End niente elytra");
			assertEquals(0, follower.status().noProgress(), "nessun watchdog in LOOK");
			assertTrue(f.x > clicked.x(), type + ": il giocatore avanza lungo la trail, x = " + f.x);
		}
	}

	/**
	 * Nell'End: ripresa dopo un riavvio (il goal salvato resta e il successivo arriva al suo arrivo), attesa finché il
	 * giocatore è in un'altra dimensione, <i>sempre l'ultima</i> con un'azione accodata dopo, come in Overworld.
	 */
	@Test
	void inTheEndTheFollowerResumesWaitsInOtherDimensionsAndStaysLast() {
		Flight f = warmedUp();
		TrailFollower.Settings s = settings(FollowNavigatorType.PREDICTIVE);
		NavQueue q = started(f, DimKey.END);
		NavTask saved = q.head();
		assertEquals(NavTask.Mode.LOOK, saved.mode());

		// "Riavvio": code e registro ricaricati, follower e runner nuovi.
		NavQueues reloaded = new NavQueues();
		reloaded.get(DimKey.END).enqueue(saved);
		reloaded.resume(DimKey.END);
		queues = reloaded;
		runner = new NavRunner(queues, mode -> mode == NavTask.Mode.LOOK ? look : elytra,
				this::reachRadius, messages, gate);
		follower = new TrailFollower(messages, n -> n);
		tick(DimKey.END, f.x, f.z, null, s);
		assertEquals(saved.id(), reloaded.get(DimKey.END).head().id(), "registro non caricato: il goal resta");
		assertNull(follower.trackedTask());

		// Giocatore in Overworld: l'azione dell'End resta ferma.
		BlockXZ g = saved.currentGoal();
		for (int t = 0; t < 5; t++) {
			tick(DimKey.OVERWORLD, g.x(), g.z(), f.log, s);
		}
		assertEquals(List.of(saved), reloaded.get(DimKey.END).tasks());
		assertNull(follower.trackedTask());

		// Di nuovo nell'End, fuori dal raggio: adottata; vola verso il goal salvato (arrivano i chunk) e al suo arrivo,
		// nel raggio di LOOK, il goal successivo.
		Flight resumed = new Flight();
		resumed.x = f.x;
		resumed.feed();
		assertTrue(NavRunner.horizontalDistance(g, resumed.x, resumed.z) >= LOOK_RADIUS);
		NavTask next = saved;
		for (int t = 0; t < 400 && next.id().equals(saved.id()); t++) {
			double before = NavRunner.horizontalDistance(g, resumed.x, resumed.z);
			tick(DimKey.END, resumed.x, resumed.z, resumed.log, s);
			next = reloaded.get(DimKey.END).head();
			assertNotNull(next, "tick " + t + " " + messages.list);
			if (next.id().equals(saved.id())) {
				assertEquals(saved.id(), follower.trackedTask(), "azione adottata");
				assertTrue(before >= LOOK_RADIUS, "goal salvato tenuto fuori dal raggio");
			} else {
				assertTrue(before < LOOK_RADIUS, "sostituito solo all'arrivo: " + before);
			}
			resumed.moveTowards(g, 12);
			resumed.feed();
		}
		assertNotEquals(saved.id(), next.id(), "al ritorno continua");
		assertEquals(NavTask.Kind.TRAIL_FOLLOW, next.kind());
		assertEquals(NavTask.Mode.LOOK, next.mode());
		assertEquals(DimKey.END, next.dim());
		assertTrue(reloaded.isRunning());
		assertEquals(0, look.count("finish"));
		assertEquals(0, messages.count("stopped"));

		// Sempre l'ultima: un'azione accodata dopo nella coda dell'End lo toglie.
		NavTask after = NavTask.create(NavTask.Kind.GOTO, DimKey.END, NavTask.Mode.LOOK, "guarda",
				List.of(new BlockXZ(0, 0)));
		reloaded.get(DimKey.END).enqueue(after);
		tick(DimKey.OVERWORLD, 0, 0, f.log, s);
		assertEquals(List.of(after), uncolored(reloaded.get(DimKey.END).tasks()));
		assertEquals(1, messages.count("stopped OTHER_ACTION"));
		assertNull(follower.trackedTask());
	}

	// ------------------------------------------------------------------ WP-58: in fondo alla coda

	private static NavTask gotoTask(DimKey dim, int x, int z) {
		return NavTask.create(NavTask.Kind.GOTO, dim, NavTask.Mode.ELYTRA, "vai", List.of(new BlockXZ(x, z)));
	}

	/**
	 * Dal menu il follower si accoda in fondo a una coda non vuota: aspetta senza calcoli, il runner esegue le azioni
	 * prima senza atterrare né andare in pausa alla fine della penultima, poi il follower parte dal punto cliccato.
	 */
	@Test
	void fromTheMenuTheFollowerWaitsAtTheEndOfTheQueueAndThenFollows() {
		Flight f = warmedUp();
		TrailFollower.Settings s = settings(FollowNavigatorType.PREDICTIVE);
		NavQueue q = queues.get(DimKey.NETHER);
		NavTask go = gotoTask(DimKey.NETHER, (int) f.x + 400, 8);
		q.enqueue(go);
		BlockXZ clicked = new BlockXZ((int) f.x + 1200, 3);
		TrailFollower.Start r = follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s, clicked);
		assertNull(r.error());
		NavTask follow = r.task();
		assertEquals(2, r.position(), "posizione in coda come le altre azioni");
		assertEquals(List.of(go, follow), uncolored(q.tasks()));
		assertEquals(follow.id(), follower.trackedTask());
		assertNull(follower.goalDirection(), "goal nel punto cliccato: nessuna direzione");
		assertEquals(NavQueues.ResumeResult.STARTED, queues.resume(DimKey.NETHER));

		boolean replaced = false;
		for (int t = 0; t < 2000 && !replaced; t++) {
			boolean waiting = q.head().id().equals(go.id());
			tick(DimKey.NETHER, f.x, f.z, f.log, s);
			NavTask head = q.head();
			assertNotNull(head, "tick " + t);
			if (waiting) {
				assertEquals(1, messages.count("goal"), "in attesa nessun goal calcolato, tick " + t);
				assertEquals(0, follower.status().noProgress(), "in attesa nessun watchdog");
			}
			replaced = head.kind() == NavTask.Kind.TRAIL_FOLLOW && !head.id().equals(follow.id());
			assertTrue(queues.isRunning(), "tick " + t);
			f.moveTowards(head.currentGoal(), 12);
			f.feed();
		}
		assertTrue(replaced, "il follower ha calcolato il goal dopo il punto cliccato");
		assertEquals(1, q.tasks().size());
		assertEquals(1, messages.count("completed"), "il goto");
		assertEquals(0, elytra.count("finish"), "nessun atterraggio alla fine della penultima azione");
		assertEquals(0, messages.count("queue_finished") + messages.count("stopped"), messages.list.toString());
		assertTrue(elytra.calls.contains("start " + go.currentGoal().x() + " " + go.currentGoal().z()));
		assertTrue(elytra.calls.contains("start " + follow.currentGoal().x() + " " + follow.currentGoal().z()));
	}

	/** Un secondo follower nella stessa coda si rifiuta; l'API con la coda non vuota resta rifiutata. */
	@Test
	void aSecondFollowerIsRefusedAndTheApiStillNeedsAnEmptyQueue() {
		Flight f = warmedUp();
		TrailFollower.Settings s = settings(FollowNavigatorType.PREDICTIVE);
		NavQueue q = queues.get(DimKey.NETHER);
		NavTask go = gotoTask(DimKey.NETHER, 0, 0);
		q.enqueue(go);
		assertEquals(TrailFollower.StartError.QUEUE_NOT_EMPTY,
				follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s).error(), "API: solo con la coda vuota");
		NavTask follow = follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s, new BlockXZ(5000, 0)).task();
		assertEquals(TrailFollower.StartError.ALREADY_FOLLOWING,
				follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s, new BlockXZ(9000, 0)).error());
		assertEquals(TrailFollower.StartError.QUEUE_NOT_EMPTY,
				follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s).error());
		assertEquals(List.of(go, follow), uncolored(q.tasks()), "coda invariata");
		assertEquals(follow.id(), follower.trackedTask(), "il primo resta seguito");
		// Nell'altra coda si può (come prima: il follower segue l'ultimo avviato).
		assertNull(follower.start(queues, DimKey.OVERWORLD, f.x, f.z, f.log, s, new BlockXZ(0, 0)).error());
	}

	/**
	 * Il follower resta sempre l'ultima azione: un'azione accodata dopo lo toglie, anche in pausa e nella coda
	 * dell'altra dimensione; anche un'azione {@code TRAIL_FOLLOW} che il follower non segue (ripresa dopo un riavvio).
	 */
	@Test
	void anActionQueuedAfterTheFollowerRemovesItEvenPausedAndInTheOtherQueue() {
		Flight f = warmedUp();
		TrailFollower.Settings s = settings(FollowNavigatorType.PREDICTIVE);
		NavQueue q = started(f, DimKey.NETHER);
		queues.pause();
		NavTask go = gotoTask(DimKey.NETHER, -5000, 0);
		q.enqueue(go);
		tick(DimKey.NETHER, f.x, f.z, f.log, s);
		assertEquals(1, messages.count("stopped OTHER_ACTION"));
		assertEquals(List.of(go), uncolored(q.tasks()));
		assertNull(follower.trackedTask());
		assertNull(follower.goalDirection());

		// In attesa in fondo alla coda del Nether, giocatore in Overworld, gate chiuso.
		setUp();
		f = warmedUp();
		NavQueue nether = queues.get(DimKey.NETHER);
		NavTask first = gotoTask(DimKey.NETHER, 100, 0);
		nether.enqueue(first);
		follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s, new BlockXZ(0, 0));
		NavTask after = gotoTask(DimKey.NETHER, 200, 0);
		nether.enqueue(after);
		follower.tick(queues, DimKey.OVERWORLD, false, 0, 0, f.log, s);
		assertEquals(List.of(first, after), uncolored(nether.tasks()));
		assertEquals(1, messages.count("stopped OTHER_ACTION"));
		assertNull(follower.trackedTask());

		// Un'azione del follower non seguita (riavvio) con un'altra dopo: tolta anche lei.
		setUp();
		NavQueue ow = queues.get(DimKey.OVERWORLD);
		NavTask saved = NavTask.create(NavTask.Kind.TRAIL_FOLLOW, DimKey.OVERWORLD, NavTask.Mode.LOOK, "follow",
				List.of(new BlockXZ(8, 8)));
		NavTask look = NavTask.create(NavTask.Kind.GOTO, DimKey.OVERWORLD, NavTask.Mode.LOOK, "guarda",
				List.of(new BlockXZ(800, 8)));
		ow.enqueue(saved);
		ow.enqueue(look);
		tick(DimKey.NETHER, 0, 0, null, s);
		assertEquals(List.of(look), uncolored(ow.tasks()));
		assertEquals(1, messages.count("stopped OTHER_ACTION"));
	}

	/**
	 * La direzione della trail si salva al calcolo del goal (dalla stima del registro di quel momento) e non cambia fino
	 * al goal successivo, anche con chunk nuovi nel registro; nessuna direzione per un goal adottato.
	 */
	@Test
	void theDirectionIsSavedWhenTheGoalIsComputedAndHeldUntilTheNext() {
		Flight f = warmedUp();
		TrailFollower.Settings s = settings(FollowNavigatorType.PREDICTIVE);
		NavTask t = follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s).task();
		TrailFollower.GoalDirection d = follower.goalDirection();
		assertNotNull(d);
		assertEquals(t.id(), d.task());
		double[] expected = GoalSelector.computeDirection(f.log, GoalSelector.TrailType.OLD, 64);
		assertEquals(expected[0], d.dx(), 1e-12);
		assertEquals(expected[1], d.dz(), 1e-12);
		assertTrue(d.dx() > 0.9, "trail lungo +X: " + d);

		queues.resume(DimKey.NETHER);
		NavQueue q = queues.get(DimKey.NETHER);
		int fed = f.log.size(CellState.OLD);
		boolean replaced = false;
		for (int i = 0; i < 400 && !replaced; i++) {
			tick(DimKey.NETHER, f.x, f.z, f.log, s);
			replaced = !q.head().id().equals(t.id());
			if (!replaced) {
				assertSame(d, follower.goalDirection(), "fissa fino al goal successivo, tick " + i);
			}
			f.moveTowards(q.head().currentGoal(), 12);
			f.feed();
		}
		assertTrue(replaced);
		assertTrue(f.log.size(CellState.OLD) > fed, "intanto sono arrivati chunk nuovi");
		TrailFollower.GoalDirection next = follower.goalDirection();
		assertNotNull(next);
		assertEquals(q.head().id(), next.task(), "direzione del goal nuovo");

		// Adozione dopo un riavvio: il goal salvato non ha una direzione.
		TrailFollower restarted = new TrailFollower(messages, n -> n);
		restarted.tick(queues, DimKey.NETHER, true, f.x, f.z, f.log, s);
		assertEquals(q.head().id(), restarted.trackedTask());
		assertNull(restarted.goalDirection());
	}

	/**
	 * Dopo una previsione fallita il goal (il candidato) si raggiunge con metà del raggio, anche dal runner: fuori da
	 * metà raggio né il follower né il runner chiudono la coda; dentro, il follower calcola il goal successivo.
	 */
	@Test
	void afterAFailedPredictionTheGoalIsReachedWithHalfTheRadiusAlsoByTheRunner() {
		Flight f = warmedUp();
		TrailFollower.Settings s = settings(FollowNavigatorType.PREDICTIVE);
		NavQueue q = queues.get(DimKey.NETHER);
		NavTask first = follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s).task();
		assertEquals(ELYTRA_RADIUS, follower.reachRadius(first, ELYTRA_RADIUS), "previsione: raggio pieno");
		queues.resume(DimKey.NETHER);

		// Il giocatore arriva sul goal previsto senza chunk nuovi della trail: previsione fallita, goal = il candidato.
		BlockXZ g = first.currentGoal();
		tick(DimKey.NETHER, g.x() + 0.5, g.z() + 0.5, f.log, s);
		NavTask back = q.head();
		assertNotEquals(first.id(), back.id());
		assertTrue(follower.status().navigatorStatus().endsWith("following candidate"),
				follower.status().navigatorStatus());
		assertEquals(ELYTRA_RADIUS / 2, follower.reachRadius(back, ELYTRA_RADIUS));
		assertEquals(ELYTRA_RADIUS, follower.reachRadius(gotoTask(DimKey.NETHER, 0, 0), ELYTRA_RADIUS),
				"le altre azioni: raggio della modalità");
		assertEquals(8, TrailFollower.reducedRadius(16), "con il minimo della config");
		assertEquals(40, TrailFollower.reducedRadius(81), "per difetto");

		// Intanto la trail arriva fino al punto raggiunto: dopo il candidato si può prevedere di nuovo.
		f.x = g.x() + 0.5;
		f.feed();
		BlockXZ c = back.currentGoal();
		for (int i = 0; i < 3; i++) {
			tick(DimKey.NETHER, c.x() + 0.5 - 60, c.z() + 0.5, f.log, s); // fuori da 40, dentro 80
		}
		assertEquals(back.id(), q.head().id(), "né il follower né il runner chiudono il goal");
		assertEquals(0, elytra.count("finish"));
		assertEquals(0, messages.count("completed") + messages.count("queue_finished"));
		assertTrue(queues.isRunning());

		tick(DimKey.NETHER, c.x() + 0.5 - 30, c.z() + 0.5, f.log, s);
		NavTask next = q.head();
		assertNotNull(next);
		assertNotEquals(back.id(), next.id(), "il follower ha calcolato il goal successivo");
		assertEquals(List.of(next), q.tasks());
		assertEquals(NavTask.Kind.TRAIL_FOLLOW, next.kind());
		assertEquals(ELYTRA_RADIUS, follower.reachRadius(next, ELYTRA_RADIUS), "di nuovo una previsione");
		assertEquals(0, elytra.count("finish"));
		assertTrue(queues.isRunning());
	}

	// ------------------------------------------------------------------ WP-89: Skeleton

	/** Le opzioni con Skeleton e la vista {@code view} (chunk). */
	static TrailFollower.Settings skeleton(int view) {
		return new TrailFollower.Settings(FollowNavigatorType.SKELETON, GoalSelector.TrailType.OLD, 64, 300, 0.5, 1.0,
				1.5, 0.5, ELYTRA_RADIUS, LOOK_RADIUS, view);
	}

	/**
	 * Con Skeleton ogni goal lo sostituisce il follower prima del runner, sempre oltre la vista e il raggio: il runner
	 * non chiude mai un goal, una partenza del pilota per goal.
	 */
	@Test
	void skeletonGoalsAreReplacedByTheFollowerBeyondTheViewAndTheRadius() {
		Flight f = warmedUp();
		TrailFollower.Settings s = skeleton(10);
		NavTask first = follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s).task();
		assertNotNull(first);
		assertEquals("Trail follower (Skeleton)", first.label());
		assertEquals(NavQueues.ResumeResult.STARTED, queues.resume(DimKey.NETHER));
		NavQueue q = queues.get(DimKey.NETHER);
		double min = Math.max(ELYTRA_RADIUS, 16 * 10) + 80;
		assertTrue(NavRunner.horizontalDistance(first.currentGoal(), f.x, f.z) >= min);
		int replaced = 0;
		for (int t = 0; t < 2500; t++) {
			UUID before = q.head().id();
			tick(DimKey.NETHER, f.x, f.z, f.log, s);
			assertEquals(1, q.tasks().size(), "tick " + t);
			NavTask head = q.head();
			if (!head.id().equals(before)) {
				replaced++;
				double d = NavRunner.horizontalDistance(head.currentGoal(), f.x, f.z);
				assertTrue(d >= min, "goal a " + d + " blocchi, tick " + t);
			}
			f.moveTowards(head.currentGoal(), 12);
			f.feed();
		}
		assertTrue(replaced >= 20, "goal " + replaced);
		assertEquals(replaced + 1, elytra.count("start"), "una partenza per goal");
		assertEquals(0, elytra.count("finish") + elytra.count("cancel"));
		assertEquals(0, messages.count("completed") + messages.count("queue_finished") + messages.count("stopped")
				+ messages.count("trail_ended"), messages.list.toString());
		assertTrue(f.x > 1000 * 16, "avanza lungo la trail, x = " + f.x);
		assertTrue(Math.abs(f.z) < 16 * 12, "resta vicino alla trail, z = " + f.z);
	}

	/** La freccia del goal è la direzione con cui Skeleton ha proiettato il goal, non la stima della trail. */
	@Test
	void withSkeletonTheArrowIsTheNavigatorDirection() {
		Flight f = warmedUp();
		TrailFollower.Settings s = skeleton(10);
		NavTask t = follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s).task();
		TrailFollower.GoalDirection d = follower.goalDirection();
		assertNotNull(d);
		assertEquals(t.id(), d.task());
		// Lo stesso navigatore con lo stesso contesto del follower al suo primo tick.
		SkeletonNavigator twin = new SkeletonNavigator();
		NavContext ctx = new NavContext();
		ctx.log = f.log;
		ctx.trailType = GoalSelector.TrailType.OLD;
		ctx.playerX = f.x;
		ctx.playerZ = f.z;
		ctx.playerChunkX = (int) Math.floor(f.x) >> 4;
		ctx.playerChunkZ = (int) Math.floor(f.z) >> 4;
		ctx.directionWindow = 64;
		ctx.reachRadius = ELYTRA_RADIUS;
		ctx.viewRadius = 10;
		GoalSelector.Goal g = twin.nextGoal(ctx);
		assertEquals(TrailFollower.goalBlock(g), t.currentGoal());
		assertArrayEquals(twin.goalDirection(), new double[]{d.dx(), d.dz()});

		queues.resume(DimKey.NETHER);
		NavQueue q = queues.get(DimKey.NETHER);
		for (int i = 0; i < 600; i++) {
			tick(DimKey.NETHER, f.x, f.z, f.log, s);
			NavTask head = q.head();
			TrailFollower.GoalDirection a = follower.goalDirection();
			assertNotNull(a);
			assertEquals(head.id(), a.task());
			if (a != d) {
				// una freccia nuova: punta al goal nuovo dal giocatore di quel tick
				double gx = head.currentGoal().x() + 0.5 - f.x;
				double gz = head.currentGoal().z() + 0.5 - f.z;
				assertTrue((gx * a.dx() + gz * a.dz()) / Math.hypot(gx, gz) > Math.cos(Math.toRadians(3)), "tick " + i);
				d = a;
			}
			f.moveTowards(head.currentGoal(), 12);
			f.feed();
		}
	}

	/** Dal menu il punto cliccato si raggiunge (raggio del runner) prima del primo goal di Skeleton. */
	@Test
	void withSkeletonTheClickedPointIsReachedFirst() {
		Flight f = warmedUp();
		TrailFollower.Settings s = skeleton(10);
		BlockXZ clicked = new BlockXZ((int) f.x + 1000, 3);
		NavTask first = follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, s, clicked).task();
		assertNull(follower.goalDirection());
		queues.resume(DimKey.NETHER);
		NavQueue q = queues.get(DimKey.NETHER);
		boolean replaced = false;
		for (int t = 0; t < 300 && !replaced; t++) {
			double before = NavRunner.horizontalDistance(first.currentGoal(), f.x, f.z);
			tick(DimKey.NETHER, f.x, f.z, f.log, s);
			replaced = !q.head().id().equals(first.id());
			assertTrue(replaced ? before < ELYTRA_RADIUS : before >= ELYTRA_RADIUS, "tick " + t + ": " + before);
			if (replaced) {
				assertTrue(NavRunner.horizontalDistance(q.head().currentGoal(), f.x, f.z)
						>= Math.max(ELYTRA_RADIUS, 16 * 10) + 80, "poi un goal di Skeleton");
			}
			f.moveTowards(q.head().currentGoal(), 12);
			f.feed();
		}
		assertTrue(replaced);
		assertEquals(0, elytra.count("finish"));
		assertNotNull(follower.goalDirection());
	}

	/** Le opzioni con il costruttore di prima del WP-89 hanno la vista non nota. */
	@Test
	void settingsWithoutTheViewHaveViewZero() {
		assertEquals(0, settings(FollowNavigatorType.PREDICTIVE).viewRadius());
		assertEquals(7, skeleton(7).viewRadius());
		assertEquals(settings(FollowNavigatorType.SKELETON), skeleton(0));
	}

	// ------------------------------------------------------------------ WP-90: opzioni di Skeleton

	/** Le opzioni con Skeleton, la vista 10 e margine e tolleranza dati. */
	static TrailFollower.Settings skeleton(int margin, int tolerance) {
		return new TrailFollower.Settings(FollowNavigatorType.SKELETON, GoalSelector.TrailType.OLD, 64, 300, 0.5, 1.0,
				1.5, 0.5, ELYTRA_RADIUS, LOOK_RADIUS, 10, margin, tolerance);
	}

	/** I costruttori di prima (10 e 11 argomenti) danno i default di Skeleton: margine 290, tolleranza 10. */
	@Test
	void oldSettingsConstructorsGiveTheSkeletonDefaults() {
		for (TrailFollower.Settings s : List.of(settings(FollowNavigatorType.PREDICTIVE), skeleton(7))) {
			assertEquals(290, s.skeletonGoalMargin());
			assertEquals(10, s.skeletonTurnTolerance());
		}
		assertEquals(skeleton(10), skeleton(290, 10));
	}

	/**
	 * Margine e tolleranza vanno dalle opzioni al contesto dei navigatori a ogni tick: il primo goal di Skeleton sta a
	 * {@code max(raggio, 16 · vista) + margine + 13} blocchi; un cambio vale dal goal successivo, senza ricreare il
	 * navigatore.
	 */
	@Test
	void skeletonOptionsReachTheNavigatorContext() {
		Flight f = warmedUp();
		TrailFollower.Settings far = skeleton(1000, 30);
		NavTask first = follower.start(queues, DimKey.NETHER, f.x, f.z, f.log, far).task();
		assertNotNull(first);
		assertEquals(1000, follower.context().skeletonGoalMargin);
		assertEquals(30, follower.context().skeletonTurnTolerance);
		assertEquals(Math.max(ELYTRA_RADIUS, 16 * 10) + 1000 + 13,
				NavRunner.horizontalDistance(first.currentGoal(), f.x, f.z), 12);

		queues.resume(DimKey.NETHER);
		NavQueue q = queues.get(DimKey.NETHER);
		TrailFollower.Settings near = skeleton(50, 5);
		tick(DimKey.NETHER, f.x, f.z, f.log, near);
		assertEquals(50, follower.context().skeletonGoalMargin);
		assertEquals(5, follower.context().skeletonTurnTolerance);
		boolean replaced = false;
		for (int t = 0; t < 3000 && !replaced; t++) {
			UUID before = q.head().id();
			tick(DimKey.NETHER, f.x, f.z, f.log, near);
			if (!q.head().id().equals(before)) {
				replaced = true;
				assertEquals(Math.max(ELYTRA_RADIUS, 16 * 10) + 50 + 13,
						NavRunner.horizontalDistance(q.head().currentGoal(), f.x, f.z), 12, "il goal dopo il cambio");
			}
			f.moveTowards(q.head().currentGoal(), 12);
			f.feed();
		}
		assertTrue(replaced);
	}
}
