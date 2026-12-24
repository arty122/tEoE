package com.teoe.map.blocks;

import com.teoe.map.core.CellState;
import com.teoe.map.core.TileKey;
import com.teoe.map.storage.StateTile;

import org.jetbrains.annotations.Nullable;

/**
 * Da un {@link BlockTile} ai pixel ABGR della sua texture (WP-128, Java puro): i colori delle mappe di Minecraft, il velo
 * dei chunk nuovi e i chunk delle aree nascoste trasparenti. Gira sul thread di conversione.
 */
final class BlockPixels {
	static final int COUNT = BlockTile.BYTES;

	private BlockPixels() {
	}

	/** I chunk per lato di un tile: 16 al livello 0, 128 al livello 3. */
	static int chunks(int level) {
		return 16 << level;
	}

	/** Il tile L0 degli stati che contiene tutti i chunk del tile dei blocchi. */
	static TileKey stateTile(BlockTile.Key key) {
		int s = 4 - key.level();
		return new TileKey(0, key.x() >> s, key.z() >> s);
	}

	/** Il velo per un colore dei nuovi della config: lo stesso colore con metà dell'alpha. */
	static int veil(int newArgb) {
		return (newArgb >>> 25) << 24 | newArgb & 0xFFFFFF;
	}

	/** I chunk {@code NEW} del tile: bit {@code z · chunks + x}. */
	static long[] newChunks(BlockTile.Key key, StateTile states) {
		int n = chunks(key.level());
		long[] bits = new long[n * n + 63 >>> 6];
		if (states.isEmpty()) {
			return bits;
		}
		int cx0 = key.minBlockX() >> 4 & 255;
		int cz0 = key.minBlockZ() >> 4 & 255;
		for (int z = 0; z < n; z++) {
			for (int x = 0; x < n; x++) {
				if (states.stateId(cz0 + z << 8 | cx0 + x) == CellState.NEW.id()) {
					int i = z * n + x;
					bits[i >>> 6] |= 1L << i;
				}
			}
		}
		return bits;
	}

	/**
	 * Scrive i {@link #COUNT} pixel di {@code out}.
	 *
	 * @param argb   i colori dei 256 valori di un pixel ({@code MapColor.getColorFromPackedId}); alpha 0 = trasparente
	 * @param news   {@link #newChunks}
	 * @param veil   {@link #veil}: ARGB sopra i chunk nuovi
	 * @param hidden i chunk nascosti, come {@code news}; {@code null} = nessuno
	 */
	static void fill(BlockTile tile, int[] argb, long[] news, int veil, long @Nullable [] hidden, int[] out) {
		int[] plain = new int[256];
		int[] veiled = new int[256];
		int a = veil >>> 24;
		for (int i = 1; i < 256; i++) { // 0 = non catturato, trasparente
			int c = argb[i];
			if (c >>> 24 != 0) {
				plain[i] = abgr(c);
				veiled[i] = abgr(c & 0xFF000000 | mix(c >> 16, veil >> 16, a) << 16 | mix(c >> 8, veil >> 8, a) << 8
						| mix(c, veil, a));
			}
		}
		byte[] pixels = tile.pixels();
		int shift = 4 - tile.key().level(); // pixel per chunk
		int n = chunks(tile.key().level());
		for (int cz = 0; cz < n; cz++) {
			for (int cx = 0; cx < n; cx++) {
				int i = cz * n + cx;
				boolean hide = hidden != null && (hidden[i >>> 6] & 1L << i) != 0;
				int[] colors = (news[i >>> 6] & 1L << i) != 0 ? veiled : plain;
				for (int z = cz << shift; z < cz + 1 << shift; z++) {
					for (int p = z << 8 | cx << shift, end = p + (1 << shift); p < end; p++) {
						out[p] = hide ? 0 : colors[pixels[p] & 0xFF];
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
