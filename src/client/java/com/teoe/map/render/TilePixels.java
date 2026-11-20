package com.teoe.map.render;

import com.teoe.map.core.DimKey;
import com.teoe.map.lod.LodPyramid;
import com.teoe.map.storage.MaskTile;
import com.teoe.map.storage.StateTile;
import com.teoe.map.storage.TileSnapshot;

/**
 * Conversione di un {@link TileSnapshot} in pixel ABGR (formato di {@code NativeImage}): 1 pixel = 1 cella, riga
 * {@code z} e colonna {@code x} della cella, cioè l'indice {@code Lod.cellIndex}. Java puro: gira sul thread dei tile.
 */
final class TilePixels {
	static final int COUNT = LodPyramid.CELLS;

	private TilePixels() {
	}

	/** Scrive tutti i {@link #COUNT} pixel di {@code out}. */
	static void fill(TileSnapshot snapshot, DimKey dim, ColorPalette palette, int[] out) {
		switch (snapshot) {
			case StateTile t -> {
				int[] colors = palette.stateAbgr(dim);
				for (int i = 0; i < COUNT; i++) {
					out[i] = colors[t.stateId(i)];
				}
			}
			case MaskTile t -> {
				int[] colors = palette.maskAbgr(dim);
				for (int i = 0; i < COUNT; i++) {
					out[i] = colors[t.mask(i) & 0xFF];
				}
			}
		}
	}
}
