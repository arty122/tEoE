package com.teoe.map.api;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Un pin da mettere con {@link PinApi#addAll} (WP-80): gli stessi argomenti di {@link PinApi#add}.
 *
 * @param dim   la dimensione
 * @param x     X del blocco, in {@code dim}
 * @param z     Z del blocco, in {@code dim}
 * @param icon  l'id della texture dell'icona ({@code namespace:percorso}); {@code null} = la bandierina di tEoE Map
 * @param label il testo del tooltip; {@code null} = nessuno
 */
public record PinRequest(MapDimension dim, int x, int z, @Nullable String icon, @Nullable String label) {
	public PinRequest {
		Objects.requireNonNull(dim, "dim");
	}
}
