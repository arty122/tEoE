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
 * Lo stato di un chunk sulla mappa.
 * <p>
 * <b>Compatibilità:</b> versioni future di tEoE Map possono aggiungere costanti (la mappa ha posto per altri stati).
 * Uno {@code switch} su questo enum deve avere un ramo {@code default}.
 */
public enum ChunkState {
	/** Nessuna classificazione nota per il chunk. */
	UNKNOWN,
	/** Chunk generato per la prima volta adesso (nessun giocatore c'era stato prima). */
	NEW,
	/** Chunk già generato in passato. */
	OLD,
	/** Chunk generato prima della 1.12 (old chunk "antico"). */
	OLD_GEN,
	/**
	 * Old chunk del Nether caricato da poco da qualcun altro: un {@link #OLD} in cui, nei primi secondi dopo l'arrivo,
	 * i fluidi si stavano ancora assestando. Si raggiunge solo da {@link #OLD} con una riconsiderazione
	 * ({@link ChunkReclassified}).
	 * <p>
	 * Fino alla 2.0.0 si chiamava {@code OLD_RECENT} (rinominata nella 4.0.0: una mod compilata contro la 2.0.0 che usa
	 * la costante va ricompilata).
	 */
	SOFT_OLD
}
