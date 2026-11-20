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

/**
 * Le impostazioni elytra che in Baritone stavano in {@code Baritone.settings()} (WP-32), immutabili: un contesto del
 * pathfinder nasce con le sue e le tiene. Seme e previsione del terreno vengono dalla config della mod (categoria
 * <i>Elytra</i>); le altre sono costanti con i default di Baritone.
 *
 * @param netherSeed               seme del Nether per prevedere il terreno dei chunk non caricati
 *                                 ({@code elytraNetherSeed})
 * @param predictTerrain           prevede il terreno dei chunk non caricati col generatore del Nether pre-1.16
 *                                 ({@code elytraPredictTerrain}); {@code false}: un chunk non caricato è aria
 * @param allowTightSpaces         {@code false}: il percorso passa solo dove c'è spazio per l'hitbox allargata
 *                                 ({@code elytraAllowTightSpaces})
 * @param cacheCullDistance        oltre questa distanza in blocchi dal giocatore i chunk del pathfinder si scartano
 *                                 ({@code elytraCacheCullDistance})
 * @param timeBetweenCacheCullSecs ogni quanti secondi si scartano ({@code elytraTimeBetweenCacheCullSecs})
 */
public record ElytraSettings(long netherSeed, boolean predictTerrain, boolean allowTightSpaces, int cacheCullDistance,
		long timeBetweenCacheCullSecs) {
	/** Il seme di default di Baritone (2b2t). */
	public static final long DEFAULT_NETHER_SEED = 146008555100680L;
	public static final boolean DEFAULT_ALLOW_TIGHT_SPACES = false;
	public static final int DEFAULT_CACHE_CULL_DISTANCE = 5000;
	public static final long DEFAULT_TIME_BETWEEN_CACHE_CULL_SECS = 180;

	// ------------------------------------------------------------------ decollo automatico (WP-34)

	/** Passo dello yaw dei candidati del decollo, in gradi (36 valori). */
	public static final int TAKEOFF_YAW_STEP = 10;
	/** Pitch dei candidati del decollo in ordine di preferenza (negativo = verso l'alto). */
	public static final float[] TAKEOFF_PITCHES = {-30, -45, -15};
	/** Blocchi che l'hitbox in planata deve percorrere senza collisioni lungo la direzione del decollo. */
	public static final double TAKEOFF_CLEAR_DISTANCE = 12;
	/**
	 * Blocchi lungo cui il margine dell'hitbox del decollo cresce da 0 a {@code MINIMUM_AVOIDANCE}: accanto a un muro il
	 * giocatore occupa già quello spazio, il margine serve solo più avanti.
	 */
	public static final double TAKEOFF_AVOIDANCE_RAMP = 2;
	/** Altezza dell'apice del salto sopra i piedi, da cui parte il controllo della direzione. */
	public static final double TAKEOFF_JUMP_HEIGHT = 1.25;
	/** Spazio libero sopra i piedi per saltare: salto (1,25) + altezza del giocatore in piedi (1,8). */
	public static final double TAKEOFF_JUMP_CLEARANCE = 3.05;
	/** La direzione del percorso punta al primo nodo a più di tanti blocchi in orizzontale dal giocatore. */
	public static final double TAKEOFF_PATH_DIRECTION_DISTANCE = 8;
	/** Velocità verticale a cui si apre l'elytra (apice del salto: ≤ 0). */
	public static final double TAKEOFF_OPEN_VY = 0;
	/** Tick in cui il bersaglio resta sulla direzione del decollo dopo il razzo. */
	public static final int TAKEOFF_HOLD_TICKS = 5;
	/** Tentativi di decollo prima di arrendersi. */
	public static final int TAKEOFF_ATTEMPTS = 3;
	/** Tick di attesa tra un tentativo fallito e il successivo. */
	public static final int TAKEOFF_RETRY_DELAY_TICKS = 20;

	/** Le impostazioni con seme e previsione dati, il resto ai default di Baritone. */
	public static ElytraSettings of(long netherSeed, boolean predictTerrain) {
		return new ElytraSettings(netherSeed, predictTerrain, DEFAULT_ALLOW_TIGHT_SPACES, DEFAULT_CACHE_CULL_DISTANCE,
				DEFAULT_TIME_BETWEEN_CACHE_CULL_SECS);
	}
}
