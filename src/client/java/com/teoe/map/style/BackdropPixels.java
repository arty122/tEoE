package com.teoe.map.style;

import java.util.Random;

/**
 * I motivi dello sfondo della mappa (WP-153), immagini quadrate di lato {@link #SIZE} che si affiancano senza
 * giunte, bianche con l'alpha del motivo (il colore lo dà la tavolozza). Curve, nebulosa e stelle cambiano nel tempo
 * ({@link FlowNoise}). Java puro e deterministico.
 */
final class BackdropPixels {
	/** Lato dell'immagine: 2 × 2 texture da 256. */
	static final int SIZE = 512;
	private static final int WHITE = 0xFFFFFF;
	/** Livelli delle curve per unità di rumore; una curva ogni {@link #INDEX_EVERY} è più marcata. */
	private static final float LEVELS = 8;
	private static final int INDEX_EVERY = 4;
	private static final int STARS = 520;
	/** Quanto ruotano in media i gradienti del rilievo e della nebulosa, in radianti al secondo. */
	private static final double TURN = 0.1;
	private static final double NEBULA_TURN = 0.17;
	/** Di quanti livelli sale il rilievo al secondo. */
	static final double RISE = 0.17;

	private static final FlowNoise RELIEF = new FlowNoise(new Random(153), 3, 3);
	private static final FlowNoise NEBULA;
	private static final Star[] SKY;

	static {
		Random random = new Random(1531);
		NEBULA = new FlowNoise(random, 2, 5);
		SKY = sky(random);
	}

	private BackdropPixels() {
	}

	/**
	 * Curve di livello come in una carta topografica, larghe un pixel, all'istante {@code seconds} dell'animazione: il
	 * rilievo si trasforma e intanto sale piano, così le curve scorrono dalle cime verso le valli.
	 */
	static void contours(double seconds, float[] h, int[] out) {
		RELIEF.at(seconds * TURN, h);
		float rise = (float) (seconds * RISE % INDEX_EVERY); // le curve marcate si ripetono: basta il resto
		for (int i = 0; i < h.length; i++) {
			h[i] = h[i] * LEVELS + rise;
		}
		for (int y = 0; y < SIZE; y++) {
			int row = y * SIZE;
			int next = (y + 1) % SIZE * SIZE;
			for (int x = 0; x < SIZE; x++) {
				float v = h[row + x];
				float dx = h[row + (x + 1) % SIZE] - v;
				float dy = h[next + x] - v;
				int curve = Math.round(v);
				float off = v - curve;
				float slope2 = dx * dx + dy * dy;
				float cover = 0;
				if (off * off < slope2) { // a meno di un pixel dalla curva: sfumata, così si muove senza scatti
					cover = 1 - Math.abs(off) / (float) Math.sqrt(slope2);
				}
				out[row + x] = pixel(Math.round((Math.floorMod(curve, INDEX_EVERY) == 0 ? 255 : 120) * cover));
			}
		}
	}

	/**
	 * Un cielo: una nebulosa appena visibile, che all'istante {@code seconds} ha preso un'altra forma, e le stelle, ferme
	 * al loro posto, che si accendono e si affievoliscono ognuna col suo ritmo.
	 */
	static void stars(double seconds, float[] cloud, int[] out) {
		NEBULA.at(seconds * NEBULA_TURN, cloud);
		for (int i = 0; i < out.length; i++) {
			out[i] = pixel(Math.round(cloud[i] * 110));
		}
		for (Star s : SKY) {
			double light = 0.75 + 0.55 * Math.sin(2 * Math.PI * (seconds / s.period() + s.phase()));
			int alpha = Math.min(255, (int) Math.round(s.alpha() * light));
			put(out, s.x(), s.y(), alpha);
			if (s.alpha() > 200) { // le più luminose, a croce
				put(out, s.x() - 1, s.y(), alpha / 3);
				put(out, s.x() + 1, s.y(), alpha / 3);
				put(out, s.x(), s.y() - 1, alpha / 3);
				put(out, s.x(), s.y() + 1, alpha / 3);
			}
		}
	}

	/** Una stella: posto, luminosità media, periodo del luccichio in secondi e sua fase (0..1). */
	private record Star(int x, int y, int alpha, double period, double phase) {
	}

	private static Star[] sky(Random random) {
		Star[] out = new Star[STARS];
		for (int i = 0; i < STARS; i++) {
			int x = random.nextInt(SIZE);
			int y = random.nextInt(SIZE);
			float light = random.nextFloat();
			int alpha = Math.round(50 + 205 * light * light * light); // tante fioche, poche luminose
			out[i] = new Star(x, y, alpha, 2.5 + 3.5 * (i * 0.618034 % 1), i * 0.754878 % 1);
		}
		return out;
	}

	/** Le macchie e la grana di una carta vecchia. */
	static void paper(float[] stains, int[] out) {
		Random random = new Random(1532);
		new FlowNoise(random, 4, 6).at(0, stains);
		for (int i = 0; i < out.length; i++) {
			out[i] = pixel(Math.round(60 + stains[i] * 190 + random.nextInt(36)));
		}
	}

	/** L'ombra ai bordi, nera, di lato {@code side}: trasparente al centro e piena negli angoli. */
	static int[] vignette(int side) {
		int[] out = new int[side * side];
		for (int y = 0; y < side; y++) {
			for (int x = 0; x < side; x++) {
				double dx = (x + 0.5) / side * 2 - 1;
				double dy = (y + 0.5) / side * 2 - 1;
				double d = Math.clamp((Math.sqrt(dx * dx + dy * dy) - 0.55) / (Math.sqrt(2) - 0.55), 0, 1);
				out[y * side + x] = (int) Math.round(255 * d * d * (3 - 2 * d)) << 24;
			}
		}
		return out;
	}

	private static void put(int[] out, int x, int y, int alpha) {
		int i = Math.floorMod(y, SIZE) * SIZE + Math.floorMod(x, SIZE);
		out[i] = pixel(Math.max(out[i] >>> 24, alpha));
	}

	private static int pixel(int alpha) {
		return Math.clamp(alpha, 0, 255) << 24 | WHITE;
	}
}
