package com.teoe.map.api;

import java.util.Objects;

/**
 * Gli stati dei chunk di un'area, letti dai dati salvati da {@link ChunkApi#query}. Immutabile.
 */
public final class ChunkGrid {
	private static final ChunkState[] STATES = ChunkState.values();

	private final ChunkArea area;
	/** Un byte per chunk, per righe (Z poi X): l'{@code ordinal} di {@link ChunkState}. */
	private final byte[] states;

	/**
	 * Lo costruisce tEoE Map.
	 *
	 * @param states un byte per chunk, per righe ({@code (cz - minZ) * width + (cx - minX)}), con l'{@code ordinal} di
	 *               {@link ChunkState}; si copia
	 */
	public ChunkGrid(ChunkArea area, byte[] states) {
		this.area = Objects.requireNonNull(area, "area");
		if (states.length != area.chunkCount()) {
			throw new IllegalArgumentException("Servono " + area.chunkCount() + " stati, non " + states.length);
		}
		for (byte b : states) {
			if (b < 0 || b >= STATES.length) {
				throw new IllegalArgumentException("Stato non valido: " + b);
			}
		}
		this.states = states.clone();
	}

	public ChunkArea area() {
		return area;
	}

	/**
	 * Lo stato del chunk {@code (cx, cz)}.
	 *
	 * @throws IndexOutOfBoundsException se il chunk non è nell'area
	 */
	public ChunkState get(int cx, int cz) {
		if (!area.contains(cx, cz)) {
			throw new IndexOutOfBoundsException("Chunk " + cx + ", " + cz + " fuori dall'area " + area);
		}
		return STATES[states[(cz - area.minZ()) * area.width() + (cx - area.minX())]];
	}

	/** Quanti chunk dell'area hanno lo stato {@code state}. */
	public int count(ChunkState state) {
		byte id = (byte) state.ordinal();
		int n = 0;
		for (byte b : states) {
			if (b == id) {
				n++;
			}
		}
		return n;
	}
}
