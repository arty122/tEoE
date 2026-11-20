package com.teoe.map.api;

/**
 * Un rettangolo di chunk, estremi compresi. Il costruttore accetta due angoli qualsiasi e li ordina, quindi
 * {@code minX <= maxX} e {@code minZ <= maxZ} valgono sempre e un'area ha almeno un chunk.
 *
 * @param minX X del chunk più a ovest
 * @param minZ Z del chunk più a nord
 * @param maxX X del chunk più a est
 * @param maxZ Z del chunk più a sud
 */
public record ChunkArea(int minX, int minZ, int maxX, int maxZ) {
	public ChunkArea {
		if (minX > maxX) {
			int t = minX;
			minX = maxX;
			maxX = t;
		}
		if (minZ > maxZ) {
			int t = minZ;
			minZ = maxZ;
			maxZ = t;
		}
		if ((long) maxX - minX >= Integer.MAX_VALUE || (long) maxZ - minZ >= Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Area troppo grande: " + minX + "," + minZ + " .. " + maxX + "," + maxZ);
		}
	}

	/** Il quadrato di lato {@code 2 * radius + 1} chunk centrato nel chunk {@code (cx, cz)}. */
	public static ChunkArea around(int cx, int cz, int radius) {
		if (radius < 0) {
			throw new IllegalArgumentException("Raggio negativo: " + radius);
		}
		return new ChunkArea(cx - radius, cz - radius, cx + radius, cz + radius);
	}

	/** Larghezza in chunk (lungo X). */
	public int width() {
		return maxX - minX + 1;
	}

	/** Altezza in chunk (lungo Z). */
	public int height() {
		return maxZ - minZ + 1;
	}

	/** Il numero di chunk dell'area. */
	public long chunkCount() {
		return (long) width() * height();
	}

	/** {@code true} se il chunk {@code (cx, cz)} è nell'area. */
	public boolean contains(int cx, int cz) {
		return cx >= minX && cx <= maxX && cz >= minZ && cz <= maxZ;
	}
}
