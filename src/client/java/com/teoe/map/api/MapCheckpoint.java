package com.teoe.map.api;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * Un checkpoint della mappa (istantanea immutabile).
 *
 * @param id        identificativo stabile
 * @param name      il nome mostrato sulla mappa
 * @param argb      il colore del marker ({@code 0xAARRGGBB})
 * @param dim       la dimensione in cui si trova
 * @param x         X del blocco, in {@code dim}
 * @param z         Z del blocco, in {@code dim}
 * @param createdAt istante di creazione, in millisecondi epoch
 * @param source    il mod id della mod che l'ha creato con l'API; {@code null} se l'ha creato il giocatore
 */
public record MapCheckpoint(UUID id, String name, int argb, MapDimension dim, int x, int z, long createdAt,
		@Nullable String source) {
	public MapCheckpoint {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(name, "name");
		Objects.requireNonNull(dim, "dim");
	}

	/** {@code true} se l'ha creato il giocatore dalla mappa. */
	public boolean byPlayer() {
		return source == null;
	}

	/** La posizione del checkpoint. */
	public BlockPos2 pos() {
		return new BlockPos2(x, z);
	}
}
