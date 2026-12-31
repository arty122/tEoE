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

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * I tentativi di trovare il segmento successivo dall'ultimo nodo del percorso (WP-156), in Java puro. Baritone, con il
 * giocatore vicino a quel nodo, segnava il percorso completo anche a centinaia di blocchi dalla meta e il pilota
 * restava lì fermo per sempre. Qui il percorso vale completo solo vicino alla meta; altrimenti dallo stesso nodo si
 * prova un {@link SearchMode} dopo l'altro, mai due volte lo stesso, e finiti quelli il segmento non c'è.
 * <p>
 * I tentativi si ricordano per nodo ({@value #MAX_NODES} nodi, esce quello usato da più tempo): con il giocatore fermo
 * un ricalcolo rimette come ultimo nodo uno di prima, e con la memoria di un nodo solo il giro "ricalcolo → A →
 * segmento → B → fallito" ripartiva ogni volta dal modo normale, 22 volte in 15 secondi (log del 2026-12-31, 18:36). Per
 * lo stesso motivo un modo che dal nodo ha dato solo un ripiego non si riprova, e uno che ha dato un segmento vero si
 * ripete al massimo {@value #MAX_FOUND} volte. Dura quanto il {@code PathManager}: un {@code pathTo} riparte da zero. Main
 * thread.
 */
final class SegmentAttempts {
	/** Nodi ricordati: molti più di quelli tra cui può girare un giocatore fermo. */
	static final int MAX_NODES = 64;
	/**
	 * Segmenti veri dallo stesso nodo prima di chiudere il modo che li ha trovati. In volo un ricalcolo può tornare a un
	 * nodo da cui si era già cercato, quindi una ripetizione è normale; tante no.
	 */
	static final int MAX_FOUND = 3;

	/** Cosa fare dopo una ricerca senza risultato. */
	enum Outcome {
		/** Il nodo è vicino alla meta: il percorso è completo. */
		COMPLETE,
		/** C'è un altro modo da provare ({@link #next}). */
		RETRY,
		/** Provati tutti: il pilota chiede un percorso nuovo al driver. */
		FAILED
	}

	private static final class Node {
		/** I modi che da qui non si provano più. */
		final Set<SearchMode> closed = EnumSet.noneOf(SearchMode.class);
		int found;
	}

	private final List<SearchMode> modes;
	private final Map<BlockPos, Node> nodes = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<BlockPos, Node> eldest) {
			return this.size() > MAX_NODES;
		}
	};

	SegmentAttempts(List<SearchMode> modes) {
		this.modes = List.copyOf(modes);
	}

	/** Il modo con cui cercare da {@code from}, l'ultimo nodo del percorso; {@code null} se non ne restano. */
	@Nullable SearchMode next(BlockPos from) {
		Node node = this.node(from);
		for (SearchMode mode : this.modes) {
			if (!node.closed.contains(mode)) {
				return mode;
			}
		}
		return null;
	}

	/** La ricerca da {@code from} non ha trovato niente in nessuno dei modi {@code tried}. */
	Outcome onFailure(BlockPos from, List<SearchMode> tried, BlockPos destination) {
		this.node(from).closed.addAll(tried);
		return this.outcome(from, destination);
	}

	/**
	 * La ricerca da {@code from} ha trovato un segmento.
	 *
	 * @param tried    i modi provati, compreso quello che l'ha trovato
	 * @param fallback è un ripiego: se si torna qui, con quei modi si rifarebbe lo stesso vicolo cieco
	 */
	void onFound(BlockPos from, List<SearchMode> tried, boolean fallback) {
		Node node = this.node(from);
		if (fallback || ++node.found >= MAX_FOUND) {
			node.closed.addAll(tried);
			node.found = 0;
		}
	}

	/** Cosa fare da {@code from} quando la ricerca non ha dato niente, o quando non restano modi. */
	Outcome outcome(BlockPos from, BlockPos destination) {
		if (isNearDestination(from, destination)) {
			return Outcome.COMPLETE;
		}
		return this.next(from) != null ? Outcome.RETRY : Outcome.FAILED;
	}

	/** I modi che da {@code from} non si provano più, in ordine, per la diagnostica. */
	List<SearchMode> closedModes(BlockPos from) {
		Node node = this.nodes.get(from);
		return node == null ? List.of() : new ArrayList<>(node.closed);
	}

	private Node node(BlockPos from) {
		return this.nodes.computeIfAbsent(from.immutable(), pos -> new Node());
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
