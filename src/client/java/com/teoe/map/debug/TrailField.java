package com.teoe.map.debug;

import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.Lod;

import java.util.Arrays;
import java.util.Random;

/**
 * Pattern {@code trails}: tracce di giocatori simulate. Ogni traccia è una passeggiata casuale lunga
 * {@value #MIN_LENGTH}-{@value #MAX_LENGTH} chunk, a segmenti di 48-160 chunk con la direzione che cambia poco a ogni
 * segmento, larga 1-3 chunk e di un solo stato (per lo più NEW).
 * <p>
 * <b>Determinismo senza tenere tutto in memoria:</b> le tracce nascono in superblocchi di 8192 chunk
 * ({@link SyntheticPattern#SUPER_SHIFT}); quelle di un superblocco dipendono solo dal seme e dalle sue coordinate.
 * Siccome una traccia non si allontana dall'origine più di {@value #MAX_LENGTH} chunk (meno di un superblocco), per
 * disegnare un superblocco bastano le tracce nate in lui e negli 8 vicini: {@link #beginSuperBlock} le rigenera, tiene i
 * segmenti che lo toccano e li divide per tile L0.
 */
final class TrailField extends SyntheticPattern {
	static final int MIN_LENGTH = 1000;
	static final int MAX_LENGTH = 6000;
	private static final int MIN_STEP = 48;
	private static final int MAX_STEP = 160;
	/**
	 * Celle coperte in media da una traccia (lunghezza media 3500 × larghezza media 2, meno le diagonali, dove la
	 * linea di Bresenham fa meno passi della lunghezza). Misurato con {@code FillBenchTest}: serve a ottenere la
	 * copertura richiesta.
	 */
	static final double CELLS_PER_TRAIL = 5600;

	private static final int SUPER = 1 << SUPER_SHIFT;
	private static final int TILES_PER_SUPER = SUPER >> Lod.TILE_SHIFT;

	private final double trailsPerSuperBlock;

	// Superblocco corrente: segmenti (x0, z0, x1, z1, larghezza, stato) e indici per tile.
	private int curSx = Integer.MIN_VALUE;
	private int curSz = Integer.MIN_VALUE;
	private int[] seg = new int[6 * 1024];
	private int segCount;
	private final int[][] buckets = new int[TILES_PER_SUPER * TILES_PER_SUPER][];
	private final int[] bucketSize = new int[TILES_PER_SUPER * TILES_PER_SUPER];

	TrailField(long seed, double density) {
		super(seed);
		this.trailsPerSuperBlock = density * SUPER * (double) SUPER / CELLS_PER_TRAIL;
	}

	@Override
	public void beginSuperBlock(int sx, int sz) {
		if (sx == curSx && sz == curSz) {
			return;
		}
		curSx = sx;
		curSz = sz;
		segCount = 0;
		Arrays.fill(bucketSize, 0);
		int minX = sx << SUPER_SHIFT;
		int minZ = sz << SUPER_SHIFT;
		for (int oz = sz - 1; oz <= sz + 1; oz++) {
			for (int ox = sx - 1; ox <= sx + 1; ox++) {
				generate(ox, oz, minX, minZ);
			}
		}
	}

	/** Genera le tracce nate nel superblocco {@code (ox, oz)} e tiene i segmenti che toccano quello corrente. */
	private void generate(int ox, int oz, int minX, int minZ) {
		Random r = new Random(ValueNoise.mix(seed, ox, oz));
		double expected = trailsPerSuperBlock;
		int count = (int) expected + (r.nextDouble() < expected - Math.floor(expected) ? 1 : 0);
		for (int t = 0; t < count; t++) {
			double x = ((long) ox << SUPER_SHIFT) + r.nextInt(SUPER);
			double z = ((long) oz << SUPER_SHIFT) + r.nextInt(SUPER);
			double heading = r.nextDouble() * Math.PI * 2;
			int remaining = MIN_LENGTH + r.nextInt(MAX_LENGTH - MIN_LENGTH + 1);
			int width = 1 + r.nextInt(3);
			double p = r.nextDouble();
			int state = p < 0.6 ? CellState.NEW.id() : p < 0.9 ? CellState.OLD.id() : CellState.OLD_GEN.id();
			while (remaining > 0) {
				int step = Math.min(remaining, MIN_STEP + r.nextInt(MAX_STEP - MIN_STEP + 1));
				double nx = x + Math.cos(heading) * step;
				double nz = z + Math.sin(heading) * step;
				addIfTouching((int) Math.round(x), (int) Math.round(z), (int) Math.round(nx), (int) Math.round(nz),
						width, state, minX, minZ);
				x = nx;
				z = nz;
				heading += r.nextGaussian() * 0.3;
				remaining -= step;
			}
		}
	}

	private void addIfTouching(int x0, int z0, int x1, int z1, int width, int state, int minX, int minZ) {
		// Riquadro del segmento allargato di 1 (il timbro della larghezza 3 sborda di 1).
		int bx0 = Math.min(x0, x1) - 1 - minX;
		int bx1 = Math.max(x0, x1) + 1 - minX;
		int bz0 = Math.min(z0, z1) - 1 - minZ;
		int bz1 = Math.max(z0, z1) + 1 - minZ;
		if (bx1 < 0 || bz1 < 0 || bx0 >= SUPER || bz0 >= SUPER) {
			return;
		}
		int index = segCount++;
		if (seg.length < segCount * 6) {
			seg = Arrays.copyOf(seg, seg.length * 2);
		}
		int o = index * 6;
		seg[o] = x0;
		seg[o + 1] = z0;
		seg[o + 2] = x1;
		seg[o + 3] = z1;
		seg[o + 4] = width;
		seg[o + 5] = state;
		int tx0 = Math.max(0, bx0) >> Lod.TILE_SHIFT;
		int tx1 = Math.min(SUPER - 1, bx1) >> Lod.TILE_SHIFT;
		int tz0 = Math.max(0, bz0) >> Lod.TILE_SHIFT;
		int tz1 = Math.min(SUPER - 1, bz1) >> Lod.TILE_SHIFT;
		for (int tz = tz0; tz <= tz1; tz++) {
			for (int tx = tx0; tx <= tx1; tx++) {
				int b = tz * TILES_PER_SUPER + tx;
				int[] list = buckets[b];
				int n = bucketSize[b];
				if (list == null) {
					list = buckets[b] = new int[16];
				} else if (n == list.length) {
					list = buckets[b] = Arrays.copyOf(list, n * 2);
				}
				list[n] = index;
				bucketSize[b] = n + 1;
			}
		}
	}

	@Override
	public void fillTile(int tileX, int tileZ, ChunkRect clip, byte[] out) {
		int sx = tileX >> (SUPER_SHIFT - Lod.TILE_SHIFT);
		int sz = tileZ >> (SUPER_SHIFT - Lod.TILE_SHIFT);
		beginSuperBlock(sx, sz);
		int b = (tileZ - (sz * TILES_PER_SUPER)) * TILES_PER_SUPER + (tileX - (sx * TILES_PER_SUPER));
		int x0 = tileX << Lod.TILE_SHIFT;
		int z0 = tileZ << Lod.TILE_SHIFT;
		// Area utile: il tile ∩ clip, in coordinate locali al tile.
		int minX = Math.max(0, clip.minX() - x0);
		int maxX = Math.min(Lod.TILE_SIZE - 1, clip.maxX() - x0);
		int minZ = Math.max(0, clip.minZ() - z0);
		int maxZ = Math.min(Lod.TILE_SIZE - 1, clip.maxZ() - z0);
		if (minX > maxX || minZ > maxZ) {
			return;
		}
		int[] list = buckets[b];
		for (int i = 0, n = bucketSize[b]; i < n; i++) {
			int o = list[i] * 6;
			draw(seg[o] - x0, seg[o + 1] - z0, seg[o + 2] - x0, seg[o + 3] - z0, seg[o + 4], (byte) seg[o + 5],
					minX, maxX, minZ, maxZ, out);
		}
	}

	/** Linea di Bresenham con un timbro quadrato di lato {@code width} a ogni passo; vince la prima traccia. */
	private static void draw(int x0, int z0, int x1, int z1, int width, byte state, int minX, int maxX, int minZ,
			int maxZ, byte[] out) {
		int lo = -((width - 1) / 2);
		int hi = width / 2;
		int dx = Math.abs(x1 - x0);
		int dz = -Math.abs(z1 - z0);
		int stepX = x0 < x1 ? 1 : -1;
		int stepZ = z0 < z1 ? 1 : -1;
		int err = dx + dz;
		int x = x0;
		int z = z0;
		while (true) {
			if (x + hi >= minX && x + lo <= maxX && z + hi >= minZ && z + lo <= maxZ) {
				for (int sz = Math.max(minZ, z + lo), ez = Math.min(maxZ, z + hi); sz <= ez; sz++) {
					int row = sz << Lod.TILE_SHIFT;
					for (int sx = Math.max(minX, x + lo), ex = Math.min(maxX, x + hi); sx <= ex; sx++) {
						if (out[row | sx] == 0) {
							out[row | sx] = state;
						}
					}
				}
			}
			if (x == x1 && z == z1) {
				break;
			}
			int e2 = 2 * err;
			if (e2 >= dz) {
				err += dz;
				x += stepX;
			}
			if (e2 <= dx) {
				err += dx;
				z += stepZ;
			}
		}
	}
}
