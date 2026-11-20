package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PredictiveNavigator} (WP-47): stesso risultato del prototipo di riferimento su voli simulati (goal emessi,
 * chiusure, rinunce), e i casi del prototipo uno per uno: primo goal con la sola direzione, punto medio con il salto
 * tra candidati, stime opposte, scala di ripiego, rinuncia, chiusura al 60%, arrivo per un goal non emesso.
 */
class PredictiveNavigatorTest {
	@Test
	void sameGoalsAsThePrototypeAlongSimulatedFlights() {
		int issued = 0;
		for (long seed = 1; seed <= 12; seed++) {
			for (GoalSelector.TrailType type : NavigatorTwin.PROTOTYPE_TYPES) {
				TrailScenes.Walk walk = TrailScenes.randomWalk(100 + seed, 900, 1 + (int) (seed % 4) * 3, 10, true);
				NavigatorTwin t = new NavigatorTwin(walk, seed % 2 == 0 ? 800 : 8192, type, 16 + (int) (seed * 53 % 200),
						seed % 2 == 0 ? 80 : 64);
				t.ctx.prediction.projectionDistance = t.ref.projectionDistance = 100 + seed * 40;
				t.ctx.prediction.fallbackSteps = t.ref.fallbackSteps = 1 + (int) (seed % 3);
				PredictiveNavigator nav = new PredictiveNavigator();
				ReferenceNavigators.Predictive refNav = new ReferenceNavigators.Predictive();
				issued += fly(t, nav, refNav, seed, type.toString());
			}
		}
		assertTrue(issued > 150, "goal emessi: " + issued);
	}

	/** Lo stesso volo per i due navigatori, passo per passo: goal, chiusure e rinunce devono coincidere. */
	private static int fly(NavigatorTwin t, PredictiveNavigator nav, ReferenceNavigators.Predictive refNav, long seed,
			String label) {
		int issued = 0;
		GoalSelector.Goal current = null;
		ReferenceNavigators.Goal refCurrent = null;
		int sinceIssue = 0;
		for (int s = 0; s <= 900; s++) {
			t.stepTo(s);
			String what = "seme " + seed + " " + label + " passo " + s;
			boolean next;
			if (current == null) {
				next = true;
			} else {
				boolean reached = nav.isGoalReached(t.ctx, current);
				assertEquals(refNav.isGoalReached(t.ref, refCurrent), reached, what + " chiuso");
				next = reached;
				if (!reached && ++sinceIssue == 60 && seed % 3 == 0) {
					// Una rinuncia del watchdog.
					nav.onGoalAbandoned(current);
					refNav.onGoalAbandoned();
					t.exclude(current);
					next = true;
				}
			}
			if (next) {
				current = nav.nextGoal(t.ctx);
				refCurrent = refNav.nextGoal(t.ref);
				NavigatorTwin.assertSameGoal(refCurrent, current, what);
				sinceIssue = 0;
				if (current != null) {
					issued++;
				}
			}
		}
		return issued;
	}

	/**
	 * WP-63: {@code BOTH} su una trail mista si comporta come il prototipo sulla stessa trail con i due tipi in una coda
	 * sola: stessi goal, stesse chiusure (i chunk nuovi dopo un goal sono la somma dei due contatori).
	 */
	@Test
	void bothIsThePrototypeOnASingleQueueOfTheSameChunks() {
		int issued = 0;
		for (long seed = 1; seed <= 12; seed++) {
			TrailScenes.Walk walk = TrailScenes.randomWalk(100 + seed, 900, 1 + (int) (seed % 4) * 3, 10, true);
			NavigatorTwin t = new NavigatorTwin(walk, 32_768, GoalSelector.TrailType.BOTH, 16 + (int) (seed * 53 % 200),
					seed % 2 == 0 ? 80 : 64);
			t.ctx.prediction.projectionDistance = t.ref.projectionDistance = 100 + seed * 40;
			t.ctx.prediction.fallbackSteps = t.ref.fallbackSteps = 1 + (int) (seed % 3);
			issued += fly(t, new PredictiveNavigator(), new ReferenceNavigators.Predictive(), seed, "BOTH");
		}
		assertTrue(issued > 75, "goal emessi: " + issued);
	}

	/** WP-63: con {@code BOTH} i chunk nuovi dopo un goal si contano su entrambe le code. */
	@Test
	void bothCountsTheNewChunksOfBothQueues() {
		for (GoalSelector.TrailType type : NavigatorTwin.PROTOTYPE_TYPES) {
			if (type == GoalSelector.TrailType.OLD_GEN) {
				continue; // la trail della scena è OLD
			}
			assertTrue(lastPredictionFailedWithFourPlusFourChunks(type), "con OLD 4 chunk nuovi non bastano");
		}
		assertFalse(lastPredictionFailedWithFourPlusFourChunks(GoalSelector.TrailType.BOTH), "con BOTH sono 8");
	}

	/** Un goal, poi 4 OLD e 4 OLD_GEN nuovi: {@code true} se alla chiusura la previsione conta come fallita. */
	private static boolean lastPredictionFailedWithFourPlusFourChunks(GoalSelector.TrailType type) {
		NavContext ctx = straightTrail(40, 30);
		ctx.trailType = type;
		PredictiveNavigator nav = new PredictiveNavigator();
		GoalSelector.Goal g = nav.nextGoal(ctx);
		assertTrue(nav.status().contains("predicted"), nav.status());
		for (int i = 0; i < 4; i++) {
			ctx.log.add(CellState.OLD, 100 + i, 50);
			ctx.log.add(CellState.OLD_GEN, 100 + i, 60);
		}
		ctx.playerX = g.chunkX() * 16 + 8;
		ctx.playerChunkX = g.chunkX();
		assertTrue(nav.isGoalReached(ctx, g));
		nav.nextGoal(ctx);
		return nav.reducedReach();
	}

	/** Una trail dritta lungo +X larga 1 con NEW attorno, giocatore al chunk {@code (px, 0)}. */
	private static NavContext straightTrail(int length, int px) {
		TrailChunkLog log = new TrailChunkLog(8192);
		for (int x = 0; x <= length; x++) {
			for (int z = -12; z <= 12; z++) {
				if (z != 0) {
					log.add(CellState.NEW, x, z);
				}
			}
			log.add(CellState.OLD, x, 0);
		}
		NavContext ctx = new NavContext();
		ctx.log = log;
		ctx.directionWindow = 16;
		ctx.playerChunkX = px;
		ctx.playerX = px * 16 + 8;
		ctx.playerZ = 8;
		return ctx;
	}

	@Test
	void firstGoalIsProjectedAlongTheDirectionOnly() {
		NavContext ctx = straightTrail(40, 30);
		PredictiveNavigator nav = new PredictiveNavigator();
		GoalSelector.Goal g = nav.nextGoal(ctx);
		assertNotNull(g);
		// Candidato (40, 0): centro 648; +300 blocchi lungo X → 948 → chunk 59.
		assertEquals(59, g.chunkX());
		assertEquals(0, g.chunkZ());
		assertTrue(nav.status().startsWith("candidate 40, 0, predicted"), nav.status());
	}

	@Test
	void secondGoalIsTheMidpointWithTheCandidateHop() {
		// Trail lungo +X fino a (40, 0) con NEW ai lati (3 righe), lasciando libera la colonna x = 40 sopra.
		TrailChunkLog log = new TrailChunkLog(8192);
		for (int x = 0; x <= 40; x++) {
			for (int z = 1; z <= 3; z++) {
				log.add(CellState.NEW, x, -z);
				if (x < 40) {
					log.add(CellState.NEW, x, z);
				}
			}
			log.add(CellState.OLD, x, 0);
		}
		NavContext ctx = new NavContext();
		ctx.log = log;
		ctx.directionWindow = 16;
		ctx.playerChunkX = 30;
		ctx.playerX = 30 * 16 + 8;
		ctx.playerZ = 8;
		PredictiveNavigator nav = new PredictiveNavigator();
		GoalSelector.Goal first = nav.nextGoal(ctx);
		assertEquals(59, first.chunkX(), nav.status());
		// La trail gira verso +Z da (40, 0) fino a (40, 10), con NEW larghi ai lati: il candidato nuovo è (40, 10).
		log.add(CellState.NEW, 41, 0);
		for (int z = 1; z <= 10; z++) {
			for (int x = 30; x <= 50; x++) {
				if (x != 40) {
					log.add(CellState.NEW, x, z);
				}
			}
			log.add(CellState.OLD, 40, z);
		}
		ctx.directionWindow = 8; // solo il tratto nuovo: direzione +Z
		ctx.playerChunkX = 40;
		ctx.playerChunkZ = 2;
		ctx.playerX = 648;
		ctx.playerZ = 2 * 16 + 8;
		GoalSelector.Goal g = nav.nextGoal(ctx);
		double[] dir = GoalSelector.computeDirection(log, ctx.trailType, ctx.directionWindow);
		assertNotNull(dir);
		assertEquals(1, dir[1], 1e-9);
		// Salto (40, 0) → (40, 10) = (0, 1): punto medio tra le due proiezioni di 300 blocchi da (40, 10).
		double ox = 648;
		double oz = 10 * 16 + 8;
		double mx = (ox + (ox + dir[0] * 300)) / 2;
		double mz = ((oz + 300) + (oz + dir[1] * 300)) / 2;
		assertEquals((int) Math.floor(mx / 16), g.chunkX(), nav.status());
		assertEquals((int) Math.floor(mz / 16), g.chunkZ(), nav.status());
		assertTrue(nav.status().startsWith("candidate 40, 10, predicted (agreement 1.0)"), nav.status());
	}

	@Test
	void opposedEstimatesAimAtTheCandidate() {
		NavContext ctx = straightTrail(40, 30);
		ctx.directionWindow = 64;
		PredictiveNavigator nav = new PredictiveNavigator();
		assertEquals(59, nav.nextGoal(ctx).chunkX());
		// La trail continua anche dall'altro capo, verso −X: il candidato nuovo è (−10, 0), il salto va verso −X mentre
		// la direzione (finestra lunga) resta +X.
		ctx.log.add(CellState.NEW, 41, 0);
		for (int x = -1; x >= -10; x--) {
			for (int z = -12; z <= 12; z++) {
				if (z != 0) {
					ctx.log.add(CellState.NEW, x, z);
				}
			}
			ctx.log.add(CellState.OLD, x, 0);
		}
		ctx.playerChunkX = 20;
		ctx.playerX = 20 * 16 + 8;
		double[] dir = GoalSelector.computeDirection(ctx.log, ctx.trailType, ctx.directionWindow);
		assertTrue(dir[0] > 0, "direzione +X");
		GoalSelector.Goal g = nav.nextGoal(ctx);
		assertEquals(-10, g.chunkX());
		assertEquals(0, g.chunkZ());
		assertTrue(nav.status().endsWith("following candidate"), nav.status());
	}

	/** WP-47: media pesata tra il salto (A) e la direzione (B), {@code hopWeight}; 0,5 = il punto medio. */
	@Test
	void hopWeightMovesTheGoalBetweenTheTwoProjections() {
		double[][] expected = new double[3][];
		double[] weights = {0, 0.25, 1};
		for (int k = 0; k < weights.length; k++) {
			// Trail lungo +X fino a (40, 0), NEW ai lati senza chiudere la colonna x = 40 verso +Z.
			TrailChunkLog log = new TrailChunkLog(8192);
			for (int x = 0; x <= 40; x++) {
				for (int z = 1; z <= 3; z++) {
					log.add(CellState.NEW, x, -z);
					if (x < 40) {
						log.add(CellState.NEW, x, z);
					}
				}
				log.add(CellState.OLD, x, 0);
			}
			NavContext ctx = new NavContext();
			ctx.log = log;
			ctx.directionWindow = 64;
			ctx.playerChunkX = 30;
			ctx.playerX = 30 * 16 + 8;
			ctx.playerZ = 8;
			ctx.prediction.hopWeight = weights[k];
			PredictiveNavigator nav = new PredictiveNavigator();
			assertEquals(40, nav.nextGoal(ctx).chunkX() - 19, "primo goal da (40, 0)");
			// La trail gira in diagonale fino a (46, 6): salto (1, 1)/√2, direzione della trail ancora circa +X.
			log.add(CellState.NEW, 41, 0);
			for (int z = 1; z <= 6; z++) {
				log.add(CellState.OLD, 40 + z, z);
				for (int x = 38; x <= 50; x++) {
					log.add(CellState.NEW, x, z);
				}
			}
			double[] dir = GoalSelector.computeDirection(ctx.log, ctx.trailType, ctx.directionWindow);
			assertTrue(dir[0] > 0.9, "direzione ancora +X");
			GoalSelector.Goal g = nav.nextGoal(ctx);
			assertTrue(nav.status().startsWith("candidate 46, 6, predicted"), nav.status());
			double ox = 46 * 16 + 8;
			double oz = 6 * 16 + 8;
			double w = weights[k];
			double hop = Math.sqrt(0.5);
			double px = (ox + hop * 300) * w + (ox + dir[0] * 300) * (1 - w);
			double pz = (oz + hop * 300) * w + (oz + dir[1] * 300) * (1 - w);
			assertEquals((int) Math.floor(px / 16), g.chunkX(), "peso " + w + " " + nav.status());
			assertEquals((int) Math.floor(pz / 16), g.chunkZ(), "peso " + w + " " + nav.status());
			expected[k] = new double[]{g.chunkX(), g.chunkZ()};
		}
		assertTrue(expected[0][1] < expected[1][1] && expected[1][1] < expected[2][1], "più peso, più verso +Z");
	}

	@Test
	void fallbackLadderAndAbandonGoToTheCandidate() {
		NavContext ctx = straightTrail(40, 30);
		ctx.prediction.minNewChunks = 8;
		PredictiveNavigator nav = new PredictiveNavigator();
		GoalSelector.Goal g = nav.nextGoal(ctx);
		// Il giocatore copre la proiezione senza chunk nuovi della trail: un gradino della scala.
		ctx.playerX = g.chunkX() * 16 + 8;
		ctx.playerChunkX = g.chunkX();
		assertTrue(nav.isGoalReached(ctx, g));
		GoalSelector.Goal back = nav.nextGoal(ctx);
		assertEquals(40, back.chunkX(), "fallbackSteps 1: dritto al candidato");
		assertTrue(nav.status().endsWith("following candidate"), nav.status());
		// Rinuncia del watchdog: un altro gradino, sempre il candidato.
		nav.onGoalAbandoned(back);
		assertEquals(40, nav.nextGoal(ctx).chunkX());
	}

	@Test
	void fallbackStepsBisectTowardsTheCandidate() {
		NavContext ctx = straightTrail(40, 30);
		ctx.prediction.fallbackSteps = 3;
		PredictiveNavigator nav = new PredictiveNavigator();
		GoalSelector.Goal g = nav.nextGoal(ctx); // chunk 59, centro 952
		ctx.playerX = 952;
		assertTrue(nav.isGoalReached(ctx, g));
		GoalSelector.Goal half = nav.nextGoal(ctx);
		assertEquals((int) Math.floor((648 + 952) / 2.0 / 16), half.chunkX());
		assertTrue(nav.status().startsWith("candidate 40, 0, backing off"), nav.status());
	}

	/**
	 * WP-58: raggio ridotto solo per i goal del ramo {@code fallbackStep > 0} (previsione fallita, rinuncia, gradini
	 * della scala); non per una previsione, né per il candidato scelto perché le stime sono opposte, né dopo un reset.
	 */
	@Test
	void onlyGoalsAfterAFailedPredictionUseTheReducedReach() {
		NavContext ctx = straightTrail(40, 30);
		PredictiveNavigator nav = new PredictiveNavigator();
		assertFalse(nav.reducedReach(), "nessun goal");
		GoalSelector.Goal g = nav.nextGoal(ctx);
		assertFalse(nav.reducedReach(), "previsione");
		ctx.playerX = g.chunkX() * 16 + 8;
		ctx.playerChunkX = g.chunkX();
		assertTrue(nav.isGoalReached(ctx, g)); // nessun chunk nuovo: previsione fallita
		nav.nextGoal(ctx);
		assertTrue(nav.status().endsWith("following candidate"), nav.status());
		assertTrue(nav.reducedReach(), "candidato dopo la previsione fallita");
		nav.onGoalAbandoned(g);
		nav.nextGoal(ctx);
		assertTrue(nav.reducedReach(), "candidato dopo una rinuncia");
		nav.reset();
		assertFalse(nav.reducedReach(), "dopo il reset");

		// Gradino intermedio della scala (fallbackSteps > 1): anche lui ridotto.
		NavContext three = straightTrail(40, 30);
		three.prediction.fallbackSteps = 3;
		PredictiveNavigator ladder = new PredictiveNavigator();
		ladder.nextGoal(three);
		three.playerX = 952;
		assertTrue(ladder.isGoalReached(three, new GoalSelector.Goal(59, 0, 0, 0)));
		ladder.nextGoal(three);
		assertTrue(ladder.status().contains("backing off"), ladder.status());
		assertTrue(ladder.reducedReach());

		// Il candidato scelto perché le due stime sono opposte non è un ripiego: raggio pieno.
		NavContext opposed = straightTrail(40, 30);
		opposed.directionWindow = 64;
		PredictiveNavigator other = new PredictiveNavigator();
		other.nextGoal(opposed);
		opposed.log.add(CellState.NEW, 41, 0);
		for (int x = -1; x >= -10; x--) {
			for (int z = -12; z <= 12; z++) {
				if (z != 0) {
					opposed.log.add(CellState.NEW, x, z);
				}
			}
			opposed.log.add(CellState.OLD, x, 0);
		}
		opposed.playerChunkX = 20;
		opposed.playerX = 20 * 16 + 8;
		assertEquals(-10, other.nextGoal(opposed).chunkX());
		assertTrue(other.status().endsWith("following candidate"), other.status());
		assertFalse(other.reducedReach());
		assertFalse(new FrontierNavigator().reducedReach(), "Frontier: sempre raggio pieno");
	}

	@Test
	void closesAtSixtyPercentOfTheProjection() {
		NavContext ctx = straightTrail(40, 30);
		ctx.reachRadius = 16;
		PredictiveNavigator nav = new PredictiveNavigator();
		GoalSelector.Goal g = nav.nextGoal(ctx); // da 648 a 952: 304 blocchi
		ctx.playerX = 952 - 304 * 0.4 - 1;
		assertFalse(nav.isGoalReached(ctx, g));
		ctx.playerX = 952 - 304 * 0.4 + 0.5;
		assertTrue(nav.isGoalReached(ctx, g));
	}

	@Test
	void aGoalItDidNotIssueUsesArrival() {
		NavContext ctx = straightTrail(40, 30);
		PredictiveNavigator nav = new PredictiveNavigator();
		GoalSelector.Goal saved = new GoalSelector.Goal(35, 0, 0, 0); // dal file delle code dopo un riavvio
		ctx.playerX = 35 * 16 + 8.5 - 100;
		assertFalse(nav.isGoalReached(ctx, saved));
		ctx.playerX = 35 * 16 + 8.5 - 79;
		assertTrue(nav.isGoalReached(ctx, saved));
		assertEquals("no candidate", nav.status());
	}

	@Test
	void noCandidateMeansTrailEnded() {
		NavContext ctx = new NavContext();
		ctx.log = new TrailChunkLog(16);
		assertNull(new PredictiveNavigator().nextGoal(ctx));
	}
}
