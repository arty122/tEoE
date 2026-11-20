package com.teoe.map.api;

/**
 * Una riconsiderazione dello stato salvato di un chunk ({@link ChunkApi#onReclassified}): oggi solo
 * {@link ChunkState#OLD} → {@link ChunkState#OLD_RECENT} nel Nether.
 *
 * @param dim  la dimensione del chunk
 * @param cx   X del chunk
 * @param cz   Z del chunk
 * @param from lo stato prima ({@link ChunkState#UNKNOWN} se non era noto in memoria)
 * @param to   lo stato dopo
 */
public record ChunkReclassified(MapDimension dim, int cx, int cz, ChunkState from, ChunkState to) {
}
