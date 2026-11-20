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

import net.minecraft.world.entity.player.Input;

/**
 * Tasti tenuti premuti dal pilota elytra (WP-33): port minimo di {@code InputOverrideHandler} di Baritone, solo salto
 * (lava, apertura dell'elytra) e accovacciarsi (atterraggio). Il mixin su {@code KeyboardInput.tick} passa i tasti
 * letti dalla tastiera per {@link #apply}.
 * <p>
 * Come Baritone ({@code PlayerMovementInput}): con almeno un tasto forzato i tasti del giocatore non contano, valgono
 * solo quelli forzati; senza tasti forzati l'input resta quello della tastiera. Solo main thread.
 */
public final class ElytraInput {
	/** I tasti che il pilota può forzare. */
	public enum Key {
		JUMP,
		SNEAK
	}

	private static final boolean[] FORCED = new boolean[Key.values().length];
	/** Tastiera ignorata anche senza tasti forzati (WP-34: il salto del decollo vuole un rilascio vero). */
	private static boolean takenOver;

	private ElytraInput() {
	}

	/** Tiene premuto ({@code true}) o rilascia {@code key}. */
	public static void force(Key key, boolean forced) {
		FORCED[key.ordinal()] = forced;
	}

	public static boolean isForced(Key key) {
		return FORCED[key.ordinal()];
	}

	/**
	 * Con {@code true} valgono solo i tasti forzati anche se sono tutti rilasciati (WP-34, decollo automatico); torna
	 * {@code false} con {@link #clearAll()}.
	 */
	public static void takeOver(boolean on) {
		takenOver = on;
	}

	/** Rilascia tutti i tasti forzati ({@code clearAllKeys} di Baritone) e restituisce la tastiera al giocatore. */
	public static void clearAll() {
		for (Key key : Key.values()) {
			FORCED[key.ordinal()] = false;
		}
		takenOver = false;
	}

	/** L'input del tick: quello della tastiera se nessun tasto è forzato, altrimenti solo i tasti forzati. */
	public static Input apply(Input keyPresses) {
		boolean jump = isForced(Key.JUMP);
		boolean sneak = isForced(Key.SNEAK);
		if (!jump && !sneak && !takenOver) {
			return keyPresses;
		}
		return new Input(false, false, false, false, jump, sneak, false);
	}
}
