package com.teoe.map.select;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.Lod;

import org.jetbrains.annotations.Nullable;

/**
 * Geometria di uno screenshot (SPEC §10): 1 pixel = 1 cella della vista al livello {@code level}. Le celle sono
 * quelle della griglia del livello (allineate come i tile), quindi ai livelli ≥ 1 i bordi possono includere qualche
 * chunk fuori dall'area selezionata.
 *
 * @param area      l'area selezionata, in chunk dello spazio della vista
 * @param level     il livello delle celle (0 = 1 pixel per chunk)
 * @param cellMinX  la cella del pixel {@code (0, 0)}
 * @param cellMinZ  la cella del pixel {@code (0, 0)}
 * @param width     larghezza del PNG
 * @param height    altezza del PNG
 */
public record ScreenshotPlan(ChunkRect area, int level, int cellMinX, int cellMinZ, int width, int height) {
	/**
	 * Pixel massimi per lato di uno screenshot: costante 32768 (WP-45: fino ad allora opzione della config con default
	 * 16384). La striscia di tile in generazione occupa {@code MAX_PX × 256 × 4} byte = 32 MB.
	 */
	public static final int MAX_PX = 32768;

	/** {@link #of(ChunkRect, int)} con {@link #MAX_PX}. */
	public static @Nullable ScreenshotPlan of(ChunkRect area) {
		return of(area, MAX_PX);
	}

	/**
	 * Il livello più basso L tale che le celle di livello L che coprono {@code area} siano al massimo {@code maxPx} per
	 * lato. È la regola di SPEC §10 ({@code max(w, h) >> L ≤ maxPx}) contando le celle effettive: un'area non allineata
	 * può toccare una cella in più.
	 *
	 * @return {@code null} se nemmeno al livello {@link Lod#MAX_LEVEL} l'area sta in {@code maxPx}
	 */
	public static @Nullable ScreenshotPlan of(ChunkRect area, int maxPx) {
		if (maxPx <= 0) {
			throw new IllegalArgumentException("maxPx deve essere positivo: " + maxPx);
		}
		for (int level = 0; level <= Lod.MAX_LEVEL; level++) {
			long w = cells(area.minX(), area.maxX(), level);
			long h = cells(area.minZ(), area.maxZ(), level);
			if (w <= maxPx && h <= maxPx) {
				return new ScreenshotPlan(area, level, area.minX() >> level, area.minZ() >> level, (int) w, (int) h);
			}
		}
		return null;
	}

	private static long cells(int min, int max, int level) {
		return (long) (max >> level) - (min >> level) + 1;
	}

	/** {@code true} se il livello è sopra lo 0: lo screenshot è ridotto e va segnalato. */
	public boolean reduced() {
		return level > 0;
	}

	/** Chunk per lato di un pixel: {@code 2^level}. */
	public int chunksPerPixel() {
		return 1 << level;
	}

	/** L'ultima cella (inclusa) sulla X. */
	public int cellMaxX() {
		return cellMinX + width - 1;
	}

	/** L'ultima cella (inclusa) sulla Z. */
	public int cellMaxZ() {
		return cellMinZ + height - 1;
	}
}
