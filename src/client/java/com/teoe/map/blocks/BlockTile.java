package com.teoe.map.blocks;

/**
 * Un tile dei blocchi mappati (WP-127, Java puro): {@value #SIZE} × {@value #SIZE} pixel, uno per {@code 2^livello}
 * blocchi, nel formato di {@code MapColor.getPackedId} ({@link MapShade#pack}); {@code 0} = non catturato. È una
 * fotografia: chi lo riceve non ne cambia i {@link #pixels()}.
 *
 * @param pixels i pixel per righe: {@code pixels[z · 256 + x]}
 */
public record BlockTile(Key key, byte[] pixels) {
	/** Pixel per lato. */
	public static final int SIZE = 256;
	static final int SHIFT = 8;
	static final int MASK = SIZE - 1;
	static final int BYTES = SIZE * SIZE;
	/**
	 * I livelli: {@code B0} (un pixel per blocco) … {@code B4} (un pixel per chunk) … {@code B6} (un pixel per 4 × 4
	 * chunk). Un tile {@code B(4 + L)} copre la stessa area del tile {@code L} degli stati (WP-131).
	 */
	public static final int LEVELS = 7;
	/** Il livello con un pixel per chunk: da qui in su un pixel è una cella del livello {@code level − CHUNK_LEVEL}. */
	public static final int CHUNK_LEVEL = 4;

	/** Il pixel {@code (px, pz)} del tile (0..255); {@code 0} = non catturato. */
	public byte at(int px, int pz) {
		return pixels[pz << SHIFT | px];
	}

	/** Livello e coordinate di un tile. Il tile copre {@code 256 · 2^level} blocchi per lato da {@link #minBlockX()}. */
	public record Key(int level, int x, int z) {
		public Key {
			if (level < 0 || level >= LEVELS) {
				throw new IllegalArgumentException("Livello dei blocchi fuori da 0.." + (LEVELS - 1) + ": " + level);
			}
		}

		/** Il tile di {@code level} che contiene il blocco. */
		public static Key ofBlock(int level, int blockX, int blockZ) {
			return new Key(level, blockX >> (SHIFT + level), blockZ >> (SHIFT + level));
		}

		/** Il tile di {@code level} che contiene il chunk (i suoi pixel, o il suo pixel, stanno sempre in un solo tile). */
		public static Key ofChunk(int level, int cx, int cz) {
			return new Key(level, cx >> (4 + level), cz >> (4 + level));
		}

		public int minBlockX() {
			return x << (SHIFT + level);
		}

		public int minBlockZ() {
			return z << (SHIFT + level);
		}

		Key parent() {
			return new Key(level + 1, x >> 1, z >> 1);
		}

		/** Il figlio {@code i} (0..3), per righe: nord-ovest, nord-est, sud-ovest, sud-est. */
		Key child(int i) {
			return new Key(level - 1, x << 1 | i & 1, z << 1 | i >> 1);
		}
	}

	/**
	 * Il pixel del livello sopra: il più frequente dei quattro figli, a parità il primo nell'ordine dato; {@code 0} non
	 * conta (il risultato è {@code 0} solo se lo sono tutti).
	 */
	static byte majority(byte a, byte b, byte c, byte d) {
		byte best = a;
		int bestCount = a == 0 ? 0 : 1 + eq(a, b) + eq(a, c) + eq(a, d);
		if (b != 0 && 1 + eq(b, c) + eq(b, d) > bestCount) {
			best = b;
			bestCount = 1 + eq(b, c) + eq(b, d);
		}
		if (c != 0 && 1 + eq(c, d) > bestCount) {
			best = c;
			bestCount = 1 + eq(c, d);
		}
		return bestCount == 0 ? d : best;
	}

	private static int eq(byte a, byte b) {
		return a == b ? 1 : 0;
	}

	/**
	 * Ricalcola in {@code parent} i pixel che coprono il rettangolo {@code (x0, z0, w, h)} del figlio {@code child}.
	 *
	 * @return {@code true} se è cambiato qualcosa
	 */
	static boolean aggregate(Key childKey, byte[] child, byte[] parent, int x0, int z0, int w, int h) {
		int offX = (childKey.x() & 1) << (SHIFT - 1);
		int offZ = (childKey.z() & 1) << (SHIFT - 1);
		boolean changed = false;
		for (int z = z0 >> 1; z <= (z0 + h - 1) >> 1; z++) {
			for (int x = x0 >> 1; x <= (x0 + w - 1) >> 1; x++) {
				int i = z << (SHIFT + 1) | x << 1;
				byte v = majority(child[i], child[i + 1], child[i + SIZE], child[i + SIZE + 1]);
				int p = (offZ + z) << SHIFT | (offX + x);
				if (parent[p] != v) {
					parent[p] = v;
					changed = true;
				}
			}
		}
		return changed;
	}
}
