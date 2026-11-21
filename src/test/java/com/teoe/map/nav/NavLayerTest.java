package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * {@link NavLayer} (WP-16, WP-20, WP-61): posizioni dei marker, code per dimensione, decimazione, hit-test, id e tooltip
 * dei goal.
 */
class NavLayerTest {
	private static final MapView OVERWORLD = new MapView("ow", Component.literal("OW"), DimKey.OVERWORLD, List.of());
	private static final MapView NETHER = new MapView("nether", Component.literal("N"), DimKey.NETHER, List.of());
	/** Lo spazio dell'overlay è quello dell'Overworld. */
	private static final MapView OVERLAY = new MapView("overlay", Component.literal("O"), DimKey.OVERWORLD,
			List.of());
	private static final Set<DimKey> OW_ONLY = Set.of(DimKey.OVERWORLD);
	private static final Set<DimKey> NETHER_ONLY = Set.of(DimKey.NETHER);
	private static final Set<DimKey> BOTH = Set.of(DimKey.OVERWORLD, DimKey.NETHER);

	/** 200×200 px, 4 px per chunk, centro (0, 0): il chunk c sta in 100 + 4c. */
	private static Camera camera() {
		Camera cam = new Camera();
		cam.setViewport(200, 200, 1);
		cam.setPixelsPerChunk(4);
		cam.centerOn(0, 0);
		return cam;
	}

	private static NavTask task(DimKey dim, BlockXZ... goals) {
		return NavTask.create(NavTask.Kind.GOTO, dim, NavActions.modeFor(dim), "T", List.of(goals));
	}

	/** Code con le azioni date, ognuna nella coda della sua dimensione. */
	private static NavQueues queues(NavTask... tasks) {
		NavQueues q = new NavQueues();
		for (NavTask t : tasks) {
			q.get(t.dim()).enqueue(t);
		}
		return q;
	}

	@Test
	void markersArePlacedInTheViewSpaceWithTheNetherTimesEight() {
		Camera cam = camera();
		NavTask ow = task(DimKey.OVERWORLD, new BlockXZ(8, 8), new BlockXZ(168, -40));
		NavTask nether = task(DimKey.NETHER, new BlockXZ(16, 16));
		NavQueues queues = queues(ow, nether);

		// Vista Overworld: solo la coda Overworld; blocco b → chunk b/16 → 100 + 4·b/16.
		List<NavLayer.Marker> m = NavLayer.place(queues, OW_ONLY, OVERWORLD, cam);
		assertEquals(2, m.size());
		assertEquals(102, m.get(0).x(), 1e-9);
		assertEquals(102, m.get(0).y(), 1e-9);
		assertEquals(142, m.get(1).x(), 1e-9);
		assertEquals(90, m.get(1).y(), 1e-9);
		assertEquals(1, m.get(0).number());
		assertTrue(m.get(0).isHeadGoal());
		assertFalse(m.get(1).isHeadGoal());

		// Vista Nether: solo la coda del Nether, chunk (1, 1) → (104, 104); è la prima della sua coda.
		m = NavLayer.place(queues, NETHER_ONLY, NETHER, cam);
		assertEquals(1, m.size());
		assertEquals(104, m.getFirst().x(), 1e-9);
		assertEquals(104, m.getFirst().y(), 1e-9);
		assertEquals(1, m.getFirst().number());
		assertEquals(DimKey.NETHER, m.getFirst().queue());
		assertTrue(m.getFirst().isHeadGoal());

		// Overlay: entrambe, il Nether ×8 → chunk OW (8, 8) → (132, 132).
		m = NavLayer.place(queues, BOTH, OVERLAY, cam);
		assertEquals(3, m.size());
		assertEquals(132, m.get(2).x(), 1e-9);
		assertEquals(132, m.get(2).y(), 1e-9);
		assertArrayEquals(new double[] {8, 8}, NavLayer.viewPos(OVERLAY, DimKey.NETHER, new BlockXZ(16, 16)));

		// La coda dell'End non compare né nell'overlay né in Overworld.
		assertTrue(NavLayer.place(queues(task(DimKey.END, new BlockXZ(0, 0))), BOTH, OVERLAY, cam).isEmpty());
		assertNull(NavLayer.viewPos(OVERLAY, DimKey.END, new BlockXZ(0, 0)));
	}

	@Test
	void theOverlayShowsBothQueuesEachWithItsNumbering() {
		Camera cam = camera();
		NavTask ow1 = task(DimKey.OVERWORLD, new BlockXZ(8, 8)); // (102, 102)
		NavTask ow2 = task(DimKey.OVERWORLD, new BlockXZ(168, -40)); // (142, 90)
		NavTask n1 = task(DimKey.NETHER, new BlockXZ(16, 16)); // ×8 → (132, 132)
		NavTask n2 = task(DimKey.NETHER, new BlockXZ(-16, 32)); // ×8 → chunk (-8, 16) → (68, 164)
		NavTask n3 = task(DimKey.NETHER, new BlockXZ(32, -16)); // ×8 → chunk (16, -8) → (164, 68)
		NavQueues queues = queues(ow1, n1, ow2, n2, n3);

		List<NavLayer.Marker> m = NavLayer.place(queues, BOTH, OVERLAY, cam);
		assertEquals(5, m.size());
		// Prima la coda Overworld (1, 2), poi quella del Nether (1, 2, 3).
		assertEquals(List.of(DimKey.OVERWORLD, DimKey.OVERWORLD, DimKey.NETHER, DimKey.NETHER, DimKey.NETHER),
				m.stream().map(NavLayer.Marker::queue).toList());
		assertEquals(List.of(1, 2, 1, 2, 3), m.stream().map(NavLayer.Marker::number).toList());
		// Il goal corrente della testa di ciascuna coda è evidenziato.
		assertEquals(List.of(true, false, true, false, false), m.stream().map(NavLayer.Marker::isHeadGoal).toList());
		assertFalse(m.get(0).sameTask(m.get(2)), "stesso numero, code diverse");

		// Hit-test: colore assegnato dalla propria coda (WP-74).
		Checkpoint hitOw = NavLayer.hitTest(queues, BOTH, OVERLAY, cam, 142, 90);
		Checkpoint hitN = NavLayer.hitTest(queues, BOTH, OVERLAY, cam, 68, 164);
		assertEquals(NavLayer.PALETTE[1], hitOw.argb());
		assertEquals(DimKey.OVERWORLD, hitOw.dim());
		assertEquals(NavLayer.PALETTE[1], hitN.argb());
		assertEquals(DimKey.NETHER, hitN.dim());
		assertEquals(-16, hitN.blockX());
		assertEquals(n2.id(), queues.goalFor(hitN.id()).task().id());
		assertEquals(NavLayer.PALETTE[2], NavLayer.hitTest(queues, BOTH, OVERLAY, cam, 164, 68).argb());

		// Finita la prima azione della coda del Nether, i numeri delle altre scalano ma i colori restano (WP-74).
		queues.get(DimKey.NETHER).advance();
		m = NavLayer.place(queues, BOTH, OVERLAY, cam);
		assertEquals(List.of(1, 2, 1, 2), m.stream().map(NavLayer.Marker::number).toList());
		assertEquals(NavLayer.PALETTE[1], NavLayer.hitTest(queues, BOTH, OVERLAY, cam, 68, 164).argb());
		assertEquals(NavLayer.PALETTE[2], NavLayer.hitTest(queues, BOTH, OVERLAY, cam, 164, 68).argb());
		assertEquals(NavLayer.PALETTE[1], NavLayer.hitTest(queues, BOTH, OVERLAY, cam, 142, 90).argb());
	}

	@Test
	void theColorComesFromTheTaskAndTheBlackOneHasAGreyBorder() {
		NavTask t = task(DimKey.OVERWORLD, new BlockXZ(8, 8));
		assertEquals(16, NavLayer.PALETTE.length);
		assertEquals(NavTask.COLORS, NavLayer.PALETTE.length);
		assertEquals(0xFFFF1A1A, NavLayer.PALETTE[0], "rosso per primo");
		assertEquals(0xFF1D1D21, NavLayer.PALETTE[NavLayer.BLACK], "il nero per ultimo");
		assertEquals(NavLayer.PALETTE.length, Arrays.stream(NavLayer.PALETTE).distinct().count());
		assertEquals(NavLayer.PALETTE[9], NavLayer.colorOf(t.withColor(9)));
		assertEquals(NavLayer.PALETTE[0], NavLayer.colorOf(t), "senza colore: il primo");
		assertEquals(0xFF000000, NavLayer.borderOf(t.withColor(14)));
		assertEquals(MapTheme.TEXT_DIM, NavLayer.borderOf(t.withColor(NavLayer.BLACK)));
		// Il checkpoint sintetico ha il colore dell'azione, non della posizione.
		NavQueue.GoalRef ref = new NavQueue.GoalRef(t.withColor(11), 0);
		assertEquals(NavLayer.PALETTE[11], NavLayer.checkpointOf(ref).argb());
	}

	@Test
	void statusLineShowsTheNonEmptyQueuesOfTheView() {
		NavQueues queues = new NavQueues();
		NavLayer both = new NavLayer(BOTH);
		assertNull(both.statusLine(queues, DimKey.NETHER, null), "code vuote: nessuna riga");
		queues.get(DimKey.NETHER).enqueue(task(DimKey.NETHER, new BlockXZ(1, 1)));
		queues.get(DimKey.NETHER).enqueue(task(DimKey.NETHER, new BlockXZ(2, 2)));
		queues.get(DimKey.END).enqueue(task(DimKey.END, new BlockXZ(3, 3)));
		// Senza lingua caricata le traduzioni restano chiavi: si controlla la struttura.
		String nether = both.statusLine(queues, DimKey.NETHER, null);
		assertNotNull(nether);
		assertTrue(nether.contains("teoe_map.nav.status"), nether);
		assertNull(new NavLayer(OW_ONLY).statusLine(queues, DimKey.NETHER, null), "la coda dell'End non è della vista");
		assertNotNull(new NavLayer(Set.of(DimKey.END)).statusLine(queues, DimKey.NETHER, null));
		queues.get(DimKey.OVERWORLD).enqueue(task(DimKey.OVERWORLD, new BlockXZ(4, 4)));
		String line = both.statusLine(queues, DimKey.NETHER, null);
		assertEquals(2, line.split("teoe_map.nav.status", -1).length - 1, line);
	}

	@Test
	void statusLineStateComesFromTheGlobalState() {
		NavQueues queues = new NavQueues();
		queues.get(DimKey.NETHER).enqueue(task(DimKey.NETHER, new BlockXZ(1, 1)));
		assertEquals("teoe_map.nav.state.paused", NavLayer.stateKey(queues, DimKey.NETHER, DimKey.NETHER));
		queues.resume(DimKey.NETHER);
		assertEquals("teoe_map.nav.state.running", NavLayer.stateKey(queues, DimKey.NETHER, DimKey.NETHER));
		assertEquals("teoe_map.nav.state.waiting", NavLayer.stateKey(queues, DimKey.OVERWORLD, DimKey.NETHER),
				"attiva, ma non è la coda della dimensione del giocatore");
		assertEquals("teoe_map.nav.state.waiting", NavLayer.stateKey(queues, DimKey.NETHER, null));
	}

	@Test
	void hitTestUsesASixPixelRadiusAndReturnsASyntheticCheckpoint() {
		Camera cam = camera();
		NavTask ow = task(DimKey.OVERWORLD, new BlockXZ(8, 8), new BlockXZ(168, -40));
		NavTask nether = task(DimKey.NETHER, new BlockXZ(16, 16));
		NavQueues q = queues(ow, nether);

		Checkpoint hit = NavLayer.hitTest(q, OW_ONLY, OVERWORLD, cam, 142 + 4, 90 + 4); // 5,66 px
		assertNotNull(hit);
		assertEquals(168, hit.blockX());
		assertEquals(-40, hit.blockZ());
		assertEquals(DimKey.OVERWORLD, hit.dim());
		assertEquals(NavLayer.PALETTE[0], hit.argb());
		NavQueue.GoalRef ref = q.goalFor(hit.id());
		assertNotNull(ref, "il checkpoint sintetico è riconosciuto dalle code");
		assertEquals(ow.id(), ref.task().id());
		assertEquals(1, ref.index());
		assertNull(NavLayer.hitTest(q, OW_ONLY, OVERWORLD, cam, 142 + 5, 90 + 5)); // 7,07 px

		// Overlay: il goal Nether ×8 in (132, 132); nella vista Nether in (104, 104).
		Checkpoint n = NavLayer.hitTest(q, BOTH, OVERLAY, cam, 133, 131);
		assertNotNull(n);
		assertEquals(DimKey.NETHER, n.dim());
		assertEquals(16, n.blockX());
		assertEquals(NavLayer.PALETTE[0], n.argb());
		assertEquals(nether.id(), q.goalFor(n.id()).task().id());
		assertNotNull(NavLayer.hitTest(q, NETHER_ONLY, NETHER, cam, 104, 104));
		assertNull(NavLayer.hitTest(q, OW_ONLY, OVERWORLD, cam, 132, 132), "il Nether non è nella vista OW");

		// Un goal raggiunto non è più colpibile e il suo id non è più riconosciuto.
		NavQueue owQueue = q.get(DimKey.OVERWORLD);
		Checkpoint first = NavLayer.hitTest(q, OW_ONLY, OVERWORLD, cam, 102, 102);
		assertNotNull(first);
		owQueue.advance();
		assertNull(NavLayer.hitTest(q, OW_ONLY, OVERWORLD, cam, 102, 102));
		assertNull(q.goalFor(first.id()));
		// Il goal successivo ora è il corrente della testa, con lo stesso id di prima.
		Checkpoint again = NavLayer.hitTest(q, OW_ONLY, OVERWORLD, cam, 142, 90);
		assertEquals(hit.id(), again.id());
		assertTrue(q.goalFor(again.id()).isCurrent());
		// Azione Overworld finita: in overlay resta solo il goal Nether.
		owQueue.advance();
		assertNull(NavLayer.hitTest(q, BOTH, OVERLAY, cam, 142, 90));
		assertEquals(NavLayer.PALETTE[0], NavLayer.hitTest(q, BOTH, OVERLAY, cam, 132, 132).argb());
	}

	@Test
	void hitTestPrefersTheNearestAndTheHeadOnTop() {
		Camera cam = camera();
		NavTask a = task(DimKey.OVERWORLD, new BlockXZ(8, 8)); // (102, 102)
		NavTask b = task(DimKey.OVERWORLD, new BlockXZ(24, 8)); // (106, 102)
		NavQueues q = queues(a, b);
		assertEquals(8, NavLayer.hitTest(q, OW_ONLY, OVERWORLD, cam, 103, 102).blockX());
		assertEquals(24, NavLayer.hitTest(q, OW_ONLY, OVERWORLD, cam, 105, 102).blockX());
		// A pari distanza vince la testa, disegnata sopra.
		assertEquals(8, NavLayer.hitTest(q, OW_ONLY, OVERWORLD, cam, 104, 102).blockX());
	}

	@Test
	void goalsCloserThanTheMinimumSpacingAreSkippedOnlyBeyondL0() {
		List<BlockXZ> goals = new ArrayList<>();
		for (int i = 0; i < 100; i++) {
			goals.add(new BlockXZ(i * 4, 0)); // 1/4 di chunk l'uno dall'altro
		}
		NavTask many = NavTask.create(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, NavTask.Mode.LOOK, "Scan", goals);
		NavTask next = task(DimKey.OVERWORLD, new BlockXZ(4, 0)); // sul secondo goal dell'altra azione

		// A L0 della piramide (4 px per chunk: 1 px l'uno dall'altro) tutti i goal, più il primo dell'azione dopo.
		Camera cam = camera();
		List<NavLayer.Marker> m = NavLayer.place(queues(many, next), OW_ONLY, OVERWORLD, cam);
		assertEquals(101, m.size());
		for (int i = 0; i < 100; i++) {
			assertEquals(i, m.get(i).ref().index());
			assertEquals(100 + i, m.get(i).x(), 1e-9);
		}
		assertEquals(2, m.get(100).number());
		assertEquals(4, NavLayer.hitTest(queues(many), OW_ONLY, OVERWORLD, cam, 101, 100).blockX());

		// Oltre L0 (0,5 px per chunk: 0,125 px l'uno dall'altro, 12,4 px in tutto) un goal ogni MIN_SPACING = 16 px:
		// il primo, più l'ultimo (WP-77: sempre tenuto) e il primo dell'azione successiva.
		Camera far = camera();
		far.setPixelsPerChunk(0.5);
		far.centerOn(0, 0);
		m = NavLayer.place(queues(many, next), OW_ONLY, OVERWORLD, far);
		assertEquals(List.of(0, 99, 0), m.stream().map(x -> x.ref().index()).toList());
		assertEquals(2, m.get(2).number());
		// Un goal saltato non si colpisce: vince quello tenuto più vicino.
		assertEquals(0, NavLayer.hitTest(queues(many), OW_ONLY, OVERWORLD, far, 100.5, 100).blockX());
	}

	@Test
	void segmentsAreClippedToTheScreen() {
		assertArrayEquals(new double[] {0, 50, 100, 50}, NavLayer.clip(-100, 50, 300, 50, 0, 0, 100, 100), 1e-9);
		assertArrayEquals(new double[] {10, 10, 20, 20}, NavLayer.clip(10, 10, 20, 20, 0, 0, 100, 100), 1e-9);
		assertNull(NavLayer.clip(-50, -10, 150, -10, 0, 0, 100, 100));
		assertNull(NavLayer.clip(-50, 0, 0, -50, 0, 0, 100, 100)); // diagonale fuori dall'angolo (0, 0)
		assertArrayEquals(new double[] {0, 0, 100, 100}, NavLayer.clip(-10, -10, 110, 110, 0, 0, 100, 100), 1e-9);
	}

	@Test
	void theFollowArrowPointsFromTheBotToTheGoalAndHoldsWhenTooClose() {
		assertEquals(0, NavLayer.arrowAngle(10, 10, 30, 10, 1), 1e-9, "est");
		assertEquals(Math.PI / 2, NavLayer.arrowAngle(10, 10, 10, 30, 0), 1e-9, "giù sullo schermo = sud");
		assertEquals(-Math.PI / 2, NavLayer.arrowAngle(10, 30, 10, 10, 0), 1e-9, "su = nord");
		assertEquals(Math.PI, NavLayer.arrowAngle(30, 10, 10, 10, 0), 1e-9, "ovest");
		// Giocatore sopra il goal: resta la direzione di prima.
		assertEquals(0.7, NavLayer.arrowAngle(10, 10, 11, 12, 0.7), 1e-9);

		NavTask follow = NavTask.create(NavTask.Kind.TRAIL_FOLLOW, DimKey.NETHER, NavActions.modeFor(DimKey.NETHER),
				"F", List.of(new BlockXZ(64, 0)));
		List<NavLayer.Marker> m = NavLayer.place(queues(follow), NETHER_ONLY, NETHER, camera());
		assertTrue(m.get(0).isFollow());
		assertFalse(m.get(0).isFinish());
		assertFalse(NavLayer.place(queues(task(DimKey.NETHER, new BlockXZ(0, 0))), NETHER_ONLY, NETHER, camera())
				.get(0).isFollow());
	}

	/**
	 * WP-58: la freccia di un goal calcolato dal navigatore punta nella direzione della trail, portata sullo schermo
	 * con {@code toViewSpace} (anche nell'overlay, Nether ×8); senza la dimensione nella vista resta l'angolo di prima.
	 */
	@Test
	void theFollowArrowCanPointAlongTheTrailDirection() {
		Camera cam = camera();
		BlockXZ goal = new BlockXZ(640, -72);
		assertEquals(0, NavLayer.directionAngle(NETHER, cam, DimKey.NETHER, goal, 1, 0, 9), 1e-9, "est");
		assertEquals(Math.PI / 2, NavLayer.directionAngle(NETHER, cam, DimKey.NETHER, goal, 0, 1, 9), 1e-9,
				"+Z = giù sullo schermo");
		double h = Math.sqrt(0.5);
		assertEquals(-Math.PI / 4, NavLayer.directionAngle(NETHER, cam, DimKey.NETHER, goal, h, -h, 9), 1e-9,
				"nord-est");
		assertEquals(-Math.PI / 4, NavLayer.directionAngle(OVERLAY, cam, DimKey.NETHER, goal, h, -h, 9), 1e-9,
				"overlay: stesso angolo");
		assertEquals(Math.PI, NavLayer.directionAngle(OVERWORLD, cam, DimKey.OVERWORLD, goal, -1, 0, 9), 1e-9);
		// Lontano dal centro e con pochi pixel per chunk l'angolo non cambia (non dipende dal giocatore né dallo zoom).
		Camera far = camera();
		far.setPixelsPerChunk(0.05);
		assertEquals(-Math.PI / 4, NavLayer.directionAngle(OVERLAY, far, DimKey.NETHER, new BlockXZ(900_000, 5), h, -h,
				9), 1e-9);
		assertEquals(9, NavLayer.directionAngle(NETHER, cam, DimKey.END, goal, 1, 0, 9), 1e-9, "dimensione non mostrata");
	}

	private static NavTask ofKind(NavTask.Kind kind, String label, BlockXZ... goals) {
		return NavTask.create(kind, DimKey.OVERWORLD, NavTask.Mode.LOOK, label, List.of(goals));
	}

	/** La prima riga con una terza lingua come lingua corrente: nome "Nome", etichetta generata "generata". */
	private static String line(NavTask t, int goalIndex, boolean hidden) {
		return NavLayer.actionLine(t, goalIndex, hidden, "Nome", "generata");
	}

	/** Il marker dell'unico goal di una coda del Nether, nella vista data. */
	private static NavLayer.Marker netherMarker(MapView view, Set<DimKey> dims) {
		NavTask t = task(DimKey.NETHER, new BlockXZ(16, -24));
		return NavLayer.place(queues(t), dims, view, camera()).getFirst();
	}

	@Test
	void everyKindHasItsNameOnTheFirstLine() {
		BlockXZ goal = new BlockXZ(1200, -340);
		for (NavTask.Kind kind : NavTask.Kind.values()) {
			NavTask t = ofKind(kind, kind == NavTask.Kind.GOTO ? "Vai a 1200 -340" : "Etichetta 1200 -340", goal);
			assertEquals(kind == NavTask.Kind.TRAIL_FOLLOW ? "Etichetta 1200 -340" : "Nome", line(t, 0, false),
					kind.name());
		}
		// Con la lingua corrente: senza lingua caricata le traduzioni restano chiavi.
		assertEquals("teoe_map.nav.kind.area_scan", NavLayer.actionLine(ofKind(NavTask.Kind.AREA_SCAN, "A", goal), 0,
				false));
		assertEquals("teoe_map.nav.kind.trail_scan", NavLayer.actionLine(ofKind(NavTask.Kind.TRAIL_SCAN, "A", goal), 0,
				false));
	}

	@Test
	void kindNamesAreTranslatedInBothLanguages() throws IOException {
		Map<NavTask.Kind, String> it = Map.of(NavTask.Kind.GOTO, "Vai a", NavTask.Kind.FINISH, "Finisci qui",
				NavTask.Kind.SPIRAL, "Spirale", NavTask.Kind.AREA_SCAN, "Carica l'area", NavTask.Kind.TRAIL_SCAN,
				"Trail del Nether");
		Map<NavTask.Kind, String> en = Map.of(NavTask.Kind.GOTO, "Go to", NavTask.Kind.FINISH, "Finish here",
				NavTask.Kind.SPIRAL, "Spiral", NavTask.Kind.AREA_SCAN, "Area scan", NavTask.Kind.TRAIL_SCAN,
				"Nether trails");
		JsonObject itLang = lang("it_it");
		JsonObject enLang = lang("en_us");
		for (NavTask.Kind kind : NavTask.Kind.values()) {
			String key = "teoe_map.nav.kind." + kind.name().toLowerCase(Locale.ROOT);
			if (kind == NavTask.Kind.TRAIL_FOLLOW) {
				assertFalse(itLang.has(key) || enLang.has(key), "il follower usa la sua etichetta");
			} else {
				assertEquals(it.get(kind), itLang.get(key).getAsString());
				assertEquals(en.get(kind), enLang.get(key).getAsString());
			}
		}
		for (String removed : List.of("name", "task", "task_current")) {
			String key = "teoe_map.nav.goal." + removed;
			assertFalse(itLang.has(key) || enLang.has(key), key);
		}
	}

	@Test
	void theGoalCountShowsOnlyWithMoreThanOneGoal() {
		List<BlockXZ> goals = new ArrayList<>();
		for (int i = 0; i < 17; i++) {
			goals.add(new BlockXZ(i, 0));
		}
		NavTask spiral = NavTask.create(NavTask.Kind.SPIRAL, DimKey.NETHER, NavTask.Mode.ELYTRA, "S", goals);
		assertEquals("Spirale 3/17", NavLayer.actionLine(spiral, 2, false, "Spirale", ""));
		assertEquals("Spirale 1/17", NavLayer.actionLine(spiral, 0, false, "Spirale", ""));
		assertEquals("Spirale 17/17", NavLayer.actionLine(spiral, 16, false, "Spirale", ""));
		assertEquals("Spirale", NavLayer.actionLine(ofKind(NavTask.Kind.SPIRAL, "S", new BlockXZ(0, 0)), 0, false,
				"Spirale", ""));
		assertEquals("Vai a", NavLayer.actionLine(ofKind(NavTask.Kind.GOTO, "Vai a 0 0", new BlockXZ(0, 0)), 0, false,
				"Vai a", "Vai a 0 0"));
		assertEquals("Finisci qui", NavLayer.actionLine(ofKind(NavTask.Kind.FINISH, "Finisci qui 0 0",
				new BlockXZ(0, 0)), 0, false, "Finisci qui", ""));
		// Tolto un goal, x e y seguono l'azione.
		assertEquals("Spirale 2/16", NavLayer.actionLine(spiral.withoutGoal(0), 1, false, "Spirale", ""));
	}

	@Test
	void theFollowerShowsItsNavigatorAndTrail() {
		for (String navigator : List.of("Predictive", "Frontier")) {
			for (String trail : List.of("Vecchi", "Vecchi (pre-1.12)", "Vecchi + Vecchi (pre-1.12)")) {
				String label = "Trail follower (" + navigator + ", " + trail + ")";
				NavTask t = ofKind(NavTask.Kind.TRAIL_FOLLOW, label, new BlockXZ(640, -72));
				assertEquals(label, line(t, 0, false));
				assertEquals(label, line(t, 0, true), "il 1.12 del tipo non è una coordinata da mascherare");
			}
		}
	}

	@Test
	void theFollowerLabelHasNavigatorAndTrailInBothLanguages() throws IOException {
		assertEquals("Trail follower (%s, %s)", lang("it_it").get("teoe_map.nav.follow.label").getAsString());
		assertEquals("Trail follower (%s, %s)", lang("en_us").get("teoe_map.nav.follow.label").getAsString());
	}

	@Test
	void aGotoShowsTheLabelOnlyWhenTheModDidNotGenerateIt() {
		BlockXZ goal = new BlockXZ(1200, -340);
		// Generate: nella lingua corrente, in una delle lingue della mod (altra sessione, nav-queue.json).
		assertEquals("Nome", line(ofKind(NavTask.Kind.GOTO, "generata", goal), 0, false));
		assertEquals("Nome", line(ofKind(NavTask.Kind.GOTO, "Vai a 1200 -340", goal), 0, false));
		assertEquals("Nome", line(ofKind(NavTask.Kind.GOTO, "Go to 1200 -340", goal), 0, false));
		// addGoal senza etichetta passa dalla stessa fabbrica del menu.
		assertEquals("teoe_map.nav.kind.goto", NavLayer.actionLine(NavActions.gotoTask(DimKey.NETHER, goal, null), 0,
				false));

		// Proprie: testo libero, stesso modello con altre coordinate, numeri che sono le coordinate del goal.
		assertEquals("Base", line(ofKind(NavTask.Kind.GOTO, "Base", goal), 0, false));
		assertEquals("Base", NavLayer.actionLine(NavActions.gotoTask(DimKey.NETHER, goal, "Base"), 0, false));
		assertEquals("Vai a 1 2", line(ofKind(NavTask.Kind.GOTO, "Vai a 1 2", goal), 0, false));
		assertEquals("Base 1200 -340", line(ofKind(NavTask.Kind.GOTO, "Base 1200 -340", goal), 0, false));
		assertEquals("Base ??? ???", line(ofKind(NavTask.Kind.GOTO, "Base 1200 -340", goal), 0, true));
		// Un'etichetta propria con più goal ha comunque x/y; una vuota non è un nome.
		assertEquals("Base 2/2", line(ofKind(NavTask.Kind.GOTO, "Base", goal, new BlockXZ(0, 0)), 1, false));
		assertEquals("Nome", line(ofKind(NavTask.Kind.GOTO, "", goal), 0, false));
	}

	@Test
	void theKnownGotoTemplatesAreTheTranslations() throws IOException {
		assertTrue(NavLayer.GOTO_LABEL_TEMPLATES.contains(lang("it_it").get("teoe_map.nav.goto.label").getAsString()));
		assertTrue(NavLayer.GOTO_LABEL_TEMPLATES.contains(lang("en_us").get("teoe_map.nav.goto.label").getAsString()));
	}

	/** Le righe del tooltip di {@code m} con le code {@code queues} in pausa e senza giocatore (WP-67). */
	private static List<String> tooltip(NavLayer.Marker m, NavQueues queues) {
		NavLayer layer = new NavLayer(BOTH);
		return NavLayer.tooltipLines(m, false, layer.tooltipRemaining(m, queues, null, null));
	}

	@Test
	void theTooltipShowsOnlyTheCoordinatesOfTheGoalDimension() {
		NavTask t = task(DimKey.NETHER, new BlockXZ(16, -24));
		NavQueues nq = queues(t);
		List<String> same = tooltip(NavLayer.place(nq, NETHER_ONLY, NETHER, camera()).getFirst(), nq);
		assertEquals(2, same.size(), same.toString());
		assertEquals("T", same.get(0), "l'etichetta di prova è un'etichetta propria");
		assertEquals("teoe_map.view.the_nether: X 16  Z -24", same.get(1));
		assertEquals(same, tooltip(NavLayer.place(nq, BOTH, OVERLAY, camera()).getFirst(), nq),
				"nell'overlay niente Overworld");

		NavTask overworld = NavTask.create(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, NavTask.Mode.LOOK, "Scan",
				List.of(new BlockXZ(128, -192)));
		NavQueues oq = queues(overworld);
		List<String> ow = tooltip(NavLayer.place(oq, BOTH, OVERLAY, camera()).getFirst(), oq);
		assertEquals(List.of("teoe_map.nav.kind.area_scan", "teoe_map.view.overworld: X 128  Z -192",
				"teoe_map.nav.tooltip.remaining"), ow, "WP-67: la terza riga, anche con un goal solo (0,0 km)");
	}

	@Test
	void theSyntheticCheckpointIsNamedLikeTheFirstLine() {
		NavTask many = NavTask.create(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, NavTask.Mode.LOOK, "Scan",
				List.of(new BlockXZ(8, 8), new BlockXZ(168, -40)));
		NavLayer.Marker m = NavLayer.place(queues(many), OW_ONLY, OVERWORLD, camera()).get(1);
		assertEquals(NavLayer.tooltipLines(m, false, Double.NaN).getFirst(), NavLayer.checkpointOf(m.ref()).name());
		assertEquals(NavLayer.tooltipLines(m, false, 1234).getFirst(), NavLayer.checkpointOf(m.ref()).name(),
				"WP-67: il nome non cambia con la riga della distanza");
		assertEquals("teoe_map.nav.kind.area_scan 2/2", NavLayer.checkpointOf(m.ref()).name());
	}

	// ------------------------------------------------------------------ WP-67: distanza rimanente

	private static TranslatableContents tc(Object c) {
		return (TranslatableContents) ((Component) c).getContents();
	}

	/** Gli argomenti di {@code teoe_map.nav.distance.km} in {@code c}: km interi e decimo. */
	private static List<Object> km(Object c) {
		TranslatableContents t = tc(c);
		assertEquals("teoe_map.nav.distance.km", t.getKey());
		return List.of(t.getArgs());
	}

	/** I km della prima parte della riga di stato, che deve averli. */
	private static List<Object> statusKm(NavLayer layer, NavQueues queues, DimKey playerDim, NavDistance.Pos player) {
		TranslatableContents part = tc(layer.statusParts(queues, playerDim, player).getFirst());
		assertEquals("teoe_map.nav.status.distance", part.getKey());
		return km(part.getArgs()[2]);
	}

	private static NavTask spiral(DimKey dim, BlockXZ... goals) {
		return NavTask.create(NavTask.Kind.SPIRAL, dim, NavActions.modeFor(dim), "S", List.of(goals));
	}

	@Test
	void theStatusLineHasTheKilometresOnlyWhileRunning() {
		// Spirale del Nether: 5000 blocchi di goal; il giocatore a 2000 blocchi dal goal corrente.
		NavQueues queues = queues(spiral(DimKey.NETHER, new BlockXZ(0, 0), new BlockXZ(3000, 4000)));
		NavLayer layer = new NavLayer(NETHER_ONLY);
		NavDistance.Pos player = new NavDistance.Pos(0.5, -1999.5);

		// In pausa: la riga di prima, senza km.
		List<Component> paused = layer.statusParts(queues, DimKey.NETHER, player);
		assertEquals(1, paused.size());
		assertEquals("teoe_map.nav.status", tc(paused.getFirst()).getKey());
		assertEquals(3, tc(paused.getFirst()).getArgs().length);
		assertEquals("teoe_map.nav.state.paused", tc(tc(paused.getFirst()).getArgs()[2]).getKey());

		// In esecuzione: resto dei goal più tratto dal giocatore, 7,0 km, tra le azioni e lo stato.
		queues.resume(DimKey.NETHER);
		TranslatableContents running = tc(layer.statusParts(queues, DimKey.NETHER, player).getFirst());
		assertEquals("teoe_map.nav.status.distance", running.getKey());
		assertEquals(4, running.getArgs().length);
		assertEquals(1, running.getArgs()[1]);
		assertEquals(List.of(7L, 0L), km(running.getArgs()[2]));
		assertEquals("teoe_map.nav.state.running", tc(running.getArgs()[3]).getKey());
		// Il giocatore si avvicina al goal: il numero scende. Senza giocatore resta il resto dei goal.
		assertEquals(List.of(6L, 0L), statusKm(layer, queues, DimKey.NETHER, new NavDistance.Pos(0.5, -999.5)));
		assertEquals(List.of(5L, 0L), statusKm(layer, queues, DimKey.NETHER, null));

		// In attesa (giocatore in un'altra dimensione): senza km.
		TranslatableContents waiting = tc(layer.statusParts(queues, DimKey.OVERWORLD, player).getFirst());
		assertEquals("teoe_map.nav.status", waiting.getKey());
		assertEquals("teoe_map.nav.state.waiting", tc(waiting.getArgs()[2]).getKey());
		// Di nuovo in pausa: i km spariscono.
		queues.pause();
		assertEquals("teoe_map.nav.status", tc(layer.statusParts(queues, DimKey.NETHER, player).getFirst()).getKey());
	}

	@Test
	void inTheOverlayOnlyTheRunningQueueHasTheKilometresInItsOwnBlocks() {
		NavQueues queues = queues(spiral(DimKey.OVERWORLD, new BlockXZ(0, 0), new BlockXZ(0, 2500)),
				spiral(DimKey.NETHER, new BlockXZ(0, 0), new BlockXZ(1000, 0)));
		queues.resume(DimKey.NETHER);
		NavLayer overlay = new NavLayer(BOTH);
		NavDistance.Pos origin = new NavDistance.Pos(0.5, 0.5);

		// Prima la coda Overworld (in attesa, senza km), poi quella del Nether in esecuzione: 1000 blocchi del Nether
		// sono 1,0 km, non 8,0.
		List<Component> parts = overlay.statusParts(queues, DimKey.NETHER, origin);
		assertEquals(2, parts.size());
		assertEquals("teoe_map.nav.status", tc(parts.get(0)).getKey());
		assertEquals("teoe_map.nav.status.distance", tc(parts.get(1)).getKey());
		assertEquals(List.of(1L, 0L), km(tc(parts.get(1)).getArgs()[2]));

		// Il giocatore passa in Overworld: ora ha i km la coda OW, il Nether è in attesa.
		parts = overlay.statusParts(queues, DimKey.OVERWORLD, origin);
		assertEquals(List.of(2L, 5L), km(tc(parts.get(0)).getArgs()[2]));
		assertEquals("teoe_map.nav.status", tc(parts.get(1)).getKey());
		// La riga è una sola, con le due parti.
		assertEquals(2, overlay.statusLine(queues, DimKey.OVERWORLD, origin).split("   ").length);
	}

	@Test
	void withTheFollowerTheDistanceIsAMinimum() {
		NavTask follow = NavTask.create(NavTask.Kind.TRAIL_FOLLOW, DimKey.NETHER, NavTask.Mode.ELYTRA, "F",
				List.of(new BlockXZ(1000, 2000)));
		NavQueues queues = queues(spiral(DimKey.NETHER, new BlockXZ(0, 0), new BlockXZ(1000, 0)), follow);
		queues.resume(DimKey.NETHER);
		TranslatableContents part = tc(new NavLayer(NETHER_ONLY)
				.statusParts(queues, DimKey.NETHER, new NavDistance.Pos(0.5, 0.5)).getFirst());
		TranslatableContents min = tc(part.getArgs()[2]);
		assertEquals("teoe_map.nav.distance.min", min.getKey());
		assertEquals(List.of(3L, 0L), km(min.getArgs()[0]), "1000 della spirale e 2000 fino al goal del follower");
	}

	@Test
	void theDistanceTextHasWholeKilometresAndTheTenth() {
		assertEquals(List.of(0L, 0L), km(NavLayer.distanceText(0, false)));
		assertEquals(List.of(0L, 8L), km(NavLayer.distanceText(800, false)));
		assertEquals(List.of(12L, 3L), km(NavLayer.distanceText(12_340, false)));
		assertEquals(List.of(1234L, 5L), km(NavLayer.distanceText(1_234_500, false)));
		assertEquals(List.of(1000L, 0L), km(NavLayer.distanceText(999_960, false)), "non 999,10");
		TranslatableContents min = tc(NavLayer.distanceText(12_340, true));
		assertEquals("teoe_map.nav.distance.min", min.getKey());
		assertEquals(List.of(12L, 3L), km(min.getArgs()[0]));
	}

	@Test
	void theDistanceKeysAreTranslatedInBothLanguages() throws IOException {
		JsonObject it = lang("it_it");
		JsonObject en = lang("en_us");
		// Il separatore decimale sta nella traduzione.
		assertEquals("%s,%s km", it.get("teoe_map.nav.distance.km").getAsString());
		assertEquals("%s.%s km", en.get("teoe_map.nav.distance.km").getAsString());
		assertEquals("≥ %s", it.get("teoe_map.nav.distance.min").getAsString());
		assertEquals("≥ %s", en.get("teoe_map.nav.distance.min").getAsString());
		assertEquals("Mancano %s", it.get("teoe_map.nav.tooltip.remaining").getAsString());
		assertEquals("%s left", en.get("teoe_map.nav.tooltip.remaining").getAsString());
		assertEquals("Coda %s: %s azioni · %s · %s", it.get("teoe_map.nav.status.distance").getAsString());
		assertEquals("%s queue: %s actions · %s · %s", en.get("teoe_map.nav.status.distance").getAsString());
		// La riga senza km non cambia.
		assertEquals("Coda %s: %s azioni · %s", it.get("teoe_map.nav.status").getAsString());
		assertEquals("%s queue: %s actions · %s", en.get("teoe_map.nav.status").getAsString());
	}

	@Test
	void theTooltipHasTheRemainingLineOnlyForSpiralsAndScans() {
		Set<NavTask.Kind> withLine = Set.of(NavTask.Kind.SPIRAL, NavTask.Kind.AREA_SCAN, NavTask.Kind.TRAIL_SCAN);
		for (NavTask.Kind kind : NavTask.Kind.values()) {
			NavTask t = NavTask.create(kind, DimKey.OVERWORLD, NavTask.Mode.LOOK, "Etichetta",
					List.of(new BlockXZ(0, 0), new BlockXZ(0, 1000)));
			NavQueues q = queues(t);
			List<String> lines = tooltip(NavLayer.place(q, OW_ONLY, OVERWORLD, camera()).getFirst(), q);
			assertEquals(withLine.contains(kind) ? 3 : 2, lines.size(), kind.name());
			if (withLine.contains(kind)) {
				assertEquals("teoe_map.nav.tooltip.remaining", lines.get(2));
			}
		}
		TranslatableContents line = tc(NavLayer.remainingLine(1000));
		assertEquals("teoe_map.nav.tooltip.remaining", line.getKey());
		assertEquals(List.of(1L, 0L), km(line.getArgs()[0]));
	}

	@Test
	void theTooltipDistanceIsTheSameOnEveryGoalOfTheAction() {
		// Coda OW: spirale di 2000 blocchi, poi un'area di 500 blocchi a 3000 blocchi dalla spirale.
		NavTask s = spiral(DimKey.OVERWORLD, new BlockXZ(0, 0), new BlockXZ(1000, 0), new BlockXZ(1000, 1000));
		NavTask area = NavTask.create(NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, NavTask.Mode.LOOK, "A",
				List.of(new BlockXZ(1000, 4000), new BlockXZ(1500, 4000)));
		NavTask go = task(DimKey.OVERWORLD, new BlockXZ(0, 9000));
		NavQueues queues = queues(s, area, go);
		NavLayer layer = new NavLayer(OW_ONLY);
		List<NavLayer.Marker> m = NavLayer.place(queues, OW_ONLY, OVERWORLD, camera());
		assertEquals(6, m.size());
		NavDistance.Pos player = new NavDistance.Pos(0.5, -2999.5); // 3000 blocchi dal goal corrente della spirale

		// In pausa: solo il resto dei goal dell'azione, uguale su tutti i suoi goal; per l'area senza il tratto dalla
		// spirale.
		for (int i = 0; i < 3; i++) {
			assertEquals(2000, layer.tooltipRemaining(m.get(i), queues, DimKey.OVERWORLD, player), 1e-9, "goal " + i);
		}
		for (int i = 3; i < 5; i++) {
			assertEquals(500, layer.tooltipRemaining(m.get(i), queues, DimKey.OVERWORLD, player), 1e-9, "goal " + i);
		}
		assertTrue(Double.isNaN(layer.tooltipRemaining(m.get(5), queues, DimKey.OVERWORLD, player)), "Vai a");

		// In esecuzione la testa conta anche il tratto dal giocatore; l'azione non in testa no.
		queues.resume(DimKey.OVERWORLD);
		for (int i = 0; i < 3; i++) {
			assertEquals(5000, layer.tooltipRemaining(m.get(i), queues, DimKey.OVERWORLD, player), 1e-9, "goal " + i);
		}
		for (int i = 3; i < 5; i++) {
			assertEquals(500, layer.tooltipRemaining(m.get(i), queues, DimKey.OVERWORLD, player), 1e-9, "goal " + i);
		}
		// In attesa (giocatore nel Nether): niente tratto dal giocatore, come in pausa.
		assertEquals(2000, layer.tooltipRemaining(m.get(1), queues, DimKey.NETHER, player), 1e-9);
	}

	@Test
	void theCachedDistancesFollowTheQueueAfterAnAdvance() {
		NavQueues queues = queues(spiral(DimKey.OVERWORLD, new BlockXZ(0, 0), new BlockXZ(1000, 0),
				new BlockXZ(1000, 1000)));
		queues.resume(DimKey.OVERWORLD);
		NavLayer layer = new NavLayer(OW_ONLY);
		NavDistance.Pos start = new NavDistance.Pos(0.5, 0.5);
		assertEquals(List.of(2L, 0L), statusKm(layer, queues, DimKey.OVERWORLD, start));
		assertEquals(List.of(2L, 0L), statusKm(layer, queues, DimKey.OVERWORLD, start), "dalla cache");
		assertEquals(2000, layer.tooltipRemaining(NavLayer.place(queues, OW_ONLY, OVERWORLD, camera()).getFirst(),
				queues, DimKey.OVERWORLD, start), 1e-9);

		queues.get(DimKey.OVERWORLD).advance();
		NavDistance.Pos second = new NavDistance.Pos(1000.5, 0.5);
		assertEquals(List.of(1L, 0L), statusKm(layer, queues, DimKey.OVERWORLD, second));
		assertEquals(1000, layer.tooltipRemaining(NavLayer.place(queues, OW_ONLY, OVERWORLD, camera()).getFirst(),
				queues, DimKey.OVERWORLD, second), 1e-9);

		queues.get(DimKey.OVERWORLD).advance();
		assertEquals(List.of(0L, 0L), statusKm(layer, queues, DimKey.OVERWORLD, new NavDistance.Pos(1000.5, 1000.5)));
	}

	// ------------------------------------------------------------------ WP-82: tempo stimato

	@Test
	void theRunningQueueHasTheEstimatedTimeAfterTheKilometres() {
		// 5000 blocchi di goal più 2000 dal giocatore = 7000 blocchi; a 20 blocchi/s sono 350 s, 6 min (5,83 per eccesso).
		NavQueues queues = queues(spiral(DimKey.NETHER, new BlockXZ(0, 0), new BlockXZ(3000, 4000)));
		queues.resume(DimKey.NETHER);
		NavLayer layer = new NavLayer(NETHER_ONLY);
		NavDistance.Pos player = new NavDistance.Pos(0.5, -1999.5);

		TranslatableContents part = tc(layer.statusParts(queues, DimKey.NETHER, player, 20).getFirst());
		assertEquals("teoe_map.nav.status.distance_eta", part.getKey());
		assertEquals(5, part.getArgs().length);
		assertEquals(1, part.getArgs()[1]);
		assertEquals(List.of(7L, 0L), km(part.getArgs()[2]));
		TranslatableContents approx = tc(part.getArgs()[3]);
		assertEquals("teoe_map.nav.eta.approx", approx.getKey());
		TranslatableContents time = tc(approx.getArgs()[0]);
		assertEquals("teoe_map.nav.eta.minutes", time.getKey());
		assertEquals(List.of(6L), List.of(time.getArgs()));
		assertEquals("teoe_map.nav.state.running", tc(part.getArgs()[4]).getKey());

		// Più lento: 1 h 57 min (7000 / 1 = 7000 s = 116,67 min → 117).
		TranslatableContents slow = tc(tc(tc(layer.statusParts(queues, DimKey.NETHER, player, 1).getFirst())
				.getArgs()[3]).getArgs()[0]);
		assertEquals("teoe_map.nav.eta.hours_minutes", slow.getKey());
		assertEquals(List.of(1L, 5L, 7L), List.of(slow.getArgs()));
	}

	@Test
	void withoutAMeasuredSpeedTheLineIsTheOneWithTheKilometres() {
		NavQueues queues = queues(spiral(DimKey.NETHER, new BlockXZ(0, 0), new BlockXZ(1000, 0)));
		queues.resume(DimKey.NETHER);
		NavLayer layer = new NavLayer(NETHER_ONLY);
		NavDistance.Pos player = new NavDistance.Pos(0.5, 0.5);
		for (double speed : new double[] {Double.NaN, 0, NavEta.MIN_SPEED / 2, -20}) {
			TranslatableContents part = tc(layer.statusParts(queues, DimKey.NETHER, player, speed).getFirst());
			assertEquals("teoe_map.nav.status.distance", part.getKey(), "velocità " + speed);
			assertEquals(4, part.getArgs().length);
		}
		// Le versioni senza velocità (WP-67) non hanno il tempo.
		assertEquals("teoe_map.nav.status.distance",
				tc(layer.statusParts(queues, DimKey.NETHER, player).getFirst()).getKey());
		assertEquals(layer.statusLine(queues, DimKey.NETHER, player),
				layer.statusLine(queues, DimKey.NETHER, player, Double.NaN));
	}

	@Test
	void pausedAndWaitingQueuesHaveNoTime() {
		NavQueues queues = queues(spiral(DimKey.OVERWORLD, new BlockXZ(0, 0), new BlockXZ(0, 2500)),
				spiral(DimKey.NETHER, new BlockXZ(0, 0), new BlockXZ(1000, 0)));
		NavLayer overlay = new NavLayer(BOTH);
		NavDistance.Pos origin = new NavDistance.Pos(0.5, 0.5);
		// In pausa: nessuna coda ha km né tempo, anche con una velocità.
		for (Component p : overlay.statusParts(queues, DimKey.NETHER, origin, 20)) {
			assertEquals("teoe_map.nav.status", tc(p).getKey());
		}
		// Attiva nel Nether: la coda OW è in attesa, senza tempo; quella del Nether ce l'ha.
		queues.resume(DimKey.NETHER);
		List<Component> parts = overlay.statusParts(queues, DimKey.NETHER, origin, 20);
		assertEquals("teoe_map.nav.status", tc(parts.get(0)).getKey());
		assertEquals("teoe_map.nav.state.waiting", tc(tc(parts.get(0)).getArgs()[2]).getKey());
		assertEquals("teoe_map.nav.status.distance_eta", tc(parts.get(1)).getKey());
	}

	@Test
	void withTheFollowerTheTimeIsAMinimum() {
		NavTask follow = NavTask.create(NavTask.Kind.TRAIL_FOLLOW, DimKey.NETHER, NavTask.Mode.ELYTRA, "F",
				List.of(new BlockXZ(1000, 2000)));
		NavQueues queues = queues(spiral(DimKey.NETHER, new BlockXZ(0, 0), new BlockXZ(1000, 0)), follow);
		queues.resume(DimKey.NETHER);
		TranslatableContents part = tc(new NavLayer(NETHER_ONLY)
				.statusParts(queues, DimKey.NETHER, new NavDistance.Pos(0.5, 0.5), 1).getFirst());
		assertEquals("teoe_map.nav.status.distance_eta", part.getKey());
		assertEquals("teoe_map.nav.distance.min", tc(part.getArgs()[2]).getKey());
		TranslatableContents min = tc(part.getArgs()[3]);
		assertEquals("teoe_map.nav.distance.min", min.getKey(), "≥ e non ~");
		TranslatableContents time = tc(min.getArgs()[0]);
		assertEquals("teoe_map.nav.eta.minutes", time.getKey(), "3000 blocchi a 1 blocco/s: 50 min");
		assertEquals(List.of(50L), List.of(time.getArgs()));
	}

	@Test
	void theEtaText() {
		assertNull(NavLayer.etaText(Double.NaN, false));
		assertEquals("teoe_map.nav.eta.under_minute", tc(tc(NavLayer.etaText(10, false)).getArgs()[0]).getKey());
		TranslatableContents approx = tc(NavLayer.etaText(3900, false));
		assertEquals("teoe_map.nav.eta.approx", approx.getKey());
		assertEquals(List.of(1L, 0L, 5L), List.of(tc(approx.getArgs()[0]).getArgs()));
		assertEquals("teoe_map.nav.distance.min", tc(NavLayer.etaText(3900, true)).getKey());
	}

	@Test
	void theTimeKeysAreTranslatedInBothLanguages() throws IOException {
		JsonObject it = lang("it_it");
		JsonObject en = lang("en_us");
		assertEquals("Coda %s: %s azioni · %s · %s · %s", it.get("teoe_map.nav.status.distance_eta").getAsString());
		assertEquals("%s queue: %s actions · %s · %s · %s", en.get("teoe_map.nav.status.distance_eta").getAsString());
		for (JsonObject l : List.of(it, en)) {
			assertEquals("~%s", l.get("teoe_map.nav.eta.approx").getAsString());
			assertEquals("< 1 min", l.get("teoe_map.nav.eta.under_minute").getAsString());
			assertEquals("%s min", l.get("teoe_map.nav.eta.minutes").getAsString());
			// I minuti a due cifre sono due argomenti, decine e unità: niente Locale né String.format.
			assertEquals("%s h %s%s min", l.get("teoe_map.nav.eta.hours_minutes").getAsString());
			assertEquals("%s h", l.get("teoe_map.nav.eta.hours").getAsString());
		}
	}

	private static JsonObject lang(String name) throws IOException {
		String path = "/assets/teoe_map/lang/" + name + ".json";
		try (InputStream in = NavLayerTest.class.getResourceAsStream(path)) {
			assertNotNull(in, path);
			return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}

	@Test
	void goalIdsAreStableAndDistinct() {
		BlockXZ p = new BlockXZ(5, 5);
		NavTask t = task(DimKey.OVERWORLD, p, new BlockXZ(9, 9), p, new BlockXZ(1, 1));
		UUID first = NavQueue.goalId(t, 0);
		UUID dup = NavQueue.goalId(t, 2);
		assertNotEquals(first, dup, "due goal con le stesse coordinate hanno id diversi");
		assertNotEquals(first, NavQueue.goalId(task(DimKey.OVERWORLD, p), 0), "azioni diverse, id diversi");

		NavQueue q = new NavQueue(DimKey.OVERWORLD);
		q.enqueue(t);
		UUID last = NavQueue.goalId(t, 3);
		assertEquals(3, q.goalFor(last).index());
		q.removeGoal(t.id(), 1); // un altro goal tolto: l'id resta
		assertEquals(2, q.goalFor(last).index());
		assertEquals(1, q.goalFor(dup).index());
		assertNull(q.goalFor(UUID.randomUUID()));
		assertEquals(1, q.positionOf(t.id()));
		assertEquals(0, q.positionOf(UUID.randomUUID()));
	}
}
