package com.teoe.map.link;

import java.util.Objects;

/**
 * I digest dei tile L0 di una dimensione: tile {@code (tileX[i], tileZ[i])} con digest {@code digest[i]}. Ci sono
 * solo i tile con almeno una cella piena.
 * <p>
 * Gli array non si copiano: chi crea l'oggetto non li modifica più.
 */
public record TileDigests(int[] tileX, int[] tileZ, long[] digest) {
	public static final TileDigests EMPTY = new TileDigests(new int[0], new int[0], new long[0]);

	public TileDigests {
		Objects.requireNonNull(tileX, "tileX");
		Objects.requireNonNull(tileZ, "tileZ");
		Objects.requireNonNull(digest, "digest");
		if (tileX.length != tileZ.length || tileX.length != digest.length) {
			throw new IllegalArgumentException("array di lunghezza diversa");
		}
	}

	public int size() {
		return digest.length;
	}
}
