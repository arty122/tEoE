/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.api: l'API pubblica per le altre mod (il resto della mod è
 * GPL-3.0-or-later).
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

package com.teoe.map.api;

/**
 * L'esito di {@link NavigationApi#followTrail()}.
 * <p>
 * <b>Compatibilità:</b> versioni future possono aggiungere costanti: uno {@code switch} deve avere un ramo
 * {@code default}.
 */
public enum FollowResult {
	/** Il trail follower è partito: un'azione {@link NavAction.Kind#TRAIL_FOLLOW} è in coda. */
	STARTED,
	/** Rifiutato: nessuna sessione o nessun giocatore. */
	NO_SESSION,
	/** Rifiutato: il giocatore non è in Overworld né nel Nether. */
	WRONG_DIM,
	/** Rifiutato: la coda della dimensione del giocatore non è vuota. */
	QUEUE_NOT_EMPTY,
	/** Rifiutato: il registro dei chunk della dimensione non è ancora caricato (subito dopo l'ingresso). */
	NOT_LOADED,
	/** Rifiutato: il giocatore non ha ancora volato abbastanza lungo la trail per stimarne la direzione. */
	WARMUP,
	/** Rifiutato: nessuna trail vicina. */
	NO_TRAIL
}
