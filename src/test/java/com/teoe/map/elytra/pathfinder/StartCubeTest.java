/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706).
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

package com.teoe.map.elytra.pathfinder;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-43: cubo di partenza di una ricerca dal giocatore ({@link PathFinder#findStart}). Lo scenario è quello del dump
 * dell'operatore del 2026-10-23 spostato vicino all'origine (stessa posizione nei cubi di 4): giocatore in planata a
 * 0,66 blocchi da un muro spesso 2 blocchi (z 12..13, y 39..44), il suo cubo contiene il muro, ovest ed est pure; il
 * primo cubo libero di findAir è a nord, dietro il muro.
 */
public class StartCubeTest {

    private static final NetherPathfinder.Dimension NETHER = NetherPathfinder.Dimension.NETHER;
    /** I piedi del giocatore nel dump (555369.044 40.231 -56689.044), a meno di multipli di 16. */
    private static final Vec3 FEET = new Vec3(9.044, 40.231, 14.956);
    private static final BlockPos NORTH_CENTER = new BlockPos(10, 42, 10);
    private static final BlockPos SOUTH_CENTER = new BlockPos(10, 42, 18);

    /** Chunk veri tutti aria da cx −1..2, cz −5..2, con il muro lungo x 0..31. */
    private static NetherPathfinder wallWorld() {
        final NetherPathfinder ctx = new NetherPathfinder(1, NETHER, 128);
        for (int cx = -1; cx <= 2; cx++) {
            for (int cz = -5; cz <= 2; cz++) {
                ctx.allocateAndInsertChunk(cx, cz);
            }
        }
        for (int x = 0; x < 32; x++) {
            for (int y = 39; y <= 44; y++) {
                for (int z = 12; z <= 13; z++) {
                    setSolid(ctx, x, y, z);
                }
            }
        }
        return ctx;
    }

    private static void setSolid(NetherPathfinder ctx, int x, int y, int z) {
        ctx.getChunk(x >> 4, z >> 4).setBlock(x & 15, y, z & 15, true);
    }

    private static NodePos feetCube() {
        return new NodePos(Size.X4, (int) Math.floor(FEET.x), (int) Math.floor(FEET.y), (int) Math.floor(FEET.z));
    }

    @Test
    public void findAirTakesTheCubeBehindTheWall() {
        // il comportamento della libreria nativa, che resta per le ricerche senza giocatore
        final NetherPathfinder ctx = wallWorld();
        final NodePos start = PathFinder.findAir(ctx, Size.X4, 9, 40, 14, true);
        assertEquals(NORTH_CENTER, start.absolutePosCenter());
        assertFalse(PathFinder.hitboxReaches(ctx, FEET.x, FEET.y, FEET.z, NORTH_CENTER.getX(), NORTH_CENTER.getY(), NORTH_CENTER.getZ()));
    }

    @Test
    public void findStartTakesTheReachableCubeOnThePlayersSide() {
        final NetherPathfinder ctx = wallWorld();
        final NodePos start = PathFinder.findStart(ctx, Size.X4, 9, 40, 14, FEET.x, FEET.y, FEET.z, true);
        assertEquals(SOUTH_CENTER, start.absolutePosCenter());
        assertTrue(PathFinder.hitboxReaches(ctx, FEET.x, FEET.y, FEET.z, SOUTH_CENTER.getX(), SOUTH_CENTER.getY(), SOUTH_CENTER.getZ()));
    }

    @Test
    public void pathFromThePlayerStartsOnItsSideAndGoesAroundTheWall() {
        final NetherPathfinder ctx = wallWorld();
        final PathSegment old = ctx.pathFind(9, 40, 14, 10, 42, -60, true, false, 10000, true, 8.0);
        assertNotNull(old);
        assertEquals(NORTH_CENTER, old.blocks.get(0), "senza i piedi del giocatore la partenza è quella di findAir");

        final PathSegment segment = ctx.pathFind(9, 40, 14, 10, 42, -60, true, false, 10000, true, 8.0, FEET);
        assertNotNull(segment);
        assertTrue(segment.finished);
        assertEquals(SOUTH_CENTER, segment.blocks.get(0));
        for (BlockPos p : segment.blocks) {
            assertFalse(ctx.getChunkOrDefault(p.getX() >> 4, p.getZ() >> 4, true).isSolid(p.getX() & 15, p.getY(), p.getZ() & 15),
                    "il percorso passa in un blocco a " + p);
        }
        assertTrue(segment.blocks.get(segment.blocks.size() - 1).getZ() < 0, "arriva dall'altra parte del muro");
    }

    @Test
    public void ownCubeOfAirIsKept() {
        final NetherPathfinder ctx = wallWorld();
        final Vec3 feet = new Vec3(9.5, 50.2, 20.5);
        final NodePos start = PathFinder.findStart(ctx, Size.X4, 9, 50, 20, feet.x, feet.y, feet.z, true);
        assertEquals(new NodePos(Size.X4, 9, 50, 20), start);
        assertEquals(PathFinder.findAir(ctx, Size.X4, 9, 50, 20, true), start);
    }

    @Test
    public void noReachableCubeFallsBackToFindAir() {
        // giocatore chiuso in una nicchia di due blocchi: nessun raggio esce, resta la scelta di findAir
        final NetherPathfinder ctx = wallWorld();
        for (int x = 6; x <= 12; x++) {
            for (int y = 37; y <= 44; y++) {
                for (int z = 11; z <= 17; z++) {
                    if (x == 9 && z == 14 && (y == 40 || y == 41)) {
                        continue;
                    }
                    setSolid(ctx, x, y, z);
                }
            }
        }
        final NodePos start = PathFinder.findStart(ctx, Size.X4, 9, 40, 14, FEET.x, FEET.y, FEET.z, true);
        assertEquals(PathFinder.findAir(ctx, Size.X4, 9, 40, 14, true), start);
        assertFalse(feetCube().equals(start));
    }
}
