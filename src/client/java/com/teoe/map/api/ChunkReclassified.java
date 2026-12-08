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
 * Una riconsiderazione dello stato salvato di un chunk ({@link ChunkApi#onReclassified}): oggi solo
 * {@link ChunkState#OLD} → {@link ChunkState#SOFT_OLD} nel Nether.
 *
 * @param dim  la dimensione del chunk
 * @param cx   X del chunk
 * @param cz   Z del chunk
 * @param from lo stato prima ({@link ChunkState#UNKNOWN} se non era noto in memoria)
 * @param to   lo stato dopo
 */
public record ChunkReclassified(MapDimension dim, int cx, int cz, ChunkState from, ChunkState to) {
}
