package com.teoe.map.core;

import java.util.List;

/** Tile di 256×256 celle al livello {@code level}; copre {@link #chunkSpan()} chunk per lato. */
public record TileKey(int level, int x, int z) {
	public TileKey {
		Lod.checkLevel(level);
	}

	/** Tile che contiene il chunk {@code (cx, cz)} al livello {@code level}. Alloca solo il risultato. */
	public static TileKey ofChunk(int level, int cx, int cz) {
		return new TileKey(level, Lod.tileCoord(level, cx), Lod.tileCoord(level, cz));
	}

	/** @throws IllegalStateException al livello {@link Lod#MAX_LEVEL} */
	public TileKey parent() {
		if (level == Lod.MAX_LEVEL) {
			throw new IllegalStateException("Il livello massimo non ha genitore: " + this);
		}
		return new TileKey(level + 1, x >> 1, z >> 1);
	}

	/**
	 * I 4 tile del livello inferiore, nell'ordine (x,z), (x+1,z), (x,z+1), (x+1,z+1).
	 * @throws IllegalStateException al livello 0
	 */
	public List<TileKey> children() {
		if (level == 0) {
			throw new IllegalStateException("Il livello 0 non ha figli: " + this);
		}
		int l = level - 1;
		int cx = x << 1;
		int cz = z << 1;
		return List.of(
				new TileKey(l, cx, cz),
				new TileKey(l, cx + 1, cz),
				new TileKey(l, cx, cz + 1),
				new TileKey(l, cx + 1, cz + 1));
	}

	/** Chunk per lato coperti dal tile: {@code 256 << level}. */
	public int chunkSpan() {
		return Lod.TILE_SIZE << level;
	}

	public int minChunkX() {
		return x << (level + Lod.TILE_SHIFT);
	}

	public int minChunkZ() {
		return z << (level + Lod.TILE_SHIFT);
	}

	/** Rettangolo dei chunk coperti dal tile. */
	public ChunkRect chunkRect() {
		int minX = minChunkX();
		int minZ = minChunkZ();
		int span = chunkSpan();
		return new ChunkRect(minX, minZ, minX + span - 1, minZ + span - 1);
	}
}
