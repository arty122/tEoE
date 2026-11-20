/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706; disegno dal fork 1.21.11 di Meteor).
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

package com.teoe.map.elytra.render;

import java.util.List;

import net.minecraft.core.BlockPos;

/**
 * La parte pura del disegno dei percorsi (WP-36): la fusione dei segmenti allineati di {@code PathRenderer.drawPath} di
 * Baritone e il taglio dell'anteprima per distanza e numero di nodi. Nessuna allocazione: si scorrono gli indici.
 */
public final class PathLines {
	/** Coppia di indici assente (nessun tratto da disegnare), risultato di {@link #nextRun}. */
	public static final long NO_RUN = -1L;

	private PathLines() {
	}

	/**
	 * L'indice dove finisce la linea che parte dal nodo {@code start}, come il ciclo interno di {@code drawPath} senza
	 * dissolvenza: i nodi successivi si aggiungono finché il passo resta lo stesso del primo.
	 *
	 * @param positions i nodi
	 * @param start     il primo nodo della linea ({@code start + 1 < end})
	 * @param end       indice esclusivo dell'ultimo nodo utilizzabile ({@code ≤ positions.size()})
	 * @return l'indice dell'ultimo nodo della linea, almeno {@code start + 1}
	 */
	public static int mergedEnd(List<BlockPos> positions, int start, int end) {
		BlockPos a = positions.get(start);
		int next = start + 1;
		BlockPos b = positions.get(next);
		int dirX = b.getX() - a.getX();
		int dirY = b.getY() - a.getY();
		int dirZ = b.getZ() - a.getZ();
		while (next + 1 < end) {
			BlockPos c = positions.get(next + 1);
			if (c.getX() - b.getX() != dirX || c.getY() - b.getY() != dirY || c.getZ() - b.getZ() != dirZ) {
				break;
			}
			b = c;
			next++;
		}
		return next;
	}

	/** Se il nodo sta entro {@code maxDistSq} (in orizzontale, al quadrato) dal punto {@code (cx, cz)}. */
	public static boolean within(BlockPos p, double cx, double cz, double maxDistSq) {
		double dx = p.getX() + 0.5 - cx;
		double dz = p.getZ() + 0.5 - cz;
		return dx * dx + dz * dz <= maxDistSq;
	}

	/**
	 * Il prossimo tratto dell'anteprima da disegnare: nodi consecutivi a partire da {@code from}, tutti entro la
	 * distanza, al massimo {@code budget}. I nodi fuori distanza prima del tratto si saltano.
	 *
	 * @return {@code (inizio << 32) | fineEsclusiva} da leggere con {@link #runStart} e {@link #runEnd}, oppure
	 *         {@link #NO_RUN} se non resta niente (o il budget è finito)
	 */
	public static long nextRun(List<BlockPos> positions, int from, double cx, double cz, double maxDistSq,
			int budget) {
		if (budget <= 0) {
			return NO_RUN;
		}
		int size = positions.size();
		int start = from;
		while (start < size && !within(positions.get(start), cx, cz, maxDistSq)) {
			start++;
		}
		if (start >= size) {
			return NO_RUN;
		}
		int limit = (int) Math.min((long) start + budget, size);
		int end = start + 1;
		while (end < limit && within(positions.get(end), cx, cz, maxDistSq)) {
			end++;
		}
		return ((long) start << 32) | end;
	}

	/** Il primo nodo di un tratto di {@link #nextRun}. */
	public static int runStart(long run) {
		return (int) (run >>> 32);
	}

	/** L'indice esclusivo dopo l'ultimo nodo di un tratto di {@link #nextRun}. */
	public static int runEnd(long run) {
		return (int) run;
	}
}
