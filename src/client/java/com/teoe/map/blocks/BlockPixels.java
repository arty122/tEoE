package com.teoe.map.blocks;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.TileKey;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.storage.MaskTile;
import com.teoe.map.storage.StateTile;
import com.teoe.map.storage.TileSnapshot;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Da un {@link BlockTile} ai suoi pixel a colori (WP-128, Java puro): i colori delle mappe di Minecraft, il velo dei
 * chunk nuovi e i chunk delle aree nascoste trasparenti. Lo usano le texture della mappa (ABGR, thread di conversione) e
 * gli screenshot (ARGB, thread di IO, WP-129).
 * <p>
 * Velo e aree nascoste si decidono per <b>cella</b>: un chunk fino a {@code B4}, poi le celle dei livelli 1 e 2 degli
 * stati (WP-131), con le stesse regole delle celle della mappa.
 */
public final class BlockPixels {
	/** Pixel di un tile. */
	public static final int COUNT = BlockTile.BYTES;

	private BlockPixels() {
	}

	/**
	 * I colori dei 256 valori di un pixel, senza e con il velo dei nuovi; {@code 0} = trasparente.
	 *
	 * @param plain  per le celle non nuove
	 * @param veiled per le celle nuove
	 */
	public record Colors(int[] plain, int[] veiled) {
		/**
		 * @param mapColors i colori ARGB dei 256 valori ({@code MapColor.getColorFromPackedId}); alpha 0 = trasparente
		 * @param newArgb   il colore dei nuovi della config per la dimensione
		 */
		public static Colors argb(int[] mapColors, int newArgb) {
			int veil = veil(newArgb);
			int a = veil >>> 24;
			int[] plain = new int[256];
			int[] veiled = new int[256];
			for (int i = 1; i < 256; i++) { // 0 = non catturato, trasparente
				int c = mapColors[i];
				if (c >>> 24 != 0) {
					plain[i] = c;
					veiled[i] = c & 0xFF000000 | mix(c >> 16, veil >> 16, a) << 16 | mix(c >> 8, veil >> 8, a) << 8
							| mix(c, veil, a);
				}
			}
			return new Colors(plain, veiled);
		}

		/** Come {@link #argb}, nell'ordine dei pixel delle texture. */
		static Colors abgr(int[] mapColors, int newArgb) {
			Colors c = argb(mapColors, newArgb);
			for (int i = 0; i < 256; i++) {
				c.plain[i] = BlockPixels.abgr(c.plain[i]);
				c.veiled[i] = BlockPixels.abgr(c.veiled[i]);
			}
			return c;
		}
	}

	/** I chunk per lato di un tile: 16 al livello 0, 1024 al livello 6. */
	static int chunks(int level) {
		return 16 << level;
	}

	/** Il livello degli stati le cui celle danno velo e aree nascoste. */
	static int cellLevel(int level) {
		return Math.max(0, level - BlockTile.CHUNK_LEVEL);
	}

	/** Le celle di {@link #cellLevel} per lato di un tile: 16 al livello 0, 256 dal livello 4. */
	static int cells(int level) {
		return Math.min(BlockTile.SIZE, chunks(level));
	}

	/** La prima cella del tile, per la coordinata {@code x} o {@code z} della sua chiave. */
	static int firstCell(int level, int tileCoord) {
		return tileCoord * cells(level);
	}

	/** Il tile degli stati, di livello {@link #cellLevel}, che contiene tutte le celle del tile dei blocchi. */
	public static TileKey stateTile(BlockTile.Key key) {
		int s = Math.max(0, BlockTile.CHUNK_LEVEL - key.level());
		return new TileKey(cellLevel(key.level()), key.x() >> s, key.z() >> s);
	}

	/** Il velo per un colore dei nuovi della config: lo stesso colore con metà dell'alpha. */
	static int veil(int newArgb) {
		return (newArgb >>> 25) << 24 | newArgb & 0xFFFFFF;
	}

	/**
	 * Le celle del tile che la mappa colora come nuove: bit {@code z · cells + x}.
	 *
	 * @param states   il tile {@link #stateTile}
	 * @param priority la priorità di {@code ColorPalette}, per le celle di più chunk
	 */
	public static long[] newCells(BlockTile.Key key, TileSnapshot states, List<CellState> priority) {
		int n = cells(key.level());
		long[] bits = new long[n * n + 63 >>> 6];
		if (states.isEmpty()) {
			return bits;
		}
		boolean[] newMask = states instanceof MaskTile ? newMasks(priority) : null;
		int x0 = firstCell(key.level(), key.x()) & 255;
		int z0 = firstCell(key.level(), key.z()) & 255;
		for (int z = 0; z < n; z++) {
			for (int x = 0; x < n; x++) {
				int cell = z0 + z << 8 | x0 + x;
				if (states instanceof MaskTile m ? newMask[m.mask(cell) & 0xFF]
						: ((StateTile) states).stateId(cell) == CellState.NEW.id()) {
					int i = z * n + x;
					bits[i >>> 6] |= 1L << i;
				}
			}
		}
		return bits;
	}

	/** Le celle nascoste del tile, come {@link #newCells}; {@code null} = nessuna. */
	public static long @Nullable [] hiddenCells(BlockTile.Key key, DimKey dim, HiddenMask mask) {
		int level = key.level();
		int n = cells(level);
		return mask.maskCells(dim, cellLevel(level), firstCell(level, key.x()), firstCell(level, key.z()), n, n);
	}

	private static boolean[] newMasks(List<CellState> priority) {
		boolean[] out = new boolean[256];
		for (int m = 1; m < out.length; m++) {
			out[m] = CellState.pick((byte) m, priority) == CellState.NEW;
		}
		return out;
	}

	/**
	 * Scrive i {@link #COUNT} pixel di {@code out}.
	 *
	 * @param news   {@link #newCells}
	 * @param hidden le celle nascoste, come {@code news}; {@code null} = nessuno
	 */
	public static void fill(BlockTile tile, Colors colors, long[] news, long @Nullable [] hidden, int[] out) {
		byte[] pixels = tile.pixels();
		int shift = Math.max(0, BlockTile.CHUNK_LEVEL - tile.key().level()); // pixel per cella
		int n = cells(tile.key().level());
		for (int cz = 0; cz < n; cz++) {
			for (int cx = 0; cx < n; cx++) {
				int i = cz * n + cx;
				boolean hide = hidden != null && (hidden[i >>> 6] & 1L << i) != 0;
				int[] table = (news[i >>> 6] & 1L << i) != 0 ? colors.veiled : colors.plain;
				for (int z = cz << shift; z < cz + 1 << shift; z++) {
					for (int p = z << 8 | cx << shift, end = p + (1 << shift); p < end; p++) {
						out[p] = hide ? 0 : table[pixels[p] & 0xFF];
					}
				}
			}
		}
	}

	private static int mix(int under, int over, int alpha) {
		return ((under & 0xFF) * (255 - alpha) + (over & 0xFF) * alpha + 127) / 255;
	}

	private static int abgr(int argb) {
		return argb & 0xFF00FF00 | argb >>> 16 & 0xFF | (argb & 0xFF) << 16;
	}
}
