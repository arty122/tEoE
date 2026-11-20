/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706): la decisione di
 * PathManager.pathfindAroundObstacles di ElytraBehavior.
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

package com.teoe.map.elytra;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.OptionalInt;

/**
 * Il controllo degli ostacoli del percorso del pilota (WP-38), in Java puro: a ogni tick dice se il percorso va
 * ricalcolato e fino a dove. È {@code pathfindAroundObstacles} di Baritone con tre differenze:
 * <ul>
 * <li>un nodo vicino "nel muro" (l'hitbox con i piedi sul nodo tocca un blocco) porta a un ricalcolo, al
 * massimo ogni {@link #IN_WALL_RECALC_INTERVAL} tick, invece di un'uscita silenziosa prima di ogni altro controllo (con
 * il volo {@code VANILLA}, fermo in aria, il nodo vicino non cambiava più e il pilota restava fermo per sempre);</li>
 * <li>i tratti tra i nodi si provano con l'hitbox (raggio centrale + la griglia di {@link HitboxRays}, come il volo)
 * invece che con un raggio
 * solo: i nodi hanno coordinate intere, i tratti corrono lungo gli spigoli dei blocchi e il raggio vede solo il blocco
 * verso +x/+y/+z dei quattro attorno allo spigolo. Oltre {@link #HITBOX_NODES} nodi dal vicino, raggio solo (costo);</li>
 * <li>{@link #HOVER_RECALC_TICKS} tick fermi in aria per un ostacolo (volo {@code VANILLA}) → ricalcolo.</li>
 * </ul>
 * L'hitbox è quella del giocatore in volo, con l'altezza della modalità ({@link Player#hitboxHeight()}, WP-48: in
 * {@code PACKET} quella in piedi, 1,8). Il mondo arriva come {@link World} (nel gioco i raggi del pathfinder sotto il read lock del contesto, nei test un
 * {@code NetherPathfinder}). Lo stato tra un tick e l'altro è solo l'ultimo ricalcolo per il nodo nel muro.
 */
public final class PathObstacles {
    /** Tick minimi tra due ricalcoli per il nodo vicino nel muro: un ricalcolo che fallisce non si ripete a ogni tick. */
    public static final int IN_WALL_RECALC_INTERVAL = 20;
    /** Tick di fila fermi in aria per un ostacolo (volo {@code VANILLA}) prima del ricalcolo. */
    public static final int HOVER_RECALC_TICKS = 20;
    /** Tick senza progressi prima del ricalcolo (Baritone). */
    static final int NO_PROGRESS_TICKS = 100;
    /** Tratti provati con l'hitbox dal nodo vicino in poi; oltre, un raggio solo (come {@code visibleRange}). */
    static final int HITBOX_NODES = 100;
    /**
     * WP-42: un tratto più lungo di così è un percorso rotto (i nodi dell'A* sono centri di cubi adiacenti di lato
     * 4..16, a meno di ~18 blocchi; una giuntura di ricalcolo sta sotto i ~32).
     */
    static final double MAX_TRACT_LENGTH = 48;
    /** Mezzo lato dell'hitbox del giocatore (0,6 in x e z, piedi alla base; l'altezza dipende dalla modalità). */
    static final double HALF_WIDTH = 0.3;

    /** Il mondo visto dal controllo. */
    public interface World {
        /** Un raggio solo da {@code start} a {@code dest} ({@code clearView}): {@code true} se libero. */
        boolean clearView(Vec3 start, Vec3 dest);

        /**
         * L'hitbox alta {@code height} con i piedi su {@code start} va in linea retta fino a {@code dest} senza toccare
         * blocchi (raggio centrale + la griglia di {@link HitboxRays}, senza margine).
         */
        boolean hitboxClear(Vec3 start, Vec3 dest, double height);

        /** Il blocco è solido nella mappa del pathfinder. */
        boolean isSolid(int x, int y, int z);

        /** Il contesto ha il chunk vero, arrivato dal server (non la previsione). */
        boolean hasChunk(int chunkX, int chunkZ);
    }

    /**
     * Il giocatore in questo tick.
     *
     * @param feet               la posizione (piedi)
     * @param eyes               gli occhi
     * @param feetBlock          il blocco dei piedi ({@code ElytraWorld.playerFeet}), per la regola del "large backtrack"
     * @param landing            il pilota sta atterrando (niente regola dei tick senza progressi)
     * @param ticksNearUnchanged tick in planata senza che il nodo più avanti raggiunto cambi
     * @param blockedHoverTicks  tick di fila fermi in aria per un ostacolo (solo volo {@code VANILLA})
     * @param insideNonColliding WP-42: l'hitbox tocca un blocco solido per il pathfinder ma senza collisione (liane):
     *                           da lì dentro ogni raggio è bloccato, quindi niente regola dei nodi non visibili
     * @param hitboxHeight       WP-48: l'altezza dell'hitbox in volo ({@link FlightMode#hitboxHeight()}), per il nodo
     *                           nel muro e i tratti
     */
    public record Player(Vec3 feet, Vec3 eyes, BlockPos feetBlock, boolean landing, int ticksNearUnchanged,
                         int blockedHoverTicks, boolean insideNonColliding, double hitboxHeight) {
    }

    /** Perché si ricalcola. */
    public enum Reason {
        NONE,
        /** {@link #NO_PROGRESS_TICKS} tick senza progressi. */
        NO_PROGRESS,
        /** Il nodo vicino è dentro un blocco. */
        IN_WALL,
        /** Un tratto tra due nodi tocca un blocco. */
        OBSTACLE,
        /** Nessun nodo visibile dal giocatore (non con il giocatore dentro un blocco senza collisione, WP-42). */
        NOT_VISIBLE,
        /** Fermo in aria per un ostacolo da {@link #HOVER_RECALC_TICKS} tick. */
        HOVER,
        /** WP-42: due nodi di fila più lontani di {@link #MAX_TRACT_LENGTH}: si ricalcola fino alla meta. */
        BROKEN
    }

    /**
     * Cosa fare.
     *
     * @param reason   il motivo ({@link Reason#NONE}: niente)
     * @param upToIncl ricalcolo dal giocatore fino a questo nodo (poi il resto del percorso); vuoto: fino alla meta
     * @param blockage il nodo dove il percorso è bloccato ({@link Reason#OBSTACLE}, {@link Reason#IN_WALL}), per il log
     */
    public record Action(Reason reason, OptionalInt upToIncl, @Nullable BlockPos blockage) {
        public static final Action NONE = new Action(Reason.NONE, OptionalInt.empty(), null);

        public boolean recalculate() {
            return this.reason != Reason.NONE;
        }
    }

    private final World world;
    private long lastInWallRecalc = Long.MIN_VALUE / 2;
    private long lastBrokenRecalc = Long.MIN_VALUE / 2;

    public PathObstacles(World world) {
        this.world = world;
    }

    /**
     * Il controllo di un tick.
     *
     * @param path          i nodi del percorso
     * @param near          il nodo più vicino al giocatore
     * @param destination   la meta (già corretta per il tetto)
     * @param recalculating un ricalcolo è già in corso: niente
     * @param tick          il tick corrente, per l'intervallo dei ricalcoli nel muro
     */
    public Action check(List<BlockPos> path, int near, BlockPos destination, Player player, boolean recalculating,
                        long tick) {
        if (recalculating || path.isEmpty()) {
            return Action.NONE;
        }
        final int rangeStartIncl = near;
        int rangeEndExcl = near;
        while (rangeEndExcl < path.size()
                && this.world.hasChunk(path.get(rangeEndExcl).getX() >> 4, path.get(rangeEndExcl).getZ() >> 4)) {
            rangeEndExcl++;
        }
        // rangeEndExcl now represents an index either not in the path, or just outside render distance
        if (rangeStartIncl >= rangeEndExcl) {
            // not loaded yet?
            return Action.NONE;
        }
        final OptionalInt rangeEnd = OptionalInt.of(rangeEndExcl - 1);

        // WP-42: un salto nel percorso (fino al tratto che esce dai chunk veri e ai nodi che il volo guarda avanti; non
        // l'ultimo tratto, che può essere la destinazione dell'atterraggio aggiunta dopo un raggio libero). Un ricalcolo
        // fino a un nodo dopo il salto lo terrebbe: si ricalcola fino alla meta, al massimo ogni IN_WALL_RECALC_INTERVAL
        final int brokenEnd = Math.min(path.size() - 2, Math.max(rangeEndExcl, near + VanillaFlight.LOOKAHEAD_NODES));
        for (int i = rangeStartIncl; i < brokenEnd; i++) {
            if (path.get(i).distSqr(path.get(i + 1)) > MAX_TRACT_LENGTH * MAX_TRACT_LENGTH) {
                if (tick - this.lastBrokenRecalc < IN_WALL_RECALC_INTERVAL) {
                    break;
                }
                this.lastBrokenRecalc = tick;
                return new Action(Reason.BROKEN, OptionalInt.empty(), path.get(i));
            }
        }

        if (!player.landing() && player.ticksNearUnchanged() > NO_PROGRESS_TICKS) {
            return new Action(Reason.NO_PROGRESS, rangeEnd, null);
        }

        final BlockPos nearPos = path.get(rangeStartIncl);
        if (this.inWall(nearPos, player.hitboxHeight())) {
            // Baritone usciva qui ("previous iterations of this function SHOULD have fixed this by now"): da fermi in
            // aria il nodo vicino non cambia più e nessun ricalcolo arrivava
            if (tick - this.lastInWallRecalc < IN_WALL_RECALC_INTERVAL) {
                return Action.NONE;
            }
            this.lastInWallRecalc = tick;
            return new Action(Reason.IN_WALL, rejoin(path, rangeEndExcl, destination, player), nearPos);
        }

        boolean canSeeAny = false;
        for (int i = rangeStartIncl; i < rangeEndExcl - 1; i++) {
            final Vec3 node = vec(path.get(i));
            // once we can see one node there's no point casting two more rays to every node after it
            if (!canSeeAny && (this.world.clearView(player.feet(), node) || this.world.clearView(player.eyes(), node))) {
                canSeeAny = true;
            }
            final Vec3 next = vec(path.get(i + 1));
            final boolean clear = i - rangeStartIncl < HITBOX_NODES
                    ? this.world.hitboxClear(node, next, player.hitboxHeight())
                    : this.world.clearView(node, next);
            if (!clear) {
                // obstacle. where do we return to pathing?
                return new Action(Reason.OBSTACLE, rejoin(path, rangeEndExcl, destination, player), path.get(i));
            }
        }
        // WP-42: dentro le liane i raggi del pathfinder partono da un blocco solido e non vedono nulla; il volo usa i
        // raggi del level e ne esce, ricalcolare a ogni tick non servirebbe
        if (!canSeeAny && !player.insideNonColliding() && rangeStartIncl < rangeEndExcl - 2) {
            return new Action(Reason.NOT_VISIBLE, rangeEnd, null);
        }
        if (player.blockedHoverTicks() >= HOVER_RECALC_TICKS) {
            return new Action(Reason.HOVER, rangeEnd, null);
        }
        return Action.NONE;
    }

    /**
     * Dove il ricalcolo torna sul percorso: dopo l'ultimo nodo nei chunk veri se è più vicino alla meta del giocatore,
     * altrimenti ("large backtrack") fino alla meta: tornare al percorso scaverebbe la buca più a fondo.
     */
    private static OptionalInt rejoin(List<BlockPos> path, int rangeEndExcl, BlockPos destination, Player player) {
        return path.get(rangeEndExcl - 1).distSqr(destination) < player.feetBlock().distSqr(destination)
                ? OptionalInt.of(rangeEndExcl - 1)
                : OptionalInt.empty();
    }

    /**
     * L'hitbox alta {@code height} con i piedi sul punto del nodo (centrata in x e z) tocca un blocco solido. Il punto è
     * uno spigolo tra otto blocchi: l'hitbox tocca i quattro sopra (x − 1..x, z − 1..z) per tutta l'altezza, non quelli
     * sotto (solo la faccia).
     */
    boolean inWall(BlockPos node, double height) {
        final int minX = Mth.floor(node.getX() - HALF_WIDTH);
        final int maxX = Mth.ceil(node.getX() + HALF_WIDTH) - 1;
        final int minZ = Mth.floor(node.getZ() - HALF_WIDTH);
        final int maxZ = Mth.ceil(node.getZ() + HALF_WIDTH) - 1;
        final int minY = node.getY();
        final int maxY = Mth.ceil(node.getY() + height) - 1;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (this.world.isSolid(x, y, z)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Il punto del nodo, come {@code NetherPath.getVec}. */
    static Vec3 vec(BlockPos pos) {
        return new Vec3(pos.getX(), pos.getY(), pos.getZ());
    }
}
