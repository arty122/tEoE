package com.teoe.map.debug;

import com.teoe.map.core.DimKey;
import com.teoe.map.pin.Pin;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/**
 * Pin sintetici (WP-79), Java puro e deterministico (stesso seme → stessi pin): per {@code /teoemap pins fill} e per il
 * benchmark del disegno. Il 70% è sparso a caso nel quadrato di lato {@code 2 × radius} blocchi intorno al centro, il
 * 30% in 64 gruppi di 64 blocchi di raggio (come le basi o i portali segnati vicini), così il diradamento lavora.
 * Tutti hanno {@code source} = {@link #SOURCE}, così {@code /teoemap pins clear} toglie solo loro.
 */
public final class SyntheticPins {
	/** Il {@code source} dei pin sintetici (lo stesso mod id dei comandi di prova dell'API). */
	public static final String SOURCE = "teoemap_debug";
	private static final int GROUPS = 64;
	private static final int GROUP_RADIUS = 64;

	private SyntheticPins() {
	}

	/**
	 * {@code count} pin di {@code dim} intorno a {@code (centerX, centerZ)}, entro {@code radius} blocchi per asse.
	 *
	 * @param createdAt l'istante del primo; i successivi un millisecondo dopo l'altro (l'ultimo è il più recente)
	 */
	public static List<Pin> generate(DimKey dim, int centerX, int centerZ, int radius, int count, long seed,
			long createdAt) {
		Random rnd = new Random(seed);
		int[][] groups = new int[GROUPS][2];
		for (int[] g : groups) {
			g[0] = centerX + rnd.nextInt(2 * radius + 1) - radius;
			g[1] = centerZ + rnd.nextInt(2 * radius + 1) - radius;
		}
		List<Pin> out = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			int x;
			int z;
			if (rnd.nextInt(10) < 3) {
				int[] g = groups[rnd.nextInt(GROUPS)];
				x = g[0] + rnd.nextInt(2 * GROUP_RADIUS + 1) - GROUP_RADIUS;
				z = g[1] + rnd.nextInt(2 * GROUP_RADIUS + 1) - GROUP_RADIUS;
			} else {
				x = centerX + rnd.nextInt(2 * radius + 1) - radius;
				z = centerZ + rnd.nextInt(2 * radius + 1) - radius;
			}
			out.add(new Pin(new UUID(rnd.nextLong(), rnd.nextLong()), dim, x, z, createdAt + i, SOURCE, null, null));
		}
		return out;
	}
}
