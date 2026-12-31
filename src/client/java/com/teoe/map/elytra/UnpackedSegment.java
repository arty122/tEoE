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
 * Modificato per tEoE Map (2026): package rinominato; BetterBlockPos di Baritone sostituito da BlockPos (stessa
 * uguaglianza per coordinate); WP-156: ripiego e modi di ricerca.
 */

package com.teoe.map.elytra;

import com.teoe.map.elytra.pathfinder.PathSegment;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * @author Brady
 */
public final class UnpackedSegment {

    private final Stream<BlockPos> path;
    private final boolean finished;
    private final boolean fallback;
    /** WP-156: i modi in cui si è cercato, in ordine; vuota per un segmento che non viene da una ricerca. */
    private final List<SearchMode> tried;
    /** WP-156: il modo che l'ha trovato. */
    private final SearchMode mode;

    public UnpackedSegment(Stream<BlockPos> path, boolean finished) {
        this(path, finished, false, SearchMode.NORMAL, List.of());
    }

    public UnpackedSegment(Stream<BlockPos> path, boolean finished, boolean fallback, SearchMode mode, List<SearchMode> tried) {
        this.path = path;
        this.finished = finished;
        this.fallback = fallback;
        this.mode = mode;
        this.tried = tried;
    }

    public UnpackedSegment append(Stream<BlockPos> other, boolean otherFinished) {
        // The new segment is only finished if the one getting added on is
        return new UnpackedSegment(Stream.concat(this.path, other), otherFinished, this.fallback, this.mode, this.tried);
    }

    public UnpackedSegment prepend(Stream<BlockPos> other) {
        return new UnpackedSegment(Stream.concat(other, this.path), this.finished, this.fallback, this.mode, this.tried);
    }

    public List<BlockPos> collect() {
        final List<BlockPos> path = this.path.collect(Collectors.toList());

        // Remove backtracks: coming back to a spot we've been means everything since then was a loop, cut it out
        // this used to remove from the list in place but leave the removed spots in the map with their old index,
        // so A B C B D C came out as A B D. the stale C -> 2 ate the real end of the path. also O(n^2) from remove(i)
        final List<BlockPos> out = new ArrayList<>(path.size());
        final Map<BlockPos, Integer> index = new HashMap<>();
        for (BlockPos pos : path) {
            Integer j = index.get(pos);
            if (j == null) {
                index.put(pos, out.size());
                out.add(pos);
                continue;
            }
            while (out.size() > j + 1) {
                index.remove(out.remove(out.size() - 1));
            }
        }
        return out;
    }

    public boolean isFinished() {
        return this.finished;
    }

    /** WP-156: la ricerca è arrivata al nodo più vicino alla meta, non al pezzo migliore ({@link PathSegment#fallback}). */
    public boolean isFallback() {
        return this.fallback;
    }

    /** WP-156: il modo che ha trovato il segmento. */
    SearchMode mode() {
        return this.mode;
    }

    /** WP-156: i modi in cui si è cercato. */
    List<SearchMode> tried() {
        return this.tried;
    }

    /** I nodi di {@code segment} alzati di {@code minY}; {@code tried}: i modi in cui si è cercato (WP-156). */
    static UnpackedSegment from(final PathSegment segment, final int minY, final SearchMode mode, final List<SearchMode> tried) {
        return new UnpackedSegment(
                segment.blocks.stream().map(pos -> pos.above(minY)),
                segment.finished,
                segment.fallback,
                segment.tight ? SearchMode.TIGHT : mode,
                tried
        );
    }
}
