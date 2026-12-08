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
