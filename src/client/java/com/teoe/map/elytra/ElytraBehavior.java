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
 * Modificato per tEoE Map (2026): package rinominato; contesto del giocatore, impostazioni, input, rotazioni e
 * inventario di Baritone sostituiti da quelli della mod (FlightSettings, ElytraInput, RotationControl,
 * ElytraInventory); dati del rendering 3D pubblicati come istantanee immutabili (WP-36), niente BuildLimitPathFinder, cache culling (lo fa ElytraWorld) e decollo
 * automatico; BetterBlockPos sostituito da BlockPos; messaggi nel log o tradotti dal pilota; il solver si
 * chiude senza aspettare; modalità di volo VANILLA (WP-37, velocità impostata con VanillaFlight); la decisione di
 * pathfindAroundObstacles spostata in PathObstacles, con il nodo nel muro, l'hitbox e il fermo in aria (WP-38);
 * percorsi dal giocatore con i suoi piedi, per il cubo di partenza (WP-43); raggi dell'hitbox da una griglia sulla
 * superficie e altezza dell'hitbox della modalità nel volo con la velocità impostata e negli ostacoli (WP-48); click
 * dell'inventario e centro del blocco uguali su Minecraft 1.21.11, 26.1 e 26.2 (WP-55, com.teoe.map.compat); segmento
 * successivo non trovato: altri modi di cercarlo, percorso completo solo vicino alla meta,
 * niente percorsi di un pilota già ripartito (WP-156, SegmentAttempts).
 */

package com.teoe.map.elytra;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.Inventory;
import com.teoe.map.elytra.look.IAimProcessor;
import com.teoe.map.elytra.look.ITickableAimProcessor;
import com.teoe.map.elytra.look.Rotation;
import com.teoe.map.elytra.look.RotationControl;
import com.teoe.map.elytra.look.RotationUtils;
import com.teoe.map.elytra.render.ElytraRenderData;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.floats.FloatIterator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AirBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import java.util.function.UnaryOperator;
import java.util.stream.StreamSupport;

/**
 * @author Brady
 */
public final class ElytraBehavior {
    /** Il thread che calcola la soluzione del tick dopo, alla fine del tick ({@code solverExecutor} di Baritone). */
    public static final String SOLVER_THREAD_NAME = "teoe-map-elytra-solver";

    /** Nodi del percorso disegnati prima del nodo più vicino al giocatore ({@code visiblePath} di Baritone). */
    static final int VISIBLE_PATH_BEHIND = 30;
    /** Nodi del percorso disegnati dal nodo più vicino in poi. */
    static final int VISIBLE_PATH_AHEAD = 100;

    // Per la mappa e il disegno nel mondo (WP-36): istantanee immutabili lette dal render thread. Baritone teneva
    // liste modificate dal solver mentre il render thread le leggeva
    private volatile BlockPos aimPos;
    private volatile List<BlockPos> visiblePath = List.of();
    private volatile List<Vec3> simulationLine = List.of();
    private volatile List<ElytraRenderData.Line> clearLines = List.of();
    private volatile List<ElytraRenderData.Line> blockedLines = List.of();
    // I raggi del ciclo corrente (da un onTick0 al successivo), null con elytraRenderRaytraces spento; volatile perché
    // setPath, che controlla un raggio, può girare sul thread del pathfinder
    private volatile RayLog rays;
    // Numero del contesto di soluzione la cui traiettoria è pubblicata: vince sempre il più recente
    private long simulationSeq = -1;
    private long nextContextSeq;
    // Le impostazioni del volo, aggiornate dal pilota a ogni tick (main thread)
    private volatile FlightSettings settings = FlightSettings.defaults();

    // :sunglasses:
    public NetherPathfinderContext npfContext;
    public IElytraPathFinder pathFinder;

    public final PathManager pathManager;
    private final ElytraPilot process;

    /**
     * Remaining cool-down ticks between firework usage
     */
    private int remainingFireworkTicks;

    /**
     * Remaining cool-down ticks after the player's position and rotation are reset by the server
     * <p>
     * WP-39: vale solo per i fuochi ({@code tickUseFireworks}, quindi {@code LEGIT}); il volo {@code VANILLA} non si ferma.
     */
    private int remainingSetBackTicks;

    // WP-37: tick del comportamento (WP-38: li usa PathObstacles)
    private long ticks;
    // Il tick del volo VANILLA ha già pubblicato la sua traiettoria (onPostTick non la azzera)
    private boolean directTicked;
    // WP-40: la discesa dall'ultima salita, aggiornata a ogni tick del pilota (VanillaFlight.FALL_BUDGET)
    private final VanillaFlight.FallTracker fall = new VanillaFlight.FallTracker();

    public boolean landingMode;

    /**
     * The most recent minimum number of firework boost ticks, equivalent to {@code 10 * (1 + Flight)}
     * <p>
     * Updated every time a firework is automatically used
     */
    private int minimumBoostTicks;

    private boolean deployedFireworkLastTick;
    private final int[] nextTickBoostCounter;

    public final BlockPos destination;
    private final boolean appendDestination;

    // WP-156: il pilota ne ha già un altro (o si è fermato); letto anche dal thread del pathfinder
    private volatile boolean destroyed;

    private final ExecutorService solverExecutor;
    private Future<Solution> solver;
    private Solution pendingSolution;
    private boolean solveNextTick;

    // auto swap
    private int invTickCountdown = 0;
    private final Queue<Runnable> invTransactionQueue = new LinkedList<>();

    public ElytraBehavior(ElytraPilot process, NetherPathfinderContext npf, BlockPos destination, boolean appendDestination) {
        this.pathManager = this.new PathManager(npf.getSettings());
        this.process = process;
        this.destination = destination.immutable();
        this.appendDestination = appendDestination;
        this.solverExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, SOLVER_THREAD_NAME);
            t.setDaemon(true);
            return t;
        });
        this.nextTickBoostCounter = new int[2];

        this.npfContext = npf;
        // niente volo sopra il tetto né oltre il limite di costruzione (BuildLimitPathFinder): solo il contesto
        this.pathFinder = npfContext;
    }

    private static LocalPlayer player() {
        return Minecraft.getInstance().player;
    }

    private static ClientLevel level() {
        return Minecraft.getInstance().level;
    }

    private static double dist(BlockPos a, BlockPos b) {
        return Math.sqrt(a.distSqr(b));
    }

    /** Le impostazioni del volo per i prossimi tick (main thread, dal pilota). */
    void setSettings(FlightSettings settings) {
        this.settings = settings;
    }

    /** Il punto mirato nell'ultimo tick, per la mappa; {@code null} se non c'è. */
    public BlockPos aimPos() {
        return this.aimPos;
    }

    /** Istantanea del disegno nel mondo (WP-36), da qualsiasi thread. */
    public ElytraRenderData renderData() {
        return new ElytraRenderData(this.visiblePath, this.aimPos, this.simulationLine, this.clearLines,
                this.blockedLines);
    }

    /**
     * Il tratto del percorso vicino al giocatore, come {@code visiblePath} di Baritone: da {@code near − 30} a
     * {@code near + 100} (escluso), tagliato ai bordi.
     */
    static <T> List<T> visibleRange(List<T> path, int near) {
        return path.subList(
                Math.max(near - VISIBLE_PATH_BEHIND, 0),
                Math.min(near + VISIBLE_PATH_AHEAD, path.size())
        );
    }

    /** Pubblica la traiettoria di un contesto se è più recente di quella pubblicata (main thread o solver). */
    private synchronized void publishSimulation(long seq, List<Vec3> line) {
        if (seq > this.simulationSeq) {
            this.simulationSeq = seq;
            this.simulationLine = List.copyOf(line);
        }
    }

    /**
     * I raggi di {@link #clearView} di un ciclo: li aggiungono il main thread e il solver, si pubblicano copiati
     * all'inizio del ciclo dopo (Baritone li svuotava a ogni tick e li disegnava mentre si riempivano).
     */
    private static final class RayLog {
        private final List<ElytraRenderData.Line> clear = new ArrayList<>();
        private final List<ElytraRenderData.Line> blocked = new ArrayList<>();

        synchronized void add(boolean isClear, Vec3 start, Vec3 dest) {
            (isClear ? this.clear : this.blocked).add(new ElytraRenderData.Line(start, dest));
        }

        synchronized List<ElytraRenderData.Line> clear() {
            return List.copyOf(this.clear);
        }

        synchronized List<ElytraRenderData.Line> blocked() {
            return List.copyOf(this.blocked);
        }
    }

    /**
     * Il server ha rimesso a posto il giocatore ({@code ClientboundPlayerPositionPacket}): niente fuochi per
     * {@link FlightSettings#FIREWORK_SETBACK_USE_DELAY} tick (solo {@code LEGIT}). WP-39: nient'altro, il volo con la
     * velocità impostata riparte subito dal punto in cui il server ha rimesso il giocatore.
     */
    public void onSetback() {
        trace("setback del server");
        this.remainingSetBackTicks = FlightSettings.FIREWORK_SETBACK_USE_DELAY;
        this.fall.onSetback();
    }

    /**
     * Il razzo del decollo automatico (WP-34): stessa scelta dello slot di {@code tickUseFireworks}, ma con la rotazione
     * del giocatore uguale a {@code rotation} attorno a {@code useItem} (il pacchetto di uso la porta e il server la
     * applica). Si registra nei contatori, così il pilota non ne usa subito un altro. {@code false} senza fuochi.
     */
    boolean useTakeoffFirework(final Rotation rotation) {
        if (!ElytraInventory.throwaway(player(), ElytraBehavior::isBoostingFireworks) &&
                !ElytraInventory.throwaway(player(), ElytraBehavior::isFireworks)) {
            return false;
        }
        RotationControl.withRotation(rotation,
                () -> Minecraft.getInstance().gameMode.useItem(player(), InteractionHand.MAIN_HAND));
        this.minimumBoostTicks = 10 * (1 + getFireworkBoost(player().getItemInHand(InteractionHand.MAIN_HAND)).orElse(0));
        this.remainingFireworkTicks = 10;
        this.deployedFireworkLastTick = true;
        return true;
    }

    /** {@code true} se c'è un fuoco usabile (hotbar o mano secondaria), senza cambiare lo slot. */
    static boolean hasUsableFireworks(final LocalPlayer player) {
        return ElytraInventory.hasUsable(player, ElytraBehavior::isFireworks);
    }

    public final class PathManager {

        public NetherPath path;
        private boolean completePath;
        private boolean recalculating;

        private int maxPlayerNear;
        private int ticksNearUnchanged;
        private int playerNear;
        // WP-38: tick di fila fermi in aria per un ostacolo (volo VANILLA), dal tick del pilota
        private int blockedHoverTicks;
        private final PathObstacles obstacles = new PathObstacles(new ObstacleWorld());
        // WP-42: chi ha calcolato il percorso e quando, per la diagnostica (ElytraTrace)
        private String createdBy = "";
        private long createdMillis;
        // WP-156: i modi già provati per il segmento successivo, e la sua ricerca in corso
        private final SegmentAttempts attempts;
        private boolean searchingNext;

        public PathManager(final ElytraSettings pathfinderSettings) {
            this.attempts = new SegmentAttempts(SearchMode.sequence(pathfinderSettings));
            // lol imagine initializing fields normally
            this.clear();
        }

        public void tick() {
            // Recalculate closest path node
            this.updatePlayerNear();
            final int prevMaxNear = this.maxPlayerNear;
            this.maxPlayerNear = Math.max(this.maxPlayerNear, this.playerNear);

            // WP-41: in PACKET il client non plana, conta il volo del pilota
            if (this.maxPlayerNear == prevMaxNear && process.isFlying(player())) {
                this.ticksNearUnchanged++;
            } else {
                this.ticksNearUnchanged = 0;
            }

            npfContext.acquireReadLock();
            try {
                // Obstacles are more important than an incomplete path, handle those first.
                this.pathfindAroundObstacles();
            } finally {
                npfContext.releaseReadLock();
            }
            this.attemptNextSegment();

        }

        public CompletableFuture<Void> pathToDestination() {
            return this.pathToDestination(ElytraWorld.playerFeet(player()), player().position());
        }

        public CompletableFuture<Void> pathToDestination(final BlockPos from, final Vec3 fromPos) {
            final long start = System.nanoTime();
            return this.path0(from, fromPos, destinationFixed(), SearchMode.NORMAL, UnaryOperator.identity(), "destinazione")
                    .thenRun(() -> {
                        final double distance = dist(this.path.get(0), this.path.get(this.path.size() - 1));
                        if (this.completePath) {
                            logVerbose(String.format("Computed path (%.1f blocks in %.4f seconds)", distance, (System.nanoTime() - start) / 1e9d));
                        } else {
                            logVerbose(String.format("Computed segment (Next %.1f blocks in %.4f seconds)", distance, (System.nanoTime() - start) / 1e9d));
                        }
                    })
                    .whenComplete((result, ex) -> {
                        this.recalculating = false;
                        if (ex != null && !ElytraBehavior.this.destroyed) {
                            final Throwable cause = ex.getCause();
                            if (cause instanceof PathCalculationException) {
                                TeoeMapClient.LOGGER.warn("Elytra: percorso verso la destinazione non trovato");
                                trace("percorso verso la destinazione non trovato");
                            } else {
                                TeoeMapClient.LOGGER.error("Elytra: errore nel calcolo del percorso", cause);
                            }
                            Minecraft.getInstance().execute(() -> process.onPathFailed(ElytraBehavior.this));
                        }
                    });
        }

        public CompletableFuture<Void> pathRecalcSegment(final OptionalInt upToIncl) {
            return this.pathRecalcSegment(upToIncl, "ricalcolo");
        }

        /** WP-42: {@code reason} dice nella diagnostica perché si è ricalcolato. */
        public CompletableFuture<Void> pathRecalcSegment(final OptionalInt upToIncl, final String reason) {
            if (this.recalculating) {
                throw new IllegalStateException("already recalculating");
            }

            this.recalculating = true;
            this.blockedHoverTicks = 0;
            final List<BlockPos> after = upToIncl.isPresent() ? this.path.subList(upToIncl.getAsInt() + 1, this.path.size()) : Collections.emptyList();
            final boolean complete = this.completePath;

            return this.path0(ElytraWorld.playerFeet(player()), player().position(), upToIncl.isPresent() ? fixDestination(this.path.get(upToIncl.getAsInt())) : destinationFixed(), SearchMode.NORMAL, segment -> joinRecalc(segment, after, complete, upToIncl.isPresent()), reason)
                    .thenRun(() -> {})
                    .whenComplete((result, ex) -> {
                        this.recalculating = false;
                        if (ex != null && !ElytraBehavior.this.destroyed) {
                            final Throwable cause = ex.getCause();
                            if (cause instanceof PathCalculationException) {
                                TeoeMapClient.LOGGER.info("Elytra: ricalcolo del segmento fallito");
                                trace("ricalcolo del segmento fallito (" + reason + ")");
                            } else {
                                TeoeMapClient.LOGGER.error("Elytra: errore nel ricalcolo del segmento", cause);
                            }
                        }
                    });
        }

        public void pathNextSegment(final int afterIncl) {
            if (this.recalculating) {
                return;
            }

            final BlockPos pathStart = this.path.get(afterIncl);
            final SearchMode mode = this.attempts.next(pathStart);
            if (mode == null) {
                this.onNoModeLeft(pathStart);
                return;
            }
            this.recalculating = true;
            this.searchingNext = true;
            final List<BlockPos> before = this.path.subList(0, afterIncl + 1);
            final long start = System.nanoTime();

            this.path0(pathStart, null, destinationFixed(), mode, segment -> segment.prepend(before.stream()), "segmento successivo")
                    .thenAccept(segment -> {
                        this.attempts.onFound(pathStart, segment.tried(), segment.isFallback());
                        process.onSegmentFound(ElytraBehavior.this);
                        final int recompute = this.path.size() - before.size() - 1;
                        final double distance = recompute > 0 ? dist(this.path.get(0), this.path.get(recompute)) : 0;

                        if (this.completePath) {
                            logVerbose(String.format("Computed path (%.1f blocks in %.4f seconds)", distance, (System.nanoTime() - start) / 1e9d));
                        } else {
                            logVerbose(String.format("Computed segment (Next %.1f blocks in %.4f seconds)", distance, (System.nanoTime() - start) / 1e9d));
                        }
                    })
                    // una ricerca fallita si completa sul thread del pathfinder: i tentativi sono del main thread
                    .whenCompleteAsync((result, ex) -> {
                        this.recalculating = false;
                        this.searchingNext = false;
                        if (ex != null && !ElytraBehavior.this.destroyed) {
                            final Throwable cause = ex.getCause();
                            List<SearchMode> tried = List.of(mode);
                            if (cause instanceof PathCalculationException notFound) {
                                tried = notFound.tried;
                            } else {
                                TeoeMapClient.LOGGER.error("Elytra: errore nel calcolo del segmento successivo", cause);
                            }
                            this.onNextSegmentFailed(pathStart, tried);
                        }
                    }, Minecraft.getInstance()::execute);
        }

        /**
         * WP-156: Baritone, con il giocatore entro 16 blocchi da {@code from}, segnava il percorso completo anche lontano
         * dalla meta (e più lontano ripeteva la stessa ricerca). Il tentativo dopo parte dal prossimo tick
         * ({@link #attemptNextSegment}).
         */
        private void onNextSegmentFailed(final BlockPos from, final List<SearchMode> tried) {
            final BlockPos dest = destinationFixed();
            final SegmentAttempts.Outcome outcome = this.attempts.onFailure(from, tried, dest);
            final String message = String.format(Locale.ROOT, "segmento successivo non trovato (%s, da %s, %.0f blocchi dalla meta): %s",
                    SearchMode.labels(tried), from.toShortString(), SegmentAttempts.horizontalDistance(from, dest), switch (outcome) {
                        case COMPLETE -> "percorso completo";
                        case RETRY -> "provo in un altro modo";
                        case FAILED -> "provati tutti i modi";
                    });
            TeoeMapClient.LOGGER.info("Elytra: {}", message);
            trace(message);
            this.apply(outcome);
        }

        /**
         * WP-156: un ricalcolo ha rimesso come ultimo nodo uno da cui si è già provato tutto. Se il pilota l'aveva già
         * detto non succede altro; se nel frattempo un segmento trovato altrove l'aveva rimesso al lavoro, lo ripete.
         */
        private void onNoModeLeft(final BlockPos from) {
            final SegmentAttempts.Outcome outcome = this.attempts.outcome(from, destinationFixed());
            if (outcome == SegmentAttempts.Outcome.FAILED && process.status() == ElytraPilot.Status.PATH_FAILED) {
                return;
            }
            final String message = "ultimo nodo " + from.toShortString() + " già provato in tutti i modi";
            TeoeMapClient.LOGGER.info("Elytra: {}", message);
            trace(message);
            this.apply(outcome);
        }

        private void apply(final SegmentAttempts.Outcome outcome) {
            switch (outcome) {
                case COMPLETE -> this.completePath = true;
                case FAILED -> process.onSegmentFailed(ElytraBehavior.this);
                case RETRY -> {
                }
            }
        }

        public void clear() {
            this.path = NetherPath.emptyPath();
            this.completePath = true;
            this.recalculating = false;
            this.playerNear = 0;
            this.ticksNearUnchanged = 0;
            this.maxPlayerNear = 0;
            this.blockedHoverTicks = 0;
        }

        /** WP-42: il percorso attuale va nella diagnostica come sostituito da {@code replacedBy}. */
        void retire(final String replacedBy) {
            process.trace.pathReplaced(this.createdMillis, System.currentTimeMillis(), this.createdBy, replacedBy,
                    this.playerNear, this.path);
        }

        private void setPath(final UnpackedSegment segment, final String reason) {
            this.retire(reason);
            // WP-156: nel log e nel dump si vede con quale modo è stato trovato il percorso
            final String createdBy = segment.mode() == SearchMode.NORMAL ? reason : reason + ", " + segment.mode().label;
            if (segment.isFallback() || segment.mode() != SearchMode.NORMAL) {
                final String message = segment.isFallback() ? "ripiego sul nodo più vicino alla meta (" + createdBy + ")"
                        : "percorso trovato (" + createdBy + ")";
                TeoeMapClient.LOGGER.info("Elytra: {}", message);
                trace(message);
            }
            this.createdBy = createdBy;
            this.createdMillis = System.currentTimeMillis();
            List<BlockPos> path = segment.collect();
            if (ElytraBehavior.this.appendDestination) {
                BlockPos dest = destinationFixed();
                BlockPos last = !path.isEmpty() ? path.get(path.size() - 1) : null;
                if (last != null && ElytraBehavior.this.clearView(Vec3.atLowerCornerOf(dest), Vec3.atLowerCornerOf(last), false)) {
                    path.add(dest);
                } else {
                    TeoeMapClient.LOGGER.info("Elytra: impossibile atterrare in {}", dest.toShortString());
                    process.landingSpotIsBad(dest);
                }
            }
            this.path = new NetherPath(path);
            this.completePath = segment.isFinished();
            this.playerNear = 0;
            this.ticksNearUnchanged = 0;
            this.maxPlayerNear = 0;
            this.blockedHoverTicks = 0;
        }

        public NetherPath getPath() {
            return this.path;
        }

        public int getNear() {
            return this.playerNear;
        }

        // WP-42: per la diagnostica
        boolean isRecalculating() {
            return this.recalculating;
        }

        int ticksNearUnchanged() {
            return this.ticksNearUnchanged;
        }

        int blockedHoverTicks() {
            return this.blockedHoverTicks;
        }

        String createdBy() {
            return this.createdBy;
        }

        // WP-156: per il pilota fermo e per la diagnostica
        boolean isSearchingNext() {
            return this.searchingNext;
        }

        List<SearchMode> failedSegmentModes() {
            return this.path.isEmpty() ? List.of() : this.attempts.closedModes(this.path.getLast());
        }

        /** Distanza orizzontale dell'ultimo nodo dalla meta; −1 senza percorso. */
        double lastNodeToDestination() {
            return this.path.isEmpty() ? -1 : SegmentAttempts.horizontalDistance(this.path.getLast(), destinationFixed());
        }

        // mickey resigned
        // WP-43: srcPos = i piedi del giocatore quando src è il suo blocco (cubo di partenza raggiungibile), se no null
        private CompletableFuture<UnpackedSegment> path0(BlockPos src, Vec3 srcPos, BlockPos dst, SearchMode mode, UnaryOperator<UnpackedSegment> operator, String reason) {
            return ElytraBehavior.this.pathFinder.pathFindAsync(src, dst, srcPos, mode)
                    .thenApply(operator)
                    .thenApplyAsync(segment -> {
                        if (ElytraBehavior.this.destroyed) {
                            // WP-156: il pilota è già ripartito o si è fermato: questo percorso non serve più a nessuno, e
                            // scriveva nella diagnostica (e bocciava il punto d'atterraggio) di quello nuovo
                            throw new CancellationException("pilota ripartito o fermato");
                        }
                        this.setPath(segment, reason);
                        return segment;
                    }, Minecraft.getInstance()::execute);
        }

        /** WP-37/38: il volo con la velocità impostata è fermo in aria in questo tick, per un ostacolo o no. */
        void onHover(final boolean blocked) {
            this.blockedHoverTicks = blocked ? this.blockedHoverTicks + 1 : 0;
        }

        // required read lock to be held
        private void pathfindAroundObstacles() {
            final LocalPlayer player = player();
            final PathObstacles.Player state = new PathObstacles.Player(player.position(), player.getEyePosition(),
                    ElytraWorld.playerFeet(player), ElytraBehavior.this.process.state == ElytraPilot.State.LANDING,
                    this.ticksNearUnchanged, this.blockedHoverTicks, insideNonColliding(level(), player.getBoundingBox()),
                    ElytraBehavior.this.settings.flightMode().hitboxHeight());
            final PathObstacles.Action action = this.obstacles.check(this.path, this.playerNear, destinationFixed(),
                    state, this.recalculating, ElytraBehavior.this.ticks);
            if (!action.recalculate()) {
                return;
            }
            if (action.reason() == PathObstacles.Reason.NO_PROGRESS) {
                this.ticksNearUnchanged = 0;
            }
            final BlockPos blockage = action.blockage();
            final double distance = dist(ElytraWorld.playerFeet(player),
                    this.path.get(action.upToIncl().orElse(this.path.size() - 1)));
            final long start = System.nanoTime();
            this.pathRecalcSegment(action.upToIncl(), "ricalcolo " + action.reason()).thenRun(() -> logVerbose(switch (action.reason()) {
                case NO_PROGRESS -> "Recalculating segment, no progress in last 100 ticks";
                case IN_WALL -> String.format("Recalculated segment, nearest node %s is in a wall (next %.1f blocks in %.4f seconds)",
                        blockage.toShortString(), distance, (System.nanoTime() - start) / 1e9d);
                case OBSTACLE -> String.format("Recalculated segment around path blockage near %s %s %s (next %.1f blocks in %.4f seconds)",
                        blockage.getX(), blockage.getY(), blockage.getZ(), distance, (System.nanoTime() - start) / 1e9d);
                case NOT_VISIBLE -> "Recalculated segment since no path points were visible";
                case HOVER -> "Recalculated segment, hovering in front of an obstacle";
                case BROKEN -> String.format("Recalculated path, broken after %s (next %.1f blocks in %.4f seconds)",
                        blockage.toShortString(), distance, (System.nanoTime() - start) / 1e9d);
                case NONE -> throw new IllegalStateException();
            }));
        }

        private void attemptNextSegment() {
            if (this.recalculating) {
                return;
            }

            final int last = this.path.size() - 1;
            final BlockPos lastPos = this.path.get(this.path.size() - 1);
            // `level().isLoaded` cannot be used here as it returns false is the y-value is beyond the build limits.
            if (!this.completePath && level().getChunkSource().hasChunk(lastPos.getX() >> 4, lastPos.getZ() >> 4)) {
                this.pathNextSegment(last);
            }
        }

        public void updatePlayerNear() {
            if (this.path.isEmpty()) {
                return;
            }

            int index = this.playerNear;
            final BlockPos pos = ElytraWorld.playerFeet(player());
            for (int i = index; i >= Math.max(index - 1000, 0); i -= 10) {
                if (path.get(i).distSqr(pos) < path.get(index).distSqr(pos)) {
                    index = i; // intentional: this changes the bound of the loop
                }
            }
            for (int i = index; i < Math.min(index + 1000, path.size()); i += 10) {
                if (path.get(i).distSqr(pos) < path.get(index).distSqr(pos)) {
                    index = i; // intentional: this changes the bound of the loop
                }
            }
            for (int i = index; i >= Math.max(index - 50, 0); i--) {
                if (path.get(i).distSqr(pos) < path.get(index).distSqr(pos)) {
                    index = i; // intentional: this changes the bound of the loop
                }
            }
            for (int i = index; i < Math.min(index + 50, path.size()); i++) {
                if (path.get(i).distSqr(pos) < path.get(index).distSqr(pos)) {
                    index = i; // intentional: this changes the bound of the loop
                }
            }
            this.playerNear = index;
        }

        public boolean isComplete() {
            return this.completePath;
        }
    }

    /**
     * Il percorso dopo un ricalcolo ({@code pathRecalcSegment}). Verso un nodo del percorso ({@code toNode}) il resto
     * del vecchio percorso ({@code after}) si attacca solo se il segmento nuovo arriva davvero a quel nodo: l'A* senza
     * generazione restituisce il pezzo migliore trovato (non finito) dopo 500 ms o 100 nodi di fila in chunk sconosciuti,
     * e Baritone lo attaccava lo stesso, con un salto anche di centinaia di blocchi attraverso il terreno che i ricalcoli
     * dopo si portavano dietro (WP-42, dump del 2026-10-22: giocatore fermo per sempre contro il muro sulla linea del
     * salto). Un segmento non finito resta da solo e non completo: il segmento dopo parte dal suo ultimo nodo. Verso la
     * meta il percorso è completo solo se il segmento è finito (Baritone lo dava completo anche quando non lo era, se lo
     * era il vecchio).
     */
    static UnpackedSegment joinRecalc(final UnpackedSegment segment, final List<BlockPos> after, final boolean complete,
                                      final boolean toNode) {
        if (!toNode || !segment.isFinished()) {
            return segment;
        }
        return segment.append(after.stream(), complete);
    }

    public void pathTo() {
        // senza il decollo automatico di Baritone (elytraAutoJump) il percorso si calcola subito, anche da terra
        this.pathManager.pathToDestination();
    }

    public void destroy() {
        // WP-42: l'ultimo percorso resta nella diagnostica
        this.pathManager.retire("pilota fermato o ripartito");
        this.destroyed = true;
        if (this.solver != null) {
            this.solver.cancel(true);
        }
        // Baritone aspettava la fine del solver su un altro thread; qui basta fermarlo: non tocca nulla di condiviso
        this.solverExecutor.shutdownNow();
    }

    public void onTick() {
        this.ticks++;
        final LocalPlayer player = player();
        this.fall.update(player.tickCount, player.getY(), player.onGround());
        if (npfContext.tryAcquireReadLock()) {
            try {
                this.onTick0();
            } finally {
                npfContext.releaseReadLock();
            }
        }
        // il culling periodico dei chunk lo fa ElytraWorld per tutto il contesto
    }

    private void onTick0() {
        // Fetch the previous solution, regardless of if it's going to be used
        this.pendingSolution = null;
        if (this.solver != null) {
            if (this.solver.isDone()) {
                try {
                    this.pendingSolution = this.solver.get();
                } catch (Exception ignored) {
                    // it doesn't matter if get() fails since the solution can just be recalculated synchronously
                } finally {
                    this.solver = null;
                }
            } else {
                // avoid wasting more cycles on a hard solution, we'll do the work synchronously
                this.solver.cancel(true);
                this.solver = null;
            }
        }

        tickInventoryTransactions();

        // Certified mojang employee incident
        if (this.remainingFireworkTicks > 0) {
            this.remainingFireworkTicks--;
        }
        if (this.remainingSetBackTicks > 0) {
            this.remainingSetBackTicks--;
        }
        if (!this.getAttachedFirework().isPresent()) {
            this.minimumBoostTicks = 0;
        }

        // Reset rendered elements
        // (i raggi del ciclo finito si pubblicano ora: il solver è già stato raccolto o annullato)
        final RayLog finished = this.rays;
        this.clearLines = finished == null ? List.of() : finished.clear();
        this.blockedLines = finished == null ? List.of() : finished.blocked();
        this.rays = this.settings.renderRaytraces() ? new RayLog() : null;
        this.visiblePath = List.of();
        this.aimPos = null;

        final List<BlockPos> path = this.pathManager.getPath();
        if (path.isEmpty()) {
            return;
        } else if (this.destination == null) { // null check why????
            this.pathManager.clear();
            return;
        }

        this.pathManager.tick();

        // copiato: il percorso del PathManager può cambiare mentre il render thread lo legge
        this.visiblePath = List.copyOf(visibleRange(this.pathManager.getPath(), this.pathManager.getNear()));
    }

    /**
     * Called by {@link ElytraPilot} when the process is in control and the player is flying
     */
    public void tick() {
        if (this.settings.flightMode().setsVelocity()) {
            this.tickDirect();
            return;
        }
        if (this.pathManager.getPath().isEmpty()) {
            return;
        }
        trySwapElytra();

        if (player().horizontalCollision) {
            logVerbose("hbonk");
        }
        if (player().verticalCollision) {
            logVerbose("vbonk");
        }

        final SolverContext solverContext = this.new SolverContext(false);
        this.solveNextTick = true;

        // If there's no previously calculated solution to use, or the context used at the end of last tick doesn't match this tick
        final Solution solution;
        if (this.pendingSolution != null && this.pendingSolution.context.equals(solverContext)) {
            solution = this.pendingSolution;
        } else {
            solution = this.solveAngles(solverContext);
            this.publishSimulation(solverContext.seq, solverContext.simulationLine);
        }

        if (this.deployedFireworkLastTick) {
            this.nextTickBoostCounter[solverContext.boost.isBoosted() ? 1 : 0]++;
            this.deployedFireworkLastTick = false;
        }

        final boolean inLava = player().isInLava();
        if (inLava) {
            ElytraInput.force(ElytraInput.Key.JUMP, true);
        }

        if (solution == null) {
            logVerbose("no solution");
            return;
        }

        RotationControl.updateTarget(solution.rotation, FlightSettings.FREE_LOOK);

        if (!solution.solvedPitch) {
            logVerbose("no pitch solution, probably gonna crash in a few ticks LOL!!!");
            return;
        } else {
            this.aimPos = BlockPos.containing(solution.goingTo.x, solution.goingTo.y, solution.goingTo.z);
        }

        this.tickUseFireworks(
                solution.context.start,
                solution.goingTo,
                solution.context.boost.isBoosted(),
                solution.forceUseFirework || inLava
        );
    }

    /**
     * Il volo con la velocità impostata (WP-37, {@link FlightMode#VANILLA}; WP-41, {@link FlightMode#PACKET}):
     * {@link VanillaFlight} sceglie la velocità del tick ({@link ElytraMotion}, la applica il mixin del movimento
     * dell'elytra, in {@code PACKET} quello di {@code travel}), al posto di soluzione e fuochi.
     * Fermo in aria senza percorso; dopo un setback vola subito (WP-39). Con il read lock del contesto, come
     * {@link #tick}.
     */
    private void tickDirect() {
        this.tickDirect(new DirectWorld(player(), false));
    }

    /**
     * {@link #tickDirect} quando il contesto del pathfinder è occupato (main thread, senza read lock): una ricerca con
     * la previsione del terreno tiene il write lock fino a 10 s e l'impacchettamento dei chunk nuovi lo prende spesso;
     * fermarsi in quei tick faceva andare il volo a scatti. Si aggiorna il nodo vicino (non tocca il contesto) e i raggi
     * si fanno sul level del client.
     */
    public void tickDirectWithoutContext() {
        this.pathManager.updatePlayerNear();
        this.tickDirect(new DirectWorld(player(), true));
    }

    private void tickDirect(final DirectWorld world) {
        this.directTicked = true;
        final LocalPlayer player = player();
        if (this.pathManager.getPath().isEmpty()) {
            ElytraMotion.set(Vec3.ZERO, this.settings.flightMode().togglesElytra());
            this.pathManager.onHover(false);
            this.publishSimulation(this.nextContextSeq++, List.of());
            return;
        }
        trySwapElytra();

        final Vec3 start = player.position();
        final VanillaFlight.Command command = this.landingMode
                ? VanillaFlight.land(start, this.pathManager.getPath().getLast(), this.settings.flightSpeed())
                : VanillaFlight.fly(start, this.pathManager.getPath(), this.pathManager.getNear(),
                        this.pathManager.isComplete(), new VanillaFlight.Params(this.settings.flightSpeed(),
                                FlightSettings.MINIMUM_AVOIDANCE, this.settings.unloadedChunkMargin()), world,
                        this.fall.fallSinceRise());
        // WP-41: in PACKET il client non plana, la velocità si applica in travel
        ElytraMotion.set(command.velocity(), this.settings.flightMode().togglesElytra());
        // WP-38: fermo per un ostacolo per HOVER_RECALC_TICKS tick di fila → ricalcolo (PathObstacles, tick dopo)
        this.pathManager.onHover(command.blocked());
        final Vec3 aim = command.aim();
        if (aim == null) {
            logVerbose(command.blocked() ? "nessun punto raggiungibile, fermo in aria" : "in attesa dei chunk, fermo in aria");
            this.publishSimulation(this.nextContextSeq++, List.of());
            return;
        }
        this.aimPos = BlockPos.containing(aim);
        // la fisica non usa la rotazione; il server la vede
        RotationControl.updateTarget(RotationUtils.calcRotationFromVec3d(start, aim, RotationControl.playerRotations()),
                FlightSettings.FREE_LOOK);
        this.publishSimulation(this.nextContextSeq++, List.of(Vec3.ZERO, aim.subtract(start)));
    }

    /**
     * Il mondo di {@link VanillaFlight}: raggi del pathfinder come {@link #isHitboxClear} (o, con {@code levelRays}, gli
     * stessi raggi sul level del main thread), chunk e collisioni dal level. WP-48: i raggi dell'hitbox partono dalla
     * griglia di {@link HitboxRays} (non dagli 8 angoli) e dall'hitbox vera del giocatore spostata con i piedi su
     * {@code start}, che può non essere la posizione attuale (raggi da dopo il passo del tick).
     */
    private final class DirectWorld implements VanillaFlight.World {
        private final LocalPlayer player;
        private final boolean levelRays;

        /**
         * @param contextBusy contesto del pathfinder occupato ({@link #tickDirectWithoutContext}): raggi sul level
         */
        DirectWorld(LocalPlayer player, boolean contextBusy) {
            this.player = player;
            this.levelRays = usesLevelRays(contextBusy, player.isInLava(), insideNonColliding(level(), player.getBoundingBox()));
        }

        @Override
        public boolean hitboxClear(Vec3 start, Vec3 dest, double margin) {
            final AABB box = this.player.getBoundingBox().move(start.subtract(this.player.position()));
            if (this.levelRays) {
                return levelHitboxClear(this.player, box, start, dest, margin);
            }
            return ElytraBehavior.this.clearView(start, dest, false, ElytraBehavior.this.rays)
                    && ElytraBehavior.this.hitboxGridClear(box, start, dest, margin);
        }

        @Override
        public boolean isChunkLoaded(int chunkX, int chunkZ) {
            // con i raggi del pathfinder serve il chunk vero nel contesto: finché non è impacchettato c'è la previsione
            return level().getChunkSource().hasChunk(chunkX, chunkZ)
                    && (this.levelRays || ElytraBehavior.this.npfContext.hasChunk(chunkX, chunkZ));
        }

        @Override
        public Vec3 collide(Vec3 velocity) {
            // come Entity.collide senza lo scalino (in planata non si sale sui blocchi)
            return Entity.collideBoundingBox(this.player, velocity, this.player.getBoundingBox(), level(), List.of());
        }

        @Override
        public boolean groundBelow(Vec3 feet, double depth) {
            // noCollision come le collisioni del movimento: blocchi (non i fluidi), entità solide, bordo del mondo
            final AABB box = this.player.getBoundingBox().move(feet.subtract(this.player.position()))
                    .expandTowards(0, -depth, 0);
            return !level().noCollision(this.player, box);
        }
    }

    /**
     * Il mondo di {@link PathObstacles} (WP-38, sotto il read lock): raggi del pathfinder, l'hitbox con i piedi sul
     * nodo e l'altezza della modalità (WP-48, griglia di {@link HitboxRays}, senza margine), i blocchi e i chunk veri
     * del contesto.
     */
    private final class ObstacleWorld implements PathObstacles.World {
        @Override
        public boolean clearView(Vec3 start, Vec3 dest) {
            return ElytraBehavior.this.clearView(start, dest, false);
        }

        @Override
        public boolean hitboxClear(Vec3 start, Vec3 dest, double height) {
            return ElytraBehavior.this.clearView(start, dest, false)
                    && ElytraBehavior.this.hitboxGridClear(flightBox(start, height), start, dest, 0);
        }

        @Override
        public boolean isSolid(int x, int y, int z) {
            return !ElytraBehavior.this.passable(x, y, z, false);
        }

        @Override
        public boolean hasChunk(int chunkX, int chunkZ) {
            return ElytraBehavior.this.npfContext.hasChunk(chunkX, chunkZ);
        }
    }

    /**
     * {@code true} se i raggi del volo {@code VANILLA} vanno fatti sul level invece che sul contesto del pathfinder: con
     * il contesto occupato (WP-37) o con il giocatore nella lava (WP-39). Per il pathfinder la lava è un blocco solido
     * ({@link SectionPacker}: solo l'aria è aria), quindi dalla lava ogni raggio risulterebbe bloccato e il giocatore
     * resterebbe fermo; sul level la lava è libera (fluidi esclusi), come {@code ignoreLava} del volo {@code LEGIT}.
     * WP-42: anche con l'hitbox dentro un blocco che il pathfinder vede solido ma che non ha collisione
     * ({@link #insideNonColliding}: liane del Nether, radici, fuoco), per lo stesso motivo: le collisioni del gioco lo
     * attraversano, i raggi del pathfinder da lì dentro no e il giocatore restava fermo in aria tra le liane.
     */
    static boolean usesLevelRays(final boolean contextBusy, final boolean inLava, final boolean insideNonColliding) {
        return contextBusy || inLava || insideNonColliding;
    }

    /**
     * WP-42: l'hitbox {@code box} tocca un blocco che per il pathfinder è solido ({@link NetherPathfinderContext#kindOf})
     * ma non ha forma di collisione, quindi il movimento del gioco ci entra: le liane del Nether (weeping e twisting),
     * le radici, il fuoco, la lava. Main thread (legge il level).
     */
    static boolean insideNonColliding(final Level level, final AABB box) {
        final BlockPos min = BlockPos.containing(box.minX, box.minY, box.minZ);
        final BlockPos max = BlockPos.containing(box.maxX - 1.0E-7, box.maxY - 1.0E-7, box.maxZ - 1.0E-7);
        for (final BlockPos pos : BlockPos.betweenClosed(min, max)) {
            final BlockState state = level.getBlockState(pos);
            if (NetherPathfinderContext.kindOf(state) == SectionPacker.SOLID && state.getCollisionShape(level, pos).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** L'hitbox in volo (0,6 × {@code height} × 0,6, WP-48) con i piedi su {@code feet}, centrata in x e z. */
    static AABB flightBox(final Vec3 feet, final double height) {
        return new AABB(feet.x - PathObstacles.HALF_WIDTH, feet.y, feet.z - PathObstacles.HALF_WIDTH,
                feet.x + PathObstacles.HALF_WIDTH, feet.y + height, feet.z + PathObstacles.HALF_WIDTH);
    }

    /**
     * Come {@link #hitboxGridClear} con il raggio dei piedi, ma sul level (blocchi con collisione, fluidi esclusi).
     * {@code box} è l'hitbox con i piedi su {@code start}.
     */
    private static boolean levelHitboxClear(final LocalPlayer player, final AABB box, final Vec3 start, final Vec3 dest,
                                            final double margin) {
        if (!levelClear(player, start, dest)) {
            return false;
        }
        final double[] src = HitboxRays.surface(box.inflate(margin));
        final Vec3 offset = dest.subtract(start);
        for (int p = 0; p < src.length; p += 3) {
            final Vec3 from = new Vec3(src[p], src[p + 1], src[p + 2]);
            if (!levelClear(player, from, from.add(offset))) {
                return false;
            }
        }
        return true;
    }

    private static boolean levelClear(final LocalPlayer player, final Vec3 start, final Vec3 dest) {
        return start.equals(dest) || level().clip(new ClipContext(start, dest, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, player)).getType() == HitResult.Type.MISS;
    }

    /** Alla fine del tick del client, con giocatore e level (il {@code TickEvent.Type.IN} di Baritone). */
    public void onPostTick() {
        if (this.solveNextTick) {
            // We're at the end of the tick, the player's position likely updated and the closest path node could've
            // changed. Updating it now will avoid unnecessary recalculation on the main thread.
            this.pathManager.updatePlayerNear();

            final SolverContext context = this.new SolverContext(true);
            this.solver = this.solverExecutor.submit(() -> {
                // a path search holds the read lock for up to 10 seconds, and a chunk waiting to be packed queues for
                // the write lock behind it. lock() won't cut in front of a queued writer, so this used to sit here for
                // the whole search while every tick cancelled it and did the full solve on the main thread instead
                // tryLock does cut in line, and the writer is stuck behind the search either way so it loses nothing
                while (!npfContext.tryAcquireReadLock()) {
                    if (Thread.interrupted()) {
                        return null; // the tick gave up on us
                    }
                    LockSupport.parkNanos(100_000L);
                }
                try {
                    final Solution solution = this.solveAngles(context);
                    // anche se annullato: se il tick ha già risolto da sé, il suo contesto è più recente e vince
                    this.publishSimulation(context.seq, context.simulationLine);
                    return solution;
                } finally {
                    npfContext.releaseReadLock();
                }
            });
            this.solveNextTick = false;
        } else if (this.directTicked) {
            // volo con la velocità impostata: la linea verso il punto mirato è già pubblicata
            this.directTicked = false;
        } else {
            // nessuna soluzione in questo tick (senza percorso, a terra): niente traiettoria, come il reset di Baritone
            this.publishSimulation(this.nextContextSeq++, List.of());
        }
    }

    // calls passable which requires a read lock
    private Solution solveAngles(final SolverContext context) {
        final NetherPath path = context.path;
        final int playerNear = landingMode ? path.size() - 1 : context.playerNear;
        final Vec3 start = context.start;
        Solution solution = null;

        for (int relaxation = 0; relaxation < 3; relaxation++) { // try for a strict solution first, then relax more and more (if we're in a corner or near some blocks, it will have to relax its constraints a bit)
            int[] heights = context.boost.isBoosted() ? new int[]{20, 10, 5, 0} : new int[]{0}; // attempt to gain height, if we can, so as not to waste the boost
            int lookahead = relaxation == 0 ? 2 : 3; // ideally this would be expressed as a distance in blocks, rather than a number of voxel steps
            //int minStep = Math.max(0, playerNear - relaxation);
            int minStep = playerNear;

            for (int i = Math.min(playerNear + 20, path.size() - 1); i >= minStep; i--) {
                if (Thread.interrupted()) return null; // cancelled by the game thread
                final List<Pair<Vec3, Integer>> candidates = new ArrayList<>();
                for (int dy : heights) {
                    if (relaxation == 0 || i == minStep) {
                        // no interp
                        candidates.add(new Pair<>(path.getVec(i), dy));
                    } else if (relaxation == 1) {
                        final double[] interps = new double[]{1.0, 0.75, 0.5, 0.25};
                        for (double interp : interps) {
                            final Vec3 dest = interp == 1.0
                                    ? path.getVec(i)
                                    : path.getVec(i).scale(interp).add(path.getVec(i - 1).scale(1.0 - interp));
                            candidates.add(new Pair<>(dest, dy));
                        }
                    } else {
                        // Create a point along the segment every block
                        final Vec3 delta = path.getVec(i).subtract(path.getVec(i - 1));
                        final int steps = Mth.floor(delta.length());
                        final Vec3 step = delta.normalize();
                        Vec3 stepped = path.getVec(i);
                        for (int interp = 0; interp < steps; interp++) {
                            candidates.add(new Pair<>(stepped, dy));
                            stepped = stepped.subtract(step);
                        }
                    }
                }

                for (final Pair<Vec3, Integer> candidate : candidates) {
                    final Integer augment = candidate.second();
                    Vec3 dest = candidate.first().add(0, augment, 0);
                    if (landingMode) {
                        dest = dest.add(0.5, 0.5, 0.5);
                    }

                    if (augment != 0) {
                        if (i + lookahead >= path.size()) {
                            continue;
                        }
                        if (start.distanceTo(dest) < 40) {
                            if (!this.clearView(dest, path.getVec(i + lookahead).add(0, augment, 0), false, context.rays)
                                    || !this.clearView(dest, path.getVec(i + lookahead), false, context.rays)) {
                                // aka: don't go upwards if doing so would prevent us from being able to see the next position **OR** the modified next position
                                continue;
                            }
                        } else {
                            // but if it's far away, allow gaining altitude if we could lose it again by the time we get there
                            if (!this.clearView(dest, path.getVec(i), false, context.rays)) {
                                continue;
                            }
                        }
                    }

                    final double minAvoidance = FlightSettings.MINIMUM_AVOIDANCE;
                    final Double growth = relaxation == 2 ? null
                            : relaxation == 0 ? 2 * minAvoidance : minAvoidance;

                    if (this.isHitboxClear(context, dest, growth)) {
                        // Yaw is trivial, just calculate the rotation required to face the destination
                        final float yaw = RotationUtils.calcRotationFromVec3d(start, dest, RotationControl.playerRotations()).getYaw();

                        final Pair<Float, Boolean> pitch = this.solvePitch(context, dest, relaxation);
                        if (pitch == null) {
                            solution = new Solution(context, new Rotation(yaw, RotationControl.playerRotations().getPitch()), null, false, false);
                            continue;
                        }

                        // A solution was found with yaw AND pitch, so just immediately return it.
                        return new Solution(context, new Rotation(yaw, pitch.first()), dest, true, pitch.second());
                    }
                }
            }
        }
        return solution;
    }

    private void tickUseFireworks(final Vec3 start, final Vec3 goingTo, final boolean isBoosted, final boolean forceUseFirework) {
        if (this.remainingSetBackTicks > 0) {
            TeoeMapClient.LOGGER.debug("Elytra: niente fuochi per il setback, ancora {} tick", this.remainingSetBackTicks);
            return;
        }
        if (this.landingMode) {
            return;
        }
        final boolean useOnDescend = !this.settings.conserveFireworks() || player().position().y < goingTo.y + 5;
        final double currentSpeed = new Vec3(
                player().getDeltaMovement().x,
                // ignore y component if we are BOTH below where we want to be AND descending
                player().position().y < goingTo.y ? Math.max(0, player().getDeltaMovement().y) : player().getDeltaMovement().y,
                player().getDeltaMovement().z
        ).lengthSqr();

        final double elytraFireworkSpeed = FlightSettings.FIREWORK_SPEED;
        if (this.remainingFireworkTicks <= 0 && (forceUseFirework || (!isBoosted
                && useOnDescend
                && (player().position().y < goingTo.y - 5 || start.distanceTo(new Vec3(goingTo.x + 0.5, player().position().y, goingTo.z + 0.5)) > 5) // UGH!!!!!!!
                && currentSpeed < elytraFireworkSpeed * elytraFireworkSpeed))
        ) {
            // Prioritize boosting fireworks over regular ones
            // TODO: Take the minimum boost time into account?
            if (!ElytraInventory.throwaway(player(), ElytraBehavior::isBoostingFireworks) &&
                    !ElytraInventory.throwaway(player(), ElytraBehavior::isFireworks)) {
                process.onNoFireworks();
                return;
            }
            logVerbose("attempting to use firework" + (forceUseFirework ? " (forced)" : ""));
            Minecraft.getInstance().gameMode.useItem(player(), InteractionHand.MAIN_HAND);
            this.minimumBoostTicks = 10 * (1 + getFireworkBoost(player().getItemInHand(InteractionHand.MAIN_HAND)).orElse(0));
            this.remainingFireworkTicks = 10;
            this.deployedFireworkLastTick = true;
        }
    }

    private final class SolverContext {

        public final NetherPath path;
        public final int playerNear;
        public final Vec3 start;
        public final Vec3 motion;
        public final AABB boundingBox;
        public final boolean ignoreLava;
        public final FireworkBoost boost;
        public final IAimProcessor aimProcessor;
        // WP-36, fuori da equals: ordine di creazione, raggi del ciclo, traiettoria scelta (scritta da chi risolve)
        final long seq;
        final RayLog rays;
        List<Vec3> simulationLine = List.of();

        /**
         * Creates a new SolverContext using the current state of the path, player, and firework boost at the time of
         * construction.
         *
         * @param async Whether the computation is being done asynchronously at the end of a game tick.
         */
        public SolverContext(boolean async) {
            this.seq = ElytraBehavior.this.nextContextSeq++;
            this.rays = ElytraBehavior.this.rays;
            this.path = ElytraBehavior.this.pathManager.getPath();
            this.playerNear = ElytraBehavior.this.pathManager.getNear();

            this.start = player().position();
            this.motion = player().getDeltaMovement();
            this.boundingBox = player().getBoundingBox();
            this.ignoreLava = player().isInLava();

            final Integer fireworkTicksExisted;
            if (async && ElytraBehavior.this.deployedFireworkLastTick) {
                final int[] counter = ElytraBehavior.this.nextTickBoostCounter;
                fireworkTicksExisted = counter[1] > counter[0] ? 0 : null;
            } else {
                fireworkTicksExisted = ElytraBehavior.this.getAttachedFirework().map(e -> e.tickCount).orElse(null);
            }
            this.boost = new FireworkBoost(fireworkTicksExisted, ElytraBehavior.this.minimumBoostTicks);

            ITickableAimProcessor aim = RotationControl.aim().fork();
            if (async) {
                // async computation is done at the end of a tick, advance by 1 to prepare for the next tick
                aim.advance(1);
            }
            this.aimProcessor = aim;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || o.getClass() != SolverContext.class) {
                return false;
            }

            SolverContext other = (SolverContext) o;
            return this.path == other.path  // Contents aren't modified, just compare by reference
                    && this.playerNear == other.playerNear
                    && Objects.equals(this.start, other.start)
                    && Objects.equals(this.motion, other.motion)
                    && Objects.equals(this.boundingBox, other.boundingBox)
                    && this.ignoreLava == other.ignoreLava
                    && Objects.equals(this.boost, other.boost);
        }
    }

    static final class FireworkBoost {

        private final Integer fireworkTicksExisted;
        private final int minimumBoostTicks;
        private final int maximumBoostTicks;

        /**
         * @param fireworkTicksExisted The ticksExisted of the attached firework entity, or {@code null} if no entity.
         * @param minimumBoostTicks    The minimum number of boost ticks that the attached firework entity, if any, will
         *                             provide.
         */
        public FireworkBoost(final Integer fireworkTicksExisted, final int minimumBoostTicks) {
            this.fireworkTicksExisted = fireworkTicksExisted;

            // this.lifetime = 10 * i + this.rand.nextInt(6) + this.rand.nextInt(7);
            this.minimumBoostTicks = minimumBoostTicks;
            this.maximumBoostTicks = minimumBoostTicks + 11;
        }

        public boolean isBoosted() {
            return this.fireworkTicksExisted != null;
        }

        /**
         * @return The guaranteed number of remaining ticks with boost
         */
        public int getGuaranteedBoostTicks() {
            return this.isBoosted() ? Math.max(0, this.minimumBoostTicks - this.fireworkTicksExisted) : 0;
        }

        /**
         * @return The maximum number of remaining ticks with boost
         */
        public int getMaximumBoostTicks() {
            return this.isBoosted() ? Math.max(0, this.maximumBoostTicks - this.fireworkTicksExisted) : 0;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || o.getClass() != FireworkBoost.class) {
                return false;
            }

            FireworkBoost other = (FireworkBoost) o;
            if (!this.isBoosted() && !other.isBoosted()) {
                return true;
            }

            return Objects.equals(this.fireworkTicksExisted, other.fireworkTicksExisted)
                    && this.minimumBoostTicks == other.minimumBoostTicks
                    && this.maximumBoostTicks == other.maximumBoostTicks;
        }
    }

    private static final class PitchResult {

        public final float pitch;
        public final double dot;
        public final List<Vec3> steps;

        public PitchResult(float pitch, double dot, List<Vec3> steps) {
            this.pitch = pitch;
            this.dot = dot;
            this.steps = steps;
        }
    }

    private static final class Solution {

        public final SolverContext context;
        public final Rotation rotation;
        public final Vec3 goingTo;
        public final boolean solvedPitch;
        public final boolean forceUseFirework;

        public Solution(SolverContext context, Rotation rotation, Vec3 goingTo, boolean solvedPitch, boolean forceUseFirework) {
            this.context = context;
            this.rotation = rotation;
            this.goingTo = goingTo;
            this.solvedPitch = solvedPitch;
            this.forceUseFirework = forceUseFirework;
        }
    }

    public static boolean isFireworks(final ItemStack itemStack) {
        if (itemStack.getItem() != Items.FIREWORK_ROCKET) {
            return false;
        }
        Fireworks fw = itemStack.get(DataComponents.FIREWORKS);
        return fw != null && fw.explosions().isEmpty();
    }

    private static boolean isBoostingFireworks(final ItemStack itemStack) {
        return getFireworkBoost(itemStack).isPresent();
    }

    private static OptionalInt getFireworkBoost(final ItemStack itemStack) {
        Fireworks fw = itemStack.get(DataComponents.FIREWORKS);
        if (fw != null && fw.explosions().isEmpty()) {
            return OptionalInt.of(fw.flightDuration());
        }
        return OptionalInt.empty();
    }

    private Optional<FireworkRocketEntity> getAttachedFirework() {
        return StreamSupport.stream(level().entitiesForRendering().spliterator(), false)
                .filter(x -> x instanceof FireworkRocketEntity)
                .filter(x -> Objects.equals(((FireworkRocketEntity) x).attachedToEntity, player()))
                .map(x -> (FireworkRocketEntity) x)
                .findFirst();
    }

    private boolean isHitboxClear(final SolverContext context, final Vec3 dest, final Double growAmount) {
        final Vec3 start = context.start;
        final boolean ignoreLava = context.ignoreLava;

        if (!this.clearView(start, dest, ignoreLava, context.rays)) {
            return false;
        }
        if (growAmount == null) {
            return true;
        }
        return this.hitboxCornersClear(context.boundingBox, start, dest, growAmount);
    }

    /**
     * WP-48: i raggi dalla griglia di {@link HitboxRays} sulla superficie di {@code box} allargata di {@code margin},
     * spostata da {@code start} a {@code dest} (il volo con la velocità impostata e il controllo degli ostacoli; un blocco
     * non passa tra due raggi). {@code box} è l'hitbox con i piedi su {@code start}.
     */
    private boolean hitboxGridClear(final AABB box, final Vec3 start, final Vec3 dest, final double margin) {
        final double[] src = HitboxRays.surface(box.inflate(margin));
        final double[] dst = HitboxRays.moved(src, dest.x - start.x, dest.y - start.y, dest.z - start.z);
        return raytrace(src.length / 3, src, dst, NetherPathfinderContext.Visibility.ALL);
    }

    /** I raggi dagli 8 angoli di {@code box} allargata di {@code growAmount}, spostata da {@code start} a {@code dest}. */
    private boolean hitboxCornersClear(final AABB box, final Vec3 start, final Vec3 dest, final double growAmount) {
        final AABB bb = box.inflate(growAmount);

        final double ox = dest.x - start.x;
        final double oy = dest.y - start.y;
        final double oz = dest.z - start.z;

        final double[] src = new double[]{
                bb.minX, bb.minY, bb.minZ,
                bb.minX, bb.minY, bb.maxZ,
                bb.minX, bb.maxY, bb.minZ,
                bb.minX, bb.maxY, bb.maxZ,
                bb.maxX, bb.minY, bb.minZ,
                bb.maxX, bb.minY, bb.maxZ,
                bb.maxX, bb.maxY, bb.minZ,
                bb.maxX, bb.maxY, bb.maxZ,
        };
        final double[] dst = new double[]{
                bb.minX + ox, bb.minY + oy, bb.minZ + oz,
                bb.minX + ox, bb.minY + oy, bb.maxZ + oz,
                bb.minX + ox, bb.maxY + oy, bb.minZ + oz,
                bb.minX + ox, bb.maxY + oy, bb.maxZ + oz,
                bb.maxX + ox, bb.minY + oy, bb.minZ + oz,
                bb.maxX + ox, bb.minY + oy, bb.maxZ + oz,
                bb.maxX + ox, bb.maxY + oy, bb.minZ + oz,
                bb.maxX + ox, bb.maxY + oy, bb.maxZ + oz,
        };

        return raytrace(8, src, dst, NetherPathfinderContext.Visibility.ALL);
    }

    public boolean clearView(Vec3 start, Vec3 dest, boolean ignoreLava) {
        return this.clearView(start, dest, ignoreLava, this.rays);
    }

    // rays: dove annotare il raggio (elytraRenderRaytraces), null per non annotarlo
    private boolean clearView(Vec3 start, Vec3 dest, boolean ignoreLava, RayLog rays) {
        final boolean clear;
        if (!ignoreLava) {
            // if start == dest then the cpp raytracer dies
            clear = start.equals(dest) || raytrace(start, dest);
        } else {
            clear = level().clip(new ClipContext(start, dest, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player())).getType() == HitResult.Type.MISS;
        }

        if (rays != null) {
            rays.add(clear, start, dest);
        }
        return clear;
    }

    static FloatArrayList pitchesToSolveFor(final float goodPitch, final boolean desperate) {
        final float minPitch = desperate ? -90 : Math.max(goodPitch - FlightSettings.PITCH_RANGE, -89);
        final float maxPitch = desperate ? 90 : Math.min(goodPitch + FlightSettings.PITCH_RANGE, 89);

        final FloatArrayList pitchValues = new FloatArrayList(Mth.ceil(maxPitch - minPitch) + 1);
        for (float pitch = goodPitch; pitch <= maxPitch; pitch++) {
            pitchValues.add(pitch);
        }
        for (float pitch = goodPitch - 1; pitch >= minPitch; pitch--) {
            pitchValues.add(pitch);
        }

        return pitchValues;
    }

    @FunctionalInterface
    private interface IntTriFunction<T> {
        T apply(int first, int second, int third);
    }

    /** Al posto di {@code baritone.api.utils.Pair}. */
    private record Pair<A, B>(A first, B second) {
    }

    private static final class IntTriple {
        public final int first;
        public final int second;
        public final int third;

        public IntTriple(int first, int second, int third) {
            this.first = first;
            this.second = second;
            this.third = third;
        }
    }

    private Pair<Float, Boolean> solvePitch(final SolverContext context, final Vec3 goal, final int relaxation) {
        final boolean desperate = relaxation == 2;
        final float goodPitch = RotationUtils.calcRotationFromVec3d(context.start, goal, RotationControl.playerRotations()).getPitch();
        final FloatArrayList pitches = pitchesToSolveFor(goodPitch, desperate);

        final IntTriFunction<PitchResult> solve = (ticks, ticksBoosted, ticksBoostDelay) ->
                this.solvePitch(context, goal, relaxation, pitches.iterator(), ticks, ticksBoosted, ticksBoostDelay);

        final List<IntTriple> tests = new ArrayList<>();

        if (context.boost.isBoosted()) {
            final int guaranteed = context.boost.getGuaranteedBoostTicks();
            if (guaranteed == 0) {
                // uncertain when boost will run out
                final int lookahead = Math.max(4, 10 - context.boost.getMaximumBoostTicks());
                tests.add(new IntTriple(lookahead, 1, 0));
            } else if (guaranteed <= 5) {
                // boost will run out within 5 ticks
                tests.add(new IntTriple(guaranteed + 5, guaranteed, 0));
            } else {
                // there's plenty of guaranteed boost
                tests.add(new IntTriple(guaranteed + 1, guaranteed, 0));
            }
        }

        // Standard test, assume (not) boosted for entire duration
        final int ticks = desperate ? 3 : context.boost.isBoosted() ? Math.max(5, context.boost.getGuaranteedBoostTicks()) : FlightSettings.SIMULATION_TICKS;
        tests.add(new IntTriple(ticks, context.boost.isBoosted() ? ticks : 0, 0));

        final Optional<PitchResult> result = tests.stream()
                .map(i -> solve.apply(i.first, i.second, i.third))
                .filter(Objects::nonNull)
                .findFirst();
        if (result.isPresent()) {
            return new Pair<>(result.get().pitch, false);
        }

        // If we used a firework would we be able to get out of the current situation??? perhaps
        if (desperate) {
            final List<IntTriple> testsBoost = new ArrayList<>();
            testsBoost.add(new IntTriple(ticks, 10, 3));
            testsBoost.add(new IntTriple(ticks, 10, 2));
            testsBoost.add(new IntTriple(ticks, 10, 1));

            final Optional<PitchResult> resultBoost = testsBoost.stream()
                    .map(i -> solve.apply(i.first, i.second, i.third))
                    .filter(Objects::nonNull)
                    .findFirst();
            if (resultBoost.isPresent()) {
                return new Pair<>(resultBoost.get().pitch, true);
            }
        }

        return null;
    }

    private PitchResult solvePitch(final SolverContext context, final Vec3 goal, final int relaxation,
                                   final FloatIterator pitches, final int ticks, final int ticksBoosted,
                                   final int ticksBoostDelay) {
        // we are at a certain velocity, but we have a target velocity
        // what pitch would get us closest to our target velocity?
        // yaw is easy so we only care about pitch

        final Vec3 goalDelta = goal.subtract(context.start);
        final Vec3 goalDirection = goalDelta.normalize();

        final Deque<PitchResult> bestResults = new ArrayDeque<>();

        while (pitches.hasNext()) {
            final float pitch = pitches.nextFloat();
            final List<Vec3> displacement = this.simulate(
                    context,
                    goalDelta,
                    pitch,
                    ticks,
                    ticksBoosted,
                    ticksBoostDelay
            );
            if (displacement == null) {
                continue;
            }
            final Vec3 last = displacement.get(displacement.size() - 1);
            double goodness = goalDirection.dot(last.normalize());
            if (landingMode) {
                goodness = -goalDelta.subtract(last).length();
            }
            final PitchResult bestSoFar = bestResults.peek();
            if (bestSoFar == null || goodness > bestSoFar.dot) {
                bestResults.push(new PitchResult(pitch, goodness, displacement));
            }
        }

        outer:
        for (final PitchResult result : bestResults) {
            if (relaxation < 2) {
                // Ensure that the goal is visible along the entire simulated path
                // Reverse order iteration since the last position is most likely to fail
                for (int i = result.steps.size() - 1; i >= 1; i--) {
                    if (!clearView(context.start.add(result.steps.get(i)), goal, context.ignoreLava, context.rays)) {
                        continue outer;
                    }
                }
            } else {
                // Ensure that the goal is visible from the final position
                if (!clearView(context.start.add(result.steps.get(result.steps.size() - 1)), goal, context.ignoreLava, context.rays)) {
                    continue;
                }
            }

            context.simulationLine = result.steps;
            return result;
        }
        return null;
    }

    private List<Vec3> simulate(final SolverContext context, final Vec3 goalDelta, final float pitch, final int ticks,
                                final int ticksBoosted, final int ticksBoostDelay) {
        final ITickableAimProcessor aimProcessor = context.aimProcessor.fork();
        Vec3 delta = goalDelta;
        Vec3 motion = context.motion;
        AABB hitbox = context.boundingBox;
        List<Vec3> displacement = new ArrayList<>(ticks + 1);
        displacement.add(Vec3.ZERO);
        int remainingTicksBoosted = ticksBoosted;

        for (int i = 0; i < ticks; i++) {
            final double cx = hitbox.minX + (hitbox.maxX - hitbox.minX) * 0.5D;
            final double cz = hitbox.minZ + (hitbox.maxZ - hitbox.minZ) * 0.5D;
            if (delta.lengthSqr() < 1) {
                break;
            }
            final Rotation rotation = aimProcessor.nextRotation(
                    RotationUtils.calcRotationFromVec3d(Vec3.ZERO, delta, RotationControl.playerRotations()).withPitch(pitch)
            );
            final Vec3 lookDirection = RotationUtils.calcLookDirectionFromRotation(rotation);

            motion = step(motion, lookDirection, rotation.getPitch());
            delta = delta.subtract(motion);

            // Collision box while the player is in motion, with additional padding for safety
            // Use expandTowards for directional swept volume (fixes #5049)
            // expandTowards handles negative vectors correctly (unlike inflate)
            // and provides full swept volume coverage (unlike move)
            final AABB inMotion = hitbox.expandTowards(motion.x, motion.y, motion.z).inflate(0.01);

            int xmin = Mth.floor(inMotion.minX);
            int xmax = Mth.ceil(inMotion.maxX);
            int ymin = Mth.floor(inMotion.minY);
            int ymax = Mth.ceil(inMotion.maxY);
            int zmin = Mth.floor(inMotion.minZ);
            int zmax = Mth.ceil(inMotion.maxZ);
            for (int x = xmin; x < xmax; x++) {
                for (int y = ymin; y < ymax; y++) {
                    for (int z = zmin; z < zmax; z++) {
                        if (!this.passable(x, y, z, context.ignoreLava)) {
                            return null;
                        }
                    }
                }
            }

            hitbox = hitbox.move(motion);
            displacement.add(displacement.get(displacement.size() - 1).add(motion));

            if (i >= ticksBoostDelay && remainingTicksBoosted-- > 0) {
                // See EntityFireworkRocket
                motion = motion.add(
                        lookDirection.x * 0.1 + (lookDirection.x * 1.5 - motion.x) * 0.5,
                        lookDirection.y * 0.1 + (lookDirection.y * 1.5 - motion.y) * 0.5,
                        lookDirection.z * 0.1 + (lookDirection.z * 1.5 - motion.z) * 0.5
                );
            }
        }

        return displacement;
    }

    static Vec3 step(final Vec3 motion, final Vec3 lookDirection, final float pitch) {
        double motionX = motion.x;
        double motionY = motion.y;
        double motionZ = motion.z;

        float pitchRadians = pitch * RotationUtils.DEG_TO_RAD_F;
        double pitchBase2 = Math.sqrt(lookDirection.x * lookDirection.x + lookDirection.z * lookDirection.z);
        double flatMotion = Math.sqrt(motionX * motionX + motionZ * motionZ);
        double thisIsAlwaysOne = lookDirection.length();
        float pitchBase3 = Mth.cos(pitchRadians);
        //System.out.println("always the same lol " + -pitchBase + " " + pitchBase3);
        //System.out.println("always the same lol " + Math.abs(pitchBase3) + " " + pitchBase2);
        //System.out.println("always 1 lol " + thisIsAlwaysOne);
        pitchBase3 = (float) ((double) pitchBase3 * (double) pitchBase3 * Math.min(1, thisIsAlwaysOne / 0.4));
        motionY += -0.08 + (double) pitchBase3 * 0.06;
        if (motionY < 0 && pitchBase2 > 0) {
            double speedModifier = motionY * -0.1 * (double) pitchBase3;
            motionY += speedModifier;
            motionX += lookDirection.x * speedModifier / pitchBase2;
            motionZ += lookDirection.z * speedModifier / pitchBase2;
        }
        if (pitchRadians < 0) { // if you are looking down (below level)
            double anotherSpeedModifier = flatMotion * (double) (-Mth.sin(pitchRadians)) * 0.04;
            motionY += anotherSpeedModifier * 3.2;
            motionX -= lookDirection.x * anotherSpeedModifier / pitchBase2;
            motionZ -= lookDirection.z * anotherSpeedModifier / pitchBase2;
        }
        if (pitchBase2 > 0) { // this is always true unless you are looking literally straight up (let's just say the bot will never do that)
            motionX += (lookDirection.x / pitchBase2 * flatMotion - motionX) * 0.1;
            motionZ += (lookDirection.z / pitchBase2 * flatMotion - motionZ) * 0.1;
        }
        motionX *= 0.99f;
        motionY *= 0.98f;
        motionZ *= 0.99f;
        //System.out.println(motionX + " " + motionY + " " + motionZ);

        return new Vec3(motionX, motionY, motionZ);
    }

    /** {@code MovementHelper.isLava} di Baritone. */
    private static boolean isLava(BlockState state) {
        Fluid f = state.getFluidState().getType();
        return f == Fluids.LAVA || f == Fluids.FLOWING_LAVA;
    }

    // any call to this must be done with the lock held
    private boolean passable(int x, int y, int z, boolean ignoreLava) {
        if (ignoreLava) {
            // dal solver si legge il level fuori dal main thread, come faceva Baritone con BlockStateInterface
            final BlockState state = level().getBlockState(new BlockPos(x, y, z));
            return state.getBlock() instanceof AirBlock || isLava(state);
        } else {
            return passable(x, y, z);
        }
    }

    private void tickInventoryTransactions() {
        if (invTickCountdown <= 0) {
            Runnable r = invTransactionQueue.poll();
            if (r != null) {
                r.run();
                invTickCountdown = FlightSettings.TICKS_BETWEEN_INVENTORY_MOVES;
            }
        }
        if (invTickCountdown > 0) invTickCountdown--;
    }

    private void queueWindowClick(int windowId, int slotId, int button) {
        invTransactionQueue.add(() -> Inventory.pickup(windowId, slotId, button, player()));
    }

    private int findGoodElytra() {
        NonNullList<ItemStack> invy = player().getInventory().getNonEquipmentItems();
        for (int i = 0; i < invy.size(); i++) {
            ItemStack slot = invy.get(i);
            if (slot.getItem() == Items.ELYTRA && (slot.getMaxDamage() - slot.getDamageValue()) > this.settings.minimumDurability()) {
                return i;
            }
        }
        return -1;
    }

    private void trySwapElytra() {
        if (!this.settings.autoSwap() || !invTransactionQueue.isEmpty()) {
            return;
        }

        ItemStack chest = player().getItemBySlot(EquipmentSlot.CHEST);
        if (chest.getItem() != Items.ELYTRA
                || chest.getMaxDamage() - chest.getDamageValue() > this.settings.minimumDurability()) {
            return;
        }

        int goodElytraSlot = findGoodElytra();
        if (goodElytraSlot != -1) {
            final int CHEST_SLOT = 6;
            final int slotId = goodElytraSlot < 9 ? goodElytraSlot + 36 : goodElytraSlot;
            queueWindowClick(player().inventoryMenu.containerId, slotId, 0);
            queueWindowClick(player().inventoryMenu.containerId, CHEST_SLOT, 0);
            queueWindowClick(player().inventoryMenu.containerId, slotId, 0);
        }
    }

    void logVerbose(String message) {
        // elytraChatSpam di Baritone: qui sempre nel log, a livello debug
        TeoeMapClient.LOGGER.debug("Elytra: {}", message);
        trace(message);
    }

    /** WP-42: un messaggio nella diagnostica ({@link ElytraTrace}), da qualsiasi thread. */
    void trace(String message) {
        this.process.trace.event(System.currentTimeMillis(), message);
    }

    // so we don't get stuck trying to pathfind through the roof
    private BlockPos fixDestination(BlockPos dst) {
        if (level().dimension() == Level.NETHER) {
            if (player().getY() >= 128 && dst.getY() < 128) {
                return new BlockPos(dst.getX(), 128, dst.getZ());
            }
            else if (player().getY() < 128 && dst.getY() >= 128) {
                return new BlockPos(dst.getX(), 64, dst.getZ());
            }
        }
        return dst;
    }

    private BlockPos destinationFixed() {
        return fixDestination(this.destination);
    }

    public boolean raytrace(double startX, double startY, double startZ, double endX, double endY, double endZ) {
        final int maxHeight = npfContext.getMaxHeight() + level().getMinY();
        final int minHeight = level().getMinY();
        final boolean isOOB = startY >= maxHeight || endY >= maxHeight || startY < minHeight || endY < minHeight;
        if (isOOB) {
            Vec3 start = new Vec3(startX, startY, startZ);
            Vec3 end = new Vec3(endX, endY, endZ);
            return level().clip(new ClipContext(start, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player())).getType() == HitResult.Type.MISS;
        }

        return npfContext.raytrace(startX, startY, startZ, endX, endY, endZ);
    }

    public boolean raytrace(Vec3 start, Vec3 end) {
        final int maxHeight = npfContext.getMaxHeight() + level().getMinY();
        final int minHeight = level().getMinY();
        final boolean isOOB = start.y >= maxHeight || end.y >= maxHeight || start.y < minHeight || end.y < minHeight;
        if (isOOB) {
            return level().clip(new ClipContext(start, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player())).getType() == HitResult.Type.MISS;
        }
        return npfContext.raytrace(start.x, start.y, start.z, end.x, end.y, end.z);
    }

    public boolean raytrace(int count, double[] src, double[] dst, int visibility) {
        if (src.length != count * 3 || src.length != dst.length) {
            throw new IllegalArgumentException("Expected source and dst to have length of " + (count * 3));
        }
        final int maxHeight = npfContext.getMaxHeight() + level().getMinY();

        boolean isOOB = false;
        for(int i = 1; i < src.length; i += 3) {
            if (src[i] >= maxHeight || src[i] < level().getMinY() ||
                    dst[i] >= maxHeight || dst[i] < level().getMinY()) {
                isOOB = true;
                break;
            }
        }

        if(isOOB) {
            for (int i = 0; i < count; i++) {
                Vec3 start = new Vec3(src[i * 3], src[i * 3 + 1], src[i * 3 + 2]);
                Vec3 end = new Vec3(dst[i * 3], dst[i * 3 + 1], dst[i * 3 + 2]);
                if (level().clip(new ClipContext(start, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player())).getType() != HitResult.Type.MISS) {
                    return false;
                }
            }
            return true;
        }

        return npfContext.raytrace(count, src, dst, visibility);
    }

    public boolean passable(int x, int y, int z) {
        if(y >= level().getMaxY() || y < level().getMinY()) {
            return true;
        }
        return npfContext.passable(x, y, z);
    }
}
