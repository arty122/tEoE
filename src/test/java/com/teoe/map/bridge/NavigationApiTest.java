package com.teoe.map.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.api.BlockPos2;
import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.FollowResult;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.NavAction;
import com.teoe.map.api.NavigationApi;
import com.teoe.map.api.ResumeResult;
import com.teoe.map.api.SessionInfo;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavActions;
import com.teoe.map.nav.NavDriver;
import com.teoe.map.nav.NavFeedback;
import com.teoe.map.nav.NavQueue;
import com.teoe.map.nav.NavQueueStore;
import com.teoe.map.nav.NavQueues;
import com.teoe.map.nav.NavReadyGate;
import com.teoe.map.nav.NavRunner;
import com.teoe.map.nav.NavTask;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.nav.plan.RowSweepPlanner;
import com.teoe.map.storage.IoExecutor;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

/** {@link NavigationApiImpl} (WP-49): accodamento, piena libertà sulle azioni, stato, thread, sessione. */
class NavigationApiTest {
	@TempDir
	Path root;
	private IoExecutor io;
	private FakeHost host;
	private ApiRuntime runtime;
	private NavigationApi nav;

	@BeforeEach
	void setUp() throws Exception {
		io = new IoExecutor();
		host = new FakeHost(io, root).open();
		runtime = new ApiRuntime(host);
		nav = new TeoeMapApiImpl("mymod", runtime).navigation();
	}

	@AfterEach
	void tearDown() {
		host.close();
		io.close();
	}

	private NavQueues queues() {
		return Objects.requireNonNull(host.navigation).queues();
	}

	private NavQueue queue(DimKey dim) {
		return Objects.requireNonNull(queues().get(dim));
	}

	/** Un'azione del giocatore, come dal menu. */
	private NavTask playerGoal(DimKey dim, int... xz) {
		List<BlockXZ> points = new ArrayList<>();
		for (int i = 0; i < xz.length; i += 2) {
			points.add(new BlockXZ(xz[i], xz[i + 1]));
		}
		NavTask t = NavTask.create(NavTask.Kind.GOTO, dim, dim.isNether() ? NavTask.Mode.ELYTRA : NavTask.Mode.LOOK,
				"del giocatore", points);
		queue(dim).enqueue(t);
		return t;
	}

	@Test
	void everyKindIsQueuedWithItsUuid() {
		UUID g = nav.addGoal(MapDimension.NETHER, 100, -200);
		UUID l = nav.addGoal(MapDimension.OVERWORLD, 1, 2, "  Casa  ");
		UUID f = nav.finishAt(MapDimension.END, 5, 6);
		UUID s = nav.spiral(MapDimension.OVERWORLD, 0, 0, 2, 4);
		UUID a = nav.scanArea(MapDimension.OVERWORLD, new ChunkArea(10, 10, 0, 0), 3);
		UUID e = nav.spiral(MapDimension.END, 100, -50, 1, 2);

		NavAction goal = nav.task(g).orElseThrow();
		assertEquals(NavAction.Kind.GOTO, goal.kind());
		assertEquals(MapDimension.NETHER, goal.dim());
		assertEquals(List.of(new BlockPos2(100, -200)), goal.goals());
		assertEquals(0, goal.position());
		assertEquals(NavTask.Mode.ELYTRA, queue(DimKey.NETHER).tasks().getFirst().mode(), "modalità dalla dimensione");

		assertEquals("Casa", nav.task(l).orElseThrow().label());
		assertEquals(NavAction.Kind.FINISH, nav.task(f).orElseThrow().kind());
		NavAction spiral = nav.task(s).orElseThrow();
		assertEquals(NavAction.Kind.SPIRAL, spiral.kind());
		assertEquals(1, spiral.position());
		assertTrue(spiral.goals().size() > 2);
		// WP-73: spirale anche nell'End, "guarda lì", dopo il Finisci qui.
		NavAction endSpiral = nav.task(e).orElseThrow();
		assertEquals(NavAction.Kind.SPIRAL, endSpiral.kind());
		assertEquals(MapDimension.END, endSpiral.dim());
		assertEquals(1, endSpiral.position());
		assertEquals(new BlockPos2(100, -50), endSpiral.goals().getFirst());
		assertEquals(NavTask.Mode.LOOK, queue(DimKey.END).tasks().get(1).mode());
		NavAction area = nav.task(a).orElseThrow();
		assertEquals(NavAction.Kind.AREA_SCAN, area.kind());
		assertEquals(2, area.position());
		// Come Carica l'area: dall'angolo più vicino al giocatore, in (0, 0).
		assertEquals(Conversions.toApi(RowSweepPlanner.plan(new ChunkRect(0, 0, 10, 10), 3, new BlockXZ(0, 0))
				.getFirst()), area.goals().getFirst());
		assertEquals(8, area.goals().getFirst().x());

		assertEquals(List.of(l, s, a), nav.tasks(MapDimension.OVERWORLD).stream().map(NavAction::id).toList());
		assertEquals(NavTask.Mode.LOOK, queue(DimKey.OVERWORLD).tasks().getFirst().mode());
		assertFalse(nav.isRunning(), "accodare non fa partire nulla");
	}

	@Test
	void invalidArgumentsAreRejected() {
		MapDimension custom = new MapDimension("mymod:mining");
		assertFalse(nav.hasQueue(custom));
		assertTrue(nav.hasQueue(MapDimension.END));
		assertThrows(IllegalArgumentException.class, () -> nav.addGoal(custom, 0, 0));
		assertThrows(IllegalArgumentException.class, () -> nav.clear(custom));
		assertEquals(List.of(), nav.tasks(custom));
		assertThrows(IllegalArgumentException.class, () -> nav.spiral(MapDimension.NETHER, 0, 0, 0, 4));
		assertThrows(IllegalArgumentException.class, () -> nav.spiral(MapDimension.NETHER, 0, 0, 101, 4));
		assertThrows(IllegalArgumentException.class, () -> nav.spiral(MapDimension.NETHER, 0, 0, 2, 65));
		assertThrows(IllegalArgumentException.class, () -> nav.scanArea(MapDimension.NETHER, new ChunkArea(0, 0, 1, 1),
				2));
		assertThrows(IllegalArgumentException.class, () -> nav.scanArea(MapDimension.END, new ChunkArea(0, 0, 1, 1),
				0));
		assertEquals(0, queues().taskCount());
	}

	@Test
	void playerActionsAreFreeToTouch() {
		NavTask head = playerGoal(DimKey.OVERWORLD, 0, 0, 100, 0, 200, 0);
		NavTask second = playerGoal(DimKey.OVERWORLD, 1, 1, 2, 2);
		UUID mod = nav.addGoal(MapDimension.OVERWORLD, 5, 5);

		// skipGoal sulla testa: avanza (come il tasto Salta).
		assertTrue(nav.skipGoal(head.id()));
		assertEquals(1, nav.task(head.id()).orElseThrow().index());
		// skipGoal su un'azione non in testa: toglie il suo goal corrente.
		assertTrue(nav.skipGoal(second.id()));
		assertEquals(List.of(new BlockPos2(2, 2)), nav.task(second.id()).orElseThrow().goals());
		// Un'azione a un goal si toglie.
		assertTrue(nav.skipGoal(mod));
		assertTrue(nav.task(mod).isEmpty());

		assertTrue(nav.removeGoal(head.id(), 2));
		assertEquals(List.of(new BlockPos2(0, 0), new BlockPos2(100, 0)), nav.task(head.id()).orElseThrow().goals());
		assertFalse(nav.removeGoal(head.id(), 5));
		assertFalse(nav.removeGoal(head.id(), -1));

		assertTrue(nav.cancel(second.id()));
		assertFalse(nav.cancel(second.id()));
		assertFalse(nav.skipGoal(UUID.randomUUID()));

		playerGoal(DimKey.NETHER, 7, 7);
		nav.addGoal(MapDimension.NETHER, 8, 8);
		assertEquals(2, nav.clear(MapDimension.NETHER));
		assertEquals(0, nav.clear(MapDimension.NETHER));
		assertEquals(1, queues().taskCount());
	}

	@Test
	void pauseAndResumeWithTheirResults() {
		assertFalse(nav.pause(), "era già in pausa");
		assertEquals(ResumeResult.EMPTY, nav.resume());
		nav.addGoal(MapDimension.OVERWORLD, 0, 0);
		assertEquals(ResumeResult.STARTED, nav.resume());
		assertTrue(nav.isRunning());
		assertEquals(ResumeResult.ALREADY_RUNNING, nav.resume());
		assertTrue(nav.pause());
		host.playerDim = new DimKey("mymod:mining");
		assertEquals(ResumeResult.NO_QUEUE, nav.resume());
		host.playerDim = null;
		assertEquals(ResumeResult.NO_SESSION, nav.resume());
	}

	@Test
	void emptyingThePlayerQueueLeavesTheRunnerMessagesOnly() {
		// Nessun toast dall'API: le pause automatiche e i loro messaggi sono quelli del runner.
		List<String> messages = new ArrayList<>();
		NavRunner runner = new NavRunner(queues(), mode -> new IdleDriver(), mode -> 10, new Recorder(messages),
				new NavReadyGate(0));
		UUID id = nav.addGoal(MapDimension.OVERWORLD, 1000, 1000);
		assertEquals(ResumeResult.STARTED, nav.resume());
		runner.tick(DimKey.OVERWORLD, true, 0, 0);
		assertTrue(nav.cancel(id));
		runner.tick(DimKey.OVERWORLD, true, 0, 0);
		assertFalse(nav.isRunning());
		assertEquals(List.of("queue_emptied minecraft:overworld"), messages);
	}

	@Test
	void changesAreNotified() {
		AtomicInteger calls = new AtomicInteger();
		queues().addListener(() -> runtime.navigationChanges.dispatch(Runnable::run)); // GameHost in gioco
		nav.onChange(calls::incrementAndGet);
		UUID id = nav.addGoal(MapDimension.OVERWORLD, 0, 0);
		nav.resume();
		nav.cancel(id);
		assertEquals(3, calls.get());
	}

	@Test
	void followTrailMapsTheFollowerResult() {
		host.followResult = null;
		assertEquals(FollowResult.NO_SESSION, nav.followTrail());
		host.followResult = new TrailFollower.Start(null, null, 0, TrailFollower.StartError.WARMUP, 8, 2);
		assertEquals(FollowResult.WARMUP, nav.followTrail());
		NavTask t = NavTask.create(NavTask.Kind.TRAIL_FOLLOW, DimKey.NETHER, NavTask.Mode.ELYTRA, "follow",
				List.of(new BlockXZ(8, 8)));
		host.followResult = new TrailFollower.Start(t, queue(DimKey.NETHER), 1, null, 0, 0);
		assertEquals(FollowResult.STARTED, nav.followTrail());
		assertEquals(3, host.followCalls);
	}

	/**
	 * WP-92: dal menu il follower va anche nell'End, dall'API no (l'API pubblica non cambia): con il giocatore nell'End
	 * {@code WRONG_DIM} come prima, senza chiedere al follower di partire; senza sessione resta {@code NO_SESSION}.
	 */
	@Test
	void followTrailInTheEndIsStillWrongDim() {
		NavTask t = NavTask.create(NavTask.Kind.TRAIL_FOLLOW, DimKey.END, NavTask.Mode.LOOK, "follow",
				List.of(new BlockXZ(8, 8)));
		host.followResult = new TrailFollower.Start(t, queue(DimKey.END), 1, null, 0, 0);
		host.playerDim = DimKey.END;
		assertEquals(FollowResult.WRONG_DIM, nav.followTrail());
		assertEquals(0, host.followCalls, "il follower non parte");
		assertTrue(queue(DimKey.END).isEmpty());
		// Overworld e Nether come prima.
		host.playerDim = DimKey.NETHER;
		assertEquals(FollowResult.STARTED, nav.followTrail());
		assertEquals(1, host.followCalls);
		host.playerDim = DimKey.END;
		host.close();
		host.followResult = null; // in gioco Navigation.tryStartFollow senza sessione
		assertEquals(FollowResult.NO_SESSION, nav.followTrail());
	}

	@Test
	void netherTrailScanCompletesWithTheTaskOrFailsAtSessionEnd() {
		CompletableFuture<UUID> ok = nav.scanNetherTrails(new ChunkArea(0, 0, 9, 9));
		assertEquals(List.of(new ChunkRect(0, 0, 9, 9)), host.trailScans);
		UUID id = UUID.randomUUID();
		host.trailResults.getFirst().complete(id);
		assertSame(id, ok.join());

		CompletableFuture<UUID> pending = nav.scanNetherTrails(new ChunkArea(0, 0, 1, 1));
		Object session = new Object();
		runtime.syncSession(session, new SessionInfo("a"));
		runtime.syncSession(null, null);
		CompletionException e = assertThrows(CompletionException.class, pending::join);
		assertTrue(e.getCause() instanceof IllegalStateException);
		assertFalse(pending.complete(UUID.randomUUID()));
	}

	/**
	 * WP-91, S3 (decisione dell'operatore): dall'API le scansioni partono come prima, dal giocatore (×8 dal Nether per
	 * le trail) o dal centro dell'area, anche con la coda non vuota; solo il menu parte dall'ultimo goal della coda.
	 */
	@Test
	void apiScansKeepTheStartOfBeforeEvenWithAQueue() {
		playerGoal(DimKey.OVERWORLD, 30_000, 30_000);
		playerGoal(DimKey.END, 30_000, 30_000);
		ChunkRect rect = new ChunkRect(0, 0, 10, 10);

		UUID a = nav.scanArea(MapDimension.OVERWORLD, new ChunkArea(10, 10, 0, 0), 3);
		BlockXZ fromPlayer = RowSweepPlanner.plan(rect, 3, new BlockXZ(0, 0)).getFirst();
		BlockXZ fromLastGoal = RowSweepPlanner.plan(rect, 3, new BlockXZ(30_000, 30_000)).getFirst();
		assertFalse(fromPlayer.equals(fromLastGoal), "il caso distingue le due regole");
		assertEquals(Conversions.toApi(fromPlayer), nav.task(a).orElseThrow().goals().getFirst());
		// Giocatore in Overworld, coda dell'End: il centro dell'area, non l'ultimo goal della coda dell'End.
		UUID e = nav.scanArea(MapDimension.END, new ChunkArea(10, 10, 0, 0), 3);
		BlockXZ center = new BlockXZ(RowSweepPlanner.center(5), RowSweepPlanner.center(5));
		assertEquals(Conversions.toApi(RowSweepPlanner.plan(rect, 3, center).getFirst()),
				nav.task(e).orElseThrow().goals().getFirst());

		ChunkRect nether = new ChunkRect(0, 0, 9, 9);
		nav.scanNetherTrails(new ChunkArea(0, 0, 9, 9));
		host.playerDim = DimKey.NETHER;
		host.playerPos = new BlockXZ(100, -50);
		nav.scanNetherTrails(new ChunkArea(0, 0, 9, 9));
		assertEquals(List.of(new BlockXZ(0, 0), new BlockXZ(800, -400)), host.trailStarts,
				"giocatore in Overworld, poi ×8 dal Nether; mai l'ultimo goal della coda Overworld");
		assertFalse(NavActions.trailScanStart(nether, queue(DimKey.OVERWORLD), DimKey.NETHER, host.playerPos)
				.equals(host.trailStarts.getLast()), "il menu partirebbe dall'ultimo goal");
	}

	@Test
	void modificationsOnlyFromTheMainThread() {
		UUID id = nav.addGoal(MapDimension.OVERWORLD, 0, 0);
		host.mainThread = false;
		assertThrows(IllegalStateException.class, () -> nav.addGoal(MapDimension.OVERWORLD, 0, 0));
		assertThrows(IllegalStateException.class, () -> nav.cancel(id));
		assertThrows(IllegalStateException.class, () -> nav.clear(MapDimension.OVERWORLD));
		assertThrows(IllegalStateException.class, nav::pause);
		assertThrows(IllegalStateException.class, nav::resume);
		assertThrows(IllegalStateException.class, nav::followTrail);
		assertThrows(IllegalStateException.class, () -> nav.scanNetherTrails(new ChunkArea(0, 0, 1, 1)));
		assertEquals(1, nav.tasks(MapDimension.OVERWORLD).size(), "le letture sì");
		assertTrue(nav.task(id).isPresent());
	}

	@Test
	void withoutSession() {
		host.close();
		assertEquals(List.of(), nav.tasks(MapDimension.OVERWORLD));
		assertTrue(nav.task(UUID.randomUUID()).isEmpty());
		assertFalse(nav.isRunning());
		assertThrows(IllegalStateException.class, () -> nav.addGoal(MapDimension.OVERWORLD, 0, 0));
		assertThrows(IllegalStateException.class, () -> nav.cancel(UUID.randomUUID()));
		assertThrows(IllegalStateException.class, nav::pause);
		assertThrows(IllegalStateException.class, () -> nav.scanNetherTrails(new ChunkArea(0, 0, 1, 1)));
		assertEquals(ResumeResult.NO_SESSION, nav.resume());
		assertEquals(FollowResult.NO_SESSION, nav.followTrail());
	}

	@Test
	void beforeLoadingOnlyEnqueuingWorks() throws Exception {
		// Lo store non ancora caricato: il caricamento si applica con un executor che teniamo fermo.
		List<Runnable> mainTasks = new ArrayList<>();
		NavQueueStore loading = NavQueueStore.open(FakeHost.WORLD, root.resolve("altro"), io, mainTasks::add);
		host.navigation = loading;
		UUID id = nav.addGoal(MapDimension.OVERWORLD, 0, 0);
		assertThrows(IllegalStateException.class, () -> nav.cancel(id));
		assertThrows(IllegalStateException.class, () -> nav.clear(MapDimension.OVERWORLD));
		assertThrows(IllegalStateException.class, nav::pause);
		assertEquals(ResumeResult.NO_SESSION, nav.resume());
		io.drain().join();
		mainTasks.forEach(Runnable::run);
		assertTrue(loading.isLoaded());
		assertEquals(List.of(id), nav.tasks(MapDimension.OVERWORLD).stream().map(NavAction::id).toList());
		assertTrue(nav.cancel(id));
	}

	/** Un driver che non arriva mai. */
	private static final class IdleDriver implements NavDriver {
		@Override
		public void start(BlockXZ goal) {
		}

		@Override
		public Status tick() {
			return Status.OK;
		}

		@Override
		public void cancel() {
		}

		@Override
		public void finish() {
		}
	}

	/** I messaggi del runner. */
	private record Recorder(List<String> list) implements NavFeedback {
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
			list.add("queue_finished " + queue.dim().id());
		}

		@Override
		public void queueEmptied(NavQueue queue) {
			list.add("queue_emptied " + queue.dim().id());
		}

		@Override
		public void taskCompleted(NavTask task) {
			list.add("completed");
		}

		@Override
		public void finishReached(NavTask task, BlockXZ goal) {
			list.add("finish");
		}
	}
}
