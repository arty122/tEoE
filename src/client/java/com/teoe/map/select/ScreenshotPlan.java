package com.teoe.map.select;

import com.teoe.map.blocks.BlockTile;
import com.teoe.map.blocks.MappedBlocksLayer;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.Lod;
import com.teoe.map.view.Camera;

import org.jetbrains.annotations.Nullable;

/**
 * Geometria di uno screenshot (SPEC §10): 1 pixel = {@code 2^scale} chunk della vista. Da 0 in su la scala è il livello
 * delle celle, 1 pixel = 1 cella; sotto 0 (WP-129, aree con chunk mappati) un chunk occupa più pixel, fino a
 * {@link #BLOCK_SCALE} con 1 pixel = 1 blocco. I pixel sono quelli della griglia della scala (allineati come i tile),
 * quindi con la scala ≥ 1 i bordi possono includere qualche chunk fuori dall'area selezionata.
 *
 * @param area      l'area selezionata, in chunk dello spazio della vista
 * @param scale     da {@link #BLOCK_SCALE} a {@link Lod#MAX_LEVEL} (0 = 1 pixel per chunk)
 * @param cellMinX  il pixel {@code (0, 0)} dell'immagine nella griglia della scala: una cella, se la scala è ≥ 0
 * @param cellMinZ  come {@code cellMinX}, sulla Z
 * @param width     larghezza del PNG
 * @param height    altezza del PNG
 */
public record ScreenshotPlan(ChunkRect area, int scale, int cellMinX, int cellMinZ, int width, int height) {
	/**
	 * Pixel massimi per lato di uno screenshot: costante 32768 (WP-45: fino ad allora opzione della config con default
	 * 16384). La striscia di tile in generazione occupa {@code MAX_PX × 256 × 4} byte = 32 MB.
	 */
	public static final int MAX_PX = 32768;

	/** La scala con un pixel per blocco. */
	public static final int BLOCK_SCALE = -BlockTile.CHUNK_LEVEL;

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
		return of(area, maxPx, 0);
	}

	/** Come {@link #of(ChunkRect, int)}, con la prima scala {@code ≥ fromScale} che sta in {@code maxPx} (WP-129). */
	public static @Nullable ScreenshotPlan of(ChunkRect area, int maxPx, int fromScale) {
		if (fromScale < BLOCK_SCALE) {
			throw new IllegalArgumentException("Scala sotto " + BLOCK_SCALE + ": " + fromScale);
		}
		if (maxPx <= 0) {
			throw new IllegalArgumentException("maxPx deve essere positivo: " + maxPx);
		}
		for (int scale = fromScale; scale <= Lod.MAX_LEVEL; scale++) {
			long w = pixels(area.minX(), area.maxX(), scale);
			long h = pixels(area.minZ(), area.maxZ(), scale);
			if (w <= maxPx && h <= maxPx) {
				return new ScreenshotPlan(area, scale, firstPixel(area.minX(), scale), firstPixel(area.minZ(), scale),
						(int) w, (int) h);
			}
		}
		return null;
	}

	/**
	 * La scala da cui parte uno screenshot con chunk mappati nell'area (senza, si parte almeno da 0): il massimo dettaglio
	 * oppure, senza {@code maxQuality} (WP-130), quello che la mappa mostra con lo zoom di {@code cam}.
	 */
	static int startScale(boolean maxQuality, Camera cam) {
		if (maxQuality) {
			return BLOCK_SCALE;
		}
		int blockLevel = MappedBlocksLayer.levelFor(cam);
		return blockLevel >= 0 ? blockLevel + BLOCK_SCALE : cam.level();
	}

	private static long pixels(int min, int max, int scale) {
		return scale < 0 ? (long) max - min + 1 << -scale : (long) (max >> scale) - (min >> scale) + 1;
	}

	private static int firstPixel(int chunk, int scale) {
		return scale < 0 ? chunk << -scale : chunk >> scale;
	}

	/** Il livello delle celle da leggere: con la scala sotto 0, i chunk (0). */
	public int level() {
		return Math.max(0, scale);
	}

	/** {@code log2} dei pixel per lato di una cella di livello {@link #level}: 0 con la scala ≥ 0. */
	public int cellShift() {
		return Math.max(0, -scale);
	}

	/** {@code true} se il livello è sopra lo 0: lo screenshot è ridotto e va segnalato. */
	public boolean reduced() {
		return scale > 0;
	}

	/** Chunk per lato di un pixel, con la scala ≥ 0: {@code 2^scale}. */
	public int chunksPerPixel() {
		return 1 << level();
	}

	/** Blocchi per lato di un pixel. */
	public int blocksPerPixel() {
		return 1 << scale - BLOCK_SCALE;
	}

	/** L'ultimo pixel (incluso) sulla X, nella griglia di {@link #cellMinX}. */
	public int cellMaxX() {
		return cellMinX + width - 1;
	}

	/** L'ultimo pixel (incluso) sulla Z, nella griglia di {@link #cellMinZ}. */
	public int cellMaxZ() {
		return cellMinZ + height - 1;
	}
}
