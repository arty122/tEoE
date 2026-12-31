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
 * Modificato per tEoE Map (2026): package rinominato; costruttore senza Level (impostazioni da ElytraSettings,
 * dimensione, minY e altezza passati da chi lo crea) e senza cache delle regioni; nessun volo sopra il tetto (altezza
 * massima 128 nel Nether); thread degli executor con un nome; block update come BlockChanges; conversione delle
 * sezioni spostata in SectionPacker; partenza dai piedi del giocatore (WP-43); coordinate dei chunk da
 * com.teoe.map.compat (WP-55, Minecraft 26.x); modo della ricerca, ripiego e
 * passaggi stretti quando la ricerca normale si esaurisce (WP-156).
 */

package com.teoe.map.elytra;

import com.teoe.map.compat.Chunks;
import com.teoe.map.elytra.pathfinder.Chunk;
import com.teoe.map.elytra.pathfinder.NetherPathfinder;
import com.teoe.map.elytra.pathfinder.PathSegment;
import com.teoe.map.elytra.pathfinder.Raytracer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.phys.Vec3;

import java.lang.ref.SoftReference;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;

/**
 * @author Brady
 */
public final class NetherPathfinderContext implements IElytraPathFinder {

    /** Thread delle scritture: impacchettamento, block update, culling, ricerche che generano terreno. */
    public static final String WRITE_THREAD_NAME = "teoe-map-elytra-write";
    /** Thread delle ricerche che non cambiano i chunk. */
    public static final String READ_THREAD_NAME = "teoe-map-elytra-read";
    /** Il tetto del Nether: senza il volo sopra il tetto il pathfinder non guarda più in alto. */
    public static final int NETHER_ROOF_HEIGHT = 128;

    // Chunk is not synchronized, and this lock is what keeps its writers and readers apart. Packing
    // fills a chunk after the table already holds it and a block update changes one that a search
    // may be reading, so both take the write lock, as culling and a search that generates terrain
    // do; every other search, and ElytraBehavior's tick and solver, take the read lock, which also
    // makes the last write visible to them. The table itself is concurrent: a chunk generated or read
    // from a region file goes in complete, and a culled one stays valid for whoever still holds it.
    // The one ray cast without the lock is the landing check in ElytraBehavior.setPath, on the game
    // thread, which can see a chunk that is being written and so a stale block, but nothing worse.
    public final ReentrantReadWriteLock rwl = new ReentrantReadWriteLock();
    public final ReentrantReadWriteLock.ReadLock readLock = rwl.readLock();
    public final ReentrantReadWriteLock.WriteLock writeLock = rwl.writeLock();
    private final int maxHeight;

    // Visible for access in BlockStateOctreeInterface
    final NetherPathfinder context;
    private final ElytraSettings settings;
    // write locked operations
    private final ExecutorService writeExecutor = Executors.newSingleThreadExecutor(r -> daemon(r, WRITE_THREAD_NAME));
    // operations that don't make changes to the chunk cache. could use multiple threads but i'm not sure if it would cause problems.
    private final ExecutorService readExecutor = Executors.newSingleThreadExecutor(r -> daemon(r, READ_THREAD_NAME));
    private final NetherPathfinder.Dimension dimension;
    final int minY;
    private final BlockStateOctreeInterface boi;

    /**
     * @param settings        impostazioni fisse per tutta la vita del contesto
     * @param dimension       la dimensione del level
     * @param minY            {@code dimensionType().minY()} del level
     * @param dimensionHeight {@code dimensionType().height()} del level
     */
    public NetherPathfinderContext(ElytraSettings settings, NetherPathfinder.Dimension dimension, int minY,
                                   int dimensionHeight) {
        this.dimension = dimension;
        this.minY = minY;
        int height = Math.min(dimensionHeight, 384);
        if (dimension == NetherPathfinder.Dimension.NETHER) height = Math.min(height, NETHER_ROOF_HEIGHT);
        this.maxHeight = height;
        this.context = new NetherPathfinder(settings.netherSeed(), dimension, height);
        this.settings = settings;
        this.boi = new BlockStateOctreeInterface(this);
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    public boolean hasChunk(ChunkPos pos) {
        return this.hasChunk(Chunks.x(pos), Chunks.z(pos));
    }

    /** Come {@link #hasChunk(ChunkPos)}, senza {@code ChunkPos} (che nei test JUnit richiederebbe i registri). */
    public boolean hasChunk(int chunkX, int chunkZ) {
        return this.context.hasChunkFromCaller(chunkX, chunkZ);
    }

    public void queueCacheCulling(int chunkX, int chunkZ, int maxDistanceBlocks) {
        this.writeExecutor.execute(() -> {
            writeLock.lock();
            try {
                this.boi.chunk = null;
                this.context.cullFarChunks(chunkX, chunkZ, maxDistanceBlocks);
            } finally {
                writeLock.unlock();
            }
        });
    }

    public void queueForPacking(final LevelChunk chunkIn) {
        final SoftReference<LevelChunk> ref = new SoftReference<>(chunkIn);
        this.writeExecutor.execute(() -> {
            // TODO: Prioritize packing recent chunks and/or ones that the path goes through,
            //       and prune the oldest chunks per chunkPackerQueueMaxSize
            final LevelChunk chunk = ref.get();
            if (chunk != null) {
                writeLock.lock();
                try {
                    // we might replace this chunk
                    this.boi.chunk = null;
                    final Chunk packed = this.context.allocateAndInsertChunk(Chunks.x(chunk.getPos()), Chunks.z(chunk.getPos()));
                    writeChunkData(chunk, packed);
                } finally {
                    writeLock.unlock();
                }
            }
        });
    }

    /** Per i test: come {@link #queueForPacking}, ma il chunk lo riempie {@code writer} invece di un {@code LevelChunk}. */
    void queuePacked(int chunkX, int chunkZ, Consumer<Chunk> writer) {
        this.writeExecutor.execute(() -> {
            writeLock.lock();
            try {
                this.boi.chunk = null;
                writer.accept(this.context.allocateAndInsertChunk(chunkX, chunkZ));
            } finally {
                writeLock.unlock();
            }
        });
    }

    /** Per i test: si completa quando le scritture accodate prima (impacchettamento, block update, culling) sono finite. */
    CompletableFuture<Void> flushWrites() {
        return CompletableFuture.runAsync(() -> {}, this.writeExecutor);
    }

    public void queueBlockUpdate(BlockChanges changes) {
        this.writeExecutor.execute(() -> {
            // not inserting or deleting from the cache hashmap but it would still be bad for this function to race with itself
            writeLock.lock();
            try {
                final Chunk chunk = this.context.getChunk(changes.chunkX(), changes.chunkZ());
                if (chunk == null) return; // this shouldn't ever happen
                for (BlockChanges.Change change : changes.changes()) {
                    BlockPos pos = change.pos().below(minY);
                    if (pos.getY() < 0 || pos.getY() >= 384) continue;
                    chunk.setBlock(pos.getX() & 15, pos.getY(), pos.getZ() & 15, change.solid());
                }
            } finally {
                writeLock.unlock();
            }
        });
    }

    @Override
    public CompletableFuture<UnpackedSegment> pathFindAsync(final BlockPos src, final BlockPos dst, final Vec3 from, final SearchMode mode) {
        final BlockPos adjustedSrc = src.below(minY);
        final BlockPos adjustedDst = dst.below(minY);
        final Vec3 adjustedFrom = from != null ? from.subtract(0, minY, 0) : null;
        boolean generate = mode.predictTerrain(this.settings) && this.dimension == NetherPathfinder.Dimension.NETHER;
        Lock l = generate ? writeLock : readLock;
        ExecutorService exec = generate ? writeExecutor : readExecutor;
        return CompletableFuture.supplyAsync(() -> {
            l.lock();
            try {
                final int timeoutMs = 10000;
                final boolean airIfUnknown = !generate; // useAirIfChunkNotLoaded
                // TODO: Determine appropriate cost value
                final double fakeChunkCost = 8.0;
                final int x1 = adjustedSrc.getX(), y1 = adjustedSrc.getY(), z1 = adjustedSrc.getZ();
                final int x2 = adjustedDst.getX(), y2 = adjustedDst.getY(), z2 = adjustedDst.getZ();
                final NetherPathfinder.Search search;
                if (mode == SearchMode.TIGHT) {
                    search = new NetherPathfinder.Search(this.context.pathFindTight(x1, y1, z1, x2, y2, z2,
                            false, timeoutMs, airIfUnknown, fakeChunkCost, adjustedFrom), false);
                } else if (mode == SearchMode.NORMAL && mode.atLeastX4(this.settings)) {
                    // WP-156: una tasca da cui coi cubi da 4 non si esce non deve fermare nessuna ricerca
                    search = this.context.pathFindOrTight(x1, y1, z1, x2, y2, z2,
                            false, timeoutMs, airIfUnknown, fakeChunkCost, adjustedFrom);
                } else {
                    search = new NetherPathfinder.Search(this.context.pathFind(x1, y1, z1, x2, y2, z2,
                            mode.atLeastX4(this.settings), // atleastX4
                            false, // refine
                            timeoutMs, airIfUnknown, fakeChunkCost,
                            adjustedFrom // WP-43
                    ), false);
                }
                final List<SearchMode> tried = search.tightTried() ? List.of(mode, SearchMode.TIGHT) : List.of(mode);
                if (search.segment() == null) {
                    throw new PathCalculationException("Path calculation failed", tried);
                }

                return UnpackedSegment.from(search.segment(), minY, mode, tried);
            } finally {
                l.unlock();
            }
        }, exec);
    }

    /**
     * Performs a raytrace from the given start position to the given end position, returning {@code true} if there is
     * visibility between the two points.
     *
     * @param startX The start X coordinate
     * @param startY The start Y coordinate
     * @param startZ The start Z coordinate
     * @param endX   The end X coordinate
     * @param endY   The end Y coordinate
     * @param endZ   The end Z coordinate
     * @return {@code true} if there is visibility between the points
     */
    public boolean raytrace(final double startX, final double startY, final double startZ,
                            final double endX, final double endY, final double endZ) {
        return Raytracer.raytrace(this.context, startX, startY - this.minY, startZ, endX, endY - this.minY, endZ, NetherPathfinder.CacheMiss.SOLID) == null;
    }

    /**
     * Performs a raytrace from the given start position to the given end position, returning {@code true} if there is
     * visibility between the two points.
     *
     * @param start The starting point
     * @param end   The ending point
     * @return {@code true} if there is visibility between the points
     */
    public boolean raytrace(final Vec3 start, final Vec3 end) {
        return raytrace(start.x, start.y, start.z, end.x, end.y, end.z);
    }

    public boolean raytrace(final int count, final double[] src, final double[] dst, final int visibility) {
        if (src.length != count * 3 || dst.length != count * 3) {
            throw new IllegalArgumentException("Bad array lengths");
        }

        for(int i = 1; i < src.length; i+= 3) {
            src[i] -= this.minY;
            dst[i] -= this.minY;
        }

        switch (visibility) {
            case Visibility.ALL:
                for (int i = 0; i < count; i++) {
                    if (!clear(src, dst, i)) {
                        return false;
                    }
                }
                return true;
            case Visibility.NONE:
                for (int i = 0; i < count; i++) {
                    if (clear(src, dst, i)) {
                        return false;
                    }
                }
                return true;
            case Visibility.ANY:
                for (int i = 0; i < count; i++) {
                    if (clear(src, dst, i)) {
                        return true;
                    }
                }
                return false;
            default:
                throw new IllegalArgumentException("lol");
        }
    }

    /** Whether ray i of a batch already in the pathfinder's y range reaches its end. */
    private boolean clear(double[] src, double[] dst, int i) {
        final int o = i * 3;
        return Raytracer.raytrace(this.context, src[o], src[o + 1], src[o + 2], dst[o], dst[o + 1], dst[o + 2], NetherPathfinder.CacheMiss.SOLID) == null;
    }

    public void raytrace(final int count, final double[] src, final double[] dst, final boolean[] hitsOut, final double[] hitPosOut) {
        if (src.length != count * 3 || dst.length != count * 3) {
            throw new IllegalArgumentException("Bad array lengths");
        }

        for(int i = 1; i < src.length; i+= 3) {
            src[i] -= this.minY;
            dst[i] -= this.minY;
        }

        for (int i = 0; i < count; i++) {
            final int o = i * 3;
            final Vec3 hit = Raytracer.raytrace(this.context, src[o], src[o + 1], src[o + 2], dst[o], dst[o + 1], dst[o + 2], NetherPathfinder.CacheMiss.SOLID);
            hitsOut[i] = hit != null;
            if (hit != null && hitPosOut != null) {
                hitPosOut[o] = hit.x;
                hitPosOut[o + 1] = hit.y;
                hitPosOut[o + 2] = hit.z;
            }
        }
    }

    public boolean passable(int x, int y, int z) {
        return !this.boi.get0(x, y, z);
    }

    public void cancel() {
        this.context.cancel();
    }

    public void destroy() {
        this.cancel();
        // Ignore anything that was queued up, just shutdown the executor
        this.readExecutor.shutdownNow();
        this.writeExecutor.shutdownNow();

        try {
            while (!this.readExecutor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)) {}
            while (!this.writeExecutor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)) {}
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        this.context.close();
    }

    /** Le impostazioni con cui è nato il contesto. */
    public ElytraSettings getSettings() {
        return this.settings;
    }

    public long getSeed() {
        return this.settings.netherSeed();
    }

    public void acquireReadLock() {
        this.readLock.lock();
    }

    public boolean tryAcquireReadLock() {
        return this.readLock.tryLock();
    }

    public void releaseReadLock() {
        this.readLock.unlock();
    }

    public int getMaxHeight() {
        return this.maxHeight;
    }

    private static void writeChunkData(LevelChunk chunk, Chunk packed) {
        try {
            LevelChunkSection[] chunkInternalStorageArray = chunk.getSections();
            final int maxSections = Math.min(chunkInternalStorageArray.length, 24); // pathfinder support stops at 384/16 sections
            for (int y0 = 0; y0 < maxSections; y0++) {
                final LevelChunkSection extendedblockstorage = chunkInternalStorageArray[y0];
                if (extendedblockstorage == null || extendedblockstorage.hasOnlyAir()) {
                    continue;
                }
                // palette e storage dal record Data (access widener del WP-11)
                final PalettedContainer.Data<BlockState> data = extendedblockstorage.getStates().data;
                final Palette<BlockState> palette = data.palette();
                final BitStorage array = data.storage();
                if (array == null) continue;
                // Mushrooms spawn on the roof and writing them as solid will cause pages to be unnecessarily allocated.
                // idFor can't be used because it may update the palette
                final byte[] kinds = new byte[palette.getSize()];
                for (int i = 0; i < kinds.length; i++) {
                    kinds[i] = kindOf(palette.valueFor(i));
                }
                SectionPacker.pack(packed, y0, kinds, array.getRaw(), array.getBits(), array.getSize());
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** Il tipo di una voce della palette per {@link SectionPacker}. */
    static byte kindOf(BlockState bs) {
        if (bs == Blocks.AIR.defaultBlockState() || bs == Blocks.CAVE_AIR.defaultBlockState()) {
            return SectionPacker.AIR;
        }
        if (bs == Blocks.RED_MUSHROOM.defaultBlockState() || bs == Blocks.BROWN_MUSHROOM.defaultBlockState()) {
            return SectionPacker.IGNORED;
        }
        return SectionPacker.SOLID;
    }

    public static final class Visibility {
        public static final int ALL = 0;
        public static final int NONE = 1;
        public static final int ANY = 2;
        private Visibility() {}
    }
}
