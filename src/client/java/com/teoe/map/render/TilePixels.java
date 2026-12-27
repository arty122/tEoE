package com.teoe.map.render;

import com.teoe.map.core.DimKey;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.lod.LodPyramid;
import com.teoe.map.storage.MaskTile;
import com.teoe.map.storage.StateTile;
import com.teoe.map.storage.TileSnapshot;

import org.jetbrains.annotations.Nullable;

/**
 * Conversione di un {@link TileSnapshot} in pixel ABGR (formato di {@code NativeImage}): 1 pixel = 1 cella, riga
 * {@code z} e colonna {@code x} della cella, cioè l'indice {@code Lod.cellIndex}. Java puro: gira sul thread dei tile (e, per la
 * console web, sui suoi thread).
 */
public final class TilePixels {
	public static final int COUNT = LodPyramid.CELLS;

	private TilePixels() {
	}

	/** Scrive tutti i {@link #COUNT} pixel di {@code out}. */
	static void fill(TileSnapshot snapshot, DimKey dim, ColorPalette palette, int[] out) {
		fill(snapshot, dim, palette, null, out);
	}

	/**
	 * Come {@link #fill(TileSnapshot, DimKey, ColorPalette, int[])}, con le celle nascoste (WP-108, bitmask di
	 * {@link HiddenMask#maskTile}; {@code null} = nessuna) trasparenti (pixel 0, come {@code EMPTY}).
	 */
	public static void fill(TileSnapshot snapshot, DimKey dim, ColorPalette palette, long @Nullable [] hidden, int[] out) {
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
		if (hidden != null) {
			for (int w = 0; w < hidden.length; w++) {
				for (long b = hidden[w]; b != 0; b &= b - 1) {
					out[(w << 6) + Long.numberOfTrailingZeros(b)] = 0;
				}
			}
		}
	}
}
