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

/**
 * Un blocco sul piano orizzontale (la Y non conta per la mappa né per la navigazione).
 *
 * @param x X del blocco
 * @param z Z del blocco
 */
public record BlockPos2(int x, int z) {
	/** X del chunk che contiene il blocco. */
	public int chunkX() {
		return x >> 4;
	}

	/** Z del chunk che contiene il blocco. */
	public int chunkZ() {
		return z >> 4;
	}
}
