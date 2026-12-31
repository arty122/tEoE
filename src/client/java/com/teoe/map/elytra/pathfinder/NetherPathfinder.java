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
 * Modificato per tEoE Map (2026): package rinominato (era baritone.process.elytra.pathfinder);
 * tolta la lettura della cache delle regioni di Baritone (BaritoneRegion); WP-43: partenza scelta dal giocatore;
 * WP-156: ripiego nel risultato, passaggi stretti quando i cubi da 4 si esauriscono.
 */

package com.teoe.map.elytra.pathfinder;

import net.minecraft.world.phys.Vec3;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A pathfinder and raytracer over a cache of one-bit-per-block chunks, for flying the nether by
 * elytra. One instance is what the native library called a context: a world's seed and dimension,
 * the chunks it has been given or has generated, and a search that can be cancelled.
 * <p>
 * The method names are the ones the native API had, with objects where it had pointers: a chunk
 * is a {@link Chunk} that stays valid for as long as it is referenced, and there is nothing to free.
 * Lookups, inserts, the search and rays may all run at the same time from different threads.
 */
public final class NetherPathfinder implements AutoCloseable {

    /** What a ray or a search makes of a chunk the table does not hold. */
    public enum CacheMiss {
        /** Generate it from the seed, and keep it. */
        GENERATE,
        /** Treat it as all air. */
        AIR,
        /** Treat it as all solid. */
        SOLID
    }

    public enum Dimension {
        OVERWORLD, NETHER, END
    }

    /** A chunk in the table, where it is, and whether it came from the game or was made up. */
    static final class Entry {
        final Chunk chunk;
        final int x;
        final int z;
        /** true for a chunk the game gave; false for one generated from the seed or assumed to be air */
        final boolean fromCaller;

        Entry(boolean fromCaller, Chunk chunk, int x, int z) {
            this.fromCaller = fromCaller;
            this.chunk = chunk;
            this.x = x;
            this.z = z;
        }
    }

    private static final Entry AIR_ENTRY = new Entry(false, Chunk.AIR, 0, 0);

    private final ConcurrentHashMap<Long, Entry> chunks = new ConcurrentHashMap<>();
    private final AtomicBoolean cancelFlag = new AtomicBoolean();
    private final ChunkGeneratorHell generator;
    private final long seed;
    private final Dimension dimension;
    final int maxHeight;

    /**
     * @param seed      the world seed, for generating terrain where no chunk is known
     * @param dimension the dimension the chunks are from, which decides their height
     * @param maxHeight the height the search and rays stay under, 1 to 384
     */
    public NetherPathfinder(long seed, Dimension dimension, int maxHeight) {
        Objects.requireNonNull(dimension, "dimension");
        if (maxHeight <= 0 || maxHeight > Chunk.HEIGHT) {
            throw new IllegalArgumentException("Invalid max height (must be between 0 and 384)");
        }
        this.seed = seed;
        this.dimension = dimension;
        this.maxHeight = maxHeight;
        this.generator = ChunkGeneratorHell.fromSeed(seed);
    }

    public long getSeed() {
        return this.seed;
    }

    public Dimension getDimension() {
        return this.dimension;
    }

    public int getMaxHeight() {
        return this.maxHeight;
    }

    @Override
    public void close() {
        cancel();
        this.chunks.clear();
    }

    /**
     * The table's key for chunk (x, z). The pair packed into a long would do, but the table hashes a
     * Long to its upper half xor its lower half, x ^ z, which over the chunks around a player takes
     * a few dozen values and turns the table's bins into trees that every lookup then walks; so the
     * packed pair is multiplied by an odd constant, a bijection that spreads every bit of both
     * halves over the upper one. The key is not decoded anywhere: an entry knows its own position.
     */
    static long key(int x, int z) {
        return (((long) x << 32) | (z & 0xFFFFFFFFL)) * 0x9E3779B97F4A7C15L;
    }

    private static boolean inBounds(int y) {
        return y >= 0 && y < Chunk.HEIGHT;
    }


    // ---- the chunk table ----

    /** Inserts a new, empty chunk from the game at (x, z), replacing any chunk there, and returns it to be filled. */
    public Chunk allocateAndInsertChunk(int x, int z) {
        final Chunk chunk = new Chunk();
        this.chunks.put(key(x, z), new Entry(true, chunk, x, z));
        return chunk;
    }

    /** The chunk at (x, z), or the shared all-solid or all-air chunk if there is none. Do not write to the shared ones. */
    public Chunk getChunkOrDefault(int x, int z, boolean solid) {
        final Entry e = this.chunks.get(key(x, z));
        return e != null ? e.chunk : (solid ? Chunk.SOLID : Chunk.AIR);
    }

    /** The chunk at (x, z), or null. */
    public Chunk getChunk(int x, int z) {
        final Entry e = this.chunks.get(key(x, z));
        return e != null ? e.chunk : null;
    }

    public boolean hasChunkFromCaller(int x, int z) {
        final Entry e = this.chunks.get(key(x, z));
        return e != null && e.fromCaller;
    }

    /** Whether the table holds chunk (x, z), whichever way it got there. */
    boolean hasChunk(int x, int z) {
        return this.chunks.containsKey(key(x, z));
    }

    /**
     * Forgets every chunk more than maxDistanceBlocks (in whole chunks) from (chunkX, chunkZ).
     */
    public void cullFarChunks(int chunkX, int chunkZ, int maxDistanceBlocks) {
        final long distChunks = maxDistanceBlocks / 16;
        final long distSq = distChunks * distChunks;
        this.chunks.values().removeIf(entry -> {
            final long dx = entry.x - chunkX;
            final long dz = entry.z - chunkZ;
            return dx * dx + dz * dz > distSq;
        });
    }

    /** How many chunks the table holds. */
    public int chunkCount() {
        return this.chunks.size();
    }

    // ---- searching ----

    /**
     * A path from (x1, y1, z1) towards (x2, y2, z2), or null if none was found in time or the
     * search was cancelled. The segment is finished if it reached the goal.
     *
     * @param atLeastX4               do not squeeze through cubes smaller than 4 blocks
     * @param refine                  drop points that are visible from an earlier one
     * @param failTimeoutInMillis     give up after this long with nothing; 0 for 30 seconds
     * @param defaultAirElseGenerate  treat unknown chunks as air, instead of generating them from the seed
     * @param fakeChunkCost           the cost of a step through a chunk that was not given by the game, against 1 for one that was
     */
    public PathSegment pathFind(int x1, int y1, int z1, int x2, int y2, int z2, boolean atLeastX4, boolean refine, int failTimeoutInMillis, boolean defaultAirElseGenerate, double fakeChunkCost) {
        return this.pathFind(x1, y1, z1, x2, y2, z2, atLeastX4, refine, failTimeoutInMillis, defaultAirElseGenerate, fakeChunkCost, null);
    }

    /**
     * WP-43: come sopra; con {@code from} (i piedi del giocatore, nel blocco (x1, y1, z1), nelle coordinate del
     * pathfinder) il cubo di partenza è quello di {@link PathFinder#findStart}: il cubo libero vicino che l'hitbox
     * raggiunge, non il primo di findAir, che può stare dietro un muro. Senza, come la libreria nativa.
     */
    public PathSegment pathFind(int x1, int y1, int z1, int x2, int y2, int z2, boolean atLeastX4, boolean refine, int failTimeoutInMillis, boolean defaultAirElseGenerate, double fakeChunkCost, Vec3 from) {
        return this.pathFind(x1, y1, z1, x2, y2, z2, atLeastX4 ? Cubes.X4 : Cubes.X2, false, refine, failTimeoutInMillis, defaultAirElseGenerate, fakeChunkCost, from).segment();
    }

    /**
     * WP-156: come {@link #pathFind} con i cubi da 2, ma solo dove passa il giocatore in piedi
     * ({@code PathFinder.hasHeadroom}): per i passaggi stretti che il pilota sceglie da solo.
     */
    public PathSegment pathFindTight(int x1, int y1, int z1, int x2, int y2, int z2, boolean refine, int failTimeoutInMillis, boolean defaultAirElseGenerate, double fakeChunkCost, Vec3 from) {
        return this.pathFind(x1, y1, z1, x2, y2, z2, Cubes.X2_STANDING, false, refine, failTimeoutInMillis, defaultAirElseGenerate, fakeChunkCost, from).segment();
    }

    /** I cubi più piccoli in cui passa una ricerca. */
    private enum Cubes {
        X4,
        X2,
        /** Da 2, con l'altezza per il giocatore in piedi. */
        X2_STANDING
    }

    /**
     * WP-156: il risultato di {@link #pathFindOrTight}.
     *
     * @param segment    il segmento, {@code null} se non c'è
     * @param tightTried si sono provati anche i cubi da 2 blocchi
     */
    public record Search(PathSegment segment, boolean tightTried) {
    }

    /**
     * WP-156: come {@link #pathFind} con {@code atLeastX4}, ma se i cubi da 4 blocchi raggiungibili finiscono senza un
     * pezzo valido (niente, o solo un ripiego) il giocatore è in una tasca da cui così non si esce, e si cerca subito
     * anche con quelli da 2 ({@link #pathFindTight}). Vince la seconda ricerca se trova di meglio: un pezzo vero, o un ripiego più vicino alla
     * meta. Una ricerca fermata dal tempo non è esaurita e resta com'è. Un {@link #cancel} ferma tutte e due.
     */
    public Search pathFindOrTight(int x1, int y1, int z1, int x2, int y2, int z2, boolean refine, int failTimeoutInMillis, boolean defaultAirElseGenerate, double fakeChunkCost, Vec3 from) {
        return this.pathFind(x1, y1, z1, x2, y2, z2, Cubes.X4, true, refine, failTimeoutInMillis, defaultAirElseGenerate, fakeChunkCost, from);
    }

    private Search pathFind(int x1, int y1, int z1, int x2, int y2, int z2, Cubes cubes, boolean tightIfExhausted, boolean refine, int failTimeoutInMillis, boolean defaultAirElseGenerate, double fakeChunkCost, Vec3 from) {
        if (!inBounds(y1) || !inBounds(y2)) {
            throw new IllegalArgumentException("Invalid y1 or y2");
        }
        // The flag is cleared when the search ends, not when one starts. Clearing it here would
        // drop a cancel that arrived while this call was still queued behind the lock -- which is
        // exactly the cancel that destroy() sends -- and that search would then run to its full
        // timeout holding the lock. Clearing on the way out instead means a cancellation is
        // honoured by the search it was aimed at and never leaks into the search after it.
        try {
            final PathFinder.Result first = this.search(x1, y1, z1, x2, y2, z2, cubes, failTimeoutInMillis, defaultAirElseGenerate, fakeChunkCost, from);
            PathFinder.Path path = first.path();
            boolean tight = false;
            final boolean trapped = tightIfExhausted && first.exhausted() && (path == null || path.fallback);
            if (trapped) {
                final PathFinder.Path other = this.search(x1, y1, z1, x2, y2, z2, Cubes.X2_STANDING, failTimeoutInMillis, defaultAirElseGenerate, fakeChunkCost, from).path();
                if (this.isCancelled()) {
                    return new Search(null, true);
                }
                if (other != null && (path == null || !other.fallback || distSqr(other, x2, y2, z2) < distSqr(path, x2, y2, z2))) {
                    path = other;
                    tight = true;
                }
            }
            if (path == null) {
                return new Search(null, trapped);
            }
            return new Search(new PathSegment(path.type == PathFinder.Path.Type.FINISHED, refine ? Raytracer.refine(this, path.blocks) : path.blocks, path.fallback, tight), trapped);
        } finally {
            this.cancelFlag.set(false);
        }
    }

    private PathFinder.Result search(int x1, int y1, int z1, int x2, int y2, int z2, Cubes cubes, int failTimeoutInMillis, boolean defaultAirElseGenerate, double fakeChunkCost, Vec3 from) {
        final Size size = cubes == Cubes.X4 ? Size.X4 : Size.X2;
        final NodePos start = from != null
                ? PathFinder.findStart(this, size, x1, y1, z1, from.x, from.y, from.z, defaultAirElseGenerate)
                : PathFinder.findAir(this, size, x1, y1, z1, defaultAirElseGenerate);
        final NodePos goal = PathFinder.findAir(this, size, x2, y2, z2, defaultAirElseGenerate);
        return PathFinder.search(this, start, goal, cubes == Cubes.X4, cubes == Cubes.X2_STANDING, failTimeoutInMillis, defaultAirElseGenerate, fakeChunkCost);
    }

    private static double distSqr(PathFinder.Path path, int x, int y, int z) {
        return path.getEndPos().distToLowCornerSqr(x, y, z);
    }

    /** Asks a running search to stop. Returns whether it had already been asked. */
    public boolean cancel() {
        return this.cancelFlag.getAndSet(true);
    }

    boolean isCancelled() {
        return this.cancelFlag.get();
    }

    boolean clearCancelled() {
        return this.cancelFlag.getAndSet(false);
    }

    // ---- for the search and the rays ----

    Entry getChunkOrAir(int cx, int cz) {
        final Entry e = this.chunks.get(key(cx, cz));
        return e != null ? e : AIR_ENTRY;
    }

    Chunk getRealChunkOrDefault(int cx, int cz, boolean solid) {
        final Entry e = this.chunks.get(key(cx, cz));
        if (e == null || !e.fromCaller) {
            return solid ? Chunk.SOLID : Chunk.AIR;
        }
        return e.chunk;
    }

    /** The chunk at (cx, cz), generated from the seed and inserted if there is none. */
    Chunk getOrGenChunk(int cx, int cz) {
        final long key = key(cx, cz);
        final Entry e = this.chunks.get(key);
        if (e != null) {
            return e.chunk;
        }
        final Chunk chunk = this.generator.generateChunk(cx, cz);
        final Entry previous = this.chunks.putIfAbsent(key, new Entry(false, chunk, cx, cz));
        // someone else generated this chunk while we were generating it
        return previous != null ? previous.chunk : chunk;
    }

    Chunk getRealChunkFromCacheOrFakeChunkMaybeGen(int cx, int cz, CacheMiss fakeChunkMode) {
        if (fakeChunkMode == CacheMiss.GENERATE) {
            return getOrGenChunk(cx, cz);
        }
        return getRealChunkOrDefault(cx, cz, fakeChunkMode == CacheMiss.SOLID);
    }
}
