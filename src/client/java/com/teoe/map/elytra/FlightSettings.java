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

package com.teoe.map.elytra;

import com.teoe.map.config.TeoeMapConfig;

/**
 * Le impostazioni del volo (WP-33) che in Baritone stavano in {@code Baritone.settings()}: quelle della config della
 * mod (categoria <i>Elytra</i>) e, come costanti, le altre con i default di Baritone. Il pilota le rilegge a ogni tick,
 * come Baritone legge le sue. WP-45: telecamera libera ({@link #FREE_LOOK}), linee attraverso i blocchi
 * ({@link #RENDER_IGNORE_DEPTH}) e margine dai blocchi ({@link #MINIMUM_AVOIDANCE}) non sono più opzioni.
 *
 * @param autoSwap                  {@code elytraAutoSwap}: cambia l'elytra consumata con una dell'inventario
 * @param minimumDurability         {@code elytraMinimumDurability}: sotto, l'elytra è da cambiare
 * @param allowEmergencyLand        {@code elytraAllowEmergencyLand}: atterra con pochi fuochi o l'elytra consumata
 * @param minFireworksBeforeLanding {@code elytraMinFireworksBeforeLanding}
 * @param conserveFireworks         {@code elytraConserveFireworks}: fuochi solo sotto la quota del percorso
 * @param autoTakeoff               {@code elytraAutoTakeoff} (WP-34): decollo automatico da terra
 * @param renderPath                {@code elytraRenderPath} (WP-36): tratto vicino, punto mirato e anteprima nel mondo
 * @param renderSimulation          {@code elytraRenderSimulation} (WP-36): traiettoria simulata nel mondo
 * @param renderRaytraces           {@code elytraRenderRaytraces} (WP-36): raggi degli ostacoli; spento non si raccolgono
 * @param flightMode                {@code elytraFlightMode} (WP-37): volo di Baritone o velocità impostata (WP-41:
 *                                  anche con l'elytra aperta e chiusa a ogni tick, {@code PACKET})
 * @param flightSpeed               {@code elytraFlightSpeed} (WP-37) in blocchi/tick (nella config blocchi/s)
 * @param unloadedChunkMargin       {@code elytraUnloadedChunkMargin} (WP-37): con la velocità impostata
 *                                  ({@code VANILLA}, {@code PACKET}) un punto vale solo se i
 *                                  chunk entro questa distanza (in chunk) sono caricati
 * @param setbackRecovery           {@code elytraSetbackRecovery} (WP-59): con i setback continui toglie e rimette
 *                                  l'elytra e riparte ({@link SetbackRecovery})
 */
public record FlightSettings(boolean autoSwap, int minimumDurability, boolean allowEmergencyLand,
		int minFireworksBeforeLanding, boolean conserveFireworks, boolean autoTakeoff, boolean renderPath, boolean renderSimulation,
		boolean renderRaytraces, FlightMode flightMode, double flightSpeed, int unloadedChunkMargin,
		boolean setbackRecovery) {
	/** {@code elytraSimulationTicks}: tick simulati per scegliere il pitch. */
	public static final int SIMULATION_TICKS = 20;
	/** {@code elytraPitchRange}: gradi provati attorno al pitch "buono". */
	public static final int PITCH_RANGE = 25;
	/** {@code elytraFireworkSpeed}: sotto questa velocità si usa un fuoco. */
	public static final double FIREWORK_SPEED = 1.2;
	/**
	 * {@code elytraFireworkSetbackUseDelay}: tick senza fuochi dopo un setback del server. Solo i fuochi (volo
	 * {@code LEGIT}): il volo continua; WP-39: è l'unico effetto di un setback (niente fermo in aria in {@code VANILLA}).
	 */
	public static final int FIREWORK_SETBACK_USE_DELAY = 15;
	/**
	 * {@code elytraMinimumAvoidance} di Baritone: margine dell'hitbox nei controlli degli ostacoli, nella scelta del
	 * punto mirato (si prova il doppio, poi il valore, poi nessun margine) e nel decollo ({@link TakeoffPlanner}). Dal
	 * WP-37 al WP-45 era un'opzione della config con questo default.
	 */
	public static final double MINIMUM_AVOIDANCE = 0.2;
	/**
	 * {@code elytraFreeLook} di Baritone: in volo la telecamera resta libera e il server riceve la rotazione del pilota.
	 * Fino al WP-45 era un'opzione (WP-33) con questo default.
	 */
	public static final boolean FREE_LOOK = true;
	/**
	 * {@code renderPathIgnoreDepth} di Baritone: le linee del volo nel mondo si vedono attraverso i blocchi. Fino al
	 * WP-45 era un'opzione della config (WP-36) con questo default.
	 */
	public static final boolean RENDER_IGNORE_DEPTH = true;
	/** {@code elytraAllowLandOnNetherFortress}. */
	public static final boolean ALLOW_LAND_ON_NETHER_FORTRESS = false;
	/** {@code ticksBetweenInventoryMoves}. */
	public static final int TICKS_BETWEEN_INVENTORY_MOVES = 1;

	public static final boolean DEFAULT_AUTO_SWAP = true;
	public static final int DEFAULT_MINIMUM_DURABILITY = 5;
	public static final boolean DEFAULT_ALLOW_EMERGENCY_LAND = true;
	public static final int DEFAULT_MIN_FIREWORKS_BEFORE_LANDING = 5;
	public static final boolean DEFAULT_CONSERVE_FIREWORKS = false;
	public static final boolean DEFAULT_AUTO_TAKEOFF = true;
	public static final boolean DEFAULT_RENDER_PATH = true;
	public static final boolean DEFAULT_RENDER_SIMULATION = true;
	public static final boolean DEFAULT_RENDER_RAYTRACES = false;
	public static final FlightMode DEFAULT_FLIGHT_MODE = FlightMode.LEGIT;
	/** Velocità delle modalità con la velocità impostata (WP-37), blocchi/s. */
	public static final int DEFAULT_FLIGHT_SPEED = 30;
	public static final int MIN_FLIGHT_SPEED = 5;
	/** 10 blocchi/tick: sotto i ~17,3 per pacchetto che il server vanilla accetta in planata. */
	public static final int MAX_FLIGHT_SPEED = 200;
	public static final int DEFAULT_UNLOADED_CHUNK_MARGIN = 0;
	public static final int MAX_UNLOADED_CHUNK_MARGIN = 8;
	/** WP-59: spento, il pilota resta quello del WP-39. */
	public static final boolean DEFAULT_SETBACK_RECOVERY = false;

	/** Le impostazioni della config attuale. */
	public static FlightSettings fromConfig(TeoeMapConfig c) {
		return new FlightSettings(c.elytraAutoSwap, c.elytraMinimumDurability, c.elytraAllowEmergencyLand,
				c.elytraMinFireworksBeforeLanding, c.elytraConserveFireworks, c.elytraAutoTakeoff, c.elytraRenderPath,
				c.elytraRenderSimulation, c.elytraRenderRaytraces, c.elytraFlightMode, c.elytraFlightSpeed / 20.0,
				c.elytraUnloadedChunkMargin, c.elytraSetbackRecovery);
	}

	/** I default di Baritone. */
	public static FlightSettings defaults() {
		return new FlightSettings(DEFAULT_AUTO_SWAP, DEFAULT_MINIMUM_DURABILITY, DEFAULT_ALLOW_EMERGENCY_LAND,
				DEFAULT_MIN_FIREWORKS_BEFORE_LANDING, DEFAULT_CONSERVE_FIREWORKS, DEFAULT_AUTO_TAKEOFF, DEFAULT_RENDER_PATH,
				DEFAULT_RENDER_SIMULATION, DEFAULT_RENDER_RAYTRACES, DEFAULT_FLIGHT_MODE, DEFAULT_FLIGHT_SPEED / 20.0,
				DEFAULT_UNLOADED_CHUNK_MARGIN, DEFAULT_SETBACK_RECOVERY);
	}
}
