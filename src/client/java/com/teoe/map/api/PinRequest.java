package com.teoe.map.api;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Un pin da mettere con {@link PinApi#addAll} (WP-80): gli stessi argomenti di
 * {@link PinApi#add(MapDimension, int, int, String, String, int)}.
 *
 * @param dim   la dimensione
 * @param x     X del blocco, in {@code dim}
 * @param z     Z del blocco, in {@code dim}
 * @param icon  l'id della texture dell'icona ({@code namespace:percorso}); {@code null} = la bandierina di tEoE Map
 * @param label il testo del tooltip; {@code null} = nessuno
 * @param worldSize il lato massimo dell'icona nel mondo, in blocchi di {@code dim}, almeno 1 (dalla 4.0.0, WP-86);
 *                  {@link PinApi#UNLIMITED_SIZE} = grande uguale a ogni zoom
 */
public record PinRequest(MapDimension dim, int x, int z, @Nullable String icon, @Nullable String label,
		int worldSize) {
	public PinRequest {
		Objects.requireNonNull(dim, "dim");
	}

	/** Una richiesta con la grandezza senza limite ({@link PinApi#UNLIMITED_SIZE}). */
	public PinRequest(MapDimension dim, int x, int z, @Nullable String icon, @Nullable String label) {
		this(dim, x, z, icon, label, PinApi.UNLIMITED_SIZE);
	}
}
