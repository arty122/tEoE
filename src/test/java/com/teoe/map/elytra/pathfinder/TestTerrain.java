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

/** Aiuto per i test fuori dal package (WP-38): terreno del Nether generato dal seme come chunk arrivati dal gioco. */
public final class TestTerrain {
    private TestTerrain() {
    }

    /** Inserisce come chunk "veri" i chunk da (cx0, cz0) a (cx1, cz1) compresi, con il terreno generato da {@code seed}. */
    public static void generateReal(NetherPathfinder ctx, long seed, int cx0, int cz0, int cx1, int cz1) {
        final ChunkGeneratorHell generator = ChunkGeneratorHell.fromSeed(seed);
        for (int cx = cx0; cx <= cx1; cx++) {
            for (int cz = cz0; cz <= cz1; cz++) {
                generator.generateChunk(cx, cz, ctx.allocateAndInsertChunk(cx, cz));
            }
        }
    }
}
