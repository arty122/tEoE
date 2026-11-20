package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;

/** Il volo con la velocità impostata (WP-37) in un mondo finto. */
class VanillaFlightTest {
	/** 30 blocchi/s. */
	private static final double SPEED = 1.5;
	private static final double EPS = 1e-9;

	/**
	 * Mondo finto: blocchi pieni, chunk non caricati. L'hitbox è 0,6 × {@code height} × 0,6 sopra i piedi (in planata
	 * 0,6, WP-48: in piedi 1,8 per i voli {@code PACKET}); la linea si
	 * controlla a passi di 0,05; il passo del tick si muove un asse alla volta (y, x, z) fino al contatto, come le
	 * collisioni del gioco.
	 */
	private static final class FakeWorld implements VanillaFlight.World {
		final Set<BlockPos> solid = new HashSet<>();
		final Set<Long> unloaded = new HashSet<>();
		Vec3 feet = Vec3.ZERO;
		double height = FlightMode.GLIDING_HEIGHT;
		/** Se non nullo sostituisce i blocchi: punto mirato e margine → libero. */
		BiPredicate clear;
		/** Se non nullo sostituisce le collisioni del passo. */
		java.util.function.UnaryOperator<Vec3> collider;

		interface BiPredicate {
			boolean test(Vec3 dest, double margin);
		}

		@Override
		public boolean hitboxClear(Vec3 start, Vec3 dest, double margin) {
			if (this.clear != null) {
				return this.clear.test(dest, margin);
			}
			AABB box = box(start).inflate(margin);
			Vec3 delta = dest.subtract(start);
			int steps = Math.max(1, (int) Math.ceil(delta.length() / 0.05));
			for (int k = 0; k <= steps; k++) {
				if (hitsSolid(box.move(delta.scale((double) k / steps)))) {
					return false;
				}
			}
			return true;
		}

		@Override
		public boolean isChunkLoaded(int chunkX, int chunkZ) {
			return !this.unloaded.contains(chunk(chunkX, chunkZ));
		}

		@Override
		public Vec3 collide(Vec3 velocity) {
			if (this.collider != null) {
				return this.collider.apply(velocity);
			}
			AABB box = box(this.feet);
			double y = axis(box, 0, velocity.y, 0);
			box = box.move(0, y, 0);
			double x = axis(box, velocity.x, 0, 0);
			box = box.move(x, 0, 0);
			double z = axis(box, 0, 0, velocity.z);
			return new Vec3(x, y, z);
		}

		/** Quanto dello spostamento su un asse ({@code dx, dy, dz}, uno solo non nullo) si fa prima del contatto. */
		private double axis(AABB box, double dx, double dy, double dz) {
			double length = dx + dy + dz;
			int steps = 1000;
			for (int k = 1; k <= steps; k++) {
				double f = (double) k / steps;
				if (hitsSolid(box.move(dx * f, dy * f, dz * f))) {
					return length * (k - 1) / steps;
				}
			}
			return length;
		}

		private boolean hitsSolid(AABB box) {
			for (BlockPos p : this.solid) {
				if (box.intersects(new AABB(p))) {
					return true;
				}
			}
			return false;
		}

		@Override
		public boolean groundBelow(Vec3 feet, double depth) {
			return hitsSolid(box(feet).expandTowards(0, -depth, 0));
		}

		AABB box(Vec3 feet) {
			return new AABB(feet.x - 0.3, feet.y, feet.z - 0.3, feet.x + 0.3, feet.y + this.height, feet.z + 0.3);
		}

		static long chunk(int cx, int cz) {
			return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
		}
	}

	private final FakeWorld world = new FakeWorld();
	private VanillaFlight.Params params = new VanillaFlight.Params(SPEED, FlightSettings.MINIMUM_AVOIDANCE, 0);
	/** WP-40: la discesa dall'ultima salita passata al volo. */
	private double fallSinceRise;

	/** Nodi lungo x a y = 64, z = 0, da 0 a {@code to} ogni {@code step} blocchi. */
	private static List<BlockPos> straight(int to, int step) {
		List<BlockPos> path = new ArrayList<>();
		for (int x = 0; x <= to; x += step) {
			path.add(new BlockPos(x, 64, 0));
		}
		return path;
	}

	private VanillaFlight.Command fly(Vec3 feet, List<BlockPos> path, int near, boolean complete) {
		this.world.feet = feet;
		return VanillaFlight.fly(feet, path, near, complete, this.params, this.world, this.fallSinceRise);
	}

	private static void assertVec(Vec3 expected, Vec3 actual) {
		assertVec(expected, actual, "");
	}

	private static void assertVec(Vec3 expected, Vec3 actual, String message) {
		assertNotNull(actual, message);
		assertEquals(expected.x, actual.x, 1e-6, message + " x di " + actual);
		assertEquals(expected.y, actual.y, 1e-6, message + " y di " + actual);
		assertEquals(expected.z, actual.z, 1e-6, message + " z di " + actual);
	}

	@Test
	void openFieldGoesToTheFarthestNodeAtTheConfiguredSpeed() {
		VanillaFlight.Command c = fly(new Vec3(0, 64, 0), straight(200, 5), 0, false);
		assertVec(new Vec3(100, 64, 0), c.aim()); // near + 20
		assertVec(new Vec3(SPEED, 0, 0), c.velocity());
	}

	@Test
	void aWallStopsTheAimAtTheLastNodeBeforeIt() {
		for (int y = 60; y < 70; y++) {
			for (int z = -3; z <= 3; z++) {
				this.world.solid.add(new BlockPos(52, y, z));
			}
		}
		VanillaFlight.Command c = fly(new Vec3(0, 64, 0), straight(100, 5), 0, false);
		assertVec(new Vec3(50, 64, 0), c.aim());
		assertVec(new Vec3(SPEED, 0, 0), c.velocity());
	}

	@Test
	void anUnloadedChunkLimitsTheAim() {
		for (int cz = -2; cz <= 2; cz++) {
			this.world.unloaded.add(FakeWorld.chunk(3, cz)); // x da 48 a 63
		}
		VanillaFlight.Command c = fly(new Vec3(0, 64, 0), straight(100, 5), 0, false);
		assertVec(new Vec3(45, 64, 0), c.aim());

		// il chunk nel mezzo della linea conta anche se il nodo mirato è caricato: si mira a metà del tratto (margine
		// 0,2), prima del chunk non caricato
		List<BlockPos> path = List.of(new BlockPos(0, 64, 0), new BlockPos(80, 64, 0));
		c = fly(new Vec3(0, 64, 0), path, 0, false);
		assertVec(new Vec3(40, 64, 0), c.aim(), "metà del tratto");

		// tutto il tratto dopo il primo chunk non è caricato: l'ultimo punto (un blocco l'uno, senza margine) nel chunk
		this.world.unloaded.add(FakeWorld.chunk(1, 0));
		this.world.unloaded.add(FakeWorld.chunk(2, 0));
		c = fly(new Vec3(0, 64, 0), path, 0, false);
		assertVec(new Vec3(15, 64, 0), c.aim(), "ultimo punto nel chunk caricato");
		assertVec(new Vec3(SPEED, 0, 0), c.velocity());
	}

	@Test
	void theEndOfACompletePathSlowsDownAndStopsAtTheCenterOfTheBlock() {
		List<BlockPos> path = List.of(new BlockPos(0, 64, 0), new BlockPos(2, 64, 0));
		VanillaFlight.Command c = fly(new Vec3(1.5, 64, 0.5), path, 1, true);
		assertVec(new Vec3(2.5, 64, 0.5), c.aim());
		assertVec(new Vec3(1, 0, 0), c.velocity());

		c = fly(new Vec3(2.5, 64, 0.5), path, 1, true);
		assertVec(new Vec3(2.5, 64, 0.5), c.aim());
		assertVec(Vec3.ZERO, c.velocity());

		// incompleto: l'ultimo nodo è un punto come gli altri, ma senza andare oltre
		c = fly(new Vec3(1.5, 64, 0), path, 1, false);
		assertVec(new Vec3(2, 64, 0), c.aim());
		assertVec(new Vec3(0.5, 0, 0), c.velocity());
	}

	/** WP-40: lontano dal suolo si scende alla velocità impostata, nella direzione del punto, qualunque sia la caduta. */
	@Test
	void aSteepDescentInTheAirKeepsTheFullSpeed() {
		this.fallSinceRise = 100;
		List<BlockPos> path = List.of(new BlockPos(0, 80, 0), new BlockPos(3, 60, 0));
		Vec3 v = fly(new Vec3(0, 80, 0), path, 0, false).velocity();
		assertEquals(SPEED, v.length(), EPS);
		assertEquals(3.0 / -20.0, v.x / v.y, EPS, "stessa direzione");
		assertEquals(0, v.z, EPS);

		// in verticale
		path = List.of(new BlockPos(0, 80, 0), new BlockPos(0, 40, 0));
		assertVec(new Vec3(0, -SPEED, 0), fly(new Vec3(0, 80, 0), path, 0, false).velocity());

		// in salita non cambia nulla
		path = List.of(new BlockPos(0, 60, 0), new BlockPos(3, 80, 0));
		assertEquals(SPEED, fly(new Vec3(0, 60, 0), path, 0, false).velocity().length(), EPS);
	}

	/** Un pavimento con la faccia di sopra a y = 64, da x = {@code fromX} a {@code toX}, z da −1 a 0. */
	private void floor(int fromX, int toX) {
		for (int x = fromX; x <= toX; x++) {
			for (int z = -1; z <= 0; z++) {
				this.world.solid.add(new BlockPos(x, 63, z));
			}
		}
	}

	private VanillaFlight.Command toward(Vec3 feet, Vec3 dest, double speed, double fall) {
		this.world.feet = feet;
		return VanillaFlight.toward(feet, dest, speed, fall, this.world);
	}

	/**
	 * WP-40: un passo che finisce sul suolo è pieno se la caduta resta entro il margine, accorciato (stessa direzione)
	 * se ne resta abbastanza, altrimenti una salita che la azzera.
	 */
	@Test
	void nearTheGroundTheFallBudgetDecides() {
		floor(-1, 1);
		Vec3 feet = new Vec3(0, 65, 0);
		Vec3 dest = new Vec3(0, 64, 0);
		assertVec(new Vec3(0, -1, 0), toward(feet, dest, SPEED, 0).velocity(), "margine sufficiente");
		assertVec(new Vec3(0, -1, 0), toward(feet, dest, SPEED, 1.5).velocity(), "margine esatto");
		assertVec(new Vec3(0, -0.5, 0), toward(feet, dest, SPEED, 2).velocity(), "accorciato al margine");
		assertVec(new Vec3(0, VanillaFlight.RESET_RISE, 0), toward(feet, dest, SPEED, 2.4).velocity(), "salita");
		assertVec(new Vec3(0, VanillaFlight.RESET_RISE, 0), toward(feet, dest, SPEED, 100).velocity(), "salita");

		// in diagonale: accorciato nella stessa direzione, la salita tiene la parte orizzontale
		feet = new Vec3(-1, 65, 0);
		Vec3 v = toward(feet, dest, SPEED, 2).velocity();
		assertEquals(-0.5, v.y, EPS);
		assertEquals(-1, v.x / v.y, EPS, "stessa direzione");
		assertVec(new Vec3(1, VanillaFlight.RESET_RISE, 0), toward(feet, dest, SPEED, 100).velocity());

		// lontano dal suolo il margine non conta
		assertVec(new Vec3(0, -SPEED, 0), toward(new Vec3(0, 70, 0), dest, SPEED, 100).velocity());
	}

	/** WP-40: sotto un soffitto che non lascia salire il punto si scarta; con margine si accorcia comunque. */
	@Test
	void underACeilingWithoutBudgetThePointIsDiscarded() {
		floor(-1, 1);
		for (int x = -1; x <= 1; x++) {
			for (int z = -1; z <= 0; z++) {
				this.world.solid.add(new BlockPos(x, 66, z));
			}
		}
		Vec3 feet = new Vec3(0, 65.38, 0); // testa a 65,98: 0,02 sotto il soffitto
		Vec3 dest = new Vec3(0, 64, 0);
		assertNull(toward(feet, dest, SPEED, 2.4));
		assertVec(new Vec3(0, -0.5, 0), toward(feet, dest, SPEED, 2).velocity());
	}

	/**
	 * WP-40: discese tick per tick fino a un punto sul pavimento (il passo del mondo finto applicato, la caduta contata
	 * come nel pilota): nessun tick tocca il suolo con la caduta oltre {@link VanillaFlight#FALL_BUDGET} e si arriva.
	 */
	@Test
	void descentsToTheFloorNeverExceedTheFallBudget() {
		floor(-1, 21);
		double maxSpeed = FlightSettings.MAX_FLIGHT_SPEED / 20.0;
		for (double speed : new double[]{SPEED, maxSpeed}) {
			for (Vec3 dest : new Vec3[]{new Vec3(0, 64, 0), new Vec3(5, 64, 0), new Vec3(20, 64, 0)}) {
				simulateDescent(new Vec3(0, 100, 0), dest, speed);
			}
		}
	}

	private void simulateDescent(Vec3 start, Vec3 dest, double speed) {
		String what = "verso " + dest + " a " + speed + " blocchi/tick";
		VanillaFlight.FallTracker tracker = new VanillaFlight.FallTracker();
		Vec3 feet = start;
		int tick = 0;
		tracker.update(tick, feet.y, false);
		int rises = 0;
		while (feet.distanceTo(dest) > 1e-6) {
			assertTrue(tick < 200, what + ": non arriva (" + feet + ")");
			VanillaFlight.Command c = toward(feet, dest, speed, tracker.fallSinceRise());
			assertNotNull(c, what);
			Vec3 v = c.velocity();
			feet = feet.add(v);
			boolean onGround = v.y < 0 && feet.y < 64 + 1e-6;
			assertTrue(feet.y > 64 - 1e-6, what + ": dentro il pavimento");
			if (onGround) {
				assertTrue(tracker.fallSinceRise() - v.y <= VanillaFlight.FALL_BUDGET + 1e-6,
						what + ": suolo con caduta " + (tracker.fallSinceRise() - v.y));
			}
			if (v.y > 0) {
				rises++;
			}
			tracker.update(++tick, feet.y, onGround);
		}
		assertTrue(rises <= 3, what + ": " + rises + " salite");
	}

	/** WP-40: la discesa dall'ultima salita, sulla posizione vera. */
	@Test
	void theFallTrackerCountsTheDescentSinceTheLastRise() {
		VanillaFlight.FallTracker f = new VanillaFlight.FallTracker();
		assertEquals(VanillaFlight.FALL_BUDGET, f.fallSinceRise(), EPS, "all'inizio sconosciuta");
		f.update(1, 100, false);
		assertEquals(VanillaFlight.FALL_BUDGET, f.fallSinceRise(), EPS);
		f.update(2, 101, false);
		assertEquals(0, f.fallSinceRise(), EPS, "salita");
		f.update(3, 99.5, false);
		f.update(4, 98, false);
		assertEquals(3, f.fallSinceRise(), EPS, "discesa");
		f.update(5, 98, false);
		assertEquals(3, f.fallSinceRise(), EPS, "fermo");
		f.update(6, 98 + VanillaFlight.FallTracker.MIN_RISE / 2, false);
		assertEquals(3, f.fallSinceRise(), EPS, "salita troppo piccola per un pacchetto");
		f.update(7, 98.1, false);
		assertEquals(0, f.fallSinceRise(), EPS);
		f.update(8, 97.6, false);
		assertEquals(0.5, f.fallSinceRise(), EPS);
		f.update(10, 97.5, false);
		assertEquals(VanillaFlight.FALL_BUDGET, f.fallSinceRise(), EPS, "tick saltato");
		f.update(11, 97, true);
		assertEquals(0, f.fallSinceRise(), EPS, "a terra");
		f.update(12, 96.5, false);
		f.onSetback();
		f.update(13, 120, false);
		assertEquals(VanillaFlight.FALL_BUDGET, f.fallSinceRise(), EPS, "dopo un setback");
		f.update(14, 110, false);
		assertEquals(VanillaFlight.FALL_BUDGET + 10, f.fallSinceRise(), EPS);
	}

	/**
	 * Un blocco accanto alla diagonale, che i raggi non vedono: il passo tocca il blocco su x e scivola su z invece di
	 * fermarsi (prima del correttivo il controllo con la scatola allargata lungo tutto il passo lo bloccava per sempre).
	 */
	@Test
	void aBlockNextToTheDiagonalMakesTheStepSlideInsteadOfStopping() {
		this.world.clear = (dest, margin) -> true;
		this.world.solid.add(new BlockPos(1, 64, 0));
		List<BlockPos> path = List.of(new BlockPos(0, 64, 0), new BlockPos(10, 64, 10));
		VanillaFlight.Command c = fly(new Vec3(0.5, 64, 0.5), path, 0, false);
		assertVec(new Vec3(10, 64, 10), c.aim());
		double side = SPEED / Math.sqrt(2);
		assertEquals(0.2, c.velocity().x, 1e-2, "fino al contatto con il blocco");
		assertEquals(side, c.velocity().z, 1e-6, "z intero");
	}

	@Test
	void aStepThatCannotAdvanceDiscardsThePointAndTriesTheNext() {
		// passi lunghi bloccati: tutti i punti a più di un blocco sono scartati, vince il primo punto del primo tratto
		// a meno di un blocco (relaxation 2)
		this.world.collider = v -> v.length() < 1 ? v : Vec3.ZERO;
		VanillaFlight.Command c = fly(new Vec3(0.2, 64, 0), straight(100, 5), 0, false);
		assertVec(new Vec3(1, 64, 0), c.aim());
		assertVec(new Vec3(0.8, 0, 0), c.velocity());

		// lo scivolamento che quasi non avanza non vale
		this.world.collider = v -> new Vec3(0, 0, v.length());
		c = fly(new Vec3(0, 64, 0.5), straight(100, 5), 0, false);
		assertNull(c.aim(), "nessun punto: fermo");
		assertVec(Vec3.ZERO, c.velocity());
	}

	@Test
	void withNothingReachableItHovers() {
		this.world.clear = (dest, margin) -> false;
		// WP-48: un punto a un passo di distanza con il passo libero si raggiunge anche senza raggi
		this.world.collider = v -> Vec3.ZERO;
		VanillaFlight.Command c = fly(new Vec3(0, 64, 0.5), straight(100, 5), 0, false);
		assertNull(c.aim());
		assertVec(Vec3.ZERO, c.velocity());
		assertSame(VanillaFlight.Command.HOVER, VanillaFlight.fly(Vec3.ZERO, List.of(), 0, true, this.params, this.world, 0));
	}

	@Test
	void aHoverTellsBlockedFromWaitingForChunks() {
		// WP-38: tutti i punti scartati dai raggi con i chunk caricati → bloccato (WP-48: e dalle collisioni, se no il
		// nodo vicino, a un passo di distanza, si raggiunge con il passo del tick)
		this.world.clear = (dest, margin) -> false;
		this.world.collider = v -> Vec3.ZERO;
		VanillaFlight.Command c = fly(new Vec3(0, 64, 0.5), straight(100, 5), 0, false);
		assertSame(VanillaFlight.Command.BLOCKED, c);
		assertTrue(c.blocked());
		this.world.collider = null;

		// tutti i punti nei chunk che mancano → in attesa, non bloccato (anche con i raggi chiusi)
		for (int cx = 1; cx <= 7; cx++) {
			this.world.unloaded.add(FakeWorld.chunk(cx, 0));
		}
		List<BlockPos> ahead = new ArrayList<>();
		for (int x = 20; x <= 100; x += 5) {
			ahead.add(new BlockPos(x, 64, 0));
		}
		c = fly(new Vec3(0, 64, 0.5), ahead, 0, false);
		assertSame(VanillaFlight.Command.HOVER, c);
		assertFalse(c.blocked());

		// basta un punto con i chunk caricati scartato dalle collisioni del passo
		this.world.clear = null;
		this.world.collider = v -> Vec3.ZERO;
		ahead.addFirst(new BlockPos(10, 64, 0));
		c = fly(new Vec3(0, 64, 0.5), ahead, 0, false);
		assertTrue(c.blocked());
		assertNull(c.aim());

		// con un punto non è mai bloccato
		this.world.collider = null;
		c = fly(new Vec3(0, 64, 0.5), ahead, 0, false);
		assertVec(new Vec3(15, 64, 0), c.aim(), "ultimo punto del tratto nel chunk caricato");
		assertFalse(c.blocked());
	}

	@Test
	void aNarrowPassagePrefersFurtherNodesWithASmallerMarginToTheNearNode() {
		this.world.clear = (dest, margin) -> margin <= FlightSettings.MINIMUM_AVOIDANCE + EPS;
		VanillaFlight.Command c = fly(new Vec3(0.2, 64, 0), straight(20, 5), 0, false);
		assertVec(new Vec3(20, 64, 0), c.aim());
	}

	@Test
	void relaxedMarginsTryPointsAlongTheSegments() {
		List<BlockPos> path = straight(20, 10);
		this.world.clear = (dest, margin) -> dest.x <= 7;
		VanillaFlight.Command c = fly(new Vec3(0.5, 64, 0), path, 0, false);
		assertVec(new Vec3(5, 64, 0), c.aim(), "metà del primo tratto (margine 0,2)");

		this.world.clear = (dest, margin) -> dest.x <= 3.5 && margin == 0;
		c = fly(new Vec3(0.5, 64, 0), path, 0, false);
		assertVec(new Vec3(3, 64, 0), c.aim(), "un punto ogni blocco (senza margine)");
	}

	@Test
	void landingMovesToTheCenterOfTheSpotWhileDescending() {
		BlockPos spot = new BlockPos(10, 60, 5);
		VanillaFlight.Command c = VanillaFlight.land(new Vec3(10.2, 70, 5.5), spot, SPEED);
		assertVec(new Vec3(0.3, -VanillaFlight.MAX_DESCENT, 0), c.velocity());
		assertVec(new Vec3(10.5, 70, 5.5), c.aim());

		c = VanillaFlight.land(new Vec3(14.5, 70, 5.5), spot, SPEED);
		assertVec(new Vec3(-SPEED, -VanillaFlight.MAX_DESCENT, 0), c.velocity());

		c = VanillaFlight.land(new Vec3(10.5, 65, 5.5), spot, SPEED);
		assertVec(new Vec3(0, -VanillaFlight.MAX_DESCENT, 0), c.velocity());
	}

	/** WP-37: con un margine di N chunk non si mira nei chunk a meno di N da un chunk non caricato. */
	@Test
	void theChunkMarginKeepsTheAimAwayFromUnloadedChunks() {
		for (int cz = -3; cz <= 3; cz++) {
			this.world.unloaded.add(FakeWorld.chunk(4, cz)); // x da 64 a 79
		}
		List<BlockPos> path = straight(200, 5);
		assertVec(new Vec3(60, 64, 0), fly(new Vec3(0, 64, 0), path, 0, false).aim(), "N = 0: fino al chunk 3");

		this.params = new VanillaFlight.Params(SPEED, FlightSettings.MINIMUM_AVOIDANCE, 1);
		assertVec(new Vec3(45, 64, 0), fly(new Vec3(0, 64, 0), path, 0, false).aim(), "N = 1: fino al chunk 2");

		this.params = new VanillaFlight.Params(SPEED, FlightSettings.MINIMUM_AVOIDANCE, 2);
		assertVec(new Vec3(30, 64, 0), fly(new Vec3(0, 64, 0), path, 0, false).aim(), "N = 2: fino al chunk 1");

		// anche di lato: un chunk non caricato accanto alla linea
		this.world.unloaded.clear();
		this.world.unloaded.add(FakeWorld.chunk(2, 1));
		this.params = new VanillaFlight.Params(SPEED, FlightSettings.MINIMUM_AVOIDANCE, 1);
		assertVec(new Vec3(15, 64, 0), fly(new Vec3(0, 64, 0), path, 0, false).aim(), "il chunk 1 confina con (2, 1)");
	}

	/**
	 * WP-37: il margine A fa provare i margini 2A, A, 0; WP-45: nel gioco A è la costante
	 * {@link FlightSettings#MINIMUM_AVOIDANCE} (0,2).
	 */
	@Test
	void theMinimumAvoidanceSetsTheMargins() {
		List<Double> margins = new ArrayList<>();
		this.world.clear = (dest, margin) -> {
			if (!margins.contains(margin)) {
				margins.add(margin);
			}
			return false;
		};
		fly(new Vec3(0, 64, 0.5), straight(20, 5), 0, false);
		assertEquals(List.of(2 * FlightSettings.MINIMUM_AVOIDANCE, FlightSettings.MINIMUM_AVOIDANCE, 0.0), margins);
		assertEquals(List.of(0.4, 0.2, 0.0), margins);

		margins.clear();
		this.params = new VanillaFlight.Params(SPEED, 0.75, 0);
		fly(new Vec3(0, 64, 0.5), straight(20, 5), 0, false);
		assertEquals(List.of(1.5, 0.75, 0.0), margins);

		// con un margine grande il passaggio stretto si fa con il margine successivo
		this.world.clear = (dest, margin) -> margin <= 0.75;
		assertVec(new Vec3(20, 64, 0), fly(new Vec3(0, 64, 0.5), straight(20, 5), 0, false).aim());
	}

	@Test
	void loadedAlongSamplesTheLine() {
		this.world.unloaded.add(FakeWorld.chunk(1, 0));
		assertTrue(VanillaFlight.loadedAlong(new Vec3(0, 64, 0), new Vec3(15, 64, 0), 0, this.world));
		assertFalse(VanillaFlight.loadedAlong(new Vec3(0, 64, 0), new Vec3(40, 64, 0), 0, this.world));
		assertTrue(VanillaFlight.loadedAlong(new Vec3(0, 64, 0), new Vec3(0, 64, 0), 0, this.world));
	}

	/**
	 * WP-39: nel gioco i raggi del volo si fanno sul level (lava libera) con il contesto occupato o con il giocatore
	 * nella lava; per il pathfinder la lava è solida e dalla lava ogni punto risulterebbe bloccato.
	 */
	@Test
	void raysOnTheLevelWithTheContextBusyOrInLava() {
		assertFalse(ElytraBehavior.usesLevelRays(false, false, false));
		assertTrue(ElytraBehavior.usesLevelRays(true, false, false));
		assertTrue(ElytraBehavior.usesLevelRays(false, true, false));
		assertTrue(ElytraBehavior.usesLevelRays(true, true, false));
	}

	/**
	 * WP-42, dal dump dell'operatore: il giocatore sta su un punto di un tratto il cui nodo dopo è oltre un muro,
	 * schiacciato tra muro e pavimento (ogni prova con il margine è bloccata). Il punto raggiunto è l'unico libero: resta
	 * fermo, ma come fermo per un ostacolo, così il percorso si ricalcola dopo {@code HOVER_RECALC_TICKS}.
	 */
	@Test
	void stuckOnAnIntermediatePointCountsAsBlocked() {
		for (int x = -5; x <= 45; x++) {
			for (int z = -1; z <= 1; z++) {
				this.world.solid.add(new BlockPos(x, 63, z));
			}
		}
		for (int y = 64; y <= 66; y++) {
			for (int z = -1; z <= 1; z++) {
				this.world.solid.add(new BlockPos(20, y, z));
			}
		}
		List<BlockPos> path = List.of(new BlockPos(0, 64, 0), new BlockPos(40, 64, 0), new BlockPos(44, 64, 0));
		VanillaFlight.Command c = fly(new Vec3(19, 64, 0), path, 0, false);
		assertVec(Vec3.ZERO, c.velocity());
		assertTrue(c.blocked(), "fermo su un punto intermedio: come un ostacolo");

		VanillaFlight.Command arrival = fly(new Vec3(44.5, 64, 0.5), path, 2, true);
		assertVec(Vec3.ZERO, arrival.velocity());
		assertFalse(arrival.blocked(), "l'arrivo del percorso completo non è un ostacolo");
	}

	/** WP-42: anche dentro un blocco solido per il pathfinder ma senza collisione (liane del Nether). */
	@Test
	void raysOnTheLevelInsideTheVines() {
		assertTrue(ElytraBehavior.usesLevelRays(false, false, true));
	}

	// ------------------------------------------------------------------ WP-48: hitbox in piedi

	/**
	 * Lo scenario del dump dell'operatore del 2026-10-25 ({@code PACKET}, hitbox in piedi): la testa (y 66,19) è a filo
	 * della faccia sud di un blocco (0, 66, −1), il percorso va a nord e in basso. Ogni linea retta dai piedi entra nel
	 * blocco prima di scendere sotto la sua faccia; il passo del tick con le collisioni (prima l'asse Y) scende sotto il
	 * blocco e da lì il punto si vede: il giocatore si stacca invece di restare fermo.
	 */
	@Test
	void aHeadFlushWithABlockGetsFreeWithTheTickStep() {
		this.world.height = FlightMode.STANDING_HEIGHT;
		this.world.solid.add(new BlockPos(0, 66, -1));
		Vec3 feet = new Vec3(0.5, 64.39, 0.3);
		List<BlockPos> path = List.of(new BlockPos(0, 62, -2), new BlockPos(0, 62, -10));
		for (BlockPos node : path) {
			assertFalse(this.world.hitboxClear(feet, VanillaFlight.point(path, path.indexOf(node), false), 0),
					"la linea retta dai piedi entra nel blocco: " + node);
		}

		VanillaFlight.Command c = fly(feet, path, 0, false);
		assertNotNull(c.aim(), "fermo in aria");
		assertTrue(c.aim().z < -2 - EPS, "un punto del tratto verso nord: " + c.aim());
		assertEquals(SPEED, c.velocity().length(), 1e-6, "passo intero");
		AABB after = this.world.box(feet.add(c.velocity()));
		assertTrue(after.maxY <= 66, "la testa passa sotto il blocco: " + after);

		// con l'hitbox in planata la linea retta passava già
		this.world.height = FlightMode.GLIDING_HEIGHT;
		assertTrue(this.world.hitboxClear(feet, new Vec3(0, 62, -10), 0));
	}

	/** WP-48: il passo del tick passa ma dopo il passo un muro copre tutti i punti: il punto resta scartato. */
	@Test
	void theTickStepDoesNotSeeThroughAWall() {
		this.world.height = FlightMode.STANDING_HEIGHT;
		this.world.solid.add(new BlockPos(0, 66, -1));
		for (int x = -4; x <= 4; x++) {
			for (int y = 56; y <= 72; y++) {
				this.world.solid.add(new BlockPos(x, y, -5));
			}
		}
		Vec3 feet = new Vec3(0.5, 64.39, 0.3);
		List<BlockPos> path = List.of(new BlockPos(0, 62, -8), new BlockPos(0, 62, -12));
		VanillaFlight.Command c = fly(feet, path, 0, false);
		assertSame(VanillaFlight.Command.BLOCKED, c);
	}
}
