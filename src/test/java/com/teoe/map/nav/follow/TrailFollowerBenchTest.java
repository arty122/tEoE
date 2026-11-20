package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tempo del calcolo di un goal del trail follower (WP-47, GUIDE §18) sul main thread: registro pieno con
 * {@code navFollowLogSize} = 65.536 voci dense della trail (striscia larga 40 chunk lungo Z, NEW ai lati, raggio
 * visivo 32), giocatore sul fronte. Criterio: sotto 2 ms con la finestra di default (256) e con la massima (2048).
 * Mediana di 50 calcoli dopo un riscaldamento, con la direzione da ricalcolare a ogni goal. {@code @Tag("bench")}.
 * WP-63: lo stesso criterio con {@code BOTH} e 65.536 voci per stato, a tratti lunghi e a tratti di un chunk (le due code
 * fuse a ogni voce, il caso peggiore della fusione).
 */
@Tag("bench")
class TrailFollowerBenchTest {
	static final double MAX_MILLIS = 2.0;

	@Test
	void goalOnAFullDenseLog() {
		int capacity = 65_536;
		List<TrailScenes.Arrival> arrivals = TrailScenes.straight(90, 40, 1700, 32, 1, CellState.OLD);
		TrailChunkLog log = TrailScenes.log(capacity, arrivals);
		assertTrue(log.size(CellState.OLD) == capacity, "trail piena: " + log.size(CellState.OLD));
		int frontZ = -1700;
		for (FollowNavigatorType type : FollowNavigatorType.values()) {
			for (int window : new int[]{256, 2048}) {
				double ms = median(type, log, GoalSelector.TrailType.OLD, frontZ, window);
				System.out.printf(Locale.ROOT, "follower %s finestra %d: %.3f ms (registro %d voci)%n", type, window,
						ms, log.size());
				assertTrue(ms < MAX_MILLIS, type + " finestra " + window + ": " + ms + " ms");
			}
		}
	}

	@Test
	void goalWithBothQueuesFull() {
		int capacity = 65_536;
		int steps = 3400;
		double worst = 0;
		for (int tract : new int[]{64, 1}) {
			List<TrailScenes.Arrival> arrivals = TrailScenes.alternatingWalk(90, 40, steps, 32, tract).arrivals();
			TrailChunkLog log = TrailScenes.log(capacity, arrivals);
			assertTrue(log.size(CellState.OLD) == capacity && log.size(CellState.OLD_GEN) == capacity,
					"code piene: " + log.size(CellState.OLD) + ", " + log.size(CellState.OLD_GEN));
			for (FollowNavigatorType type : FollowNavigatorType.values()) {
				for (int window : new int[]{256, 2048}) {
					double ms = median(type, log, GoalSelector.TrailType.BOTH, -steps, window);
					System.out.printf(Locale.ROOT, "follower BOTH %s tratti %d finestra %d: %.3f ms (registro %d voci)%n",
							type, tract, window, ms, log.size());
					worst = Math.max(worst, ms);
				}
			}
		}
		assertTrue(worst < MAX_MILLIS, "il più lento: " + worst + " ms");
	}

	private static double median(FollowNavigatorType type, TrailChunkLog log, GoalSelector.TrailType trail, int frontZ,
			int window) {
		int runs = 50;
		double[] t = new double[runs];
		for (int warm = 0; warm < 100; warm++) {
			once(type, log, trail, frontZ, window);
		}
		for (int i = 0; i < runs; i++) {
			long t0 = System.nanoTime();
			once(type, log, trail, frontZ, window);
			t[i] = (System.nanoTime() - t0) / 1e6;
		}
		java.util.Arrays.sort(t);
		return t[runs / 2];
	}

	private static void once(FollowNavigatorType type, TrailChunkLog log, GoalSelector.TrailType trail, int frontZ,
			int window) {
		log.directionChanges = -1; // in gioco tra due goal il registro cambia: niente direzione già calcolata
		TrailNavigator nav = type.create();
		NavContext ctx = new NavContext();
		ctx.log = log;
		ctx.trailType = trail;
		ctx.playerChunkX = 0;
		ctx.playerChunkZ = frontZ;
		ctx.playerX = 8;
		ctx.playerZ = frontZ * 16 + 8;
		ctx.directionWindow = window;
		assertNotNull(nav.nextGoal(ctx));
	}
}
