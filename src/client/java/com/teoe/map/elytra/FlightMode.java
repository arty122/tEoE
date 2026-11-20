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
 * Come vola il pilota della mod (WP-37, {@code elytraFlightMode}).
 */
public enum FlightMode {
	/** Il volo di Baritone: planata simulata e fuochi d'artificio, come un giocatore (WP-33). */
	LEGIT,
	/**
	 * Velocità impostata direttamente verso il percorso ({@link VanillaFlight}), con l'elytra aperta davvero: niente
	 * fuochi, la durabilità si consuma come planando.
	 */
	VANILLA,
	/**
	 * Come {@link #VANILLA}, ma a ogni tick l'elytra si apre prima del pacchetto di posizione e si chiude dopo
	 * ({@link PacketGlide}, WP-41): il server vede la posizione in planata e finisce il tick con l'elytra chiusa, quindi
	 * la durabilità non si consuma. Il client non plana: la velocità si applica in {@code travel} ({@link ElytraMotion}).
	 */
	PACKET;

	/** {@code true} se la modalità usa i fuochi d'artificio (controlli alla partenza, razzo del decollo). */
	public boolean usesFireworks() {
		return this == LEGIT;
	}

	/**
	 * {@code true} se il volo apre e chiude l'elytra a ogni tick con i pacchetti ({@link PacketGlide}, WP-41) e il
	 * movimento non passa dalla planata del client.
	 */
	public boolean togglesElytra() {
		return this == PACKET;
	}

	/**
	 * WP-48: l'altezza dell'hitbox del giocatore in volo, blocchi. Con {@link #togglesElytra()} il client e il server
	 * (a fine tick) non planano: posa in piedi, 0,6 × 1,8 × 0,6; altrimenti la posa in planata, 0,6 × 0,6 × 0,6.
	 */
	public double hitboxHeight() {
		return this.togglesElytra() ? STANDING_HEIGHT : GLIDING_HEIGHT;
	}

	/** Altezza dell'hitbox in planata (posa {@code FALL_FLYING}). */
	public static final double GLIDING_HEIGHT = 0.6;
	/** Altezza dell'hitbox in piedi (posa {@code STANDING}). */
	public static final double STANDING_HEIGHT = 1.8;

	/** {@code true} se il pilota imposta la velocità del giocatore ({@link ElytraMotion}) invece di planare. */
	public boolean setsVelocity() {
		return this != LEGIT;
	}
}
