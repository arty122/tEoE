package com.teoe.map.link;

import java.util.Objects;

/**
 * Un blocco di celle classificate di una dimensione: posizioni dei chunk impacchettate ({@code cx} nei 32 bit alti,
 * come {@code TrailChunkLog.pack}) e stati ({@code CellState.id}) allo stesso indice.
 * <p>
 * Gli array non si copiano: chi crea il blocco non li modifica più.
 */
public record CellBatch(long[] positions, byte[] states) {
	public CellBatch {
		Objects.requireNonNull(positions, "positions");
		Objects.requireNonNull(states, "states");
		if (positions.length != states.length) {
			throw new IllegalArgumentException("positions e states di lunghezza diversa");
		}
	}

	public int size() {
		return positions.length;
	}

	public static long pack(int cx, int cz) {
		return ((long) cx << 32) | (cz & 0xFFFF_FFFFL);
	}

	public static int unpackX(long pos) {
		return (int) (pos >> 32);
	}

	public static int unpackZ(long pos) {
		return (int) pos;
	}
}
