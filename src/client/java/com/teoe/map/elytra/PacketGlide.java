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
 * I pacchetti della modalità {@link FlightMode#PACKET} (WP-41), in Java puro: quando mandare
 * {@code START_FALL_FLYING} perché il server veda il pacchetto di posizione con l'elytra aperta e finisca il suo tick
 * con l'elytra chiusa.
 * <p>
 * Dal bytecode Mojmap 1.21.11: {@code handlePlayerCommand(START_FALL_FLYING)} apre ({@code tryToStartFallFlying}: non
 * plana, {@code canGlide}, non in acqua) oppure chiude ({@code stopFallFlying}), cioè è un interruttore;
 * {@code fallFlyTicks} (1 di durabilità ogni 20) si azzera solo nel tick del giocatore che non plana
 * ({@code LivingEntity.tick}); {@code clientIsFloating} (espulsione per volo dopo 80 tick con
 * {@code allow-flight=false}) si calcola a ogni pacchetto di movimento ed è falso se in quel momento il giocatore plana.
 * I pacchetti di un tick del client arrivano insieme e il server li elabora prima del tick del giocatore. Quindi a ogni
 * tick del client: apri prima di {@code LocalPlayer.sendPosition} (se lo stato atteso è "chiusa"), chiudi dopo.
 * <p>
 * Lo stato dell'elytra sul server non si vede: lo si tiene come stato atteso. Se un'apertura fallisce (per il server a
 * terra o in acqua, elytra al limite) o il server chiude da solo, l'ordine si inverte e resta invertito (posizione con
 * l'elytra chiusa, tick con l'elytra aperta). Il server sincronizza al giocatore stesso il flag dell'elytra a ogni suo
 * tick ({@code ServerEntity.sendDirtyEntityData}, {@code sendToTrackingPlayersAndSelf}), con il valore di fine tick: a
 * regime è falso; se resta vero per {@link #DESYNC_TICKS} tick si manda un comando in più che chiude (correzione), poi
 * si aspetta {@link #DESYNC_COOLDOWN_TICKS} tick, il tempo perché il flag nuovo torni dal server.
 * <p>
 * Solo main thread (tick del pilota e {@code sendPosition} del giocatore).
 */
public final class PacketGlide {
	/** Tick di fila con il flag dell'elytra vero dal server prima di una correzione. */
	public static final int DESYNC_TICKS = 3;
	/**
	 * Tick di attesa dopo l'avvio e dopo una correzione, in cui il flag vero non conta (sta ancora tornando dal server).
	 * Un flag falso la chiude subito: l'ordine è giusto.
	 */
	public static final int DESYNC_COOLDOWN_TICKS = 20;

	private boolean active;
	/** L'elytra sul server come la lasciano i comandi già mandati. */
	private boolean expectedOpen;
	private int desyncTicks;
	private int cooldown;

	/**
	 * Un tick del pilota, prima del tick del giocatore.
	 *
	 * @param flying       il volo {@code PACKET} deve essere attivo (pilota in {@code PACKET}, decollo finito, non a
	 *                     terra, elytra usabile)
	 * @param serverFlying il flag dell'elytra del giocatore locale ({@code isFallFlying}), cioè l'ultimo valore
	 *                     sincronizzato dal server
	 * @return {@code true} se va mandato subito un {@code START_FALL_FLYING} di correzione
	 */
	public boolean tick(boolean flying, boolean serverFlying) {
		if (!flying) {
			this.active = false;
			return false;
		}
		if (!this.active) {
			// si parte con l'elytra aperta dal decollo o dall'apertura in caduta
			this.active = true;
			this.expectedOpen = true;
			this.desyncTicks = 0;
			this.cooldown = DESYNC_COOLDOWN_TICKS;
			return false;
		}
		if (!serverFlying) {
			this.desyncTicks = 0;
			this.cooldown = 0;
			return false;
		}
		if (this.cooldown > 0) {
			this.cooldown--;
			return false;
		}
		if (++this.desyncTicks < DESYNC_TICKS) {
			return false;
		}
		// il server finisce i tick con l'elytra aperta: un comando in più la chiude e riallinea l'ordine
		this.desyncTicks = 0;
		this.cooldown = DESYNC_COOLDOWN_TICKS;
		return true;
	}

	/** {@code HEAD} di {@code sendPosition}: {@code true} se va mandato un {@code START_FALL_FLYING} (apre). */
	public boolean beforePosition() {
		if (!this.active || this.expectedOpen) {
			return false;
		}
		this.expectedOpen = true;
		return true;
	}

	/** Uscita da {@code sendPosition}: {@code true} se va mandato un {@code START_FALL_FLYING} (chiude). */
	public boolean afterPosition() {
		if (!this.active) {
			return false;
		}
		this.expectedOpen = false;
		return true;
	}

	/**
	 * Il volo si ferma (pilota fermo, cambio di modalità, a terra): niente pacchetti fino al prossimo avvio.
	 *
	 * @return {@code true} se era attivo e l'elytra sul server è chiusa: in aria il chiamante può riaprirla con un
	 *         {@code START_FALL_FLYING}, così il giocatore plana invece di cadere
	 */
	public boolean stop() {
		boolean closed = this.active && !this.expectedOpen;
		this.active = false;
		return closed;
	}

	public boolean active() {
		return this.active;
	}

	/** L'elytra sul server come la lasciano i comandi già mandati (per i test e il log). */
	boolean expectedOpen() {
		return this.expectedOpen;
	}
}
