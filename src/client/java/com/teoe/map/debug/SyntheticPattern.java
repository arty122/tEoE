package com.teoe.map.debug;

import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.Lod;

import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/**
 * Dati sintetici per {@code /teoemap fill} e per i benchmark (WP12). Java puro e deterministico: lo stesso seme dà
 * sempre le stesse celle, indipendentemente dall'ordine in cui si generano i tile.
 * <p>
 * Un pattern riempie un tile L0 alla volta ({@link #fillTile}) con gli id degli stati (0 = vuoto). {@link SyntheticFill}
 * visita i tile per "superblocchi" di {@value #SUPER_SHIFT} bit (8192 chunk, il lato di un tile L5) e chiama
 * {@link #beginSuperBlock} prima dei tile di ogni superblocco: le tracce preparano lì i segmenti che lo toccano.
 * <p>
 * Gli stati non sono casuali cella per cella: vengono da un campo a grande scala ({@value #REGION_SCALE} chunk), così
 * anche ai livelli alti (bitmask con la priorità) la mappa mostra regioni di colori diversi.
 */
public abstract class SyntheticPattern {
	/** Lato di un superblocco: 2^13 = 8192 chunk (un tile L5). */
	public static final int SUPER_SHIFT = 13;
	static final int REGION_SCALE = 1024;

	public enum Kind {
		/** Macchie (rumore a due ottave sopra una soglia); {@code density} = frazione delle celle piene. */
		NOISE(0.25),
		/** Linee casuali lunghe 1000-6000 chunk, larghe 1-3; {@code density} = copertura approssimata. */
		TRAILS(0.05),
		/** Tutto pieno; {@code density} ignorata. */
		DENSE(1),
		/** Scacchiera di chunk (metà delle celle); {@code density} ignorata. */
		CHECKER(0.5);

		private final double defaultDensity;

		Kind(double defaultDensity) {
			this.defaultDensity = defaultDensity;
		}

		public double defaultDensity() {
			return defaultDensity;
		}

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}

		/** @return il pattern con quel nome (senza distinzione di maiuscole), oppure {@code null} */
		public static Kind parse(String s) {
			for (Kind k : values()) {
				if (k.id().equalsIgnoreCase(s)) {
					return k;
				}
			}
			return null;
		}
	}

	protected final long seed;

	protected SyntheticPattern(long seed) {
		this.seed = seed;
	}

	/**
	 * @param density frazione delle celle da riempire, in (0, 1]; per {@code dense} e {@code checker} è ignorata
	 */
	public static SyntheticPattern create(Kind kind, double density, long seed) {
		if (!(density > 0 && density <= 1)) {
			throw new IllegalArgumentException("density fuori da (0, 1]: " + density);
		}
		return switch (kind) {
			case NOISE -> new Noise(seed, density);
			case TRAILS -> new TrailField(seed, density);
			case DENSE -> new Dense(seed);
			case CHECKER -> new Checker(seed);
		};
	}

	/** Chiamato prima dei tile del superblocco {@code (sx, sz)} (coordinate {@code chunk >> SUPER_SHIFT}). */
	public void beginSuperBlock(int sx, int sz) {
	}

	/**
	 * Scrive in {@code out} (65.536 byte, indice per righe come {@link Lod#cellIndex}) gli id degli stati del tile L0
	 * {@code (tileX, tileZ)}, solo per i chunk dentro {@code clip}; il resto resta 0. {@code out} arriva azzerato.
	 */
	public abstract void fillTile(int tileX, int tileZ, ChunkRect clip, byte[] out);

	/** Stato della regione che contiene il chunk: OLD per la maggior parte, poi NEW, poco OLD_GEN. */
	protected final int regionState(int cx, int cz) {
		double v = ValueNoise.sample(seed ^ 0x5DEECE66DL, cx / (double) REGION_SCALE, cz / (double) REGION_SCALE);
		if (v < 0.5) {
			return CellState.OLD.id();
		}
		return v < 0.85 ? CellState.NEW.id() : CellState.OLD_GEN.id();
	}

	// ------------------------------------------------------------------ pattern

	private static final class Dense extends SyntheticPattern {
		Dense(long seed) {
			super(seed);
		}

		@Override
		public void fillTile(int tileX, int tileZ, ChunkRect clip, byte[] out) {
			int x0 = tileX << Lod.TILE_SHIFT;
			int z0 = tileZ << Lod.TILE_SHIFT;
			// Lo stato cambia solo su scala REGION_SCALE: lo si calcola per blocchi di 16×16 chunk.
			for (int bz = 0; bz < Lod.TILE_SIZE; bz += 16) {
				for (int bx = 0; bx < Lod.TILE_SIZE; bx += 16) {
					byte s = (byte) regionState(x0 + bx + 8, z0 + bz + 8);
					for (int z = bz; z < bz + 16; z++) {
						int cz = z0 + z;
						for (int x = bx; x < bx + 16; x++) {
							if (clip.contains(x0 + x, cz)) {
								out[(z << Lod.TILE_SHIFT) | x] = s;
							}
						}
					}
				}
			}
		}
	}

	private static final class Checker extends SyntheticPattern {
		Checker(long seed) {
			super(seed);
		}

		@Override
		public void fillTile(int tileX, int tileZ, ChunkRect clip, byte[] out) {
			int x0 = tileX << Lod.TILE_SHIFT;
			int z0 = tileZ << Lod.TILE_SHIFT;
			byte s = (byte) regionState(x0 + 128, z0 + 128);
			for (int z = 0; z < Lod.TILE_SIZE; z++) {
				for (int x = (z + x0 + z0) & 1; x < Lod.TILE_SIZE; x += 2) {
					if (clip.contains(x0 + x, z0 + z)) {
						out[(z << Lod.TILE_SHIFT) | x] = s;
					}
				}
			}
		}
	}

	/** Macchie: rumore a valori con due ottave (64 e 16 chunk) sopra una soglia scelta per avere {@code density}. */
	private static final class Noise extends SyntheticPattern {
		private static final double SCALE = 64;
		private final double threshold;

		Noise(long seed, double density) {
			super(seed);
			// Soglia = quantile (1 − density) del rumore, stimato su un campione fisso.
			Random r = new Random(seed);
			double[] sample = new double[20_000];
			for (int i = 0; i < sample.length; i++) {
				sample[i] = value(r.nextInt(1 << 20), r.nextInt(1 << 20));
			}
			Arrays.sort(sample);
			int i = (int) Math.floor((1 - density) * sample.length);
			threshold = density >= 1 ? Double.NEGATIVE_INFINITY : sample[Math.min(sample.length - 1, i)];
		}

		private double value(int cx, int cz) {
			return 0.7 * ValueNoise.sample(seed, cx / SCALE, cz / SCALE)
					+ 0.3 * ValueNoise.sample(seed + 1, cx / (SCALE / 4), cz / (SCALE / 4));
		}

		@Override
		public void fillTile(int tileX, int tileZ, ChunkRect clip, byte[] out) {
			int x0 = tileX << Lod.TILE_SHIFT;
			int z0 = tileZ << Lod.TILE_SHIFT;
			for (int z = 0; z < Lod.TILE_SIZE; z++) {
				int cz = z0 + z;
				for (int x = 0; x < Lod.TILE_SIZE; x++) {
					int cx = x0 + x;
					if (clip.contains(cx, cz) && value(cx, cz) >= threshold) {
						out[(z << Lod.TILE_SHIFT) | x] = (byte) regionState(cx, cz);
					}
				}
			}
		}
	}

	/** Rumore a valori su reticolo intero, interpolato con smoothstep; valori in [0, 1). */
	static final class ValueNoise {
		private ValueNoise() {
		}

		static double sample(long seed, double x, double z) {
			int ix = (int) Math.floor(x);
			int iz = (int) Math.floor(z);
			double fx = x - ix;
			double fz = z - iz;
			double sx = fx * fx * (3 - 2 * fx);
			double sz = fz * fz * (3 - 2 * fz);
			double a = lattice(seed, ix, iz);
			double b = lattice(seed, ix + 1, iz);
			double c = lattice(seed, ix, iz + 1);
			double d = lattice(seed, ix + 1, iz + 1);
			double top = a + (b - a) * sx;
			double bottom = c + (d - c) * sx;
			return top + (bottom - top) * sz;
		}

		static double lattice(long seed, int x, int z) {
			return (mix(seed, x, z) >>> 11) * 0x1.0p-53;
		}

		/** Hash di 64 bit di (seme, x, z) (finalizzatore di SplitMix64). */
		static long mix(long seed, int x, int z) {
			long h = seed ^ ((long) x * 0x9E3779B97F4A7C15L) ^ ((long) z * 0xC2B2AE3D27D4EB4FL);
			h ^= h >>> 33;
			h *= 0xFF51AFD7ED558CCDL;
			h ^= h >>> 33;
			h *= 0xC4CEB9FE1A85EC53L;
			h ^= h >>> 33;
			return h;
		}
	}
}
