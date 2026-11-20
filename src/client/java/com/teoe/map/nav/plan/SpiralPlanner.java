package com.teoe.map.nav.plan;

import com.teoe.map.core.BlockXZ;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * La spirale quadrata (SPEC §15.5, WP-17; Nether e Overworld), in Java puro: il centro, poi gli <b>angoli</b> di
 * una spirale con lati lunghi 1, 1, 2, 2, 3, 3, … × {@code gapChunks × 16} blocchi, nelle direzioni +X, +Z, −X, −Z a rotazione, per
 * {@code 4 × turns} lati. Ogni giro (4 lati) allarga la spirale di un passo per parte, quindi due anelli consecutivi
 * distano sempre {@code gapChunks × 16} blocchi.
 * <p>
 * <b>Deviazione voluta dalla reference</b> ({@code docs/reference/trailfollower/SpiralNether.java}): lì i goal sono
 * punti sugli assi ({@code initialPos ± lunghezza·gap} su un solo asse), che con Baritone diventano una spirale a rombo
 * con passo non costante; gli angoli danno un passo costante.
 */
public final class SpiralPlanner {
	/** Blocchi per chunk. */
	public static final int CHUNK = 16;

	private static final int[] DX = {1, 0, -1, 0};
	private static final int[] DZ = {0, 1, 0, -1};

	private SpiralPlanner() {
	}

	/**
	 * I goal della spirale: {@code 1 + 4 × turns}, il primo è il centro (prima ci si arriva), poi gli angoli.
	 *
	 * @param center    il centro, in blocchi della dimensione della spirale
	 * @param turns     i giri, almeno 1
	 * @param gapChunks la distanza tra due giri in chunk, almeno 1
	 * @throws IllegalArgumentException se {@code turns} o {@code gapChunks} sono minori di 1
	 * @throws ArithmeticException      se un angolo esce dall'intervallo di {@code int}
	 */
	public static List<BlockXZ> plan(BlockXZ center, int turns, int gapChunks) {
		Objects.requireNonNull(center, "center");
		check(turns, gapChunks);
		long step = (long) gapChunks * CHUNK;
		int sides = 4 * turns;
		List<BlockXZ> goals = new ArrayList<>(1 + sides);
		goals.add(center);
		long x = center.x();
		long z = center.z();
		for (int k = 1; k <= sides; k++) {
			long length = sideLength(k) * step;
			int dir = (k - 1) % 4;
			x += DX[dir] * length;
			z += DZ[dir] * length;
			goals.add(new BlockXZ(Math.toIntExact(x), Math.toIntExact(z)));
		}
		return goals;
	}

	/** La lunghezza del lato {@code k} (da 1) in passi: 1, 1, 2, 2, 3, 3, … */
	public static int sideLength(int k) {
		return (k + 1) / 2;
	}

	/**
	 * La lunghezza della spirale in blocchi, dal centro all'ultimo angolo (senza il tratto per arrivare al centro):
	 * la somma dei lati, {@code 2 × turns × (2 × turns + 1)} passi di {@code gapChunks × 16} blocchi.
	 */
	public static long length(int turns, int gapChunks) {
		check(turns, gapChunks);
		long n = 2L * turns;
		return n * (n + 1) * gapChunks * CHUNK;
	}

	private static void check(int turns, int gapChunks) {
		if (turns < 1) {
			throw new IllegalArgumentException("turns < 1: " + turns);
		}
		if (gapChunks < 1) {
			throw new IllegalArgumentException("gapChunks < 1: " + gapChunks);
		}
	}
}
