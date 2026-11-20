package com.teoe.map.core;

/**
 * Costanti e matematica dei livelli di dettaglio (SPEC §3, §5.1, §7.1).
 * <p>
 * Al livello L, per il chunk {@code c}: cella {@code lc = c >> L}, tile {@code lc >> 8}, cella nel tile {@code lc & 255}.
 * Gli shift aritmetici sono divisioni per difetto anche con coordinate negative.
 */
public final class Lod {
	public static final int TILE_SIZE = 256;
	public static final int TILE_SHIFT = 8;
	public static final int MAX_LEVEL = 8;

	private static final int CELL_MASK = TILE_SIZE - 1;

	private Lod() {
	}

	/** Coordinata del tile che contiene il chunk {@code c} al livello {@code level}. */
	public static int tileCoord(int level, int c) {
		return c >> (level + TILE_SHIFT);
	}

	/** Coordinata (0..255) nel tile della cella che contiene il chunk {@code c} al livello {@code level}. */
	public static int cellCoord(int level, int c) {
		return (c >> level) & CELL_MASK;
	}

	/** Indice 0..65535 della cella nel tile, per righe: {@code cellZ * 256 + cellX}. */
	public static int cellIndex(int level, int cx, int cz) {
		return (cellCoord(level, cz) << TILE_SHIFT) | cellCoord(level, cx);
	}

	/**
	 * Livello per un certo numero di chunk per pixel: {@code clamp(floor(log2(chunksPerPixel)), 0, MAX_LEVEL)}.
	 * Valori ≤ 1 o NaN danno 0.
	 */
	public static int levelFor(double chunksPerPixel) {
		if (!(chunksPerPixel > 1.0)) {
			return 0;
		}
		// getExponent è floor(log2) esatto per i double normali (anche sulle potenze di 2, a differenza di Math.log).
		return Math.min(Math.getExponent(chunksPerPixel), MAX_LEVEL);
	}

	static void checkLevel(int level) {
		if (level < 0 || level > MAX_LEVEL) {
			throw new IllegalArgumentException("Livello fuori range [0, " + MAX_LEVEL + "]: " + level);
		}
	}
}
