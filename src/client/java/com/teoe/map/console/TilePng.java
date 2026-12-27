package com.teoe.map.console;

import com.teoe.map.core.DimKey;
import com.teoe.map.core.Lod;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.render.TilePixels;
import com.teoe.map.select.StreamingPngWriter;
import com.teoe.map.storage.TileSnapshot;

import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** Un tile della mappa come PNG 256 × 256, un pixel per cella, con gli stessi colori della mappa del gioco (WP-134). */
final class TilePng {
	private TilePng() {
	}

	/** I pixel ARGB del tile; le celle vuote e quelle di {@code hidden} sono 0. */
	static int[] pixels(TileSnapshot tile, DimKey dim, ColorPalette palette, long @Nullable [] hidden) {
		int[] out = new int[TilePixels.COUNT];
		TilePixels.fill(tile, dim, palette, hidden, out);
		for (int i = 0; i < out.length; i++) {
			out[i] = ColorPalette.toAbgr(out[i]); // da ABGR ad ARGB
		}
		return out;
	}

	/** {@code true} se non c'è niente da vedere. */
	static boolean isEmpty(int[] pixels) {
		for (int p : pixels) {
			if (p != 0) {
				return false;
			}
		}
		return true;
	}

	static byte[] encode(int[] pixels) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
		try (StreamingPngWriter png = new StreamingPngWriter(out, Lod.TILE_SIZE, Lod.TILE_SIZE)) {
			for (int z = 0; z < Lod.TILE_SIZE; z++) {
				png.writeRow(pixels, z * Lod.TILE_SIZE);
			}
		} catch (IOException e) {
			throw new IllegalStateException("scrittura in memoria fallita", e);
		}
		return out.toByteArray();
	}
}
