package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tempi di {@link SkeletonNavigator} (WP-89, GUIDE §18) sul main thread, con il registro pieno: 65.536 voci dense per
 * stato con {@code BOTH} (striscia larga 40 chunk lungo −Z a tratti OLD e OLD_GEN di 64 chunk, NEW ai lati, vista 32),
 * giocatore sul fronte e a metà della trail. Misura:
 * <ul>
 * <li><b>analisi</b> (un tick con l'analisi della finestra, {@code nextGoal}): criterio sotto i 2 ms di §18;</li>
 * <li><b>avvio</b> (il primo {@code onTick}: tutte le voci del registro nelle celle viste, verso iniziale): scatto una
 * tantum all'avvio o alla ripresa del follower, si scrive in §18 (sopra i 50 ms il WP chiede di fermarsi);</li>
 * <li><b>tick senza analisi</b> ({@code onTick} con una voce nuova e {@code isGoalReached} fuori dal periodo).</li>
 * </ul>
 * Mediane di più esecuzioni dopo un riscaldamento (l'analisi dopo 2.000, a JIT caldo: le prime ~800 di un processo
 * costano 2–4 volte tanto). {@code @Tag("bench")}.
 */
@Tag("bench")
class SkeletonNavigatorBenchTest {
	static final double MAX_ANALYSIS_MILLIS = 2.0;
	static final double MAX_START_MILLIS = 50.0;

	@Test
	void timesOnAFullLog() {
		int capacity = 65_536;
		int steps = 3400;
		List<TrailScenes.Arrival> arrivals = TrailScenes.alternatingWalk(90, 40, steps, 32, 64).arrivals();
		TrailChunkLog log = TrailScenes.log(capacity, arrivals);
		assertTrue(log.size(CellState.OLD) == capacity && log.size(CellState.OLD_GEN) == capacity,
				"code piene: " + log.size(CellState.OLD) + ", " + log.size(CellState.OLD_GEN));

		double start = median(30, 5, () -> {
			SkeletonNavigator nav = new SkeletonNavigator();
			NavContext ctx = context(log, -steps);
			long t0 = System.nanoTime();
			nav.onTick(ctx);
			return System.nanoTime() - t0;
		});
		System.out.printf(Locale.ROOT, "Skeleton avvio (%d voci): %.3f ms%n", log.size(GoalSelector.TrailType.BOTH),
				start);
		assertTrue(start < MAX_START_MILLIS, "avvio: " + start + " ms");

		double worst = 0;
		for (int frontZ : new int[]{-steps, -steps / 2}) {
			SkeletonNavigator nav = new SkeletonNavigator();
			NavContext ctx = context(log, frontZ);
			nav.onTick(ctx);
			// In gioco l'analisi gira ogni 10 tick per tutto il volo: si misura a JIT caldo (servono ~800 analisi).
			double analysis = median(200, 2000, () -> {
				ctx.tick++;
				long t0 = System.nanoTime();
				nav.nextGoal(ctx); // un tick nuovo: analisi della finestra
				return System.nanoTime() - t0;
			});
			String where = frontZ == -steps ? "fronte" : "metà";
			System.out.printf(Locale.ROOT, "Skeleton analisi (%s): %.3f ms, %s%n", where, analysis, nav.status());
			worst = Math.max(worst, analysis);

			// Senza analisi: il goal appena emesso, a 5 tick dall'analisi (non un tick dei campioni dello sblocco); una
			// voce nuova a tick.
			ctx.tick++;
			if ((ctx.tick + 5) % 25 == 0) {
				ctx.tick++;
			}
			GoalSelector.Goal goal = nav.nextGoal(ctx);
			int[] next = {0};
			double plain = median(200, 1000, () -> {
				ctx.tick += 5;
				log.add(CellState.OLD, 1_000 + next[0]++, 0);
				long t0 = System.nanoTime();
				nav.onTick(ctx);
				boolean reached = nav.isGoalReached(ctx, goal);
				long t = System.nanoTime() - t0;
				ctx.tick -= 5;
				assertTrue(!reached);
				return t;
			});
			System.out.printf(Locale.ROOT, "Skeleton tick senza analisi (%s): %.1f µs%n", where, plain * 1000);
		}
		assertTrue(worst < MAX_ANALYSIS_MILLIS, "analisi: " + worst + " ms");
	}

	private static NavContext context(TrailChunkLog log, int chunkZ) {
		NavContext ctx = new NavContext();
		ctx.log = log;
		ctx.trailType = GoalSelector.TrailType.BOTH;
		ctx.playerChunkX = 0;
		ctx.playerChunkZ = chunkZ;
		ctx.playerX = 8;
		ctx.playerZ = chunkZ * 16 + 8;
		ctx.directionWindow = 256;
		ctx.reachRadius = 250;
		ctx.viewRadius = 8;
		return ctx;
	}

	/** La mediana in ms di {@code runs} misure (in ns) dopo {@code warm} di riscaldamento. */
	private static double median(int runs, int warm, java.util.function.LongSupplier once) {
		for (int i = 0; i < warm; i++) {
			once.getAsLong();
		}
		double[] t = new double[runs];
		for (int i = 0; i < runs; i++) {
			t[i] = once.getAsLong() / 1e6;
		}
		Arrays.sort(t);
		return t[runs / 2];
	}
}
