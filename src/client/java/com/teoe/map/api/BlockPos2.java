package com.teoe.map.api;

/**
 * Un blocco sul piano orizzontale (la Y non conta per la mappa né per la navigazione).
 *
 * @param x X del blocco
 * @param z Z del blocco
 */
public record BlockPos2(int x, int z) {
	/** X del chunk che contiene il blocco. */
	public int chunkX() {
		return x >> 4;
	}

	/** Z del chunk che contiene il blocco. */
	public int chunkZ() {
		return z >> 4;
	}
}
