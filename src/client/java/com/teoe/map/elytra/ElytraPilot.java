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
 * Modificato per tEoE Map (2026): da ElytraProcess, la parte che serve alla mod. Niente sistema dei processi
 * (PathingCommand) né decollo automatico (LOCATE_JUMP, GET_TO_JUMP, PAUSE: usavano il pathfinder a piedi); niente
 * disconnectOnArrival e notifiche; il contesto del pathfinder è di ElytraWorld; la ricerca del punto d'atterraggio sta
 * in LandingSearch; tick dagli eventi Fabric; uno stato per il driver della navigazione; messaggi tradotti; modalità di
 * volo senza fuochi (WP-37) e con l'elytra aperta e chiusa a ogni tick (WP-41, PacketGlide); eventi, messaggi e
 * centro del blocco uguali su Minecraft 1.21.11, 26.1 e 26.2 (WP-55, com.teoe.map.compat); con i setback continui
 * toglie e rimette l'elytra e riparte (WP-59, SetbackWatch e SetbackRecovery); segmento successivo non trovato,
 * ricerca dell'atterraggio non più a ogni tick, stato del volo per il controllo del pilota fermo (WP-156); setback in
 * volo segnalati alle statistiche (WP-157).
 */

package com.teoe.map.elytra;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.Client;
import com.teoe.map.compat.Inventory;
import com.teoe.map.compat.LevelEvents;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.elytra.look.Rotation;
import com.teoe.map.elytra.look.RotationControl;
import com.teoe.map.elytra.look.RotationUtils;
import com.teoe.map.elytra.render.ElytraRenderData;

import it.unimi.dsi.fastutil.booleans.BooleanConsumer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AirBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Il pilota elytra della mod (WP-33): vola verso una destinazione nel Nether con {@link ElytraBehavior}, cerca un
 * punto d'atterraggio quando il percorso è finito e atterra; atterra prima se restano pochi fuochi o l'elytra è quasi
 * rotta. Da terra o dalla lava (WP-39) decolla da solo ({@link TakeoffSequence}, WP-34, con {@code elytraAutoTakeoff});
 * se il giocatore cade apre l'elytra. I setback del server non lo fermano (WP-39); con {@code elytraSetbackRecovery}
 * quelli continui fanno togliere e rimettere l'elytra prima di ripartire (WP-59, {@link SetbackRecovery}). In {@link FlightMode#PACKET}
 * (WP-41) manda i comandi dell'elytra di {@link PacketGlide} attorno al pacchetto di posizione e vale "in volo" il volo
 * {@code PACKET} attivo invece della planata del client ({@link #isFlying}). Uno solo per il client ({@link #get()}).
 * <p>
 * Tick come in Baritone: all'inizio del tick del client il tick del processo (macchina a stati, guida), alla fine la
 * soluzione per il tick dopo sul thread del solver. Solo main thread.
 */
public final class ElytraPilot {
    /** Lo stato del volo, come {@code ElytraProcess.State} senza gli stati del decollo automatico. */
    public enum State {
        FLYING,
        START_FLYING,
        LANDING
    }

    /** Cosa vede il driver della navigazione. */
    public enum Status {
        /** Nessuna destinazione (mai partito, fermato, atterrato all'arrivo). */
        IDLE,
        /** Sta volando, aspetta di partire o atterra. */
        WORKING,
        /** Il percorso verso la destinazione non si trova: il driver riprova. */
        PATH_FAILED,
        /** Si è fermato per un motivo già scritto in chat (atterraggio d'emergenza, partenza impossibile). */
        FAILED
    }

    /** Ogni quanti tick si ripete "decollo…" nell'action bar durante il decollo automatico. */
    static final int TAKEOFF_HINT_TICKS = 10;
    /** Ogni quanti tick si ripete il messaggio "salta per partire" mentre il pilota aspetta a terra. */
    static final int READY_HINT_TICKS = 200;
    /** Ogni quanti millisecondi al massimo si ripete "nessun fuoco" (Baritone lo scriveva a ogni tentativo). */
    static final long NO_FIREWORKS_MESSAGE_MILLIS = 10_000;
    /** Il punto d'atterraggio si cerca a meno di tanti blocchi dall'ultimo nodo del percorso (Baritone). */
    static final double LANDING_SEARCH_DISTANCE = 48;
    /** Quota della destinazione di una {@code GoalXZ} in Baritone: il pathfinder la sposta. */
    public static final int DESTINATION_Y = 64;

    private static final ElytraPilot INSTANCE = new ElytraPilot();

    public State state = State.START_FLYING;
    private Status status = Status.IDLE;
    private boolean goingToLandingSpot;
    private BlockPos landingSpot;
    private ElytraBehavior behavior;
    private FlightSettings settings = FlightSettings.defaults();
    private int landingColumnHeight = LandingSearch.SHORT_LANDING_COLUMN_HEIGHT;
    private final Set<BlockPos> badLandingSpots = new HashSet<>();
    private LandingSearch landingSearchState;
    /** WP-156: attesa dopo una ricerca del punto d'atterraggio esaurita. */
    private final LandingRetry landingRetry = new LandingRetry();
    /** WP-156: coda finita, nessun driver ritenta più: senza un percorso il pilota atterra dove si trova. */
    private boolean unattended;
    /** Atterraggio d'emergenza iniziato: alla fine il driver si ferma con un errore. */
    private boolean emergency;
    private int readyHintTicks;
    /** Il decollo automatico in corso o in attesa del prossimo tentativo (WP-34); {@code null} se non c'è. */
    private @Nullable TakeoffSequence takeoff;
    private int takeoffHintTicks;
    private long lastNoFireworksMessage;
    /** WP-41: i comandi dell'elytra della modalità {@code PACKET}. */
    private final PacketGlide packetGlide = new PacketGlide();
    /** WP-42: percorsi sostituiti e messaggi recenti per {@code /teoemap elytra dump}. */
    final ElytraTrace trace = new ElytraTrace();
    /** WP-59: tick del pilota (contati in {@code START_CLIENT_TICK}), per {@link SetbackWatch}. */
    private long ticks;
    /** WP-59: i setback continui che bloccano il volo. */
    private final SetbackWatch setbackWatch = new SetbackWatch();
    /** WP-59: il protocollo in corso (elytra tolta e rimessa); vive fuori da {@link ElytraBehavior}. */
    private @Nullable SetbackRecovery recovery;
    /** WP-59: la destinazione dell'ultimo {@link #pathTo}, verso cui il pilota riparte dopo il protocollo. */
    private int destinationX;
    private int destinationZ;
    private boolean hasDestination;
    /** WP-59: protocolli fatti verso la destinazione attuale (per il log). */
    private int recoveries;
    /** WP-59: "inventario pieno" già scritto in chat per la destinazione attuale. */
    private boolean noSpaceReported;

    /** Per la mappa: percorso, punto mirato e punto d'atterraggio (letti dal render thread). */
    private volatile List<BlockPos> publishedPath = List.of();
    private volatile @Nullable BlockPos publishedLandingSpot;

    private static BooleanConsumer setbackListener = piloted -> {
    };

    private ElytraPilot() {
    }

    public static ElytraPilot get() {
        return INSTANCE;
    }

    /** Chiamato una volta da {@code onInitializeClient}, dopo {@code RotationControl.init()}. */
    public static void init() {
        ClientTickEvents.START_CLIENT_TICK.register(INSTANCE::onStartTick);
        ClientTickEvents.END_CLIENT_TICK.register(INSTANCE::onEndTick);
        // Baritone distruggeva il comportamento all'uscita dal mondo (onWorldEvent)
        LevelEvents.registerAfterLevelChange((client, level) -> INSTANCE.abandon());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(INSTANCE::abandon));
    }

    // ------------------------------------------------------------------ comandi (driver)

    /**
     * Vola verso {@code (x, z)} nel Nether, come {@code ElytraProcess.pathTo(GoalXZ)}: il percorso riparte dalla
     * posizione attuale. Se non si può partire lo dice in chat e lo stato diventa {@link Status#FAILED}.
     */
    public void pathTo(int x, int z) {
        if (!this.hasDestination || x != this.destinationX || z != this.destinationZ) {
            this.recoveries = 0;
            this.noSpaceReported = false;
        }
        this.destinationX = x;
        this.destinationZ = z;
        this.hasDestination = true;
        this.unattended = false;
        this.setbackWatch.reset();
        if (this.recovery != null && !this.recovery.cancelled()) {
            // WP-59: elytra tolta, il protocollo riparte verso la destinazione nuova appena l'ha rimessa
            this.trace.event(System.currentTimeMillis(), "pathTo " + x + " " + z + " durante il protocollo dei setback");
            return;
        }
        this.restartTo(x, z);
    }

    /** {@link #pathTo} senza ricordare la destinazione: anche la ripartenza dopo il protocollo dei setback (WP-59). */
    private void restartTo(int x, int z) {
        LocalPlayer player = player();
        ClientLevel level = level();
        this.emergency = false;
        this.readyHintTicks = 0;
        if (player == null || level == null || level.dimension() != Level.NETHER) {
            fail("teoe_map.elytra.not_nether");
            return;
        }
        BlockPos destination = new BlockPos(x, DESTINATION_Y, z);
        this.trace.event(System.currentTimeMillis(), "pathTo " + x + " " + z);
        if (!isSupportedPos(destination) || !isSupportedPos(ElytraWorld.playerFeet(player))) {
            fail("teoe_map.elytra.unsupported");
            return;
        }
        this.settings = FlightSettings.fromConfig(TeoeMapConfig.get());
        // Baritone faceva questo controllo prima del decollo automatico (LOCATE_JUMP)
        if (!isFlying(player) && shouldLandForSafety()) {
            fail("teoe_map.elytra.cannot_start");
            return;
        }
        this.pathTo0(destination, false);
    }

    /**
     * Ferma tutto: niente percorso, tasti rilasciati, nessuna rotazione forzata. WP-59: un protocollo dei setback in corso
     * rimette comunque l'elytra (subito, se è tolta) e poi non riparte.
     */
    public void stop() {
        if (this.recovery != null) {
            this.recovery.cancel();
        }
        this.setbackWatch.reset();
        ElytraMotion.clear();
        this.stopPacketGlide(player());
        this.onLostControl();
        this.emergency = false;
        this.unattended = false;
        this.status = Status.IDLE;
        ElytraInput.clearAll();
        RotationControl.clearTarget();
    }

    public Status status() {
        return this.status;
    }

    /** WP-156: ultimo goal raggiunto, il driver non segue più il pilota, che va avanti fino alla destinazione e atterra. */
    public void finish() {
        this.unattended = true;
    }

    /**
     * WP-156, per il controllo del pilota fermo: la posizione del giocatore, o {@code null} quando star fermi è normale
     * (non in volo, decollo, atterraggio, recupero dai setback).
     */
    public @Nullable Vec3 cruisePosition() {
        LocalPlayer player = player();
        if (player == null || this.behavior == null || this.recovery != null || this.takeoff != null
                || this.state == State.LANDING || !isFlying(player)) {
            return null;
        }
        return player.position();
    }

    /** WP-156: è in corso la ricerca del segmento successivo. */
    public boolean isSearchingNextSegment() {
        return this.behavior != null && this.behavior.pathManager.isSearchingNext();
    }

    /** WP-156: un messaggio del driver per la diagnostica. */
    public void note(String message) {
        this.trace.event(System.currentTimeMillis(), message);
    }

    /** Cambio di level o disconnect: come {@link #stop}, ma il protocollo dei setback si abbandona (WP-59). */
    private void abandon() {
        if (this.recovery != null) {
            TeoeMapClient.LOGGER.info("Elytra: protocollo dei setback abbandonato (level cambiato o disconnessione)");
            this.trace.event(System.currentTimeMillis(), "protocollo dei setback abbandonato");
            this.recovery = null;
        }
        this.hasDestination = false;
        this.stop();
    }

    // WP-42: per la diagnostica (ElytraDump), main thread
    @Nullable ElytraBehavior behavior() {
        return this.behavior;
    }

    FlightSettings settings() {
        return this.settings;
    }

    boolean packetGlideActive() {
        return this.packetGlide.active();
    }

    boolean takeoffInProgress() {
        return this.takeoff != null;
    }

    /** Il percorso del volo per la mappa (vuoto senza volo); da qualsiasi thread. */
    public List<BlockPos> path() {
        return this.publishedPath;
    }

    /** Il punto mirato nell'ultimo tick, per la mappa; {@code null} se non c'è. */
    public @Nullable BlockPos aimPos() {
        ElytraBehavior b = this.behavior;
        return b == null ? null : b.aimPos();
    }

    /**
     * Quello che il pilota disegna nel mondo (WP-36), da qualsiasi thread: {@link ElytraRenderData#EMPTY} senza volo.
     */
    public ElytraRenderData renderData() {
        ElytraBehavior b = this.behavior;
        return b == null ? ElytraRenderData.EMPTY : b.renderData();
    }

    /** Il punto d'atterraggio scelto, per la mappa; {@code null} se non c'è. */
    public @Nullable BlockPos landingSpot() {
        return this.publishedLandingSpot;
    }

    // ------------------------------------------------------------------ modalità PACKET (WP-41)

    /**
     * Il giocatore è in volo per il pilota: in {@link FlightMode#PACKET} il volo {@code PACKET} attivo e non a terra (il
     * client non plana: il server chiude l'elytra a ogni tick), altrimenti la planata ({@code isFallFlying}).
     */
    boolean isFlying(LocalPlayer player) {
        if (this.settings.flightMode().togglesElytra()) {
            return this.packetGlide.active() && !player.onGround();
        }
        return player.isFallFlying();
    }

    /**
     * WP-157: il giocatore è in volo con l'elytra, chiunque lo guidi: come {@link #isFlying}, ma vale anche la planata del
     * client quando il pilota della mod non vola (motore Baritone).
     */
    public boolean isGliding(LocalPlayer player) {
        return player.isFallFlying() || isFlying(player);
    }

    /**
     * WP-157, le statistiche: {@code listener} riceve sul main thread ogni setback del server arrivato col giocatore in
     * volo, con {@code true} se vola il pilota della mod.
     */
    public static void setSetbackListener(BooleanConsumer listener) {
        setbackListener = listener;
    }

    /**
     * WP-41, all'inizio del tick del pilota: il volo {@code PACKET} parte quando il giocatore plana (decollo finito o
     * elytra aperta in caduta) e resta finché è in aria, fuori dall'acqua (il server non apre l'elytra in acqua) e con
     * un'elytra usabile ({@code canGlideUsing}, come {@code canGlide} del server); manda la correzione dell'ordine.
     */
    private void tickPacketGlide(LocalPlayer player) {
        boolean flying = this.settings.flightMode().togglesElytra()
                && (this.takeoff == null || !this.takeoff.inProgress())
                && canGlideInAir(player)
                && (this.packetGlide.active() || player.isFallFlying());
        if (!flying) {
            this.stopPacketGlide(player);
            return;
        }
        boolean wasActive = this.packetGlide.active();
        if (this.packetGlide.tick(true, player.isFallFlying())) {
            TeoeMapClient.LOGGER.debug("Elytra: elytra aperta sul server a fine tick, comando di correzione (PACKET)");
            sendStartFallFlying(player);
        }
        if (!wasActive) {
            TeoeMapClient.LOGGER.debug("Elytra: volo PACKET attivo");
        }
    }

    /**
     * Ferma il volo {@code PACKET}; se l'elytra sul server è chiusa e il giocatore è ancora in aria la riapre, così
     * plana come dopo uno stop in {@code VANILLA} invece di cadere (l'atterraggio arriva a terra: lì non si riapre).
     */
    private void stopPacketGlide(@Nullable LocalPlayer player) {
        if (!this.packetGlide.active()) {
            return;
        }
        boolean closed = this.packetGlide.stop();
        TeoeMapClient.LOGGER.debug("Elytra: volo PACKET fermo");
        if (closed && player != null && Minecraft.getInstance().getConnection() != null && canGlideInAir(player)) {
            sendStartFallFlying(player);
        }
    }

    /** In aria, fuori dall'acqua, non su un veicolo e con un'elytra usabile: il server può aprire l'elytra. */
    private static boolean canGlideInAir(LocalPlayer player) {
        return !player.onGround() && !player.isInWater() && !player.isPassenger()
                && LivingEntity.canGlideUsing(player.getItemBySlot(EquipmentSlot.CHEST), EquipmentSlot.CHEST);
    }

    /** {@code HEAD} di {@code LocalPlayer.sendPosition} (mixin): in {@code PACKET} apre l'elytra se il server la ha chiusa. */
    public void beforeSendPosition(LocalPlayer player) {
        if (this.packetGlide.beforePosition()) {
            sendStartFallFlying(player);
        }
    }

    /** Uscita da {@code LocalPlayer.sendPosition} (mixin): in {@code PACKET} chiude l'elytra prima del tick del server. */
    public void afterSendPosition(LocalPlayer player) {
        if (this.packetGlide.afterPosition()) {
            sendStartFallFlying(player);
        }
    }

    private static void sendStartFallFlying(LocalPlayer player) {
        player.connection.send(new ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
    }

    // ------------------------------------------------------------------ dai pacchetti e da ElytraBehavior

    /**
     * Da {@code ClientboundPlayerPositionPacket} (main thread). WP-39: il pilota ignora i setback (non si ferma, il
     * decollo non perde il tentativo); resta solo il ritardo dei fuochi in {@code LEGIT} ({@link ElytraBehavior#onSetback}).
     * WP-59: il setback va anche a {@link SetbackWatch}; se conta (opzione accesa, pilota in volo) lo decide il tick.
     */
    public void onSetback() {
        LocalPlayer player = player();
        if (player != null && isGliding(player)) {
            setbackListener.accept(this.behavior != null && isFlying(player)); // WP-157: anche col recupero spento
        }
        this.setbackWatch.onSetback(this.ticks);
        if (this.behavior != null) {
            TeoeMapClient.LOGGER.debug("Elytra: setback del server ({})", this.settings.flightMode());
            this.behavior.onSetback();
        }
    }

    /** {@link ElytraBehavior} non ha trovato il percorso verso la destinazione (main thread). */
    void onPathFailed(ElytraBehavior from) {
        if (this.behavior == from && from.pathManager.getPath().isEmpty()) {
            this.status = Status.PATH_FAILED;
        }
    }

    /**
     * WP-156: dall'ultimo nodo del percorso, lontano dalla meta, nessun modo di cercare trova altro (main thread). Il
     * driver riparte dalla posizione del giocatore; il pilota intanto continua sul percorso che ha.
     */
    void onSegmentFailed(ElytraBehavior from) {
        if (this.behavior != from) {
            return;
        }
        this.status = Status.PATH_FAILED;
        if (this.goingToLandingSpot) {
            this.landingSpotIsBad(from.destination);
        }
    }

    /** WP-156: segmento trovato (main thread), per esempio da un nodo diverso dopo un ricalcolo. */
    void onSegmentFound(ElytraBehavior from) {
        if (this.behavior == from && this.status == Status.PATH_FAILED) {
            this.status = Status.WORKING;
        }
    }

    /** {@link ElytraBehavior} voleva un fuoco e non ce n'è. */
    void onNoFireworks() {
        long now = System.currentTimeMillis();
        if (now - this.lastNoFireworksMessage >= NO_FIREWORKS_MESSAGE_MILLIS) {
            this.lastNoFireworksMessage = now;
            message(Component.translatable("teoe_map.elytra.no_fireworks").withStyle(ChatFormatting.RED), false);
        }
    }

    public void landingSpotIsBad(BlockPos endPos) {
        badLandingSpots.add(endPos);
        goingToLandingSpot = false;
        this.landingSpot = null;
        this.publishedLandingSpot = null;
        this.landingSearchState = null;
        this.landingRetry.reset();
        this.state = State.FLYING;
    }

    // ------------------------------------------------------------------ tick

    private void onStartTick(Minecraft mc) {
        this.ticks++;
        // la velocità impostata vale un tick: se il pilota non la imposta di nuovo, torna la planata
        ElytraMotion.clear();
        if (this.recovery != null) {
            if (mc.player == null) {
                this.recovery = null;
            } else {
                this.tickRecovery(mc.player);
                return;
            }
        }
        ElytraBehavior behavior = this.behavior;
        if (behavior == null || mc.player == null || mc.level == null) {
            // pilota fermo senza stop() (fallito, atterrato): niente più comandi dell'elytra
            this.stopPacketGlide(mc.player);
            return;
        }
        if (ElytraWorld.current() != behavior.npfContext) {
            // contesto chiuso o ricreato (level cambiato, impostazioni del pathfinder cambiate)
            TeoeMapClient.LOGGER.info("Elytra: il contesto del pathfinder è cambiato, il pilota si ferma");
            this.stop();
            return;
        }
        this.settings = FlightSettings.fromConfig(TeoeMapConfig.get());
        behavior.setSettings(this.settings);
        LocalPlayer player = mc.player;
        boolean counting = this.settings.setbackRecovery() && this.status == Status.WORKING && !player.onGround()
                && (this.takeoff == null || !this.takeoff.inProgress());
        if (this.setbackWatch.onTick(this.ticks, player.getX(), player.getZ(), counting)) {
            this.startRecovery(player);
            return;
        }
        this.onTick(mc.player);
        this.publishedPath = this.behavior == null ? List.of() : List.copyOf(this.behavior.pathManager.getPath());
    }

    private void onEndTick(Minecraft mc) {
        if (this.behavior != null && mc.player != null && mc.level != null) {
            this.behavior.onPostTick();
        }
    }

    private void onTick(LocalPlayer player) {
        this.tickPacketGlide(player);
        this.behavior.onTick();

        boolean safetyLanding = false;
        if (isFlying(player) && shouldLandForSafety()) {
            if (this.settings.allowEmergencyLand()) {
                if (!this.emergency) {
                    message(Component.translatable("teoe_map.elytra.emergency_landing").withStyle(ChatFormatting.YELLOW), false);
                    TeoeMapClient.LOGGER.info("Elytra: atterraggio d'emergenza, pochi fuochi o elytra quasi rotta");
                }
                this.emergency = true;
                safetyLanding = true;
            } else {
                TeoeMapClient.LOGGER.debug("Elytra: pochi fuochi o elytra quasi rotta, ma l'atterraggio d'emergenza è spento");
            }
        }
        // WP-156: a coda finita nessuno ritenta, quindi un percorso che non va avanti finisce qui
        final boolean landHere = this.unattended && this.status == Status.PATH_FAILED;
        if (isFlying(player) && this.state != State.LANDING && (this.behavior.pathManager.isComplete() || safetyLanding || landHere)) {
            final BlockPos last = this.behavior.pathManager.path.getLast();
            if (last != null && (player.position().distanceToSqr(Vec3.atCenterOf(last)) < (LANDING_SEARCH_DISTANCE * LANDING_SEARCH_DISTANCE) || safetyLanding) && (!goingToLandingSpot || (safetyLanding && this.landingSpot == null))
                    && this.landingRetry.ready(this.ticks)) {
                if (this.landingRetry.announce()) {
                    TeoeMapClient.LOGGER.info("Elytra: percorso completo, cerco un punto d'atterraggio sicuro");
                }
                BlockPos landingSpot = findSafeLandingSpot(ElytraWorld.playerFeet(player));
                // if this fails we will just keep orbiting the last node until we run out of rockets or the user intervenes
                if (landingSpot != null) {
                    TeoeMapClient.LOGGER.info("Elytra: punto d'atterraggio possibile in {}", landingSpot.toShortString());
                    this.pathTo0(landingSpot, true);
                    this.landingSpot = landingSpot;
                    this.publishedLandingSpot = landingSpot;
                    this.goingToLandingSpot = true;
                } else {
                    this.goingToLandingSpot = false;
                }
            }

            if (last != null && player.position().distanceToSqr(Vec3.atCenterOf(last)) < 1) {
                // we are goingToLandingSpot and we are in the last node of the path
                if (this.goingToLandingSpot && landingSpot != null) {
                    this.state = State.LANDING;
                    TeoeMapClient.LOGGER.info("Elytra: sopra il punto d'atterraggio, atterro");
                }
            }
        }

        if (this.state == State.LANDING) {
            final BlockPos endPos = this.landingSpot != null ? this.landingSpot : behavior.pathManager.path.getLast();
            if (isFlying(player) && endPos != null) {
                Vec3 from = player.position();
                Vec3 to = new Vec3(((double) endPos.getX()) + 0.5, from.y, ((double) endPos.getZ()) + 0.5);
                Rotation rotation = RotationUtils.calcRotationFromVec3d(from, to, RotationControl.playerRotations());
                RotationControl.updateTarget(new Rotation(rotation.getYaw(), 0), FlightSettings.FREE_LOOK); // this will be overwritten, probably, by behavior tick

                if (player.position().y < endPos.getY() - this.landingColumnHeight) {
                    TeoeMapClient.LOGGER.info("Elytra: punto d'atterraggio non valido, ne cerco un altro");
                    landingSpotIsBad(endPos);
                }
            }
        }

        if (this.takeoff != null && this.takeoff.inProgress()) {
            // dal salto alla fine del mantenimento comanda la sequenza del decollo, anche quando plana già
            this.runTakeoff(player);
            return;
        }

        if (isFlying(player)) {
            this.takeoff = null;
            behavior.landingMode = this.state == State.LANDING;
            ElytraInput.clearAll();
            if (this.behavior.npfContext.tryAcquireReadLock()) {
                try {
                    behavior.tick();
                } finally {
                    this.behavior.npfContext.releaseReadLock();
                }
            } else if (this.settings.flightMode().setsVelocity()) {
                // contesto occupato da una scrittura (ricerca con previsione, impacchettamento): si vola con i raggi
                // sul level invece di fermarsi
                behavior.tickDirectWithoutContext();
            }
            // LEGIT con il free look: un tick senza bersaglio (contesto occupato da una scrittura, nessuna soluzione)
            // faceva planare verso la telecamera; si tiene la rotazione del tick precedente
            if (!this.settings.flightMode().setsVelocity()) {
                RotationControl.holdLastTarget();
            }
            return;
        } else if (this.state == State.LANDING) {
            if (player.getDeltaMovement().multiply(1, 0, 1).length() > 0.001) {
                TeoeMapClient.LOGGER.debug("Elytra: atterrato, aspetto che la velocità si azzeri");
                ElytraInput.force(ElytraInput.Key.SNEAK, true);
                return;
            }
            boolean wasEmergency = this.emergency;
            ElytraInput.clearAll();
            this.onLostControl();
            this.emergency = false;
            if (wasEmergency) {
                message(Component.translatable("teoe_map.elytra.emergency_landed").withStyle(ChatFormatting.YELLOW), false);
                this.status = Status.FAILED;
            } else {
                message(Component.translatable("teoe_map.elytra.landed"), false);
                this.status = Status.IDLE;
            }
            return;
        }

        this.state = State.START_FLYING;
        // Decollo automatico (WP-34): da terra o dalla lava (WP-39), quando c'è il primo segmento del percorso (serve la sua
        // direzione)
        if (this.takeoff != null || (this.settings.autoTakeoff() && (player.onGround() || player.isInLava())
                && !this.behavior.pathManager.getPath().isEmpty())) {
            if (this.runTakeoff(player)) {
                return;
            }
        }

        // Senza decollo automatico, in attesa del percorso o in aria: il giocatore salta da sé, il pilota apre l'elytra
        // in caduta
        ElytraInput.clearAll();
        // TODO 1.21.5: replace `player.getDeltaMovement().y < -0.377` with `player.fallDistance > 1.0f` (Baritone)
        if (player.getDeltaMovement().y < -0.377) {
            ElytraInput.force(ElytraInput.Key.JUMP, true);
        } else if (player.onGround() && this.takeoff == null && !this.settings.autoTakeoff() && this.readyHintTicks-- <= 0) {
            this.readyHintTicks = READY_HINT_TICKS;
            message(Component.translatable("teoe_map.elytra.ready"), true);
        }
    }

    // ------------------------------------------------------------------ setback continui (WP-59)

    /**
     * Il server blocca il volo con i setback ({@link SetbackWatch}): il pilota si sospende (comportamento distrutto ma
     * stato {@link Status#WORKING}, così il driver non conta un fallimento) e parte il protocollo.
     */
    private void startRecovery(LocalPlayer player) {
        this.recoveries++;
        TeoeMapClient.LOGGER.info("Elytra: setback continui per {} tick, protocollo {}: tolgo e rimetto l'elytra",
                SetbackWatch.STUCK_TICKS, this.recoveries);
        this.trace.event(System.currentTimeMillis(), "setback continui, protocollo " + this.recoveries);
        message(Component.translatable("teoe_map.elytra.setback_recovery.start").withStyle(ChatFormatting.YELLOW), false);
        ElytraMotion.clear();
        this.stopPacketGlide(player);
        this.onLostControl();
        ElytraInput.clearAll();
        RotationControl.clearTarget();
        this.recovery = new SetbackRecovery(new RecoveryActions());
    }

    private void tickRecovery(LocalPlayer player) {
        SetbackRecovery recovery = this.recovery;
        SetbackRecovery.Outcome outcome = recovery.tick(new RecoveryPlayer(player, this.settings.minimumDurability()));
        if (outcome == SetbackRecovery.Outcome.RUNNING) {
            return;
        }
        this.recovery = null;
        this.setbackWatch.reset();
        switch (outcome) {
            case RESTORED -> {
                TeoeMapClient.LOGGER.info("Elytra: elytra rimessa, riparto verso {} {}", this.destinationX, this.destinationZ);
                message(Component.translatable("teoe_map.elytra.setback_recovery.done"), true);
                this.restartAfterRecovery();
            }
            case NO_SPACE -> {
                TeoeMapClient.LOGGER.info("Elytra: inventario pieno, non tolgo l'elytra");
                if (!this.noSpaceReported) {
                    this.noSpaceReported = true;
                    message(Component.translatable("teoe_map.elytra.setback_recovery.no_space").withStyle(ChatFormatting.RED), false);
                }
                this.restartAfterRecovery();
            }
            case SKIPPED -> {
                TeoeMapClient.LOGGER.debug("Elytra: protocollo dei setback saltato ({})", recovery.skipReason());
                this.restartAfterRecovery();
            }
            case NO_ELYTRA -> {
                TeoeMapClient.LOGGER.warn("Elytra: l'elytra tolta non si trova più, il pilota si ferma");
                this.fail("teoe_map.elytra.setback_recovery.no_elytra");
            }
            case CANCELLED -> TeoeMapClient.LOGGER.info("Elytra: protocollo dei setback finito dopo lo stop, elytra nel petto");
            default -> {
            }
        }
    }

    private void restartAfterRecovery() {
        if (this.hasDestination && this.status == Status.WORKING) {
            this.restartTo(this.destinationX, this.destinationZ);
        }
    }

    /** Il giocatore come lo vede {@link SetbackRecovery}. */
    private record RecoveryPlayer(LocalPlayer player, int minimumDurability) implements SetbackRecovery.PlayerState {
        @Override
        public SetbackRecovery.Item chest() {
            return kind(this.player.getItemBySlot(EquipmentSlot.CHEST));
        }

        @Override
        public SetbackRecovery.Item inventory(int index) {
            return kind(this.player.getInventory().getNonEquipmentItems().get(index));
        }

        @Override
        public boolean canClick() {
            return this.player.containerMenu == this.player.inventoryMenu && this.player.containerMenu.getCarried().isEmpty();
        }

        @Override
        public double y() {
            return this.player.getY();
        }

        private SetbackRecovery.Item kind(ItemStack stack) {
            if (stack.isEmpty()) {
                return SetbackRecovery.Item.EMPTY;
            }
            if (stack.getItem() != Items.ELYTRA) {
                return SetbackRecovery.Item.OTHER;
            }
            // come findGoodElytra di ElytraBehavior
            return stack.getMaxDamage() - stack.getDamageValue() > this.minimumDurability
                    ? SetbackRecovery.Item.GOOD_ELYTRA : SetbackRecovery.Item.WORN_ELYTRA;
        }
    }

    /** I click del protocollo sulla finestra dell'inventario, come lo scambio dell'elytra. */
    private final class RecoveryActions implements SetbackRecovery.Actions {
        @Override
        public void click(int menuSlot) {
            LocalPlayer player = player();
            if (player != null) {
                Inventory.pickup(player.inventoryMenu.containerId, menuSlot, 0, player);
            }
        }

        @Override
        public void trace(String message) {
            TeoeMapClient.LOGGER.debug("Elytra: {}", message);
            ElytraPilot.this.trace.event(System.currentTimeMillis(), message);
        }
    }

    // ------------------------------------------------------------------ decollo automatico (WP-34)

    /**
     * Un tick del decollo; {@code true} se in questo tick non deve fare altro nessuno (sequenza in corso, conclusa o
     * fallita, o attesa tra due tentativi a terra o nella lava). Tra un tentativo e l'altro in aria risponde
     * {@code false}: se il giocatore sta cadendo il pilota apre l'elytra come nel WP-33.
     */
    private boolean runTakeoff(LocalPlayer player) {
        if (this.takeoff == null) {
            this.takeoff = new TakeoffSequence(new TakeoffActions(player), this.settings.flightMode().usesFireworks());
            this.takeoffHintTicks = 0;
        }
        TakeoffSequence sequence = this.takeoff;
        switch (sequence.tick(new TakeoffPlayer(player))) {
            case DONE -> {
                TeoeMapClient.LOGGER.info("Elytra: decollo riuscito al tentativo {}", sequence.attempt());
                this.takeoff = null;
                return true;
            }
            case FAILED -> {
                String key = sequence.failureKey();
                TeoeMapClient.LOGGER.info("Elytra: decollo non riuscito ({})", key);
                this.takeoff = null;
                this.fail(key != null ? key : TakeoffSequence.KEY_FAILED);
                return true;
            }
            case RUNNING -> {
                if (sequence.inProgress() && this.takeoffHintTicks-- <= 0) {
                    this.takeoffHintTicks = TAKEOFF_HINT_TICKS;
                    message(Component.translatable("teoe_map.elytra.takeoff.running", sequence.attempt()), true);
                }
                return sequence.inProgress()
                        || (sequence.waitingToRetry() && (player.onGround() || player.isInLava()));
            }
        }
        return false;
    }

    /** Lo stato del giocatore per la sequenza. */
    private record TakeoffPlayer(LocalPlayer player) implements TakeoffSequence.PlayerState {
        @Override
        public boolean onGround() {
            return this.player.onGround();
        }

        @Override
        public boolean fallFlying() {
            return this.player.isFallFlying();
        }

        @Override
        public double verticalSpeed() {
            return this.player.getDeltaMovement().y;
        }

        @Override
        public boolean inLava() {
            return this.player.isInLava();
        }
    }

    /** Le azioni della sequenza sul giocatore, sul pilota e sul comportamento del volo. */
    private final class TakeoffActions implements TakeoffSequence.Actions {
        private final LocalPlayer player;

        TakeoffActions(LocalPlayer player) {
            this.player = player;
        }

        @Override
        public @Nullable String checkBeforeJump() {
            ClientLevel level = level();
            if (level == null || level.dimension() != Level.NETHER) {
                return "teoe_map.elytra.not_nether";
            }
            if (shouldLandForSafety()) {
                return "teoe_map.elytra.cannot_start";
            }
            if (ElytraPilot.this.settings.flightMode().usesFireworks() && !ElytraBehavior.hasUsableFireworks(this.player)) {
                return "teoe_map.elytra.no_fireworks";
            }
            // WP-39: dalla lava si decolla (tryToStartFallFlying rifiuta solo l'acqua)
            if (this.player.isInWater()) {
                return "teoe_map.elytra.takeoff.in_water";
            }
            if (this.player.isPassenger()) {
                return "teoe_map.elytra.takeoff.vehicle";
            }
            if (this.player.onClimbable()) {
                return "teoe_map.elytra.takeoff.climbing";
            }
            if (this.player.hasEffect(MobEffects.LEVITATION)) {
                return "teoe_map.elytra.takeoff.levitation";
            }
            return null;
        }

        @Override
        public TakeoffPlanner.Plan plan(double startHeight) {
            ClientLevel level = level();
            long start = System.nanoTime();
            TakeoffPlanner.Plan plan = TakeoffPlanner.plan(this.player.position(), startHeight,
                    ElytraPilot.this.behavior.pathManager.getPath(), this.player.getYRot(),
                    box -> level.noCollision(this.player, box));
            TeoeMapClient.LOGGER.info("Elytra: decollo {} yaw {} pitch {} partenza +{} ({} µs)", plan.outcome(),
                    plan.yaw(), plan.pitch(), startHeight, (System.nanoTime() - start) / 1000);
            return plan;
        }

        @Override
        public void aim(float yaw, float pitch) {
            RotationControl.updateTarget(new Rotation(yaw, pitch), FlightSettings.FREE_LOOK);
        }

        @Override
        public void jump(boolean pressed) {
            // anche "rilasciato" deve valere sulla tastiera: un salto tenuto dal giocatore impedirebbe la nuova pressione
            ElytraInput.takeOver(true);
            ElytraInput.force(ElytraInput.Key.JUMP, pressed);
        }

        @Override
        public boolean useFirework(float yaw, float pitch) {
            return ElytraPilot.this.behavior.useTakeoffFirework(new Rotation(yaw, pitch));
        }

        @Override
        public void release() {
            ElytraInput.clearAll();
            RotationControl.clearTarget();
        }
    }

    // ------------------------------------------------------------------ dal processo di Baritone

    private void pathTo0(BlockPos destination, boolean appendDestination) {
        if (player() == null) {
            return;
        }
        this.onLostControl();
        NetherPathfinderContext context = ElytraWorld.acquire();
        if (context == null) {
            fail("teoe_map.elytra.not_nether");
            return;
        }
        this.behavior = new ElytraBehavior(this, context, destination, appendDestination);
        this.behavior.setSettings(this.settings);
        this.status = Status.WORKING;
        this.behavior.pathTo();
    }

    private void onLostControl() {
        TakeoffSequence sequence = this.takeoff;
        this.takeoff = null;
        if (sequence != null) {
            sequence.cancel();
        }
        this.state = State.START_FLYING;
        this.goingToLandingSpot = false;
        this.landingSpot = null;
        this.publishedLandingSpot = null;
        this.landingSearchState = null;
        this.landingRetry.reset();
        this.publishedPath = List.of();
        ElytraBehavior b = this.behavior;
        if (b != null) {
            this.behavior = null;
            b.destroy();
        }
    }

    /** Nel Nether senza volo sopra il tetto ({@code isSupportedPos} di Baritone con {@code elytraAllowAboveRoof} spento). */
    private static boolean isSupportedPos(BlockPos pos) {
        ClientLevel level = level();
        final int minY = level.dimensionType().minY();
        return pos.getY() >= minY && pos.getY() < NetherPathfinderContext.NETHER_ROOF_HEIGHT - 1;
    }

    private boolean shouldLandForSafety() {
        LocalPlayer player = player();
        ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
        if (chest.getItem() != Items.ELYTRA || chest.getMaxDamage() - chest.getDamageValue() < this.settings.minimumDurability()) {
            // elytrabehavior replaces when durability <= minimumDurability, so if durability < minimumDurability then we can reasonably assume that the elytra will soon be broken without replacement
            return true;
        }
        if (!this.settings.flightMode().usesFireworks()) {
            // WP-37: senza fuochi conta solo l'elytra
            return false;
        }

        NonNullList<ItemStack> inv = player.getInventory().getNonEquipmentItems();
        int qty = 0;
        for (int i = 0; i < 36; i++) {
            if (ElytraBehavior.isFireworks(inv.get(i))) {
                qty += inv.get(i).getCount();
            }
        }
        return qty <= this.settings.minFireworksBeforeLanding();
    }

    private BlockPos findSafeLandingSpot(BlockPos start) {
        ClientLevel level = level();
        final boolean useHeightmap = player().getY() > level.getHeight(Heightmap.Types.MOTION_BLOCKING, start.getX(), start.getZ());
        if (this.landingSearchState == null || !this.landingSearchState.isCompatible(start, useHeightmap)) {
            this.landingSearchState = new LandingSearch(new LevelTerrain(level), start, this.behavior.destination, useHeightmap, this.badLandingSpots);
        } else {
            this.landingSearchState.updateStartPosition(start);
        }
        BlockPos landingSpot = this.landingSearchState.advance(System.nanoTime() + LandingSearch.LANDING_SEARCH_BUDGET_NANOS, start.getY());
        if (landingSpot != null) {
            this.landingColumnHeight = this.landingSearchState.landingColumnHeight();
        }
        if (landingSpot != null || this.landingSearchState.isExhausted()) {
            if (landingSpot == null) {
                this.landingRetry.onExhausted(this.ticks);
            }
            this.landingSearchState = null;
        }
        return landingSpot;
    }

    /** {@code isSafeBlock} di Baritone. */
    static boolean isSafeBlock(Block block) {
        return block == Blocks.NETHERRACK || block == Blocks.GRAVEL || block == Blocks.SOUL_SAND || block == Blocks.SOUL_SOIL || (block == Blocks.NETHER_BRICKS && FlightSettings.ALLOW_LAND_ON_NETHER_FORTRESS)
                || block == Blocks.STONE || block == Blocks.DEEPSLATE || block == Blocks.GRASS_BLOCK || block == Blocks.SAND || block == Blocks.RED_SAND || block == Blocks.TERRACOTTA
                || block == Blocks.SNOW || block == Blocks.ICE || block == Blocks.MYCELIUM || block == Blocks.PODZOL
                || block == Blocks.DARK_OAK_LEAVES || block == Blocks.JUNGLE_LEAVES
                || block == Blocks.END_STONE || block == Blocks.BEDROCK
                || block == Blocks.OBSIDIAN || block == Blocks.COBBLESTONE;
    }

    /** Il level come lo vede {@link LandingSearch}. */
    private record LevelTerrain(ClientLevel level) implements LandingSearch.Terrain {
        @Override
        public Kind kind(int x, int y, int z) {
            Block block = level.getBlockState(new BlockPos(x, y, z)).getBlock();
            if (block == Blocks.AIR) {
                return Kind.AIR;
            }
            if (block instanceof AirBlock) {
                return Kind.OTHER_AIR;
            }
            return isSafeBlock(block) ? Kind.SAFE : Kind.OTHER;
        }

        @Override
        public boolean isChunkLoaded(int chunkX, int chunkZ) {
            return level.getChunkSource().hasChunk(chunkX, chunkZ);
        }

        @Override
        public int motionBlockingHeight(int x, int z) {
            return level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
        }

        @Override
        public int minY() {
            return level.dimensionType().minY();
        }

        @Override
        public int maxYExclusive() {
            // isInBounds di Baritone nel Nether senza volo sopra il tetto
            return NetherPathfinderContext.NETHER_ROOF_HEIGHT - 1;
        }
    }

    // ------------------------------------------------------------------ utilità

    private void fail(String key) {
        this.trace.event(System.currentTimeMillis(), "fallito: " + key);
        this.onLostControl();
        this.status = Status.FAILED;
        message(Component.translatable(key).withStyle(ChatFormatting.RED), false);
    }

    private static void message(Component text, boolean actionBar) {
        LocalPlayer player = player();
        if (player != null) {
            Client.displayClientMessage(player, text, actionBar);
        }
    }

    private static @Nullable LocalPlayer player() {
        return Minecraft.getInstance().player;
    }

    private static @Nullable ClientLevel level() {
        return Minecraft.getInstance().level;
    }
}
