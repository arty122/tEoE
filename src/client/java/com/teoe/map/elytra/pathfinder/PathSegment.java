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
 * Modificato per tEoE Map (2026): package rinominato (era baritone.process.elytra.pathfinder); WP-156: ripiego e
 * passaggi stretti.
 */

package com.teoe.map.elytra.pathfinder;

import java.util.List;
import net.minecraft.core.BlockPos;

public class PathSegment {
    public final boolean finished;
    public final List<BlockPos> blocks;
    /** WP-156: il pezzo arriva al nodo visitato più vicino alla meta ({@code PathFinder.bestPathSoFar}). */
    public final boolean fallback;
    /** WP-156: trovato con i cubi da 2 dopo che quelli da 4 si erano esauriti ({@link NetherPathfinder#pathFindOrTight}). */
    public final boolean tight;

    public PathSegment(boolean finished, List<BlockPos> blocks, boolean fallback, boolean tight) {
        this.finished = finished;
        this.blocks = blocks;
        this.fallback = fallback;
        this.tight = tight;
    }
}