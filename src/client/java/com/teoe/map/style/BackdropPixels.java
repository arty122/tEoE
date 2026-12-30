package com.teoe.map.style;

import java.util.Random;

/**
 * I motivi dello sfondo della mappa (WP-153), calcolati una volta: immagini quadrate di lato {@link #SIZE} che si
 * affiancano senza giunte, bianche con l'alpha del motivo (il colore lo dà la tavolozza). Java puro e deterministico.
 */
final class BackdropPixels {
	/** Lato dell'immagine: 2 × 2 texture da 256. */
	static final int SIZE = 512;
	private static final int WHITE = 0xFFFFFF;
	/** Livelli delle curve per unità di rumore; una curva ogni {@link #INDEX_EVERY} è più marcata. */
	private static final float LEVELS = 8;
	private static final int INDEX_EVERY = 4;
	private static final int STARS = 520;

	private BackdropPixels() {
	}

	/** Curve di livello come in una carta topografica, larghe un pixel. */
	static int[] contours() {
		float[] h = noise(new Random(153), 3, 3);
		int[] out = new int[SIZE * SIZE];
		for (int y = 0; y < SIZE; y++) {
			for (int x = 0; x < SIZE; x++) {
				int here = level(h[y * SIZE + x]);
				int right = level(h[y * SIZE + (x + 1) % SIZE]);
				int below = level(h[(y + 1) % SIZE * SIZE + x]);
				if (here == right && here == below) {
					continue;
				}
				int upper = Math.max(here, Math.max(right, below)); // la quota della curva attraversata
				out[y * SIZE + x] = pixel(Math.floorMod(upper, INDEX_EVERY) == 0 ? 255 : 120);
			}
		}
		return out;
	}

	private static int level(float v) {
		return (int) Math.floor(v * LEVELS);
	}

	/** Un cielo: una nebulosa appena visibile e le stelle, le più luminose a croce. */
	static int[] stars() {
		Random random = new Random(1531);
		float[] cloud = noise(random, 2, 5);
		int[] out = new int[SIZE * SIZE];
		for (int i = 0; i < out.length; i++) {
			out[i] = pixel(Math.round(Math.max(0, cloud[i]) * 110));
		}
		for (int i = 0; i < STARS; i++) {
			int x = random.nextInt(SIZE);
			int y = random.nextInt(SIZE);
			float light = random.nextFloat();
			int alpha = Math.round(50 + 205 * light * light * light); // tante fioche, poche luminose
			put(out, x, y, alpha);
			if (alpha > 200) {
				put(out, x - 1, y, alpha / 3);
				put(out, x + 1, y, alpha / 3);
				put(out, x, y - 1, alpha / 3);
				put(out, x, y + 1, alpha / 3);
			}
		}
		return out;
	}

	/** Le macchie e la grana di una carta vecchia. */
	static int[] paper() {
		Random random = new Random(1532);
		float[] stains = noise(random, 4, 6);
		int[] out = new int[SIZE * SIZE];
		for (int i = 0; i < out.length; i++) {
			out[i] = pixel(Math.round(60 + stains[i] * 190 + random.nextInt(36)));
		}
		return out;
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

	/**
	 * Rumore di Perlin a più ottave, circa -1..1, che si ripete ogni {@link #SIZE} pixel.
	 *
	 * @param cells celle della prima ottava lungo un lato; ogni ottava dopo le raddoppia e dimezza il peso
	 */
	private static float[] noise(Random random, int cells, int octaves) {
		float[] out = new float[SIZE * SIZE];
		float weight = 1;
		for (int o = 0; o < octaves; o++, cells *= 2, weight /= 2) {
			float[] gx = new float[cells * cells];
			float[] gy = new float[cells * cells];
			for (int i = 0; i < gx.length; i++) {
				double a = random.nextDouble() * 2 * Math.PI;
				gx[i] = (float) Math.cos(a);
				gy[i] = (float) Math.sin(a);
			}
			for (int y = 0; y < SIZE; y++) {
				float v = (float) y * cells / SIZE;
				int j = (int) v;
				float fy = v - j;
				float sy = smooth(fy);
				for (int x = 0; x < SIZE; x++) {
					float u = (float) x * cells / SIZE;
					int i = (int) u;
					float fx = u - i;
					int a = j * cells + i;
					int b = j * cells + (i + 1) % cells;
					int c = (j + 1) % cells * cells + i;
					int d = (j + 1) % cells * cells + (i + 1) % cells;
					float sx = smooth(fx);
					float top = lerp(gx[a] * fx + gy[a] * fy, gx[b] * (fx - 1) + gy[b] * fy, sx);
					float bottom = lerp(gx[c] * fx + gy[c] * (fy - 1), gx[d] * (fx - 1) + gy[d] * (fy - 1), sx);
					out[y * SIZE + x] += lerp(top, bottom, sy) * weight;
				}
			}
		}
		return out;
	}

	private static float smooth(float t) {
		return t * t * t * (t * (t * 6 - 15) + 10);
	}

	private static float lerp(float a, float b, float t) {
		return a + (b - a) * t;
	}
}
