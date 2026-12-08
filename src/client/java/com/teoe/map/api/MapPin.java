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
import java.util.UUID;

/**
 * Un pin della mappa (istantanea immutabile): una posizione segnata, con un'icona e un testo facoltativi (WP-80).
 *
 * @param id        identificativo stabile
 * @param dim       la dimensione in cui si trova
 * @param x         X del blocco, in {@code dim}
 * @param z         Z del blocco, in {@code dim}
 * @param icon      l'id della texture dell'icona ({@code namespace:percorso}, per esempio
 *                  {@code "miamod:textures/pin/portal.png"}); {@code null} = la bandierina di tEoE Map
 * @param label     il testo del tooltip; {@code null} = nessuno (il tooltip dice "Pin")
 * @param source    il mod id della mod che l'ha messo con l'API; {@code null} se l'ha messo il giocatore
 * @param createdAt istante di creazione, in millisecondi epoch
 * @param worldSize il lato massimo dell'icona nel mondo, in blocchi di {@code dim} (dalla 4.0.0, WP-86, vedi
 *                  {@link PinApi}); {@link PinApi#UNLIMITED_SIZE} = grande uguale a ogni zoom
 */
public record MapPin(UUID id, MapDimension dim, int x, int z, @Nullable String icon, @Nullable String label,
		@Nullable String source, long createdAt, int worldSize) {
	public MapPin {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(dim, "dim");
	}

	/** Un pin con la grandezza senza limite ({@link PinApi#UNLIMITED_SIZE}). */
	public MapPin(UUID id, MapDimension dim, int x, int z, @Nullable String icon, @Nullable String label,
			@Nullable String source, long createdAt) {
		this(id, dim, x, z, icon, label, source, createdAt, PinApi.UNLIMITED_SIZE);
	}

	/** {@code true} se il pin è grande uguale a ogni zoom ({@link PinApi#UNLIMITED_SIZE}). */
	public boolean unlimitedSize() {
		return worldSize == PinApi.UNLIMITED_SIZE;
	}

	/** {@code true} se l'ha messo il giocatore dalla mappa. */
	public boolean byPlayer() {
		return source == null;
	}

	/** La posizione del pin. */
	public BlockPos2 pos() {
		return new BlockPos2(x, z);
	}
}
