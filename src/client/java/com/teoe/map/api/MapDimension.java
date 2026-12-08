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
 * Una dimensione del mondo, con l'id di Minecraft ({@code minecraft:overworld}, {@code minecraft:the_nether},
 * {@code minecraft:the_end} o l'id di una dimensione custom).
 *
 * @param id l'id della dimensione, non vuoto
 */
public record MapDimension(String id) {
	public static final MapDimension OVERWORLD = new MapDimension("minecraft:overworld");
	public static final MapDimension NETHER = new MapDimension("minecraft:the_nether");
	public static final MapDimension END = new MapDimension("minecraft:the_end");

	/** Il rapporto tra le coordinate dell'Overworld e quelle del Nether. */
	public static final int NETHER_SCALE = 8;

	public MapDimension {
		Objects.requireNonNull(id, "id");
		if (id.isBlank()) {
			throw new IllegalArgumentException("Id della dimensione vuoto");
		}
	}

	public boolean isNether() {
		return equals(NETHER);
	}

	/**
	 * Il blocco del Nether che corrisponde al blocco {@code overworld} dell'Overworld: ÷8 per difetto
	 * ({@code floorDiv}).
	 */
	public static BlockPos2 toNether(BlockPos2 overworld) {
		return new BlockPos2(Math.floorDiv(overworld.x(), NETHER_SCALE), Math.floorDiv(overworld.z(), NETHER_SCALE));
	}

	/** Il blocco dell'Overworld che corrisponde al blocco {@code nether} del Nether: ×8. */
	public static BlockPos2 toOverworld(BlockPos2 nether) {
		return new BlockPos2(nether.x() * NETHER_SCALE, nether.z() * NETHER_SCALE);
	}
}
