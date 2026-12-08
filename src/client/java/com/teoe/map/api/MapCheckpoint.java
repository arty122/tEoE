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
