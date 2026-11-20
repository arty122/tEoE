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

import com.teoe.map.elytra.pathfinder.Chunk;

/**
 * Da una sezione di 16×16×16 blocchi del gioco ai bit "solido" del {@link Chunk} del pathfinder (WP-32): la parte
 * pura di {@code NetherPathfinderContext.writeChunkData} di Baritone, senza classi di Minecraft, per poterla testare.
 * Chi chiama legge palette e {@code BitStorage} della sezione e dice per ogni voce della palette se è aria, da ignorare
 * o solida.
 */
public final class SectionPacker {
	/** Voce della palette solida. */
	public static final byte SOLID = 0;
	/** Voce della palette che è aria ({@code AIR} o {@code CAVE_AIR}). */
	public static final byte AIR = 1;
	/**
	 * Voce della palette non solida ma che non conta come aria: i funghi rossi e marroni, che crescono sul tetto e
	 * scritti come solidi allocherebbero pagine inutili (commento di Baritone).
	 */
	public static final byte IGNORED = 2;

	private SectionPacker() {
	}

	/**
	 * Scrive i blocchi solidi della sezione {@code section} (0..23) in {@code out}. Come in Baritone: se nella palette
	 * non c'è aria la sezione si riempie tutta (anche le voci {@link #IGNORED}); altrimenti si scrivono solidi i blocchi
	 * la cui voce non è {@link #AIR} né {@link #IGNORED} (una voce oltre la palette conta solida). I blocchi non solidi
	 * non si scrivono: il chunk parte vuoto.
	 *
	 * @param kinds tipo di ogni voce della palette, indice = id della voce
	 * @param raw   i {@code long} del {@code BitStorage} (le voci non stanno mai a cavallo di due {@code long})
	 * @param bits  bit per voce; 0 = palette a valore singolo, già gestita dal controllo sull'aria
	 * @param size  numero di voci (4096 per una sezione)
	 */
	public static void pack(Chunk out, int section, byte[] kinds, long[] raw, int bits, int size) {
		boolean anyAir = false;
		for (byte k : kinds) {
			if (k == AIR) {
				anyAir = true;
				break;
			}
		}
		if (!anyAir) {
			out.fillSection(section, true);
			return;
		}
		if (bits <= 0) {
			return; // valore singolo che è aria
		}
		final long maxEntryValue = (1L << bits) - 1L;
		final int yReal = section << 4;
		for (int i = 0, idx = 0; i < raw.length && idx < size; ++i) {
			final long l = raw[i];
			for (int offset = 0; offset <= (64 - bits) && idx < size; offset += bits, ++idx) {
				final int value = (int) ((l >> offset) & maxEntryValue);
				// Avoid unnecessary writes that may trigger a page allocation
				if (value >= kinds.length || kinds[value] == SOLID) {
					out.setBlock(idx & 15, yReal + (idx >> 8), (idx >> 4) & 15, true);
				}
			}
		}
	}
}
