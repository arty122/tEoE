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
 * tolta la lettura della cache delle regioni di Baritone (BaritoneRegion); WP-43: findStart; WP-156: ripiego sul nodo
 * visitato più vicino alla meta quando il pezzo migliore è alla partenza, ricerca esaurita distinta da quella a tempo.
 */

package com.teoe.map.elytra.pathfinder;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ForkJoinTask;

/**
 * A* over cubes of the chunk octrees, as the native PathFinder.cpp had it. A node is a cube of 2
 * to 16 blocks that is all air; a step to a neighbour grows the neighbour to the largest empty
 * cube it sits in, or shrinks it into the four smaller cubes on the shared face until they are
 * empty or too small.
 */
final class PathFinder {

    static final double MIN_DIST_PATH = 5; // might want to increase this
    private static final double MIN_IMPROVEMENT = 0.01;
    /**
     * WP-156: dopo tanti millisecondi una ricerca senza un pezzo migliore si ferma, se ha un ripiego valido; senza
     * ripiego va avanti fino a {@code timeoutMs}. Tarato sul caso dello stallo del 2026-12-31 (WP-156, <i>Esito</i>).
     */
    static final long FALLBACK_TIMEOUT = 2000;
    // The native PathFinder.cpp's order rather than Direction.values(), so the search expands
    // neighbours as it always has.
    private static final Direction[] ALL_FACES = {Direction.UP, Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

    static final class Path {
        enum Type {
            SEGMENT,
            FINISHED
        }

        final Type type;
        final BlockPos start;
        final BlockPos goal; // where the path wants to go, not necessarily where it ends
        final List<BlockPos> blocks;
        /** WP-156: il pezzo arriva al nodo visitato più vicino alla meta, non a quello di costo combinato minore. */
        final boolean fallback;

        Path(Type type, BlockPos start, BlockPos goal, List<BlockPos> blocks) {
            this(type, start, goal, blocks, false);
        }

        Path(Type type, BlockPos start, BlockPos goal, List<BlockPos> blocks, boolean fallback) {
            this.type = type;
            this.start = start;
            this.goal = goal;
            this.blocks = blocks;
            this.fallback = fallback;
        }

        BlockPos getEndPos() {
            // this should basically never be empty
            return !this.blocks.isEmpty() ? this.blocks.get(this.blocks.size() - 1) : this.start;
        }
    }

    /**
     * WP-156: il risultato di una ricerca. {@code exhausted}: i cubi raggiungibili sono finiti, quindi con cubi della
     * stessa misura altro tempo non servirebbe; falso se si è fermata per il tempo, per i chunk sconosciuti o annullata.
     */
    record Result(Path path, boolean exhausted) {
    }

    private PathFinder() {}

    private static PathNode getNodeAtPosition(Map<NodePos, PathNode> map, NodePos pos, BlockPos goal) {
        PathNode node = map.get(pos);
        if (node == null) {
            node = new PathNode(pos, goal);
            map.put(pos, node);
        }
        return node;
    }

    private static Path createPath(PathNode end, BlockPos startPos, BlockPos goal, Path.Type type, boolean fallback) {
        final List<BlockPos> blocks = new ArrayList<>();
        for (PathNode current = end; current != null; current = current.previous) {
            blocks.add(current.pos.absolutePosCenter());
        }
        Collections.reverse(blocks);
        return new Path(type, startPos, goal, blocks, fallback);
    }

    static boolean isInBounds(int worldHeight, int y) {
        return y >= 0 && y < worldHeight;
    }

    private static boolean closeToGoal(NodePos node, BlockPos goal) {
        return node.centerDistSqr(goal) <= 16 * 16;
    }

    private static boolean inGoal(NodePos node, BlockPos goal) {
        if (!closeToGoal(node, goal)) return false;
        final int x = node.minX(), y = node.minY(), z = node.minZ();
        final int w = node.size.width();
        return goal.getX() >= x && goal.getX() <= x + w &&
                goal.getY() >= y && goal.getY() <= y + w &&
                goal.getZ() >= z && goal.getZ() <= z + w;
    }

    private static boolean leavesStart(PathNode end, BlockPos startPos) {
        return end.pos.centerDistSqr(startPos) > MIN_DIST_PATH * MIN_DIST_PATH;
    }

    /**
     * WP-156: {@code closest} è il ripiego, usato solo se {@code end} (il costo combinato minore) è rimasto alla
     * partenza: nei chunk previsti un passo costa più di quanto avvicina, quindi una ricerca arrivata quasi alla meta
     * può avere ancora la partenza come nodo migliore. {@code closest} è la partenza se nessun nodo visitato è più
     * vicino alla meta.
     */
    private static Path bestPathSoFar(PathNode end, PathNode closest, BlockPos startPos, BlockPos goal) {
        if (leavesStart(end, startPos)) {
            return createPath(end, startPos, goal, Path.Type.SEGMENT, false);
        }
        if (leavesStart(closest, startPos)) {
            return createPath(closest, startPos, goal, Path.Type.SEGMENT, true);
        }
        // the path took too long and got nowhere
        return null;
    }

    // ---- neighbour expansion ----

    private interface Callback {
        void accept(NodePos neighbor, Chunk chunk, boolean fromCaller);
    }

    /**
     * Called inside a big neighbour cube whose lowest corner is (x, y, z); iterates the 4 sub cubes
     * that are adjacent to the original cube: the corner of the layer that touches it, one step
     * along each of the layer's two axes, and both. The face is relative to the original cube, the
     * size is the sub cubes'.
     */
    private static void forEachSubCube(Chunk chunk, boolean fromCaller, int x, int y, int z, Direction face, Size sz, Size minSize, Callback callback) {
        final int w = sz.width();
        int ax = 0, ay = 0, az = 0, bx = 0, by = 0, bz = 0;
        switch (face) {
            case UP:
                ax = w; bz = w;
                break;
            case DOWN:
                y += w; ax = w; bz = w;
                break;
            case NORTH:
                z += w; ax = w; by = w;
                break;
            case SOUTH:
                ax = w; by = w;
                break;
            case EAST:
                az = w; by = w;
                break;
            default: // WEST
                x += w; az = w; by = w;
                break;
        }
        forEachNeighborInCube(chunk, fromCaller, new NodePos(sz, x, y, z), face, sz, false, minSize, callback);
        forEachNeighborInCube(chunk, fromCaller, new NodePos(sz, x + ax, y + ay, z + az), face, sz, false, minSize, callback);
        forEachNeighborInCube(chunk, fromCaller, new NodePos(sz, x + bx, y + by, z + bz), face, sz, false, minSize, callback);
        forEachNeighborInCube(chunk, fromCaller, new NodePos(sz, x + ax + bx, y + ay + by, z + az + bz), face, sz, false, minSize, callback);
    }

    private static void forEachNeighborInCube(Chunk chunk, boolean fromCaller, NodePos neighborNode, Direction face, Size size, boolean sizeChange, Size minSize, Callback callback) {
        if (sizeChange) {
            callback.accept(neighborNode, chunk, fromCaller);
            return;
        }
        final int x = neighborNode.minX(), y = neighborNode.minY(), z = neighborNode.minZ();
        if (chunk.isEmpty(size, x & 15, y, z & 15)) {
            callback.accept(neighborNode, chunk, fromCaller);
            return;
        }
        if (size != Size.X1) {
            final Size nextSize = size.smaller();
            // Don't shrink cubes to X1 because they suck and make the path try to squeeze through small areas
            if (nextSize.ordinal() < minSize.ordinal()) return;
            forEachSubCube(chunk, fromCaller, x, y, z, face, nextSize, minSize, callback);
        }
    }

    /** Grows the neighbour to the largest empty cube it is in, then iterates what is on the face. */
    private static void growThenIterate(Chunk chunk, boolean fromCaller, NodePos pos, Direction face, Size minSize, Callback callback) {
        final Size originalSize = pos.size;
        final int x = pos.minX(), y = pos.minY(), z = pos.minZ();
        for (Size s = originalSize; ; s = s.larger()) {
            if (s == Size.X16 || !chunk.isEmpty(s.larger(), x & 15, y, z & 15)) {
                forEachNeighborInCube(chunk, fromCaller, new NodePos(s, x, y, z), face, s, originalSize != s, minSize, callback);
                return;
            }
        }
    }

    // ---- the search ----

    /**
     * WP-156: sopra il cubo da 2 c'è un altro strato d'aria. I nodi sono i centri dei cubi, quindi con i piedi sul nodo
     * di un cubo da 2 sotto un soffitto resta un blocco solo, e il giocatore in piedi dei voli {@code PACKET} (1,8) non
     * passa: il volo restava fermo davanti e {@code PathObstacles} ricalcolava lo stesso percorso a ogni tick.
     */
    private static boolean hasHeadroom(Chunk chunk, NodePos pos) {
        final int x = pos.minX() & 15, y = pos.minY() + 2, z = pos.minZ() & 15;
        return y < Chunk.HEIGHT && !chunk.isSolid(x, y, z) && !chunk.isSolid(x + 1, y, z)
                && !chunk.isSolid(x, y, z + 1) && !chunk.isSolid(x + 1, y, z + 1);
    }

    private static final class Search implements Callback {
        final Map<NodePos, PathNode> map = new HashMap<>();
        final BinaryHeapOpenSet openSet = new BinaryHeapOpenSet();
        final BlockPos goalCenter;
        final BlockPos startCenter;
        final double fakeChunkCost;
        final boolean headroom;
        PathNode currentNode;
        PathNode bestSoFar;
        double bestHeuristicSoFar;
        boolean failing = true;

        Search(BlockPos goalCenter, BlockPos startCenter, double fakeChunkCost, boolean headroom) {
            this.goalCenter = goalCenter;
            this.startCenter = startCenter;
            this.fakeChunkCost = fakeChunkCost;
            this.headroom = headroom;
        }

        @Override
        public void accept(NodePos neighborPos, Chunk chunk, boolean fromCaller) {
            if (this.headroom && neighborPos.size == Size.X2 && !hasHeadroom(chunk, neighborPos)) {
                return;
            }
            final PathNode neighborNode = getNodeAtPosition(this.map, neighborPos, this.goalCenter);
            final double cost = fromCaller ? 1 : this.fakeChunkCost;
            final double tentativeCost = this.currentNode.cost + cost;
            if (neighborNode.cost - tentativeCost > MIN_IMPROVEMENT) {
                neighborNode.previous = this.currentNode;
                neighborNode.cost = tentativeCost;
                neighborNode.combinedCost = tentativeCost + neighborNode.estimatedCostToGoal;

                if (neighborNode.isOpen()) {
                    this.openSet.update(neighborNode);
                } else {
                    this.openSet.insert(neighborNode); // dont double count, dont insert into open set if it's already there
                }

                final double heuristic = neighborNode.combinedCost;
                if (this.bestHeuristicSoFar - heuristic > MIN_IMPROVEMENT) {
                    this.bestHeuristicSoFar = heuristic;
                    this.bestSoFar = neighborNode;
                    if (this.failing && neighborPos.centerDistSqr(this.startCenter) > MIN_DIST_PATH * MIN_DIST_PATH) {
                        this.failing = false;
                    }
                }
            }
        }
    }

    /**
     * One segment of a path from start towards goal. Returns a FINISHED path if it reached the
     * goal, a SEGMENT if it ran out of time but got somewhere, and null if it got nowhere or was
     * cancelled. WP-156: "somewhere" is also the visited node closest to the goal, when it is closer
     * than the start ({@link #bestPathSoFar}); with one, the search waits only {@link #FALLBACK_TIMEOUT}.
     */
    static Path findPathSegment(NetherPathfinder ctx, NodePos start, NodePos goal, boolean x4Min, int timeoutMs, boolean airIfFake, double fakeChunkCost) {
        return search(ctx, start, goal, x4Min, false, timeoutMs, airIfFake, fakeChunkCost).path();
    }

    /**
     * {@link #findPathSegment}, che dice anche se la ricerca si è esaurita (WP-156).
     *
     * @param headroom nei cubi da 2 solo se ci passa il giocatore in piedi ({@link #hasHeadroom})
     */
    static Result search(NetherPathfinder ctx, NodePos start, NodePos goal, boolean x4Min, boolean headroom, int timeoutMs, boolean airIfFake, double fakeChunkCost) {
        final NetherPathfinder.CacheMiss fakeChunkMode = airIfFake ? NetherPathfinder.CacheMiss.AIR : NetherPathfinder.CacheMiss.GENERATE;
        final Size minSize = x4Min ? Size.X4 : Size.X2;
        final BlockPos goalCenter = goal.absolutePosCenter();
        final BlockPos startCenter = start.absolutePosCenter();

        final Search s = new Search(goalCenter, startCenter, fakeChunkCost, headroom);
        final LongSet doneFull = new LongOpenHashSet();

        final PathNode startNode = getNodeAtPosition(s.map, start, new BlockPos(goal.minX(), goal.minY(), goal.minZ()));
        startNode.cost = 0;
        startNode.combinedCost = startNode.estimatedCostToGoal;
        s.openSet.insert(startNode);
        ctx.getRealChunkFromCacheOrFakeChunkMaybeGen((start.minX() >> 4), (start.minZ() >> 4), fakeChunkMode);

        s.bestSoFar = startNode;
        s.bestHeuristicSoFar = startNode.estimatedCostToGoal;
        PathNode closest = startNode;
        double closestDistSq = start.centerDistSqr(goalCenter);

        final long startTime = System.currentTimeMillis();
        final long primaryTimeoutTime = startTime + 500L;
        final long timeout = timeoutMs != 0 ? timeoutMs : 30_000L;
        final long failureTimeout = startTime + timeout;
        final long fallbackTimeout = startTime + FALLBACK_TIMEOUT;

        int numNodes = 0;
        int fakeChunkVisits = 0; // if this gets too high we return
        while (!s.openSet.isEmpty()) {
            if ((numNodes & 63) == 0) { // only look at the clock once every 64 nodes
                final long now = System.currentTimeMillis();
                if (now >= failureTimeout || (!s.failing && now >= primaryTimeoutTime)
                        || (now >= fallbackTimeout && leavesStart(closest, startCenter))) {
                    return new Result(bestPathSoFar(s.bestSoFar, closest, startCenter, goalCenter), false);
                } else if (ctx.isCancelled()) {
                    return new Result(null, false);
                }
            }
            numNodes++;

            final PathNode currentNode = s.openSet.removeLowest();
            s.currentNode = currentNode;
            if (inGoal(currentNode.pos, goalCenter)) {
                return new Result(createPath(currentNode, startCenter, goalCenter, Path.Type.FINISHED, false), false);
            }
            final NodePos pos = currentNode.pos;
            final double distSq = pos.centerDistSqr(goalCenter);
            if (distSq < closestDistSq) {
                closestDistSq = distSq;
                closest = currentNode;
            }
            final Size size = pos.size;
            final int x = pos.minX(), y = pos.minY(), z = pos.minZ();
            final int w = size.width();
            final int cx = (x >> 4);
            final int cz = (z >> 4);
            final NetherPathfinder.Entry currentChunk = ctx.getChunkOrAir(cx, cz);
            if (!currentChunk.fromCaller) {
                fakeChunkVisits++;
            } else {
                fakeChunkVisits = 0;
            }
            if (fakeChunkVisits >= 100 && airIfFake) {
                return new Result(bestPathSoFar(s.bestSoFar, closest, startCenter, goalCenter), false);
            }
            if (!airIfFake && doneFull.add(NetherPathfinder.key(cx, cz))) {
                generateMissingNeighbours(ctx, cx, cz);
            }

            for (Direction face : ALL_FACES) {
                final int nx = x + face.getStepX() * w;
                final int ny = y + face.getStepY() * w;
                final int nz = z + face.getStepZ() * w;
                if (face == Direction.UP || face == Direction.DOWN) {
                    if (!isInBounds(ctx.maxHeight, ny)) continue;
                }
                final int neighborCx = (nx >> 4);
                final int neighborCz = (nz >> 4);
                final NetherPathfinder.Entry entry = neighborCx == cx && neighborCz == cz ? currentChunk : ctx.getChunkOrAir(neighborCx, neighborCz);
                growThenIterate(entry.chunk, entry.fromCaller, new NodePos(size, nx, ny, nz), face, minSize, s);
            }
        }
        return new Result(bestPathSoFar(s.bestSoFar, closest, startCenter, goalCenter), true);
    }

    private static final int[] NEIGHBOUR_OFFSETS = {0, -1, 0, 1, 1, 0, -1, 0}; // north, south, east, west

    /**
     * Generates those of the four chunks around (cx, cz) that the table does not have yet, all at
     * once: the first on this thread and the others on the common pool, as the native library did
     * on its worker threads. A chunk the table has costs one probe. The native library handed all
     * four to its threads whether they existed or not, and its threads were idle workers of its own;
     * a task on the common pool costs more than the probe, and a search over terrain that is all
     * there, which is what a flight over loaded chunks runs, would pay it for every chunk it enters.
     */
    private static void generateMissingNeighbours(NetherPathfinder ctx, int cx, int cz) {
        List<ForkJoinTask<?>> missing = null;
        for (int i = 0; i < NEIGHBOUR_OFFSETS.length; i += 2) {
            final int nx = cx + NEIGHBOUR_OFFSETS[i];
            final int nz = cz + NEIGHBOUR_OFFSETS[i + 1];
            if (ctx.hasChunk(nx, nz)) {
                continue;
            }
            if (missing == null) {
                missing = new ArrayList<>(4);
            }
            missing.add(ForkJoinTask.adapt((Runnable) () -> ctx.getOrGenChunk(nx, nz)));
        }
        if (missing != null) {
            ForkJoinTask.invokeAll(missing); // runs the first here and forks the rest to the pool
        }
    }

    /** Segment after segment until the goal, generating terrain. What the native main.cpp ran. */
    static Path findPathFull(NetherPathfinder ctx, NodePos start, NodePos goal, double fakeChunkCost) {
        if (!isInBounds(ctx.maxHeight, start.absolutePosCenter().getY())) {
            throw new IllegalArgumentException("start is out of bounds");
        }
        final List<Path> segments = new ArrayList<>();
        while (true) {
            final NodePos lastPathEnd;
            if (!segments.isEmpty()) {
                final BlockPos lastEnd = segments.get(segments.size() - 1).getEndPos();
                lastPathEnd = new NodePos(Size.X2, lastEnd.getX(), lastEnd.getY(), lastEnd.getZ());
            } else {
                lastPathEnd = start;
            }
            final Path path = findPathSegment(ctx, lastPathEnd, goal, true, 0, false, fakeChunkCost);
            if (path == null) {
                if (ctx.clearCancelled()) {
                    return null;
                }
                break;
            }
            final BlockPos end = path.getEndPos();
            ctx.cullFarChunks((end.getX() >> 4), (end.getZ() >> 4), 200);
            segments.add(path);
            if (path.type == Path.Type.FINISHED) break;
        }
        if (segments.isEmpty()) {
            return null;
        }
        final List<BlockPos> blocks = new ArrayList<>();
        for (Path segment : segments) {
            blocks.addAll(segment.blocks);
        }
        final Path first = segments.get(0);
        return new Path(segments.get(segments.size() - 1).type, first.start, first.goal, blocks);
    }

    /** The nearest cube of the given size around block (x, y, z) that is all air, searching outwards. */
    static NodePos findAir(NetherPathfinder ctx, Size size, int x, int y, int z, boolean airIfFake) {
        if (!isInBounds(ctx.maxHeight, y)) {
            throw new IllegalArgumentException("position is out of bounds: " + x + ", " + y + ", " + z);
        }
        final NodePos start = new NodePos(size, x, y, z);
        final ArrayDeque<NodePos> queue = new ArrayDeque<>();
        final Set<NodePos> visited = new HashSet<>();
        queue.add(start);
        visited.add(start);
        final int w = size.width();
        while (!queue.isEmpty()) {
            final NodePos node = queue.poll();
            final int nx = node.minX(), ny = node.minY(), nz = node.minZ();
            if (isInBounds(ctx.maxHeight, ny)) {
                final Chunk chunk = airIfFake
                        ? ctx.getChunkOrAir((nx >> 4), (nz >> 4)).chunk
                        : ctx.getOrGenChunk((nx >> 4), (nz >> 4));
                if (chunk.isEmpty(size, nx & 15, ny, nz & 15)) {
                    return node;
                }
                push(queue, visited, new NodePos(size, nx - w, ny, nz)); // west
                push(queue, visited, new NodePos(size, nx + w, ny, nz)); // east
                push(queue, visited, new NodePos(size, nx, ny, nz - w)); // north
                push(queue, visited, new NodePos(size, nx, ny, nz + w)); // south
                push(queue, visited, new NodePos(size, nx, ny + w, nz)); // above
                push(queue, visited, new NodePos(size, nx, ny - w, nz)); // below
            }
        }
        // shouldn't be possible to exit the while loop
        throw new IllegalStateException("no air anywhere around " + x + ", " + y + ", " + z);
    }

    private static void push(ArrayDeque<NodePos> queue, Set<NodePos> visited, NodePos pos) {
        if (visited.add(pos)) queue.add(pos);
    }

    // ---- WP-43: partenza dal giocatore ----

    /** Metà del lato e altezza dell'hitbox in planata (posa {@code FALL_FLYING}, 0,6 × 0,6 × 0,6, piedi sul punto). */
    static final double START_HALF_WIDTH = 0.3;
    static final double START_HEIGHT = 0.6;
    /** Fin dove (passi di un cubo, come la ricerca di findAir) si cerca un cubo libero che il giocatore raggiunge. */
    static final int START_SEARCH_STEPS = 2;

    /**
     * WP-43: il cubo da cui parte una ricerca chiesta per un giocatore con i piedi in (fx, fy, fz), nel blocco
     * (x, y, z). Se il cubo del blocco è tutto aria è quello, come in findAir. Altrimenti findAir prende il primo cubo
     * libero nell'ordine fisso ovest, est, nord, sud, sopra, sotto, anche se sta dietro un muro: il percorso partiva
     * dall'altra parte, il volo con la velocità impostata non vedeva nessun nodo e restava fermo in aria, e ogni
     * ricalcolo ripartiva dallo stesso cubo (dump dell'operatore del 2026-10-23). Qui, tra i cubi tutti aria entro
     * {@link #START_SEARCH_STEPS} passi, vince il più vicino ai piedi fra quelli che l'hitbox in planata raggiunge in
     * linea retta (raggio dei piedi e 8 angoli, chunk non arrivati dal gioco solidi come per i raggi del volo); se
     * nessuno è raggiungibile resta findAir.
     */
    static NodePos findStart(NetherPathfinder ctx, Size size, int x, int y, int z, double fx, double fy, double fz, boolean airIfFake) {
        final NodePos own = new NodePos(size, x, y, z);
        if (isAir(ctx, own, airIfFake)) {
            return own;
        }
        final int w = size.width();
        NodePos best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (int dx = -START_SEARCH_STEPS; dx <= START_SEARCH_STEPS; dx++) {
            for (int dy = -START_SEARCH_STEPS; dy <= START_SEARCH_STEPS; dy++) {
                for (int dz = -START_SEARCH_STEPS; dz <= START_SEARCH_STEPS; dz++) {
                    final int steps = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
                    if (steps == 0 || steps > START_SEARCH_STEPS) {
                        continue;
                    }
                    final NodePos node = new NodePos(size, own.minX() + dx * w, own.minY() + dy * w, own.minZ() + dz * w);
                    if (!isAir(ctx, node, airIfFake)) {
                        continue;
                    }
                    final BlockPos c = node.absolutePosCenter();
                    final double ex = c.getX() - fx, ey = c.getY() - fy, ez = c.getZ() - fz;
                    final double distSq = ex * ex + ey * ey + ez * ez;
                    if (distSq < bestDistSq && hitboxReaches(ctx, fx, fy, fz, c.getX(), c.getY(), c.getZ())) {
                        best = node;
                        bestDistSq = distSq;
                    }
                }
            }
        }
        return best != null ? best : findAir(ctx, size, x, y, z, airIfFake);
    }

    /** Il cubo è dentro l'altezza e tutto aria, con i chunk letti come in findAir. */
    private static boolean isAir(NetherPathfinder ctx, NodePos node, boolean airIfFake) {
        final int nx = node.minX(), ny = node.minY(), nz = node.minZ();
        if (!isInBounds(ctx.maxHeight, ny) || !isInBounds(ctx.maxHeight, ny + node.size.width() - 1)) {
            return false;
        }
        final Chunk chunk = airIfFake
                ? ctx.getChunkOrAir((nx >> 4), (nz >> 4)).chunk
                : ctx.getOrGenChunk((nx >> 4), (nz >> 4));
        return chunk.isEmpty(node.size, nx & 15, ny, nz & 15);
    }

    /** L'hitbox in planata con i piedi in (fx, fy, fz) arriva con i piedi in (tx, ty, tz) senza toccare blocchi. */
    static boolean hitboxReaches(NetherPathfinder ctx, double fx, double fy, double fz, double tx, double ty, double tz) {
        if (Raytracer.raytrace(ctx, fx, fy, fz, tx, ty, tz, NetherPathfinder.CacheMiss.SOLID) != null) {
            return false;
        }
        for (int i = 0; i < 8; i++) {
            final double ox = (i & 1) == 0 ? -START_HALF_WIDTH : START_HALF_WIDTH;
            final double oy = (i & 2) == 0 ? 0 : START_HEIGHT;
            final double oz = (i & 4) == 0 ? -START_HALF_WIDTH : START_HALF_WIDTH;
            if (Raytracer.raytrace(ctx, fx + ox, fy + oy, fz + oz, tx + ox, ty + oy, tz + oz, NetherPathfinder.CacheMiss.SOLID) != null) {
                return false;
            }
        }
        return true;
    }
}
