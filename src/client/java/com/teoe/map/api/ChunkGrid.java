/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.api: l'API pubblica per le altre mod (il resto della mod è
 * GPL-3.0-or-later).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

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
