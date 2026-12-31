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
 * Modificato per tEoE Map (2026): la ricerca del punto d'atterraggio di ElytraProcess (LandingSearchState,
 * checkLandingSpot, isAtEdge, isColumnAir, hasAirBubble, isInBounds) in una classe a sé, sopra un'interfaccia del
 * terreno (Terrain) invece del level, per poterla testare; l'altezza della colonna si legge dopo advance invece di
 * scriverla nel processo; BetterBlockPos sostituito da BlockPos; WP-156: la cave air vale come aria anche per
 * l'espansione e per la discesa.
 */

package com.teoe.map.elytra;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;

import java.util.Comparator;
import java.util.HashSet;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Ricerca di un punto d'atterraggio sicuro, a passi con un budget di tempo per tick (WP-33, da {@code ElytraProcess}).
 */
final class LandingSearch {

    /** Il terreno visto dalla ricerca; in gioco è il level, nei test un terreno finto. */
    interface Terrain {
        /** Come la ricerca vede un blocco. */
        enum Kind {
            /** {@code Blocks.AIR} (esattamente). */
            AIR,
            /**
             * Un altro {@code AirBlock} (cave air, void air): vale come {@link #AIR}. Le grotte del Nether sono scavate con
             * la cave air: finché bloccava l'espansione e la discesa, da lì dentro la ricerca finiva subito (WP-156).
             */
            OTHER_AIR,
            /** Un blocco su cui si può atterrare ({@code isSafeBlock}). */
            SAFE,
            /** Tutto il resto. */
            OTHER
        }

        Kind kind(int x, int y, int z);

        boolean isChunkLoaded(int chunkX, int chunkZ);

        /** {@code getHeight(Heightmap.Types.MOTION_BLOCKING, x, z)}. */
        int motionBlockingHeight(int x, int z);

        int minY();

        /** {@code isInBounds}: y < questo valore (nel Nether senza volo sopra il tetto, 127). */
        int maxYExclusive();
    }

    static final int SHORT_LANDING_COLUMN_HEIGHT = 15;
    static final int LONG_LANDING_COLUMN_HEIGHT = 39;
    static final long LANDING_SEARCH_BUDGET_NANOS = TimeUnit.MILLISECONDS.toNanos(25); // half a tick

    private final Terrain terrain;
    private final Set<BlockPos> badLandingSpots;
    private final BlockPos origin;
    private final boolean useHeightmap;
    private final Queue<BlockPos> queue;
    private final Set<BlockPos> visited = new HashSet<>();
    private final LongOpenHashSet checkedPositions = new LongOpenHashSet();
    private boolean exhausted;
    private int landingColumnHeight = SHORT_LANDING_COLUMN_HEIGHT;

    /**
     * @param origin          dove parte la ricerca (i piedi del giocatore)
     * @param dest            la destinazione del percorso: se il suo chunk è caricato si cerca vicino a lei
     * @param useHeightmap    giocatore sopra la heightmap: si cerca sulla superficie, altrimenti sottoterra
     * @param badLandingSpots punti già scartati (condiviso con il pilota)
     */
    LandingSearch(Terrain terrain, BlockPos origin, BlockPos dest, boolean useHeightmap, Set<BlockPos> badLandingSpots) {
        this.terrain = terrain;
        this.badLandingSpots = badLandingSpots;
        this.origin = origin;
        this.useHeightmap = useHeightmap;
        final BlockPos target = isChunkLoaded(dest) ? dest : origin;
        this.queue = new PriorityQueue<>(Comparator.<BlockPos>comparingInt(pos -> (pos.getX() - target.getX()) * (pos.getX() - target.getX()) + (pos.getZ() - target.getZ()) * (pos.getZ() - target.getZ())).thenComparingInt(pos -> -pos.getY()));
        this.queue.add(target);
    }

    boolean isCompatible(BlockPos start, boolean useHeightmap) {
        // Restart if we've moved more than a chunk so the priority adjusts and newly loaded chunks get revisited
        return this.useHeightmap == useHeightmap && this.origin.distSqr(start) <= (16 * 16);
    }

    void updateStartPosition(BlockPos start) {
        if (this.visited.add(start)) {
            this.queue.add(start);
        }
    }

    boolean isExhausted() {
        return this.exhausted;
    }

    /** L'altezza della colonna d'aria sopra l'ultimo punto trovato: il pilota la usa per scartarlo se scende troppo. */
    int landingColumnHeight() {
        return this.landingColumnHeight;
    }

    /**
     * Avanza fino a {@code deadline} ({@code System.nanoTime()}); il punto trovato (già alzato della colonna d'aria) o
     * {@code null}.
     *
     * @param playerFeetY la quota dei piedi del giocatore adesso
     */
    BlockPos advance(long deadline, int playerFeetY) {
        while (!this.queue.isEmpty()) {
            if (System.nanoTime() >= deadline) {
                return null;
            }
            BlockPos qPos = this.queue.poll();
            if (!isChunkLoaded(qPos)) {
                continue;
            }
            BlockPos landing = this.useHeightmap ? this.advanceHeightmap(qPos, playerFeetY) : this.advanceUnderground(qPos);
            if (landing != null) {
                return landing;
            }
        }
        this.exhausted = true;
        return null;
    }

    private BlockPos advanceUnderground(BlockPos pos) {
        if (isInBounds(pos) && isAir(pos.getX(), pos.getY(), pos.getZ())) {
            BlockPos actualLandingSpot = checkLandingSpot(pos);
            if (actualLandingSpot != null) {
                landingColumnHeight = SHORT_LANDING_COLUMN_HEIGHT;
                if (isColumnAir(actualLandingSpot, landingColumnHeight) && hasAirBubble(actualLandingSpot.above(landingColumnHeight)) && !badLandingSpots.contains(actualLandingSpot.above(landingColumnHeight))) {
                    return actualLandingSpot.above(landingColumnHeight);
                }
            }
            if (this.visited.add(pos.north())) this.queue.add(pos.north());
            if (this.visited.add(pos.east())) this.queue.add(pos.east());
            if (this.visited.add(pos.south())) this.queue.add(pos.south());
            if (this.visited.add(pos.west())) this.queue.add(pos.west());
            if (this.visited.add(pos.above())) this.queue.add(pos.above());
            if (this.visited.add(pos.below())) this.queue.add(pos.below());
        }
        return null;
    }

    private BlockPos advanceHeightmap(BlockPos qPos, int playerFeetY) {
        int height = terrain.motionBlockingHeight(qPos.getX(), qPos.getZ());
        BlockPos pos = new BlockPos(qPos.getX(), height + 1, qPos.getZ());
        if (isInBounds(pos) && isAir(pos.getX(), pos.getY(), pos.getZ())) {
            BlockPos actualLandingSpot = checkLandingSpot(pos);
            if (actualLandingSpot != null) {
                landingColumnHeight = playerFeetY - actualLandingSpot.getY() < LONG_LANDING_COLUMN_HEIGHT ? SHORT_LANDING_COLUMN_HEIGHT : LONG_LANDING_COLUMN_HEIGHT;
                if (hasAirBubble(actualLandingSpot.above(landingColumnHeight)) && !badLandingSpots.contains(actualLandingSpot.above(landingColumnHeight))) {
                    return actualLandingSpot.above(landingColumnHeight);
                }
            }
            if (this.visited.add(pos.north())) this.queue.add(pos.north());
            if (this.visited.add(pos.east())) this.queue.add(pos.east());
            if (this.visited.add(pos.south())) this.queue.add(pos.south());
            if (this.visited.add(pos.west())) this.queue.add(pos.west());
        }
        return null;
    }

    private boolean isChunkLoaded(BlockPos pos) {
        return terrain.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
    }

    private boolean isInBounds(BlockPos pos) {
        return pos.getY() >= terrain.minY() && pos.getY() < terrain.maxYExclusive();
    }

    private boolean isSafeBlock(BlockPos pos) {
        return terrain.kind(pos.getX(), pos.getY(), pos.getZ()) == Terrain.Kind.SAFE;
    }

    private boolean isAir(int x, int y, int z) {
        return isAir(terrain.kind(x, y, z));
    }

    private static boolean isAir(Terrain.Kind kind) {
        return kind == Terrain.Kind.AIR || kind == Terrain.Kind.OTHER_AIR;
    }

    private boolean isAtEdge(BlockPos pos) {
        return !isSafeBlock(pos.north())
                || !isSafeBlock(pos.south())
                || !isSafeBlock(pos.east())
                || !isSafeBlock(pos.west())
                // corners
                || !isSafeBlock(pos.north().west())
                || !isSafeBlock(pos.north().east())
                || !isSafeBlock(pos.south().west())
                || !isSafeBlock(pos.south().east());
    }

    private boolean isColumnAir(BlockPos landingSpot, int minHeight) {
        final int maxY = landingSpot.getY() + minHeight;
        for (int y = landingSpot.getY() + 1; y <= maxY; y++) {
            if (!isAir(landingSpot.getX(), y, landingSpot.getZ())) {
                return false;
            }
        }
        return true;
    }

    private boolean hasAirBubble(BlockPos pos) {
        final int radius = 4; // Half of the full width, rounded down, as we're counting blocks in each direction from the center
        for (int x = -radius; x <= radius; x++) {
            for (int y = -radius; y <= radius; y++) {
                for (int z = -radius; z <= radius; z++) {
                    if (!isAir(pos.getX() + x, pos.getY() + y, pos.getZ() + z)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private BlockPos checkLandingSpot(BlockPos pos) {
        BlockPos.MutableBlockPos mut = new BlockPos.MutableBlockPos(pos.getX(), pos.getY(), pos.getZ());
        while (mut.getY() >= terrain.minY()) {
            if (checkedPositions.contains(mut.asLong())) {
                return null;
            }
            checkedPositions.add(mut.asLong());
            Terrain.Kind kind = terrain.kind(mut.getX(), mut.getY(), mut.getZ());
            if (kind == Terrain.Kind.SAFE) {
                if (!isAtEdge(mut)) {
                    return mut.immutable();
                }
                return null;
            } else if (!isAir(kind)) {
                return null;
            }
            mut.set(mut.getX(), mut.getY() - 1, mut.getZ());
        }
        return null; // void
    }
}
