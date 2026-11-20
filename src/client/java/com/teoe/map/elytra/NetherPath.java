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
 * Modificato per tEoE Map (2026): package rinominato; BetterBlockPos di Baritone sostituito da BlockPos; costruttore
 * pubblico (lo usa anche l'anteprima del percorso).
 */

package com.teoe.map.elytra;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.AbstractList;
import java.util.Collections;
import java.util.List;

/**
 * @author Brady
 */
public final class NetherPath extends AbstractList<BlockPos> {

    private static final NetherPath EMPTY_PATH = new NetherPath(Collections.emptyList());

    private final List<BlockPos> backing;

    public NetherPath(List<BlockPos> backing) {
        this.backing = backing;
    }

    @Override
    public BlockPos get(int index) {
        return this.backing.get(index);
    }

    @Override
    public int size() {
        return this.backing.size();
    }

    /**
     * @return The last position in the path, or {@code null} if empty
     */
    public BlockPos getLast() {
        return this.isEmpty() ? null : this.backing.get(this.backing.size() - 1);
    }

    public Vec3 getVec(int index) {
        final BlockPos pos = this.get(index);
        return new Vec3(pos.getX(), pos.getY(), pos.getZ());
    }

    public static NetherPath emptyPath() {
        return EMPTY_PATH;
    }
}
