package com.teoe.map.style;

import java.util.Arrays;
import java.util.Random;

/**
 * Rumore di Perlin a più ottave, circa -1..1, che si ripete ogni {@link BackdropPixels#SIZE} pixel e cambia nel tempo
 * (WP-153): ogni gradiente ruota piano, con velocità e verso propri, quindi il disegno si trasforma senza scatti e senza
 * un periodo visibile. Java puro e deterministico; immutabile, si usa da qualunque thread.
 */
final class FlowNoise {
	private static final int SIZE = BackdropPixels.SIZE;

	private final int cells;
	/** Per ottava, l'angolo dei gradienti all'istante 0. */
	private final float[][] angles;
	/** Per ottava, la velocità di rotazione: 0,5..1,5 in un verso o nell'altro. */
	private final float[][] spins;

	/** @param cells celle della prima ottava lungo un lato; ogni ottava dopo le raddoppia e dimezza il peso */
	FlowNoise(Random random, int cells, int octaves) {
		this.cells = cells;
		angles = new float[octaves][];
		spins = new float[octaves][];
		for (int o = 0; o < octaves; o++) {
			int n = cells << o;
			angles[o] = new float[n * n];
			spins[o] = new float[n * n];
			for (int i = 0; i < n * n; i++) {
				angles[o][i] = (float) (random.nextDouble() * 2 * Math.PI);
				float r = i * 0.618034f % 1; // non da random: il disegno all'istante 0 non deve cambiare
				spins[o][i] = (i % 2 == 0 ? 1 : -1) * (0.5f + r);
			}
		}
	}

	/** Mette in {@code out}, per righe, il rumore con i gradienti ruotati in media di {@code turn} radianti. */
	void at(double turn, float[] out) {
		Arrays.fill(out, 0);
		int[] left = new int[SIZE];
		float[] frac = new float[SIZE];
		float[] ease = new float[SIZE];
		float weight = 1;
		for (int o = 0; o < angles.length; o++, weight /= 2) {
			int n = cells << o;
			float[] gx = new float[n * n];
			float[] gy = new float[n * n];
			for (int i = 0; i < gx.length; i++) {
				double a = angles[o][i] + turn * spins[o][i];
				gx[i] = (float) Math.cos(a) * weight;
				gy[i] = (float) Math.sin(a) * weight;
			}
			for (int x = 0; x < SIZE; x++) {
				float u = (float) x * n / SIZE;
				left[x] = (int) u;
				frac[x] = u - left[x];
				ease[x] = smooth(frac[x]);
			}
			for (int y = 0; y < SIZE; y++) {
				int top = left[y] * n;
				int bottom = (left[y] + 1) % n * n;
				float fy = frac[y];
				float sy = ease[y];
				for (int x = 0; x < SIZE; x++) {
					int i = left[x];
					int j = i + 1 == n ? 0 : i + 1;
					float fx = frac[x];
					float sx = ease[x];
					float t = lerp(gx[top + i] * fx + gy[top + i] * fy, gx[top + j] * (fx - 1) + gy[top + j] * fy, sx);
					float b = lerp(gx[bottom + i] * fx + gy[bottom + i] * (fy - 1),
							gx[bottom + j] * (fx - 1) + gy[bottom + j] * (fy - 1), sx);
					out[y * SIZE + x] += lerp(t, b, sy);
				}
			}
		}
	}

	private static float smooth(float t) {
		return t * t * t * (t * (t * 6 - 15) + 10);
	}

	private static float lerp(float a, float b, float t) {
		return a + (b - a) * t;
	}
}
