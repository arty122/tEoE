package com.teoe.map.nav;

import static com.teoe.map.nav.NavTestTasks.uncolored;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.teoe.map.action.MapAction;
import com.teoe.map.action.PointContext;
import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.NavActions.Destination;
import com.teoe.map.nav.NavActions.FinishAction;
import com.teoe.map.nav.NavActions.GotoAction;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * <i>Finisci qui</i> (WP-22): esecuzione nel {@link NavRunner} (driver fermato con {@code cancel}, azione tolta,
 * navigazione in pausa, disconnessione chiesta una volta), file delle code, rientro in pausa, destinazione dell'azione e
 * marker del layer. Senza Minecraft.
 */
class NavFinishTest {
	private static final int LOOK_RADIUS = 64;
	private static final int ELYTRA_RADIUS = 80;
	private static final WorldId WORLD = WorldId.ofServer("play.example.org");

	@TempDir
	Path root;
	private IoExecutor io;
	private NavQueues queues;
	private NavQueue ow;
	private NavQueue nether;
	private NavQueueTest.FakeDriver look;
	private NavQueueTest.FakeDriver elytra;
	private NavQueueTest.Messages messages;
	private NavRunner runner;

	@BeforeEach
	void setUp() {
		io = new IoExecutor();
		look = new NavQueueTest.FakeDriver();
		elytra = new NavQueueTest.FakeDriver();
		messages = new NavQueueTest.Messages();
		useQueues(new NavQueues());
	}

	@AfterEach
	void tearDown() {
		io.close();
	}

	private void useQueues(NavQueues q) {
		queues = q;
		ow = q.get(DimKey.OVERWORLD);
		nether = q.get(DimKey.NETHER);
		runner = new NavRunner(q, mode -> mode == NavTask.Mode.LOOK ? look : elytra,
				t -> t.mode() == NavTask.Mode.LOOK ? LOOK_RADIUS : ELYTRA_RADIUS, messages);
	}

	private static NavTask finish(DimKey dim, int x, int z) {
		return NavTask.create(NavTask.Kind.FINISH, dim, NavActions.modeFor(dim), "F " + x + " " + z,
				List.of(new BlockXZ(x, z)));
	}

	private static NavTask goTo(DimKey dim, String label, int x, int z) {
		return NavTask.create(NavTask.Kind.GOTO, dim, NavActions.modeFor(dim), label,
				List.of(new BlockXZ(x, z)));
	}

	private long finishes() {
		return messages.list.stream().filter(m -> m.startsWith("finish ")).count();
	}

	// ------------------------------------------------------------------ runner

	@Test
	void reachedFinishCancelsTheDriverPausesAndDisconnectsOnce() {
		NavTask a = goTo(DimKey.OVERWORLD, "A", 1000, 0);
		NavTask f = finish(DimKey.OVERWORLD, 2000, 0);
		NavTask b = goTo(DimKey.OVERWORLD, "B", 3000, 0);
		ow.enqueue(a);
		ow.enqueue(f);
		ow.enqueue(b);
		queues.resume(DimKey.OVERWORLD);

		runner.tick(DimKey.OVERWORLD, 0, 0);
		runner.tick(DimKey.OVERWORLD, 1000, 0); // A raggiunta
		runner.tick(DimKey.OVERWORLD, 1500, 0);
		assertEquals(new BlockXZ(2000, 0), look.goal, "si va verso il Finisci qui come verso un goal qualsiasi");
		assertEquals(0, finishes());

		runner.tick(DimKey.OVERWORLD, 1950, 0); // 50 < 64: raggiunto
		assertEquals(1, look.count("cancel"), "driver fermato con cancel");
		assertEquals(0, look.count("finish"), "nessun finish: niente atterraggio");
		assertNull(look.goal);
		assertNull(runner.activeDriver());
		assertEquals(List.of(b), uncolored(ow.tasks()), "Finisci qui tolto, l'azione dopo resta in coda");
		assertFalse(queues.isRunning());
		assertEquals(List.of("completed A", "finish F 2000 0 2000 0"), messages.list);

		for (int i = 0; i < 5; i++) {
			runner.tick(DimKey.OVERWORLD, 1950, 0);
		}
		assertEquals(1, finishes(), "una volta sola");
		assertEquals(List.of(b), uncolored(ow.tasks()));
		assertEquals(1, look.count("start 2000 0"));
		assertEquals(0, look.count("start 3000 0"), "in pausa non si insegue l'azione dopo");
	}

	@Test
	void finishAsLastGoalOfTheQueueCancelsTheElytraInsteadOfFinishing() {
		nether.enqueue(finish(DimKey.NETHER, 0, 1000));
		queues.resume(DimKey.NETHER);
		runner.tick(DimKey.NETHER, 0, 0);
		runner.tick(DimKey.NETHER, 0, 950); // 50 < 80
		assertEquals(1, elytra.count("cancel"), "anche in volo: cancel, non l'atterraggio del pilota");
		assertEquals(0, elytra.count("finish"));
		assertTrue(nether.isEmpty());
		assertFalse(queues.isRunning());
		assertEquals(1, finishes());
		runner.tick(DimKey.NETHER, 0, 950);
		assertEquals(List.of("finish F 0 1000 0 1000"), messages.list, "né coda finita né svuotata");
	}

	@Test
	void finishNotYetReachedDoesNotDisconnect() {
		ow.enqueue(finish(DimKey.OVERWORLD, 1000, 0));
		queues.resume(DimKey.OVERWORLD);
		runner.tick(DimKey.OVERWORLD, 0, 0);
		runner.tick(DimKey.OVERWORLD, 1000 - LOOK_RADIUS - 1, 0);
		assertEquals(0, finishes());
		assertTrue(queues.isRunning());
		assertEquals(new BlockXZ(1000, 0), look.goal);
		queues.pause();
		runner.tick(DimKey.OVERWORLD, 1000, 0); // dentro il raggio ma in pausa
		assertEquals(0, finishes(), "in pausa non si raggiungono goal");
	}

	@Test
	void alreadyInsideTheRadiusDisconnectsOnTheFirstTick() {
		ow.enqueue(finish(DimKey.OVERWORLD, 10, 10));
		queues.resume(DimKey.OVERWORLD);
		runner.tick(DimKey.OVERWORLD, 0, 0);
		assertEquals(1, finishes());
		assertTrue(ow.isEmpty());
		assertEquals(List.of(), look.calls, "nessun driver avviato");
	}

	@Test
	void theNavigationIsPaused() {
		ow.enqueue(finish(DimKey.OVERWORLD, 0, 0));
		ow.enqueue(goTo(DimKey.OVERWORLD, "B", 500, 0));
		nether.enqueue(goTo(DimKey.NETHER, "N", 5, 5));
		queues.resume(DimKey.OVERWORLD);
		runner.tick(DimKey.OVERWORLD, 0, 0);
		assertEquals(1, finishes());
		assertFalse(queues.isRunning(), "lo stato è uno solo: vale per tutte le code");
		runner.tick(DimKey.NETHER, 0, 0);
		assertTrue(elytra.calls.isEmpty(), "entrando nel Nether non parte nulla");
	}

	@Test
	void skipCancelAndClearOnAFinishNeverDisconnect() {
		// Salta (keybind): il goal corrente della testa.
		ow.enqueue(finish(DimKey.OVERWORLD, 1000, 0));
		NavTask b = goTo(DimKey.OVERWORLD, "B", 0, 1000);
		ow.enqueue(b);
		queues.resume(DimKey.OVERWORLD);
		runner.tick(DimKey.OVERWORLD, 0, 0);
		ow.skipGoal();
		assertEquals(List.of(b), uncolored(ow.tasks()));
		runner.tick(DimKey.OVERWORLD, 1000, 0); // dove era il Finisci qui
		assertTrue(queues.isRunning());

		// Annulla (keybind) e Svuota.
		ow.clear();
		ow.enqueue(finish(DimKey.OVERWORLD, 1000, 0));
		queues.resume(DimKey.OVERWORLD);
		ow.cancelHead();
		runner.tick(DimKey.OVERWORLD, 1000, 0);
		ow.enqueue(finish(DimKey.OVERWORLD, 1000, 0));
		queues.resume(DimKey.OVERWORLD);
		ow.clear();
		runner.tick(DimKey.OVERWORLD, 1000, 0);

		// Click destro sul goal: Salta, Annulla questa azione, Svuota la coda.
		for (String id : List.of(NavGoalActions.SKIP_ID, NavGoalActions.CANCEL_TASK_ID, NavGoalActions.CLEAR_ID)) {
			NavTask f = finish(DimKey.OVERWORLD, 1000, 0);
			ow.enqueue(f);
			ow.enqueue(goTo(DimKey.OVERWORLD, "C", 0, -1000));
			queues.resume(DimKey.OVERWORLD);
			runner.tick(DimKey.OVERWORLD, 0, 0);
			Checkpoint marker = NavLayer.checkpointOf(new NavQueue.GoalRef(f, 0));
			MapAction<PointContext> action = NavGoalActions.all(() -> queues).stream()
					.filter(a -> a.id().equals(id)).findFirst().orElseThrow();
			action.execute(new PointContext(WORLD, DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 1000, 0,
					CellState.OLD, marker));
			assertNull(ow.get(f.id()), id);
			runner.tick(DimKey.OVERWORLD, 1000, 0);
			ow.clear();
		}
		assertEquals(0, finishes());
	}

	// ------------------------------------------------------------------ file e rientro

	private Path dir() {
		return root.resolve("teoe_map").resolve(WORLD.folderName());
	}

	private NavQueueStore openLoaded() throws Exception {
		NavQueueStore s = NavQueueStore.open(WORLD, dir(), io, Runnable::run);
		s.loaded().get(5, TimeUnit.SECONDS);
		return s;
	}

	private JsonObject rootJson() throws Exception {
		return JsonParser.parseString(Files.readString(dir().resolve(NavQueueStore.FILE_NAME))).getAsJsonObject();
	}

	private @Nullable JsonObject queueJson(DimKey dim) throws Exception {
		JsonObject q = JsonParser.parseString(Files.readString(dir().resolve(NavQueueStore.FILE_NAME)))
				.getAsJsonObject().getAsJsonObject("queues");
		return q.has(dim.id()) ? q.getAsJsonObject(dim.id()) : null;
	}

	@Test
	void finishRoundTripsInTheFile() {
		NavTask f = new NavTask(UUID.randomUUID(), NavTask.Kind.FINISH, DimKey.NETHER, NavTask.Mode.ELYTRA,
				"Finisci qui 120 -34", List.of(new BlockXZ(120, -34)), 0, 1);
		Map<DimKey, List<NavTask>> content = new LinkedHashMap<>();
		content.put(DimKey.NETHER, List.of(goTo(DimKey.NETHER, "N", 1, 2).withColor(0), f));
		content.put(DimKey.END, List.of(finish(DimKey.END, -5, 7).withColor(0)));
		String json = NavQueueStore.toJson(content);
		assertTrue(json.contains("\"kind\": \"FINISH\""), json);
		assertEquals(content, NavQueueStore.fromJson(json).queues());
	}

	@Test
	void afterTheFinishTheFileHasNoRunningQueue() throws Exception {
		NavQueueStore s = openLoaded();
		useQueues(s.queues());
		ow.enqueue(finish(DimKey.OVERWORLD, 0, 0));
		NavTask b = goTo(DimKey.OVERWORLD, "B", 500, 0);
		ow.enqueue(b);
		queues.resume(DimKey.OVERWORLD);
		s.flush().get(5, TimeUnit.SECONDS);
		assertTrue(rootJson().get("running").getAsBoolean());

		runner.tick(DimKey.OVERWORLD, 0, 0);
		assertEquals(1, finishes());
		s.flush().get(5, TimeUnit.SECONDS);
		assertFalse(rootJson().has("running"), "al rientro la navigazione è in pausa");
		JsonObject q = queueJson(DimKey.OVERWORLD);
		assertNotNull(q);
		assertEquals(1, q.getAsJsonArray("tasks").size(), "resta solo l'azione dopo il Finisci qui");

		NavQueueStore again = openLoaded();
		assertFalse(again.queues().isRunning());
		assertEquals(List.of(b), uncolored(again.queue(DimKey.OVERWORLD).tasks()));
	}

	@Test
	void finishDuringTheWaitAfterJoinPausesForTheNextJoin() throws Exception {
		// Sessione precedente: navigazione attiva alla disconnessione, con un Finisci qui in testa al Nether.
		NavQueueStore before = openLoaded();
		before.queue(DimKey.NETHER).enqueue(finish(DimKey.NETHER, 0, 0));
		before.queue(DimKey.NETHER).enqueue(goTo(DimKey.NETHER, "N", 5000, 0));
		before.queues().resume(DimKey.NETHER);
		before.flush().get(5, TimeUnit.SECONDS);

		// Rientro: attiva; dopo l'attesa il goal è già raggiunto.
		NavQueueStore s = openLoaded();
		assertTrue(s.queues().isRunning());
		useQueues(s.queues());
		runner = new NavRunner(queues, mode -> mode == NavTask.Mode.LOOK ? look : elytra,
				t -> t.mode() == NavTask.Mode.LOOK ? LOOK_RADIUS : ELYTRA_RADIUS, messages, new NavReadyGate());
		for (int i = 0; i < NavReadyGate.WAIT_TICKS - 1; i++) {
			runner.tick(DimKey.NETHER, 0, 0);
		}
		assertEquals(0, finishes(), "nessun goal prima dell'attesa");
		runner.tick(DimKey.NETHER, 0, 0);
		assertEquals(1, finishes());
		s.flush().get(5, TimeUnit.SECONDS);
		assertFalse(rootJson().has("running"));
		assertFalse(openLoaded().queues().isRunning());
	}

	// ------------------------------------------------------------------ azione

	private static PointContext point(DimKey viewDim, Set<DimKey> dataDims, int x, int z) {
		return new PointContext(WORLD, viewDim, dataDims, x, z, CellState.OLD, null);
	}

	@Test
	void destinationIsTheSameAsGoto() {
		Set<DimKey> overlay = Set.of(DimKey.OVERWORLD, DimKey.NETHER);
		DimKey moon = new DimKey("mymod:moon");
		List<PointContext> views = List.of(point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 1608, -40),
				point(DimKey.NETHER, Set.of(DimKey.NETHER), 200, 8), point(DimKey.END, Set.of(DimKey.END), 1000, -8),
				point(moon, Set.of(moon), 0, 0), point(DimKey.OVERWORLD, overlay, 1608, -40));
		List<DimKey> players = new ArrayList<>(List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END, moon));
		players.add(null);
		for (PointContext ctx : views) {
			for (DimKey player : players) {
				String what = ctx.viewDim().id() + " " + ctx.dataDims().size() + " " + player;
				assertEquals(NavActions.destination(ctx, player), FinishAction.destination(ctx, player), what);
				NavQueues gq = new NavQueues();
				NavQueues fq = new NavQueues();
				List<NavActions.Queued> gotos = new ArrayList<>();
				List<NavActions.Queued> fins = new ArrayList<>();
				Destination gd = GotoAction.run(ctx, gq, player, gotos::add);
				Destination fd = FinishAction.run(ctx, fq, player, fins::add);
				assertEquals(gd, fd, what);
				assertEquals(gotos.size(), fins.size(), what);
				if (!fins.isEmpty()) {
					NavTask g = gotos.getFirst().task();
					NavTask f = fins.getFirst().task();
					assertEquals(NavTask.Kind.FINISH, f.kind());
					assertEquals(g.dim(), f.dim(), what);
					assertEquals(g.mode(), f.mode(), what);
					assertEquals(g.waypoints(), f.waypoints(), what);
					assertFalse(fq.isRunning(), "la navigazione non parte");
				}
				assertEquals(GotoAction.isAvailable(ctx, true), FinishAction.isAvailable(ctx, true));
				assertFalse(FinishAction.isAvailable(ctx, false), "senza sessione");
			}
		}
		// Casi espliciti: overlay con il giocatore nel Nether → coordinate ÷8; con il giocatore nell'End → errore.
		PointContext ov = point(DimKey.OVERWORLD, overlay, 1608, -40);
		NavQueues q = new NavQueues();
		List<NavActions.Queued> out = new ArrayList<>();
		assertEquals(new Destination(DimKey.NETHER, null), FinishAction.run(ov, q, DimKey.NETHER, out::add));
		assertEquals(List.of(new BlockXZ(201, -5)), out.getFirst().task().waypoints());
		assertEquals(new Destination(null, Destination.OVERLAY_WRONG_DIM),
				FinishAction.destination(ov, DimKey.END));
	}

	// ------------------------------------------------------------------ layer

	@Test
	void theFinishMarkerIsRecognisableAndHitLikeTheOthers() {
		MapView view = new MapView("ow", Component.literal("OW"), DimKey.OVERWORLD, List.of());
		Camera cam = new Camera();
		cam.setViewport(200, 200, 1);
		cam.setPixelsPerChunk(4);
		cam.centerOn(0, 0);
		NavTask a = goTo(DimKey.OVERWORLD, "A", 8, 8);
		NavTask f = finish(DimKey.OVERWORLD, 168, -40);
		ow.enqueue(a);
		ow.enqueue(f);
		ow.enqueue(goTo(DimKey.OVERWORLD, "C", -160, 160));

		List<NavLayer.Marker> m = NavLayer.place(queues, Set.of(DimKey.OVERWORLD), view, cam);
		assertEquals(3, m.size());
		assertFalse(m.get(0).isFinish());
		assertTrue(m.get(1).isFinish());
		assertFalse(m.get(2).isFinish());
		assertEquals(2, m.get(1).number());
		assertTrue(m.get(1).radius() > m.get(2).radius(), "più grande di un goal normale non corrente");

		// Hit-test: blocco (168, -40) → (142, 90), raggio di 6 px come gli altri goal.
		Checkpoint hit = NavLayer.hitTest(queues, Set.of(DimKey.OVERWORLD), view, cam, 145, 92);
		assertNotNull(hit);
		assertEquals(NavQueue.goalId(f, 0), hit.id());
		assertEquals(NavLayer.PALETTE[1], hit.argb());
		assertEquals(168, hit.blockX());
		assertEquals(-40, hit.blockZ());
		assertNull(NavLayer.hitTest(queues, Set.of(DimKey.OVERWORLD), view, cam, 142 + 7, 90));
		assertNotNull(queues.goalFor(hit.id()), "le azioni sui goal lo riconoscono");

		// In testa: goal corrente, più grande ancora.
		ow.cancelHead();
		NavLayer.Marker head = NavLayer.place(queues, Set.of(DimKey.OVERWORLD), view, cam).getFirst();
		assertTrue(head.isFinish());
		assertTrue(head.isHeadGoal());
		assertTrue(head.radius() > m.get(1).radius());
		assertTrue(head.radius() >= m.get(0).radius(), "almeno come il goal corrente normale");
	}
}
