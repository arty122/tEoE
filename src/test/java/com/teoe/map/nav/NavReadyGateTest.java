package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.storage.IoExecutor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * L'attesa a mondo pronto ({@link NavReadyGate}) e il rientro nel mondo con lo stato globale della navigazione (WP-28):
 * uno {@link NavQueueStore} vero su una cartella temporanea, un {@link NavRunner} con driver finti e il cancello di
 * {@link NavReadyGate#WAIT_TICKS} tick; la disconnessione che non mette in pausa e non cambia il file.
 */
class NavReadyGateTest {
	private static final WorldId WORLD = WorldId.ofServer("play.example.org");

	@TempDir
	Path root;
	private IoExecutor io;
	private NavQueueTest.FakeDriver look;
	private NavQueueTest.FakeDriver elytra;
	private NavQueueTest.Messages messages;

	@BeforeEach
	void setUp() {
		io = new IoExecutor();
		look = new NavQueueTest.FakeDriver();
		elytra = new NavQueueTest.FakeDriver();
		messages = new NavQueueTest.Messages();
	}

	@AfterEach
	void tearDown() {
		io.close();
	}

	private Path dir() {
		return root.resolve("teoe_map").resolve(WORLD.folderName());
	}

	private Path file() {
		return dir().resolve(NavQueueStore.FILE_NAME);
	}

	private NavQueueStore openLoaded() throws Exception {
		NavQueueStore s = NavQueueStore.open(WORLD, dir(), io, Runnable::run);
		s.loaded().get(5, TimeUnit.SECONDS);
		return s;
	}

	/** Il runner di {@link Navigation}: attesa di {@link NavReadyGate#WAIT_TICKS} tick. */
	private NavRunner runnerOf(NavQueueStore s) {
		return new NavRunner(s.queues(), mode -> mode == NavTask.Mode.LOOK ? look : elytra,
				t -> t.mode() == NavTask.Mode.LOOK ? 64 : 80, messages, new NavReadyGate());
	}

	private static NavTask ow(int x, int z) {
		return NavTask.create(NavTask.Kind.GOTO, DimKey.OVERWORLD, NavTask.Mode.LOOK, "OW", List.of(new BlockXZ(x, z)));
	}

	private static NavTask nether(int x, int z) {
		return NavTask.create(NavTask.Kind.GOTO, DimKey.NETHER, NavTask.Mode.ELYTRA, "Nether",
				List.of(new BlockXZ(x, z)));
	}

	/** WP-47: {@link NavReadyGate#wouldOpen} dice in anticipo, senza cambiare lo stato, cosa farà il tick. */
	@Test
	void wouldOpenPredictsTheTick() {
		NavReadyGate gate = new NavReadyGate(3);
		Random rnd = new Random(47);
		DimKey[] dims = {DimKey.OVERWORLD, DimKey.NETHER, null};
		for (int i = 0; i < 2000; i++) {
			boolean ready = rnd.nextInt(6) != 0;
			DimKey dim = dims[rnd.nextInt(10) == 0 ? rnd.nextInt(3) : 0];
			boolean reset = rnd.nextInt(15) == 0;
			boolean predicted = gate.wouldOpen(ready, dim, reset);
			assertEquals(predicted, gate.wouldOpen(ready, dim, reset), "senza effetti");
			if (reset) {
				gate.reset();
			}
			assertEquals(predicted, gate.tick(ready, dim), "passo " + i);
		}
		NavReadyGate open = new NavReadyGate(0);
		assertTrue(open.wouldOpen(true, DimKey.NETHER, true));
		assertFalse(open.wouldOpen(false, DimKey.NETHER, false));
	}

	/**
	 * La sessione prima della disconnessione: una coda del Nether e una dell'Overworld, navigazione attiva se
	 * {@code running}; il file salvato. Lo store si lascia senza chiuderlo, come fa {@link Navigation} al DISCONNECT.
	 */
	private void previousSession(boolean running) throws Exception {
		NavQueueStore s = openLoaded();
		s.queue(DimKey.NETHER).enqueue(nether(10_000, 0));
		s.queue(DimKey.OVERWORLD).enqueue(ow(10_000, 0));
		if (running) {
			assertEquals(NavQueues.ResumeResult.STARTED, s.queues().resume(DimKey.NETHER));
		}
		s.flush().get(5, TimeUnit.SECONDS);
	}

	private JsonObject rootJson() throws Exception {
		return JsonParser.parseString(Files.readString(file())).getAsJsonObject();
	}

	private static void ticks(NavRunner r, DimKey dim, int n) {
		for (int i = 0; i < n; i++) {
			r.tick(dim, 0, 0);
		}
	}

	@Test
	void gateCountsConsecutiveReadyTicksInTheSameDimension() {
		NavReadyGate g = new NavReadyGate(3);
		assertFalse(g.tick(true, DimKey.NETHER));
		assertFalse(g.tick(true, DimKey.NETHER));
		assertTrue(g.tick(true, DimKey.NETHER));
		assertTrue(g.tick(true, DimKey.NETHER), "resta aperto");
		assertFalse(g.tick(true, DimKey.OVERWORLD), "cambio di dimensione: azzera");
		assertFalse(g.tick(true, DimKey.OVERWORLD));
		assertFalse(g.tick(false, DimKey.OVERWORLD), "non pronto: azzera");
		assertFalse(g.tick(true, DimKey.OVERWORLD));
		assertFalse(g.tick(true, DimKey.OVERWORLD));
		assertTrue(g.tick(true, DimKey.OVERWORLD));
		g.reset();
		assertFalse(g.tick(true, DimKey.OVERWORLD));
		assertFalse(g.tick(true, null));
		assertTrue(new NavReadyGate(0).tick(true, DimKey.END), "senza attesa");
		assertFalse(new NavReadyGate(0).tick(false, DimKey.END));
		assertThrows(IllegalArgumentException.class, () -> new NavReadyGate(-1));
		assertEquals(40, NavReadyGate.WAIT_TICKS);
	}

	@Test
	void joinWithRunningInTheRootRunsInAnyDimensionAfterTheWait() throws Exception {
		previousSession(true);
		assertTrue(rootJson().get("running").getAsBoolean());
		assertFalse(rootJson().getAsJsonObject("queues").getAsJsonObject(DimKey.NETHER.id()).has("running"),
				"il running per coda non si scrive più");

		// Rientro in Overworld (non nella dimensione in cui era partita): attiva, la coda OW parte dopo l'attesa.
		NavQueueStore s = openLoaded();
		assertTrue(s.queues().isRunning());
		NavRunner r = runnerOf(s);
		ticks(r, DimKey.OVERWORLD, NavReadyGate.WAIT_TICKS - 1);
		assertTrue(look.calls.isEmpty(), "nessun driver prima dei 40 tick");
		r.tick(DimKey.OVERWORLD, 0, 0);
		assertEquals(List.of("start 10000 0", "tick"), look.calls);
		assertTrue(messages.list.isEmpty());

		// Poi nel Nether: altri 40 tick, poi parte la coda del Nether.
		ticks(r, DimKey.NETHER, NavReadyGate.WAIT_TICKS - 1);
		assertTrue(elytra.calls.isEmpty());
		r.tick(DimKey.NETHER, 0, 0);
		assertEquals(1, elytra.count("start"));
		assertEquals(List.of("still_running minecraft:the_nether 1"), messages.list);
	}

	@Test
	void joinWithoutRunningStaysPaused() throws Exception {
		previousSession(false);
		assertFalse(rootJson().has("running"));
		NavQueueStore s = openLoaded();
		assertFalse(s.queues().isRunning());
		NavRunner r = runnerOf(s);
		ticks(r, DimKey.NETHER, 3 * NavReadyGate.WAIT_TICKS);
		assertTrue(elytra.calls.isEmpty());
		assertEquals(1, s.queue(DimKey.NETHER).tasks().size());
	}

	@Test
	void runningSurvivesWithAllQueuesEmpty() throws Exception {
		NavQueueStore s = openLoaded();
		s.queue(DimKey.NETHER).enqueue(nether(10_000, 0));
		s.queues().resume(DimKey.NETHER);
		s.queue(DimKey.NETHER).clear(); // in Overworld: la coda svuotata non è quella del giocatore
		s.flush().get(5, TimeUnit.SECONDS);
		assertTrue(rootJson().get("running").getAsBoolean());
		assertEquals(0, rootJson().getAsJsonObject("queues").size());
		assertTrue(openLoaded().queues().isRunning());
	}

	@Test
	void disconnectingNeitherPausesNorChangesTheFile() throws Exception {
		NavQueueStore s = openLoaded();
		NavRunner r = new NavRunner(s.queues(), mode -> mode == NavTask.Mode.LOOK ? look : elytra,
				t -> t.mode() == NavTask.Mode.LOOK ? 64 : 80, messages);
		s.queue(DimKey.NETHER).enqueue(nether(10_000, 0));
		s.queues().resume(DimKey.NETHER);
		r.tick(DimKey.NETHER, 0, 0);
		assertSame(elytra, r.activeDriver());
		s.flush().get(5, TimeUnit.SECONDS);
		String before = Files.readString(file());

		// DISCONNECT / chiusura del gioco: Navigation ferma il driver e lascia lo store.
		r.stop();
		assertTrue(elytra.calls.contains("cancel"));
		assertNull(r.activeDriver());
		assertTrue(s.queues().isRunning(), "la disconnessione non mette in pausa");
		s.flush().get(5, TimeUnit.SECONDS);
		assertEquals(before, Files.readString(file()), "la disconnessione non riscrive il file");
		assertTrue(openLoaded().queues().isRunning(), "al rientro la navigazione è attiva");
		assertTrue(messages.list.isEmpty());
	}

	@Test
	void dimensionChangeDoesNotPauseNorRewriteTheState() throws Exception {
		NavQueueStore s = openLoaded();
		NavRunner r = runnerOf(s);
		s.queue(DimKey.NETHER).enqueue(nether(10_000, 0));
		s.queues().resume(DimKey.NETHER);
		ticks(r, DimKey.NETHER, NavReadyGate.WAIT_TICKS);
		r.tick(DimKey.OVERWORLD, 0, 0);
		r.levelChanged();
		r.tick(DimKey.OVERWORLD, 0, 0);
		assertTrue(s.queues().isRunning());
		s.flush().get(5, TimeUnit.SECONDS);
		assertTrue(rootJson().get("running").getAsBoolean());
	}
}
