package com.teoe.map.core;

import java.util.Iterator;
import java.util.NoSuchElementException;

/** Rettangolo di chunk con estremi inclusi. Richiede {@code min ≤ max}; per due angoli qualsiasi usare {@link #normalized}. */
public record ChunkRect(int minX, int minZ, int maxX, int maxZ) {
	public ChunkRect {
		if (minX > maxX || minZ > maxZ) {
			throw new IllegalArgumentException("ChunkRect con min > max: " + minX + "," + minZ + " .. " + maxX + "," + maxZ);
		}
		if ((long) maxX - minX >= Integer.MAX_VALUE || (long) maxZ - minZ >= Integer.MAX_VALUE) {
			throw new IllegalArgumentException("ChunkRect troppo grande");
		}
	}

	/** Rettangolo tra due angoli in qualunque ordine (es. inizio e fine di un trascinamento). */
	public static ChunkRect normalized(int x1, int z1, int x2, int z2) {
		return new ChunkRect(Math.min(x1, x2), Math.min(z1, z2), Math.max(x1, x2), Math.max(z1, z2));
	}

	public int width() {
		return maxX - minX + 1;
	}

	public int height() {
		return maxZ - minZ + 1;
	}

	public boolean contains(int cx, int cz) {
		return cx >= minX && cx <= maxX && cz >= minZ && cz <= maxZ;
	}

	public boolean intersects(ChunkRect other) {
		return minX <= other.maxX && other.minX <= maxX && minZ <= other.maxZ && other.minZ <= maxZ;
	}

	/** I tile del livello {@code level} che intersecano il rettangolo, per righe (z, poi x). Generati in modo lazy. */
	public Iterable<TileKey> tilesAt(int level) {
		Lod.checkLevel(level);
		int tMinX = Lod.tileCoord(level, minX);
		int tMinZ = Lod.tileCoord(level, minZ);
		int tMaxX = Lod.tileCoord(level, maxX);
		int tMaxZ = Lod.tileCoord(level, maxZ);
		return () -> new Iterator<>() {
			private int x = tMinX;
			private int z = tMinZ;

			@Override
			public boolean hasNext() {
				return z <= tMaxZ;
			}

			@Override
			public TileKey next() {
				if (z > tMaxZ) {
					throw new NoSuchElementException();
				}
				TileKey key = new TileKey(level, x, z);
				if (x == tMaxX) {
					x = tMinX;
					z++;
				} else {
					x++;
				}
				return key;
			}
		};
	}
}
