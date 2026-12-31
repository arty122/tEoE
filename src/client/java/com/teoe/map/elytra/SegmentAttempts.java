/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra (WP-156).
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

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * I tentativi di trovare il segmento successivo dall'ultimo nodo del percorso (WP-156), in Java puro. Baritone, con il
 * giocatore vicino a quel nodo, segnava il percorso completo anche a centinaia di blocchi dalla meta e il pilota
 * restava lì fermo per sempre. Qui il percorso vale completo solo vicino alla meta; altrimenti dallo stesso nodo si
 * prova un {@link SearchMode} dopo l'altro, mai due volte lo stesso, e finiti quelli il segmento non c'è. Main thread.
 */
final class SegmentAttempts {
	/** Cosa fare dopo una ricerca senza risultato. */
	enum Outcome {
		/** Il nodo è vicino alla meta: il percorso è completo. */
		COMPLETE,
		/** C'è un altro modo da provare ({@link #next}). */
		RETRY,
		/** Provati tutti: il pilota chiede un percorso nuovo al driver. */
		FAILED
	}

	private final List<SearchMode> modes;
	private @Nullable BlockPos node;
	/** Quanti modi sono già falliti dal nodo. */
	private int failed;

	SegmentAttempts(List<SearchMode> modes) {
		this.modes = List.copyOf(modes);
	}

	/** Il modo con cui cercare da {@code from}, l'ultimo nodo del percorso; {@code null} se sono già falliti tutti. */
	@Nullable SearchMode next(BlockPos from) {
		if (!from.equals(this.node)) {
			this.node = from.immutable();
			this.failed = 0;
		}
		return this.failed < this.modes.size() ? this.modes.get(this.failed) : null;
	}

	/** La ricerca chiesta con l'ultimo {@link #next} non ha trovato niente. */
	Outcome onFailure(BlockPos destination) {
		this.failed++;
		if (isNearDestination(this.node, destination)) {
			return Outcome.COMPLETE;
		}
		return this.failed < this.modes.size() ? Outcome.RETRY : Outcome.FAILED;
	}

	/** La ricerca ha trovato il segmento: dallo stesso nodo, se il percorso ci torna, si riparte dal modo normale. */
	void onSuccess() {
		this.node = null;
		this.failed = 0;
	}

	/** I modi falliti dall'ultimo nodo, in ordine, per la diagnostica. */
	List<SearchMode> failedModes() {
		return this.modes.subList(0, this.failed);
	}

	/**
	 * L'ultimo nodo è abbastanza vicino alla meta da cercare lì il punto d'atterraggio. In orizzontale: la quota della
	 * meta è di comodo ({@link ElytraPilot#DESTINATION_Y}).
	 */
	static boolean isNearDestination(BlockPos node, BlockPos destination) {
		return horizontalDistance(node, destination) < ElytraPilot.LANDING_SEARCH_DISTANCE;
	}

	static double horizontalDistance(BlockPos a, BlockPos b) {
		return Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ());
	}
}
