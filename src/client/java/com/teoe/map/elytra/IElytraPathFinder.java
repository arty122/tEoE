/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Modificato per tEoE Map (2026): package rinominato; WP-43: partenza dai piedi del giocatore;
 * WP-156: modo della ricerca.
 */

package com.teoe.map.elytra;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.CompletableFuture;

public interface IElytraPathFinder {
    default CompletableFuture<UnpackedSegment> pathFindAsync(final BlockPos src, final BlockPos dst) {
        return this.pathFindAsync(src, dst, null, SearchMode.NORMAL);
    }

    /**
     * WP-43: {@code from} = i piedi del giocatore quando {@code src} è il suo blocco: il percorso parte dal cubo libero
     * vicino che la sua hitbox raggiunge in linea retta, non dal primo cubo libero in un ordine fisso (che può stare
     * dietro un muro). {@code null} quando si parte da un nodo.
     *
     * @param mode WP-156: come cercare
     */
    CompletableFuture<UnpackedSegment> pathFindAsync(final BlockPos src, final BlockPos dst, final Vec3 from, final SearchMode mode);
}
