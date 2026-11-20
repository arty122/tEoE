package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.teoe.map.elytra.TakeoffPlanner.Outcome;
import com.teoe.map.elytra.TakeoffPlanner.Plan;

/** {@link TakeoffPlanner} (WP-34) su un terreno finto di blocchi pieni. */
class TakeoffPlannerTest {
	/** I piedi del giocatore: al centro del blocco (0, 64, 0), sopra il pavimento a y = 63. */
	private static final Vec3 FEET = new Vec3(0.5, 64, 0.5);
	private static final float FALLBACK_YAW = 130;

	/** Blocchi pieni; {@link #isFree} come {@code AABB.intersects}: toccare una faccia non è una collisione. */
	private static final class Blocks implements TakeoffPlanner.Space {
		final Set<BlockPos> solid = new HashSet<>();

		/** Un pavimento a y = 63 di lato 41 attorno all'origine. */
		static Blocks field() {
			Blocks b = new Blocks();
			b.fill(-20, 63, -20, 20, 63, 20);
			return b;
		}

		Blocks fill(int x0, int y0, int z0, int x1, int y1, int z1) {
			for (int x = x0; x <= x1; x++) {
				for (int y = y0; y <= y1; y++) {
					for (int z = z0; z <= z1; z++) {
						solid.add(new BlockPos(x, y, z));
					}
				}
			}
			return this;
		}

		@Override
		public boolean isFree(AABB box) {
			for (int x = (int) Math.floor(box.minX); x < box.maxX; x++) {
				for (int y = (int) Math.floor(box.minY); y < box.maxY; y++) {
					for (int z = (int) Math.floor(box.minZ); z < box.maxZ; z++) {
						if (solid.contains(new BlockPos(x, y, z))) {
							return false;
						}
					}
				}
			}
			return true;
		}
	}

	/** Un percorso verso est (+X, yaw 270) con i nodi da x = 0 a 20, che poi gira verso nord. */
	private static List<BlockPos> eastPath() {
		List<BlockPos> path = new ArrayList<>();
		for (int x = 0; x <= 20; x++) {
			path.add(new BlockPos(x, 64, 0));
		}
		for (int z = -1; z >= -20; z--) {
			path.add(new BlockPos(20, 64, z));
		}
		return path;
	}

	private static void assertPlan(Outcome outcome, float yaw, float pitch, Plan plan) {
		assertEquals(new Plan(outcome, yaw, pitch), plan);
	}

	@Test
	void openFieldTakesThePathDirectionWithThePreferredPitch() {
		// Il primo nodo a più di 8 blocchi è (9, 64, 0): est; i nodi dopo (verso nord) non contano.
		assertPlan(Outcome.OK, 270, -30, TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, Blocks.field()));
	}

	@Test
	void wallInThePathDirectionTakesTheNearestFreeYaw() {
		// Muro a x = 2, da z = -3 verso sud: chiude est e sud-est. A nord-est l'hitbox (1 blocco di lato con il margine)
		// deve superare z = -3 prima di arrivare a x = 2: serve lo yaw 190 (80° dal percorso), mentre 200 tocca il muro.
		// A sud il primo libero sarebbe 0 (90° dal percorso), più lontano.
		Blocks blocks = Blocks.field().fill(2, 60, -3, 2, 90, 50);
		assertPlan(Outcome.OK, 190, -30, TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, blocks));
	}

	@Test
	void lowCeilingLeavesOnlyTheShallowPitch() {
		// Soffitto con il fondo a y = 70: l'hitbox all'apice va da 65,05 a 66,05; in 12 blocchi sale di 3,11 a −15°
		// (cima a 69,16, libero), di 6 a −30° e di 8,49 a −45° (urtano). Il salto (fino a 67,05) ci sta.
		Blocks blocks = Blocks.field().fill(-20, 70, -20, 20, 70, 20);
		assertPlan(Outcome.OK, 270, -15, TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, blocks));
	}

	/**
	 * Giocatore appoggiato a un muro nella direzione del percorso (caso visto in gioco): con il margine pieno da subito
	 * la partenza toccava il muro e nessuna direzione era libera. Ora decolla allontanandosi dal muro: 0 e 180 (paralleli
	 * al muro, a 90° dal percorso) lo toccano col margine, il primo dopo è 10 (a destra, verso −X).
	 */
	@Test
	void againstAWallItTakesOffAwayFromIt() {
		Vec3 feet = new Vec3(0.7, 64, 0.5); // hitbox da x = 0,4 a 1,0: tocca il muro
		Blocks blocks = Blocks.field().fill(1, 64, -20, 1, 90, 20);
		assertPlan(Outcome.OK, 10, -30, TakeoffPlanner.plan(feet, eastPath(), FALLBACK_YAW, blocks));
	}

	/** Corridoio largo un blocco con il giocatore fuori centro: solo il giro senza margine trova la direzione. */
	@Test
	void aTightCorridorIsFoundWithoutTheMargin() {
		Vec3 feet = new Vec3(0.5, 64, 0.6); // hitbox da z = 0,3 a 0,9; con il margine pieno arriva a 1,1
		Blocks blocks = Blocks.field().fill(-20, 64, -1, 20, 90, -1).fill(-20, 64, 1, 20, 90, 1);
		assertPlan(Outcome.OK, 270, -30, TakeoffPlanner.plan(feet, eastPath(), FALLBACK_YAW, blocks));
	}

	@Test
	void closedOnEverySideHasNoDirection() {
		// Una stanza vuota da -2 a 2 in x/z e da 64 a 68 in y, con le pareti piene attorno.
		Blocks blocks = new Blocks().fill(-3, 63, -3, 3, 69, 3);
		blocks.solid.removeIf(p -> Math.abs(p.getX()) <= 2 && Math.abs(p.getZ()) <= 2 && p.getY() >= 64 && p.getY() <= 68);
		assertPlan(Outcome.NO_DIRECTION, 0, 0, TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, blocks));
	}

	@Test
	void pathDirectionHalfwayBetweenTwoCandidatesTakesTheOneOnTheRight() {
		// Nodo (-10, 64, 10): centro a (-9,5; 10,5), dx = -10, dz = 10 → yaw 45, a metà tra 40 e 50: vince 50 (a destra).
		List<BlockPos> path = List.of(new BlockPos(-10, 64, 10));
		assertPlan(Outcome.OK, 50, -30, TakeoffPlanner.plan(FEET, path, FALLBACK_YAW, Blocks.field()));
		// Anche attraverso lo 0: 355 è a metà tra 350 e 0, vince 0.
		assertPlan(Outcome.OK, 0, -30, TakeoffPlanner.plan(FEET, List.of(), 355, Blocks.field()));
		// L'ordine completo comincia dai due a parità, poi i successivi alternando destra e sinistra.
		int[] order = TakeoffPlanner.yawOrder(45);
		assertArrayEquals(new int[] {50, 40, 60, 30, 70, 20}, Arrays.copyOf(order, 6));
	}

	@Test
	void tooLittleHeadroomHasNoJumpSpace() {
		// Tunnel alto 2 blocchi: soffitto a y = 66.
		Blocks blocks = Blocks.field().fill(-20, 66, -20, 20, 66, 20);
		assertPlan(Outcome.NO_JUMP_SPACE, 0, 0, TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, blocks));
		// Con il soffitto a y = 68 il salto (fino a 67,05) ci sta.
		Blocks higher = Blocks.field().fill(-20, 68, -20, 20, 68, 20);
		assertEquals(Outcome.NO_DIRECTION, TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, higher).outcome());
	}

	/** WP-39, dalla lava: altezza di partenza 0, niente controllo dello spazio per il salto. */
	@Test
	void fromLavaThereIsNoJumpSpaceCheck() {
		// Un blocco sopra la testa (y = 66): da terra niente salto, dalla lava si parte verso est.
		Blocks blocks = Blocks.field().fill(0, 66, 0, 0, 66, 0);
		assertPlan(Outcome.NO_JUMP_SPACE, 0, 0, TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, blocks));
		assertPlan(Outcome.OK, 270, -30, TakeoffPlanner.plan(FEET, 0, eastPath(), FALLBACK_YAW, blocks));

		// Nessun box del salto chiesto allo spazio: tutti i box sono hitbox in planata (alte 0,6, più il margine).
		List<AABB> asked = new ArrayList<>();
		TakeoffPlanner.Space recording = box -> {
			asked.add(box);
			return false;
		};
		assertEquals(Outcome.NO_DIRECTION, TakeoffPlanner.plan(FEET, 0, eastPath(), FALLBACK_YAW, recording).outcome());
		assertEquals(2 * 108, asked.size(), "un box per candidato e giro (il primo passo), nessuno per il salto");
		for (AABB box : asked) {
			assertTrue(box.getYsize() < 1, "solo hitbox in planata: " + box);
		}
	}

	/** WP-39, dalla lava: la direzione si sceglie con l'hitbox che parte dai piedi, non dall'apice del salto. */
	@Test
	void fromLavaTheFlightStartsAtTheFeet() {
		// Soffitto a y = 68: dall'apice (65,25) nessun pitch ci passa (sotto), dai piedi (64) a −15° sì (cima 67,9 con
		// il margine).
		Blocks ceiling = Blocks.field().fill(-20, 68, -20, 20, 68, 20);
		assertEquals(Outcome.NO_DIRECTION, TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, ceiling).outcome());
		assertPlan(Outcome.OK, 270, -15, TakeoffPlanner.plan(FEET, 0, eastPath(), FALLBACK_YAW, ceiling));
		// Il primo box provato parte dai piedi.
		AABB[] first = {null};
		TakeoffPlanner.plan(FEET, 0, eastPath(), FALLBACK_YAW, box -> {
			if (first[0] == null) {
				first[0] = box;
			}
			return true;
		});
		double step = ElytraSettings.TAKEOFF_CLEAR_DISTANCE
				/ Math.ceil(ElytraSettings.TAKEOFF_CLEAR_DISTANCE / TakeoffPlanner.MAX_STEP);
		double margin = FlightSettings.MINIMUM_AVOIDANCE * step / ElytraSettings.TAKEOFF_AVOIDANCE_RAMP;
		assertEquals(FEET.y + Math.sin(Math.toRadians(30)) * step - margin, first[0].minY, 1e-9);
	}

	@Test
	void pathWithinEightBlocksTakesTheLastNode() {
		// Nessun nodo a più di 8 blocchi: l'ultimo, (-5, 64, 0), è a ovest (yaw 90), anche se i primi vanno a est.
		List<BlockPos> path = List.of(new BlockPos(1, 64, 0), new BlockPos(3, 64, 0), new BlockPos(7, 64, 3),
				new BlockPos(-5, 64, 0));
		assertPlan(Outcome.OK, 90, -30, TakeoffPlanner.plan(FEET, path, FALLBACK_YAW, Blocks.field()));
		// Un nodo esattamente a 8 blocchi non basta: conta ancora l'ultimo.
		List<BlockPos> atEight = List.of(new BlockPos(8, 64, 0), new BlockPos(0, 64, 5));
		assertPlan(Outcome.OK, 0, -30, TakeoffPlanner.plan(FEET, atEight, FALLBACK_YAW, Blocks.field()));
	}

	@Test
	void emptyPathOrLastNodeUnderThePlayerTakesTheFallbackYaw() {
		assertPlan(Outcome.OK, FALLBACK_YAW, -30, TakeoffPlanner.plan(FEET, List.of(), FALLBACK_YAW, Blocks.field()));
		assertPlan(Outcome.OK, FALLBACK_YAW, -30, TakeoffPlanner.plan(FEET, null, FALLBACK_YAW, Blocks.field()));
		List<BlockPos> here = List.of(new BlockPos(0, 64, 0), new BlockPos(0, 70, 0));
		assertPlan(Outcome.OK, FALLBACK_YAW, -30, TakeoffPlanner.plan(FEET, here, FALLBACK_YAW, Blocks.field()));
	}

	@Test
	void worstCaseTriesEveryCandidate() {
		// Terreno che respinge solo all'ultimo passo: tutti i 108 candidati si provano fino in fondo.
		Vec3 startCenter = new Vec3(FEET.x, FEET.y + ElytraSettings.TAKEOFF_JUMP_HEIGHT + TakeoffPlanner.GLIDE_SIZE / 2,
				FEET.z);
		long[] calls = {0};
		TakeoffPlanner.Space late = box -> {
			calls[0]++;
			return box.getCenter().distanceTo(startCenter) < ElytraSettings.TAKEOFF_CLEAR_DISTANCE - 0.1;
		};
		Plan plan = TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, late);
		assertEquals(Outcome.NO_DIRECTION, plan.outcome());
		int steps = (int) Math.ceil(ElytraSettings.TAKEOFF_CLEAR_DISTANCE / TakeoffPlanner.MAX_STEP);
		assertEquals(1 + 2 * 108L * steps, calls[0], "salto + due giri (con e senza margine)");

		// Il terreno finto con i blocchi, più caro di questa funzione: soffitto a y = 68 che respinge ogni candidato in
		// entrambi i giri (a y = 69 il giro senza margine passa a −15°: cima a 68,96).
		Blocks ceiling = Blocks.field().fill(-20, 68, -20, 20, 68, 20);
		assertEquals(Outcome.NO_DIRECTION, TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, ceiling).outcome());
		for (int i = 0; i < 200; i++) { // riscaldamento del JIT
			TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, late);
			TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, ceiling);
		}
		int runs = 200;
		long t0 = System.nanoTime();
		for (int i = 0; i < runs; i++) {
			TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, late);
		}
		long t1 = System.nanoTime();
		for (int i = 0; i < runs; i++) {
			TakeoffPlanner.plan(FEET, eastPath(), FALLBACK_YAW, ceiling);
		}
		long t2 = System.nanoTime();
		System.out.printf("TakeoffPlanner caso peggiore: %.1f µs (funzione), %.1f µs (blocchi finti) per piano%n",
				(t1 - t0) / 1000.0 / runs, (t2 - t1) / 1000.0 / runs);
	}
}
