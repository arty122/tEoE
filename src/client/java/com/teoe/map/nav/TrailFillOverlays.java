package com.teoe.map.nav;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.nav.plan.TrailGapFiller;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Le celle presunte del riempimento dei buchi (WP-27) delle scansioni delle trail in coda, per id del task
 * {@code TRAIL_SCAN}, disegnate da {@link TrailFillLayer}. Solo in RAM: non si salvano mai (dopo un riavvio i goal
 * restano in {@code nav-queue.json}, le celle presunte no). Java puro.
 * <p>
 * <b>Ciclo di vita</b> (gestito da {@link Navigation}): un esito si aggiunge quando il task si accoda
 * ({@code TrailScanJob}); si toglie quando il task non è più nella coda Overworld ({@link #retain}, da un listener
 * delle code: goal tutti raggiunti, azione annullata, coda svuotata); tutto si svuota a fine sessione ({@link #clear}).
 * <p>
 * <b>Thread:</b> si modifica solo dal main thread; {@link #snapshot()} restituisce una mappa immutabile, leggibile da
 * qualsiasi thread (il render thread la legge a ogni frame).
 */
public final class TrailFillOverlays {
	/**
	 * L'esito di un riempimento con il suo rettangolo.
	 *
	 * @param netherRect il rettangolo della selezione in chunk del Nether (la cella {@code (0, 0)} dell'esito è il suo
	 *                   angolo minimo)
	 * @param cells      le celle presunte
	 */
	public record Fill(ChunkRect netherRect, TrailGapFiller.Result cells) {
		public Fill {
			Objects.requireNonNull(netherRect, "netherRect");
			Objects.requireNonNull(cells, "cells");
			if (cells.width() != netherRect.width() || cells.height() != netherRect.height()) {
				throw new IllegalArgumentException("esito " + cells.width() + "×" + cells.height()
						+ " su un rettangolo " + netherRect.width() + "×" + netherRect.height());
			}
		}
	}

	private volatile Map<UUID, Fill> fills = Map.of();

	/** Aggiunge (o sostituisce) l'esito del task {@code taskId}. Main thread. */
	public void put(UUID taskId, Fill fill) {
		Map<UUID, Fill> next = new LinkedHashMap<>(fills);
		next.put(Objects.requireNonNull(taskId, "taskId"), Objects.requireNonNull(fill, "fill"));
		fills = Collections.unmodifiableMap(next);
	}

	/**
	 * Tiene solo gli esiti dei task ancora in {@code tasks} (la coda Overworld). Main thread.
	 *
	 * @return {@code true} se ne ha tolto almeno uno
	 */
	public boolean retain(Collection<NavTask> tasks) {
		Map<UUID, Fill> current = fills;
		if (current.isEmpty()) {
			return false;
		}
		Set<UUID> ids = new HashSet<>();
		for (NavTask t : tasks) {
			ids.add(t.id());
		}
		if (ids.containsAll(current.keySet())) {
			return false;
		}
		Map<UUID, Fill> next = new LinkedHashMap<>();
		current.forEach((id, f) -> {
			if (ids.contains(id)) {
				next.put(id, f);
			}
		});
		fills = Collections.unmodifiableMap(next);
		return true;
	}

	/** Toglie tutto (fine sessione). Main thread. */
	public void clear() {
		fills = Map.of();
	}

	/** Gli esiti, nell'ordine in cui si sono aggiunti: una mappa immutabile, da qualsiasi thread. */
	public Map<UUID, Fill> snapshot() {
		return fills;
	}

	public boolean isEmpty() {
		return fills.isEmpty();
	}
}
