package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.BiFunction;

/**
 * Trail sintetiche per i test del follower: un giocatore che vola lungo una retta e riceve i chunk nel raggio visivo
 * (cerchio di raggio {@code R}, come la vista cilindrica dei chunk di Minecraft dalla 1.20.2) che non ha ancora visto,
 * a righe sul fronte (ordinati per z, poi x), come in volo.
 * Lo stato di un chunk lo decide una funzione della posizione: trail o {@code NEW} attorno.
 */
final class TrailScenes {
	/** Un arrivo: lo stato e la posizione. */
	record Arrival(CellState state, int cx, int cz) {
	}

	private TrailScenes() {
	}

	/**
	 * Una trail dritta all'angolo {@code degrees} (0 = lungo +X, 90 = lungo −Z sulla mappa come {@code TrailAngle}:
	 * versore {@code (cos θ, −sin θ)}), larga {@code width} chunk, con il giocatore che parte dall'origine e fa
	 * {@code steps} passi di un chunk lungo il versore (verso {@code +1} o {@code −1}), raggio visivo {@code radius}.
	 * Fuori dalla striscia {@code NEW}; la striscia è {@code trail}.
	 */
	static List<Arrival> straight(double degrees, int width, int steps, int radius, int sign, CellState trail) {
		double rad = Math.toRadians(degrees);
		double ux = Math.cos(rad);
		double uz = -Math.sin(rad);
		double half = width / 2.0;
		return fly(ux * sign, uz * sign, steps, radius, (x, z) -> {
			double perp = Math.abs(-uz * x + ux * z);
			return perp <= half ? trail : CellState.NEW;
		});
	}

	/** Il volo lungo {@code (dx, dz)} (versore) con lo stato da {@code state}. */
	static List<Arrival> fly(double dx, double dz, int steps, int radius, BiFunction<Integer, Integer, CellState> state) {
		return flight(dx, dz, steps, radius, state).arrivals();
	}

	/** Come {@link #straight}, con le posizioni del volo ({@link Walk}). */
	static Walk straightWalk(double degrees, int width, int steps, int radius, CellState trail) {
		double rad = Math.toRadians(degrees);
		double ux = Math.cos(rad);
		double uz = -Math.sin(rad);
		double half = width / 2.0;
		return flight(ux, uz, steps, radius, (x, z) -> Math.abs(-uz * x + ux * z) <= half ? trail : CellState.NEW);
	}

	/**
	 * Come {@link #straightWalk}, con la striscia a tratti alternati di {@code tract} chunk lungo la trail: {@code OLD},
	 * poi {@code OLD_GEN}, come una trail che passa da un tipo all'altro (WP-63).
	 */
	static Walk alternatingWalk(double degrees, int width, int steps, int radius, int tract) {
		double rad = Math.toRadians(degrees);
		double ux = Math.cos(rad);
		double uz = -Math.sin(rad);
		double half = width / 2.0;
		return flight(ux, uz, steps, radius, (x, z) -> {
			if (Math.abs(-uz * x + ux * z) > half) {
				return CellState.NEW;
			}
			return Math.floorMod((int) Math.floor((ux * x + uz * z) / tract), 2) == 0 ? CellState.OLD : CellState.OLD_GEN;
		});
	}

	private static Walk flight(double dx, double dz, int steps, int radius,
			BiFunction<Integer, Integer, CellState> state) {
		List<Arrival> out = new ArrayList<>();
		LongOpenHashSet seen = new LongOpenHashSet();
		int[][] positions = new int[steps + 1][];
		int[] at = new int[steps + 1];
		for (int s = 0; s <= steps; s++) {
			int px = (int) Math.round(dx * s);
			int pz = (int) Math.round(dz * s);
			positions[s] = new int[]{px, pz};
			for (int z = pz - radius; z <= pz + radius; z++) {
				for (int x = px - radius; x <= px + radius; x++) {
					long dx2 = (long) (x - px) * (x - px);
					long dz2 = (long) (z - pz) * (z - pz);
					if (dx2 + dz2 <= (long) radius * radius && seen.add(TrailChunkLog.pack(x, z))) {
						out.add(new Arrival(state.apply(x, z), x, z));
					}
				}
			}
			at[s] = out.size();
		}
		return new Walk(out, positions, at);
	}

	/**
	 * Una trail a passeggiata casuale (seme fisso): il giocatore vola a passi di un chunk con una direzione che cambia
	 * piano, la trail è larga {@code width} attorno al suo percorso (tipo {@code trail}, a tratti {@code OLD_GEN} se
	 * {@code mixed}), fuori {@code NEW}; ogni tanto un buco nella trail. {@code positions[s]} è la posizione al passo
	 * {@code s}, {@code arrivalsAt[s]} il numero di arrivi fino a quel passo compreso.
	 */
	record Walk(List<Arrival> arrivals, int[][] positions, int[] arrivalsAt) {
	}

	static Walk randomWalk(long seed, int steps, int width, int radius, boolean mixed) {
		Random rnd = new Random(seed);
		double[] px = new double[steps + 1];
		double[] pz = new double[steps + 1];
		double heading = rnd.nextDouble() * 2 * Math.PI;
		for (int s = 1; s <= steps; s++) {
			heading += (rnd.nextDouble() - 0.5) * 0.25;
			px[s] = px[s - 1] + Math.cos(heading);
			pz[s] = pz[s - 1] + Math.sin(heading);
		}
		LongOpenHashSet trail = new LongOpenHashSet();
		LongOpenHashSet holes = new LongOpenHashSet();
		LongOpenHashSet gen = new LongOpenHashSet();
		double half = width / 2.0;
		int h = (int) Math.ceil(half);
		for (int s = 0; s <= steps; s++) {
			int cx = (int) Math.round(px[s]);
			int cz = (int) Math.round(pz[s]);
			boolean isGen = mixed && (s / 40) % 3 == 2;
			for (int dz = -h; dz <= h; dz++) {
				for (int dx = -h; dx <= h; dx++) {
					if (dx * dx + dz * dz <= half * half + 0.25) {
						long k = TrailChunkLog.pack(cx + dx, cz + dz);
						trail.add(k);
						if (isGen) {
							gen.add(k);
						}
					}
				}
			}
			if (rnd.nextInt(25) == 0) {
				holes.add(TrailChunkLog.pack(cx, cz));
			}
		}
		List<Arrival> out = new ArrayList<>();
		LongOpenHashSet seen = new LongOpenHashSet();
		int[][] positions = new int[steps + 1][];
		int[] at = new int[steps + 1];
		for (int s = 0; s <= steps; s++) {
			int cx = (int) Math.round(px[s]);
			int cz = (int) Math.round(pz[s]);
			positions[s] = new int[]{cx, cz};
			for (int z = cz - radius; z <= cz + radius; z++) {
				for (int x = cx - radius; x <= cx + radius; x++) {
					long k = TrailChunkLog.pack(x, z);
					if ((long) (x - cx) * (x - cx) + (long) (z - cz) * (z - cz) <= (long) radius * radius
							&& seen.add(k)) {
						CellState st = trail.contains(k) && !holes.contains(k)
								? gen.contains(k) ? CellState.OLD_GEN : CellState.OLD : CellState.NEW;
						out.add(new Arrival(st, x, z));
					}
				}
			}
			at[s] = out.size();
		}
		return new Walk(out, positions, at);
	}

	// ---- Mondi per un volo libero (WP-89): lo stato di ogni chunk, trail o NEW attorno ----

	/** Una striscia senza fine all'angolo {@code degrees} (come {@link #straight}) per l'origine, larga {@code width}. */
	static BiFunction<Integer, Integer, CellState> stripe(double degrees, int width, CellState trail) {
		double rad = Math.toRadians(degrees);
		double ux = Math.cos(rad);
		double uz = -Math.sin(rad);
		double half = width / 2.0;
		return (x, z) -> Math.abs(-uz * x + ux * z) <= half ? trail : CellState.NEW;
	}

	/** Una trail lungo +X sull'asse z = 0 fino a {@code cornerX}, poi lungo +Z (curva a 90°), larga {@code width}. */
	static BiFunction<Integer, Integer, CellState> bend(int width, int cornerX, CellState trail) {
		double half = width / 2.0;
		return (x, z) -> x <= cornerX + half && Math.abs(z) <= half
				|| Math.abs(x - cornerX) <= half && z >= -half ? trail : CellState.NEW;
	}

	/** Due trail larghe {@code width} che si incrociano a 90°: la principale sull'asse z = 0, l'altra in x = {@code crossX}. */
	static BiFunction<Integer, Integer, CellState> cross(int width, int crossX, CellState trail) {
		double half = width / 2.0;
		return (x, z) -> Math.abs(z) <= half || Math.abs(x - crossX) <= half ? trail : CellState.NEW;
	}

	/** Una trail lungo +X sull'asse z = 0, larga {@code width}, che finisce in {@code endX}. */
	static BiFunction<Integer, Integer, CellState> ending(int width, int endX, CellState trail) {
		double half = width / 2.0;
		return (x, z) -> x <= endX && Math.abs(z) <= half ? trail : CellState.NEW;
	}

	/** Gli arrivi nel registro, nell'ordine. */
	static TrailChunkLog log(int capacity, List<Arrival> arrivals) {
		TrailChunkLog log = new TrailChunkLog(capacity);
		for (Arrival a : arrivals) {
			log.add(a.state(), a.cx(), a.cz());
		}
		return log;
	}
}
