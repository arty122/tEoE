/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra (WP-42).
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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * La memoria recente del pilota per la diagnostica (WP-42, {@code /teoemap elytra dump}): gli ultimi percorsi
 * sostituiti, con chi li ha creati e perché sono stati sostituiti, e gli ultimi messaggi del volo (quelli di
 * {@code logVerbose}, i setback, i ricalcoli falliti). Due messaggi uguali di fila diventano uno con il conteggio, così
 * un "fermo in aria" ripetuto a ogni tick non spinge fuori il resto. Sta nel pilota e sopravvive ai cambi di
 * {@code ElytraBehavior} (ripartenze del driver, punto d'atterraggio). Thread-safe: i messaggi arrivano anche dal
 * solver.
 */
public final class ElytraTrace {
	/** Percorsi sostituiti tenuti. */
	public static final int MAX_PATHS = 30;
	/** Messaggi tenuti. */
	public static final int MAX_EVENTS = 100;

	/**
	 * Un percorso sostituito.
	 *
	 * @param createdMillis  quando è arrivato
	 * @param replacedMillis quando è stato sostituito
	 * @param createdBy      chi l'ha calcolato (destinazione, ricalcolo e motivo, segmento successivo)
	 * @param replacedBy     chi l'ha sostituito
	 * @param near           il nodo più vicino al giocatore alla sostituzione
	 * @param nodes          i nodi
	 */
	public record PathEntry(long createdMillis, long replacedMillis, String createdBy, String replacedBy, int near,
							List<BlockPos> nodes) {
	}

	/**
	 * Un messaggio.
	 *
	 * @param firstMillis la prima volta
	 * @param lastMillis  l'ultima volta (uguale alla prima se non si è ripetuto)
	 * @param count       quante volte di fila
	 */
	public record Event(long firstMillis, long lastMillis, String message, int count) {
	}

	private final ArrayDeque<PathEntry> paths = new ArrayDeque<>();
	private final ArrayDeque<Event> events = new ArrayDeque<>();

	/** Un percorso sostituito; uno vuoto non si tiene. */
	public synchronized void pathReplaced(long createdMillis, long nowMillis, String createdBy, String replacedBy,
										  int near, List<BlockPos> nodes) {
		if (nodes.isEmpty()) {
			return;
		}
		if (this.paths.size() == MAX_PATHS) {
			this.paths.removeFirst();
		}
		this.paths.addLast(new PathEntry(createdMillis, nowMillis, createdBy, replacedBy, near, List.copyOf(nodes)));
	}

	/** Un messaggio; uguale all'ultimo → solo il conteggio e l'ora dell'ultima volta. */
	public synchronized void event(long nowMillis, String message) {
		Objects.requireNonNull(message);
		Event last = this.events.peekLast();
		if (last != null && last.message().equals(message)) {
			this.events.removeLast();
			this.events.addLast(new Event(last.firstMillis(), nowMillis, message, last.count() + 1));
			return;
		}
		if (this.events.size() == MAX_EVENTS) {
			this.events.removeFirst();
		}
		this.events.addLast(new Event(nowMillis, nowMillis, message, 1));
	}

	/** I percorsi sostituiti, dal più vecchio. */
	public synchronized List<PathEntry> paths() {
		return new ArrayList<>(this.paths);
	}

	/** I messaggi, dal più vecchio. */
	public synchronized List<Event> events() {
		return new ArrayList<>(this.events);
	}
}
