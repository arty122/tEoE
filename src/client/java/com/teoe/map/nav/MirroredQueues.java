package com.teoe.map.nav;

import com.teoe.map.core.DimKey;
import com.teoe.map.link.QueueShare;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Le code di un'altra istanza (WP-145) come {@link NavQueues} da leggere (WP-146), così mappa, elenco e ologramma del Goal
 * Manager le trattano come le proprie. È una copia per il disegno: non si salva, non naviga e non torna a chi l'ha
 * mandata; chi la mostra non la modifica.
 * <p>
 * Si aggiorna solo quando arriva un contenuto nuovo, e le azioni che non cambiano restano gli stessi oggetti, con la stessa
 * lista di goal: le cache per identità valgono e nessun goal si copia. Java puro, render thread.
 */
final class MirroredQueues {
	private final NavQueues queues = new NavQueues();
	private final Map<DimKey, List<QueueShare.Task>> shown = new HashMap<>();
	private Map<QueueShare.Task, NavTask> tasks = new IdentityHashMap<>();
	private QueueShare.Queues source = new QueueShare.Queues(false, 0, List.of());

	/** Le code dell'ultimo {@link #update}: sempre lo stesso oggetto. */
	NavQueues queues() {
		return queues;
	}

	/** Quante azioni mancano perché oltre i limiti della condivisione. */
	int omitted() {
		return source.omitted();
	}

	void update(QueueShare.Queues now) {
		if (now == source) {
			return;
		}
		source = now;
		Map<QueueShare.Task, NavTask> kept = new IdentityHashMap<>();
		for (DimKey dim : NavQueues.DIMS) {
			List<QueueShare.Task> list = now.tasks(dim);
			boolean changed = shown.put(dim, list) != list;
			List<NavTask> out = new ArrayList<>(list.size());
			for (QueueShare.Task t : list) {
				NavTask task = tasks.get(t);
				if (task == null) {
					task = task(dim, t);
				}
				kept.put(t, task);
				out.add(task);
			}
			if (changed) {
				queues.get(dim).load(out);
			}
		}
		tasks = kept;
		queues.load(now.running());
	}

	/** Un tipo o una modalità di una versione successiva valgono un goal qualunque: l'etichetta resta la sua. */
	private static NavTask task(DimKey dim, QueueShare.Task t) {
		NavTask.Kind kind = switch (t.kind()) {
			case GOTO, OTHER -> NavTask.Kind.GOTO;
			case SPIRAL -> NavTask.Kind.SPIRAL;
			case AREA_SCAN -> NavTask.Kind.AREA_SCAN;
			case TRAIL_SCAN -> NavTask.Kind.TRAIL_SCAN;
			case FINISH -> NavTask.Kind.FINISH;
			case TRAIL_FOLLOW -> NavTask.Kind.TRAIL_FOLLOW;
		};
		NavTask.Mode mode = switch (t.mode()) {
			case ELYTRA -> NavTask.Mode.ELYTRA;
			case LOOK -> NavTask.Mode.LOOK;
			case OTHER -> NavActions.modeFor(dim);
		};
		return new NavTask(t.id(), kind, dim, mode, t.label(), t.goals(), t.index(), t.color());
	}
}
