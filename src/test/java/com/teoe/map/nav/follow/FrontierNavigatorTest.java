package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FrontierNavigator} (WP-47): stesso risultato del prototipo di riferimento (a parità di direzione e di raggio di
 * arrivo) su trail casuali con seme fisso; ripiego senza vincoli; arrivo con il raggio del runner.
 */
class FrontierNavigatorTest {
	@Test
	void sameGoalsAsThePrototypeOnRandomTrails() {
		int compared = 0;
		for (long seed = 1; seed <= 12; seed++) {
			for (GoalSelector.TrailType type : NavigatorTwin.PROTOTYPE_TYPES) {
				int capacity = seed % 3 == 0 ? 600 : 8192;
				TrailScenes.Walk walk = TrailScenes.randomWalk(seed, 400, 1 + (int) (seed % 5) * 2, 10, true);
				NavigatorTwin t = new NavigatorTwin(walk, capacity, type, 16 + (int) (seed * 37 % 300), 80);
				t.ctx.w1 = t.ref.w1 = 0.5 + seed % 4;
				t.ctx.w3 = t.ref.w3 = seed % 3 * 0.7;
				FrontierNavigator nav = new FrontierNavigator();
				ReferenceNavigators.Frontier refNav = new ReferenceNavigators.Frontier();
				for (int s = 0; s <= 400; s += 7) {
					t.stepTo(s);
					GoalSelector.Goal g = nav.nextGoal(t.ctx);
					NavigatorTwin.assertSameGoal(refNav.nextGoal(t.ref), g, "seme " + seed + " " + type + " passo " + s);
					if (g != null) {
						compared++;
						assertEquals(refNav.isGoalReached(t.ref, new ReferenceNavigators.Goal(g.chunkX(), g.chunkZ(),
								0, 0)), nav.isGoalReached(t.ctx, g));
						if (s % 5 == 0) {
							t.exclude(g);
						}
					}
				}
			}
		}
		assertTrue(compared > 500, "goal confrontati: " + compared);
	}

	/**
	 * WP-63: {@code BOTH} su una trail mista dà gli stessi goal, punteggi compresi, del prototipo sulla stessa trail con
	 * i due tipi in una coda sola: è la definizione di "fusione per numero di arrivo". Capacità larga: nessuna voce
	 * esce (le capacità sono per stato, e il prototipo qui ha una coda sola).
	 */
	@Test
	void bothIsThePrototypeOnASingleQueueOfTheSameChunks() {
		int compared = 0;
		int mixed = 0;
		for (long seed = 1; seed <= 12; seed++) {
			TrailScenes.Walk walk = TrailScenes.randomWalk(seed, 400, 1 + (int) (seed % 5) * 2, 10, true);
			NavigatorTwin t = new NavigatorTwin(walk, 16_384, GoalSelector.TrailType.BOTH, 16 + (int) (seed * 37 % 300), 80);
			t.ctx.w1 = t.ref.w1 = 0.5 + seed % 4;
			t.ctx.w3 = t.ref.w3 = seed % 3 * 0.7;
			FrontierNavigator nav = new FrontierNavigator();
			ReferenceNavigators.Frontier refNav = new ReferenceNavigators.Frontier();
			for (int s = 0; s <= 400; s += 7) {
				t.stepTo(s);
				GoalSelector.Goal g = nav.nextGoal(t.ctx);
				NavigatorTwin.assertSameGoal(refNav.nextGoal(t.ref), g, "seme " + seed + " passo " + s);
				if (g != null) {
					compared++;
					mixed += t.log.typeAt(g.chunkX(), g.chunkZ()) == CellState.OLD_GEN ? 1 : 0;
					if (s % 5 == 0) {
						t.exclude(g);
					}
				}
			}
		}
		assertTrue(compared > 500, "goal confrontati: " + compared);
		assertTrue(mixed > 50, "goal sui tratti OLD_GEN: " + mixed);
	}

	@Test
	void fallsBackToUnconstrainedCandidates() {
		TrailChunkLog log = new TrailChunkLog(64);
		log.add(CellState.OLD, 2, 0); // più vicino di MIN_GOAL_DISTANCE
		NavContext ctx = new NavContext();
		ctx.log = log;
		GoalSelector.Goal g = new FrontierNavigator().nextGoal(ctx);
		assertNotNull(g);
		assertEquals(2, g.chunkX());
	}

	@Test
	void arrivalUsesTheRunnerRadiusInBlocks() {
		NavContext ctx = new NavContext();
		ctx.reachRadius = 80;
		GoalSelector.Goal g = new GoalSelector.Goal(10, 0, 0, 0); // blocco 168, 8: centro 168.5, 8.5
		ctx.playerX = 168.5 - 79.9;
		ctx.playerZ = 8.5;
		assertTrue(new FrontierNavigator().isGoalReached(ctx, g));
		ctx.playerX = 168.5 - 80;
		assertFalse(new FrontierNavigator().isGoalReached(ctx, g), "raggio escluso, come NavRunner.reached");
	}
}
