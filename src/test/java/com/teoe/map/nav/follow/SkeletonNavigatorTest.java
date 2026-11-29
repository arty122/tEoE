package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SkeletonNavigator} (WP-89) su un volo sintetico: il giocatore vola verso il goal e riceve i chunk che entrano
 * nella vista circolare (come {@link TrailScenes}), il navigatore è guidato come dal follower ({@code onTick},
 * {@code isGoalReached}, {@code nextGoal} nello stesso tick). Distanza minima dei goal, trail dritte strette e larghe,
 * curva, incrocio, re-steering, goal non del navigatore, sblocco, vista, nessuna trail, reset, determinismo, direzione.
 */
class SkeletonNavigatorTest {
	/** Blocchi per tick del giocatore (il doppio dell'elytra: voli più corti, stessa geometria). */
	static final double SPEED = 3;

	/** Un goal emesso: tick, posizione del giocatore, goal, direzione del navigatore. */
	record Issued(long tick, double px, double pz, GoalSelector.Goal goal, double[] dir) {
		/** La distanza del goal come la misura il runner (centro del chunk, dal centro del blocco). */
		double distance() {
			return Math.hypot(goal.chunkX() * 16 + 8 + 0.5 - px, goal.chunkZ() * 16 + 8 + 0.5 - pz);
		}

		/** L'angolo della direzione del navigatore, in gradi (atan2 di z, x). */
		double degrees() {
			return Math.toDegrees(Math.atan2(dir[1], dir[0]));
		}
	}

	/** Il volo: mondo, registro, contesto e navigatore, guidati come dal follower. */
	static final class Flight {
		final BiFunction<Integer, Integer, CellState> world;
		final TrailChunkLog log = new TrailChunkLog(65_536);
		final LongOpenHashSet received = new LongOpenHashSet();
		final NavContext ctx = new NavContext();
		final int view;
		SkeletonNavigator nav = new SkeletonNavigator();
		final List<Issued> issued = new ArrayList<>();
		double x;
		double z = 8.5;
		long tick;
		GoalSelector.@Nullable Goal goal;

		/**
		 * @param view   la vista dei chunk ricevuti, in chunk
		 * @param ctxView la vista nel contesto ({@link NavContext#viewRadius}, 0 = non nota)
		 */
		Flight(BiFunction<Integer, Integer, CellState> world, int view, int ctxView, int reach) {
			this.world = world;
			this.view = view;
			ctx.log = log;
			ctx.trailType = GoalSelector.TrailType.OLD;
			ctx.viewRadius = ctxView;
			ctx.reachRadius = reach;
			ctx.directionWindow = 256;
		}

		Flight(BiFunction<Integer, Integer, CellState> world, int view, int reach) {
			this(world, view, view, reach);
		}

		/** I chunk nella vista non ancora ricevuti, a righe (z, poi x). */
		void receive() {
			int pcx = (int) Math.floor(x) >> 4;
			int pcz = (int) Math.floor(z) >> 4;
			for (int cz = pcz - view; cz <= pcz + view; cz++) {
				for (int cx = pcx - view; cx <= pcx + view; cx++) {
					long dx = cx - pcx;
					long dz = cz - pcz;
					if (dx * dx + dz * dz <= (long) view * view && received.add(TrailChunkLog.pack(cx, cz))) {
						log.add(world.apply(cx, cz), cx, cz);
					}
				}
			}
		}

		/** Il warm-up: lungo +X sull'asse della trail dal chunk {@code fromChunk} al chunk {@code toChunk}. */
		Flight warmup(int fromChunk, int toChunk) {
			for (int c = fromChunk; c <= toChunk; c++) {
				x = c * 16 + 8.5;
				receive();
			}
			return this;
		}

		/** Un tick del follower: contesto, {@code onTick}, goal finito → nuovo goal nello stesso tick; poi il volo. */
		void step(double speed) {
			ctx.playerX = x;
			ctx.playerZ = z;
			ctx.playerChunkX = (int) Math.floor(x) >> 4;
			ctx.playerChunkZ = (int) Math.floor(z) >> 4;
			ctx.tick = tick++;
			nav.onTick(ctx);
			if (goal == null || nav.isGoalReached(ctx, goal)) {
				goal = nav.nextGoal(ctx);
				assertNotNull(goal, "Skeleton non finisce mai la trail");
				double[] dir = nav.goalDirection();
				assertNotNull(dir);
				issued.add(new Issued(ctx.tick, x, z, goal, dir));
			}
			double gx = goal.chunkX() * 16 + 8.5 - x;
			double gz = goal.chunkZ() * 16 + 8.5 - z;
			double d = Math.hypot(gx, gz);
			if (d > speed) {
				x += gx / d * speed;
				z += gz / d * speed;
			}
			receive();
		}

		void fly(int ticks) {
			for (int t = 0; t < ticks; t++) {
				step(SPEED);
			}
		}
	}

	private static Flight straight(int width, int view, int reach) {
		return new Flight(TrailScenes.stripe(0, width, CellState.OLD), view, reach).warmup(-300, 0);
	}

	private static double minimum(int view, int reach) {
		return Math.max(reach, 16.0 * view) + 80;
	}

	// ---- Distanza minima ----

	@Test
	void everyGoalIsBeyondTheViewAndTheReachRadius() {
		List<BiFunction<Integer, Integer, CellState>> worlds = List.of(TrailScenes.stripe(0, 3, CellState.OLD),
				TrailScenes.stripe(0, 25, CellState.OLD), TrailScenes.bend(5, 60, CellState.OLD),
				TrailScenes.cross(5, 60, CellState.OLD), TrailScenes.ending(5, 60, CellState.OLD));
		for (int w = 0; w < worlds.size(); w++) {
			for (int view : new int[]{4, 6, 8, 12}) {
				for (int reach : new int[]{80, 250}) {
					Flight f = new Flight(worlds.get(w), view, reach).warmup(-300, 0);
					f.fly(2500);
					String what = "mondo " + w + " vista " + view + " raggio " + reach;
					assertTrue(f.issued.size() > 10, what + ": goal " + f.issued.size());
					for (Issued g : f.issued) {
						assertTrue(g.distance() >= minimum(view, reach), what + ": goal a " + g.distance() + " al tick "
								+ g.tick());
						assertFalse(Double.isNaN(g.dir()[0]) || Double.isNaN(g.dir()[1]), what);
					}
				}
			}
		}
	}

	// ---- Trail dritte ----

	/** Strette e larghe quanto la vista o di più: i goal restano davanti, anche dopo molti re-steering. */
	@Test
	void onAStraightTrailTheGoalsStayAhead() {
		for (int width : new int[]{1, 3, 13, 25, 49}) {
			Flight f = straight(width, 6, 250);
			f.fly(6000);
			assertTrue(f.issued.size() >= 50, "larga " + width + ": goal " + f.issued.size());
			for (Issued g : f.issued) {
				double ang = Math.toDegrees(Math.atan2(g.goal().chunkZ() * 16 + 8.5 - g.pz(),
						g.goal().chunkX() * 16 + 8.5 - g.px()));
				assertTrue(Math.abs(ang) <= 20, "larga " + width + ": goal a " + ang + "° al tick " + g.tick());
			}
			assertTrue(f.x > 6000 * SPEED * 0.9, "larga " + width + ": avanza, x = " + f.x);
		}
	}

	// ---- Curva e incrocio ----

	/** Il giocatore resta entro {@code lostDistance} (24 chunk) dalla trail. */
	private static void assertNearTrail(Flight f, String what) {
		int pcx = (int) Math.floor(f.x) >> 4;
		int pcz = (int) Math.floor(f.z) >> 4;
		int r = 24;
		for (int dz = -r; dz <= r; dz++) {
			for (int dx = -r; dx <= r; dx++) {
				if (dx * dx + dz * dz <= r * r && f.world.apply(pcx + dx, pcz + dz) == CellState.OLD) {
					return;
				}
			}
		}
		fail(what + ": a più di 24 chunk dalla trail in " + pcx + ", " + pcz);
	}

	private static void fail(String message) {
		assertTrue(false, message);
	}

	@Test
	void aRightAngleBendIsFollowed() {
		for (int view : new int[]{4, 6, 8}) {
			Flight f = new Flight(TrailScenes.bend(5, 60, CellState.OLD), view, 250).warmup(-300, 0);
			for (int t = 0; t < 6000; t++) {
				f.step(SPEED);
				if (t % 10 == 0) {
					assertNearTrail(f, "vista " + view + " tick " + t);
				}
			}
			assertTrue((int) Math.floor(f.z) >> 4 > 400, "vista " + view + ": lungo il ramo +Z, z = " + f.z);
		}
	}

	/** Incrocio a 90° pulito: resta sulla principale. */
	@Test
	void aCleanRightAngleCrossingKeepsTheMainTrail() {
		for (int view : new int[]{4, 6, 8}) {
			Flight f = new Flight(TrailScenes.cross(5, 60, CellState.OLD), view, 250).warmup(-300, 0);
			f.fly(6000);
			int pcx = (int) Math.floor(f.x) >> 4;
			int pcz = (int) Math.floor(f.z) >> 4;
			assertTrue(pcx > 400 && Math.abs(pcz) <= 24, "vista " + view + ": in " + pcx + ", " + pcz);
		}
	}

	// ---- Fine di un goal ----

	/** Con la direzione voluta oltre 10° da quella del goal, il goal finisce solo al tick di analisi. */
	@Test
	void reSteeringHappensOnlyOnAnalysisTicks() {
		Flight f = straight(3, 6, 250);
		f.fly(400);
		while (f.issued.getLast().tick() != f.tick - 1) {
			f.step(SPEED); // fino a un tick con un goal nuovo, quindi con un'analisi
		}
		long analysed = f.issued.getLast().tick();
		GoalSelector.Goal current = f.goal;
		// Oltre la frontiera (a 6 chunk) arriva una curva a 90° verso +Z e la trail dritta finisce: le uscite ora sono
		// attorno a +80°, il goal a 0°.
		int pcx = (int) Math.floor(f.x) >> 4;
		for (int cz = 0; cz <= 8; cz++) {
			assertTrue(f.log.add(CellState.OLD, pcx + 7, cz));
		}
		for (int cz = -8; cz <= 8; cz++) {
			for (int cx = pcx - 8; cx <= pcx + 12; cx++) {
				if (!f.log.isKnown(cx, cz)) {
					f.log.add(CellState.NEW, cx, cz);
				}
			}
		}
		NavContext ctx = f.ctx;
		while (f.tick < analysed + 10) {
			tickWithout(f);
			assertFalse(f.nav.isGoalReached(ctx, current), "tick " + ctx.tick + " senza analisi");
		}
		tickWithout(f);
		assertEquals(analysed + 10, ctx.tick);
		assertTrue(f.nav.isGoalReached(ctx, current), "tick di analisi: direzione cambiata; " + f.nav.status());
	}

	/** Il contesto e {@code onTick} di un tick, senza chiedere la fine del goal. */
	private static void tickWithout(Flight f) {
		f.ctx.playerX = f.x;
		f.ctx.playerZ = f.z;
		f.ctx.playerChunkX = (int) Math.floor(f.x) >> 4;
		f.ctx.playerChunkZ = (int) Math.floor(f.z) >> 4;
		f.ctx.tick = f.tick++;
		f.nav.onTick(f.ctx);
	}

	/** Un goal non del navigatore (punto cliccato, goal adottato) resta finché il giocatore non è nel raggio. */
	@Test
	void aForeignGoalLastsUntilArrival() {
		for (boolean adopted : new boolean[]{false, true}) {
			Flight f = straight(3, 6, 250);
			if (adopted) {
				f.fly(300); // un navigatore che ha già volato, poi uno nuovo con il goal salvato
				f.nav = new SkeletonNavigator();
				f.issued.clear();
			}
			GoalSelector.Goal clicked = new GoalSelector.Goal(((int) f.x >> 4) + 150, 0, 0, 0);
			f.goal = clicked;
			for (int t = 0; t < 3000 && f.issued.isEmpty(); t++) {
				double d = Math.hypot(clicked.chunkX() * 16 + 8 + 0.5 - f.x, 8 + 0.5 - f.z);
				f.step(SPEED);
				assertEquals(d < 250, !f.issued.isEmpty(), "adottato " + adopted + ": sostituito solo nel raggio, " + d);
			}
			assertFalse(f.issued.isEmpty(), "adottato " + adopted);
			Issued first = f.issued.getFirst();
			assertTrue(first.distance() >= minimum(6, 250), "poi un goal di Skeleton: " + first.distance());
		}
	}

	/**
	 * Giocatore fermo per 12 campioni: il goal ruota di 40° per {@code STUCK_HOLD} tick, poi torna lungo la trail; la
	 * volta dopo di −40°.
	 */
	@Test
	void aStillPlayerGetsTheGoalTurnedBy40Degrees() {
		Flight f = straight(3, 6, 250);
		f.fly(200);
		int before = f.issued.size();
		for (int t = 0; t < 700; t++) {
			f.step(0);
		}
		List<Issued> after = f.issued.subList(before, f.issued.size());
		String angles = after.stream().map(g -> g.tick() + ": " + Math.round(g.degrees())).toList().toString();
		Issued turned = after.stream().filter(g -> g.degrees() > 30 && g.degrees() < 50).findFirst().orElse(null);
		assertNotNull(turned, "goal ruotato di 40°: " + angles);
		for (Issued g : after) {
			if (g.tick() > turned.tick() && g.tick() < turned.tick() + 250) {
				assertEquals(turned.degrees(), g.degrees(), 1e-6, "ruotato per 250 tick: " + angles);
			}
		}
		Issued back = after.stream().filter(g -> g.tick() >= turned.tick() + 250).findFirst().orElse(null);
		assertNotNull(back, "dopo 250 tick un goal nuovo: " + angles);
		assertTrue(back.tick() < turned.tick() + 250 + 10, "al primo tick di analisi: " + angles);
		assertEquals(turned.degrees() - 40, back.degrees(), 1e-6, "di nuovo lungo la trail: " + angles);
		assertTrue(after.stream().anyMatch(g -> g.tick() > back.tick() && Math.abs(g.degrees() - back.degrees() + 40) < 1e-6),
				"la seconda volta −40°: " + angles);
	}

	// ---- Vista ----

	@Test
	void anUnknownViewCountsAs12AndAWideViewStaysInTheWindow() {
		Flight unknown = new Flight(TrailScenes.stripe(0, 3, CellState.OLD), 6, 0, 80).warmup(-300, 0);
		unknown.fly(1000);
		for (Issued g : unknown.issued) {
			assertTrue(g.distance() >= minimum(12, 80), "vista 0 = 12: " + g.distance());
		}
		Flight wide = new Flight(TrailScenes.stripe(0, 65, CellState.OLD), 32, 80).warmup(-100, 0);
		wide.fly(600);
		assertTrue(wide.issued.size() > 3);
		for (Issued g : wide.issued) {
			assertTrue(g.distance() >= minimum(32, 80), "vista 32: " + g.distance());
			assertFalse(Double.isNaN(g.dir()[0]) || Double.isNaN(g.dir()[1]));
		}
	}

	// ---- Senza trail ----

	/** Nessuna trail nella finestra, e oltre la fine della trail: goal lungo il verso di lungo periodo, mai null. */
	@Test
	void withoutTrailTheGoalFollowsTheLongTermHeading() {
		Flight far = straight(3, 6, 250);
		far.x += 200 * 16; // a 200 chunk dalla trail nota: niente nella finestra
		far.step(0);
		assertTrue(far.nav.status().startsWith("[h] nessuna trail nella finestra"), far.nav.status());
		assertTrue(far.issued.getFirst().dir()[0] > 0.99, "verso iniziale lungo +X");

		Flight end = new Flight(TrailScenes.ending(5, 100, CellState.OLD), 6, 250).warmup(-300, 0);
		end.fly(6000);
		assertTrue((int) Math.floor(end.x) >> 4 > 400, "prosegue oltre la fine, x = " + end.x);
		for (Issued g : end.issued) {
			if (g.px() > 200 * 16) {
				assertTrue(g.dir()[0] > 0.95, "dritto oltre la fine: " + g.degrees() + "° al tick " + g.tick());
			}
		}
	}

	// ---- Stato ----

	@Test
	void resetClearsTheStateAndTheSameInputsGiveTheSameGoals() {
		Flight a = straight(13, 6, 250);
		a.fly(1500);
		assertFalse(a.nav.status().isEmpty());
		a.nav.reset();
		assertEquals("", a.nav.status());
		assertNull(a.nav.goalDirection());

		Flight b = straight(13, 6, 250);
		b.fly(1500);
		Flight c = straight(13, 6, 250);
		c.nav = a.nav; // azzerato: come nuovo
		c.fly(1500);
		assertEquals(b.issued.size(), c.issued.size());
		for (int i = 0; i < b.issued.size(); i++) {
			Issued x = b.issued.get(i);
			Issued y = c.issued.get(i);
			assertEquals(x.tick(), y.tick());
			assertEquals(x.goal(), y.goal());
			assertArrayEquals(x.dir(), y.dir());
		}
	}

	@Test
	void goalDirectionIsTheUnitVectorTowardsTheGoal() {
		assertNull(new SkeletonNavigator().goalDirection(), "prima del primo goal");
		Flight f = new Flight(TrailScenes.bend(5, 60, CellState.OLD), 6, 250).warmup(-300, 0);
		f.fly(3000);
		for (Issued g : f.issued) {
			assertEquals(1, Math.hypot(g.dir()[0], g.dir()[1]), 1e-9);
			double gx = g.goal().chunkX() * 16 + 8.5 - g.px();
			double gz = g.goal().chunkZ() * 16 + 8.5 - g.pz();
			double cos = (gx * g.dir()[0] + gz * g.dir()[1]) / Math.hypot(gx, gz);
			assertTrue(cos > Math.cos(Math.toRadians(3)), "goal lungo la direzione, tick " + g.tick());
		}
		assertEquals("Skeleton", f.nav.name());
		assertFalse(f.nav.reducedReach());
		assertTrue(f.nav.debugCandidates().isEmpty());
	}

	// ---- Opzioni dalla config (WP-90) ----

	/** Impronta dei goal emessi: tick e chunk, in ordine. */
	private static long fingerprint(Flight f) {
		long h = 17;
		for (Issued g : f.issued) {
			h = h * 31 + g.tick();
			h = h * 31 + g.goal().chunkX();
			h = h * 31 + g.goal().chunkZ();
		}
		return h;
	}

	/**
	 * Con i default del contesto (margine 290, tolleranza 10) i goal sono quelli del WP-89: le impronte sono state
	 * calcolate con il {@code SkeletonNavigator} del commit {@code 6e12da8}, con le costanti {@code GOAL_MARGIN} e
	 * {@code TURN_TOL}.
	 */
	@Test
	void withTheDefaultsTheGoalsAreThoseOfWp89() {
		assertEquals(290, new NavContext().skeletonGoalMargin);
		assertEquals(10, new NavContext().skeletonTurnTolerance);
		Flight a = straight(3, 6, 250);
		a.fly(3000);
		assertEquals(36, a.issued.size());
		assertEquals(new GoalSelector.Goal(35, 0, 0, 0), a.issued.getFirst().goal());
		assertEquals(-6528654380955098507L, fingerprint(a));
		Flight b = new Flight(TrailScenes.bend(5, 60, CellState.OLD), 6, 250).warmup(-300, 0);
		b.fly(3000);
		assertEquals(91, b.issued.size());
		assertEquals(549140492565695094L, fingerprint(b));
		Flight c = new Flight(TrailScenes.cross(5, 60, CellState.OLD), 8, 80).warmup(-300, 0);
		c.fly(3000);
		assertEquals(36, c.issued.size());
		assertEquals(6494376575343922611L, fingerprint(c));
	}

	/**
	 * Il goal sta a {@code max(raggio, 16 · vista) + margine + 13} blocchi dal giocatore, a meno dello scarto del centro
	 * del chunk (al più 8 blocchi per asse): con il margine del contesto 50, 290 e 1000.
	 */
	@Test
	void theMarginOfTheContextMovesTheGoals() {
		for (int margin : new int[]{50, 290, 1000}) {
			for (int reach : new int[]{80, 250}) {
				Flight f = straight(3, 6, reach);
				f.ctx.skeletonGoalMargin = margin;
				f.fly(3000);
				double expected = Math.max(reach, 16.0 * 6) + margin + SkeletonNavigator.QUANTIZE_SLACK;
				assertTrue(f.issued.size() > 3, "margine " + margin + ": goal " + f.issued.size());
				for (Issued g : f.issued) {
					assertEquals(expected, g.distance(), 8 * Math.sqrt(2) + 0.5,
							"margine " + margin + " raggio " + reach + " tick " + g.tick());
				}
			}
		}
	}

	/** Un margine cambiato a volo in corso vale dal goal successivo, con lo stesso navigatore. */
	@Test
	void aMarginChangedDuringTheFlightAppliesFromTheNextGoal() {
		Flight f = straight(3, 6, 250);
		f.fly(600);
		SkeletonNavigator same = f.nav;
		int before = f.issued.size();
		f.ctx.skeletonGoalMargin = 1000;
		f.fly(1500);
		assertTrue(f.nav == same);
		assertTrue(f.issued.size() > before, "goal nuovi dopo il cambio");
		for (Issued g : f.issued.subList(0, before)) {
			assertEquals(250 + 290 + 13, g.distance(), 12, "prima, tick " + g.tick());
		}
		for (Issued g : f.issued.subList(before, f.issued.size())) {
			assertEquals(250 + 1000 + 13, g.distance(), 12, "dopo, tick " + g.tick());
		}
	}

	/**
	 * Un goal di Skeleton che finisce con il giocatore ancora lontano (oltre la distanza di rinnovo) finisce per il
	 * re-steering. Su una curva: con la tolleranza 180 (mai) nessuno, con 5 più che con 10 e con 45 (tra 10 e 45 l'ordine
	 * non è garantito: i voli si separano dopo il primo goal diverso).
	 */
	@Test
	void theToleranceOfTheContextDecidesTheReSteering() {
		int[] tolerances = {5, 10, 45, 180};
		int[] resteers = new int[tolerances.length];
		for (int i = 0; i < tolerances.length; i++) {
			Flight f = new Flight(TrailScenes.bend(5, 60, CellState.OLD), 6, 250).warmup(-300, 0);
			f.ctx.skeletonTurnTolerance = tolerances[i];
			f.fly(4000);
			double refresh = 250 + 30 + SkeletonNavigator.QUANTIZE_SLACK;
			for (int k = 1; k < f.issued.size(); k++) {
				Issued prev = f.issued.get(k - 1);
				Issued next = f.issued.get(k);
				double d = Math.hypot(prev.goal().chunkX() * 16 + 8.5 - next.px(),
						prev.goal().chunkZ() * 16 + 8.5 - next.pz());
				if (d >= refresh) {
					resteers[i]++;
				}
			}
		}
		String what = "re-steering con 5, 10, 45, 180 gradi: " + java.util.Arrays.toString(resteers);
		assertEquals(0, resteers[3], what);
		assertTrue(resteers[0] > resteers[1], what);
		assertTrue(resteers[0] > resteers[2], what);
		assertTrue(resteers[1] > 0 && resteers[2] > 0, what);
	}
}
