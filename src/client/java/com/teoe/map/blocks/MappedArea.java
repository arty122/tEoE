package com.teoe.map.blocks;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;

import java.util.Objects;
import java.util.UUID;

/**
 * Un'area mappata (WP-126): i chunk che il giocatore vuole vedere con i blocchi. Java puro, immutabile.
 *
 * @param id        identificativo
 * @param dim       Overworld o End ({@link #supports})
 * @param shape     la forma, in chunk di {@code dim}, entro ±{@value #MAX_COORD} chunk
 * @param createdAt millisecondi dall'epoch
 */
public record MappedArea(UUID id, DimKey dim, ChunkShape shape, long createdAt) {
	/** Il limite delle coordinate della forma, in chunk (30 milioni di blocchi, il bordo del mondo). */
	public static final int MAX_COORD = 1_875_000;

	public MappedArea {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(dim, "dim");
		Objects.requireNonNull(shape, "shape");
		if (!supports(dim)) {
			throw new IllegalArgumentException("niente aree mappate in " + dim.id());
		}
		ChunkRect b = shape.bounds();
		if (b.minX() < -MAX_COORD || b.minZ() < -MAX_COORD || b.maxX() > MAX_COORD || b.maxZ() > MAX_COORD) {
			throw new IllegalArgumentException("forma oltre ±" + MAX_COORD + " chunk: " + shape);
		}
	}

	/** {@code true} per le dimensioni che possono avere aree mappate: Overworld ed End. */
	public static boolean supports(DimKey dim) {
		return DimKey.OVERWORLD.equals(dim) || DimKey.END.equals(dim);
	}
}
