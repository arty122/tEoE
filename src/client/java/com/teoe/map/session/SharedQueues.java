package com.teoe.map.session;

import com.teoe.map.link.PlayerActivity;
import com.teoe.map.link.QueueShare;
import com.teoe.map.nav.NavQueue;
import com.teoe.map.nav.NavQueues;
import com.teoe.map.nav.NavTask;

import java.util.ArrayList;
import java.util.List;

/**
 * Le code di navigazione → quello che si manda alle altre istanze (WP-145): una {@link QueueShare.Queue} per ognuna delle
 * tre code, anche vuota, entro i limiti di {@link QueueShare#limited}. Java puro.
 * <p>
 * I goal passano per riferimento (le liste di {@link NavTask} sono immutabili): sul main thread il costo dipende da quante
 * azioni ci sono, non da quanti goal.
 */
final class SharedQueues {
	private SharedQueues() {
	}

	static QueueShare.Queues of(NavQueues queues) {
		List<QueueShare.Queue> out = new ArrayList<>();
		for (NavQueue q : queues.all()) {
			List<QueueShare.Task> tasks = new ArrayList<>();
			for (NavTask t : q.tasks()) {
				if (!t.finished()) { // una finita non resta in coda (NavQueue)
					tasks.add(new QueueShare.Task(t.id(), kind(t.kind()), mode(t.mode()), t.color(), t.label(), t.index(),
							t.waypoints()));
				}
			}
			out.add(new QueueShare.Queue(q.dim(), tasks));
		}
		return QueueShare.limited(queues.isRunning(), out);
	}

	/** Come in {@code nav.NavActivity}. */
	private static PlayerActivity.Kind kind(NavTask.Kind kind) {
		return switch (kind) {
			case GOTO -> PlayerActivity.Kind.GOTO;
			case SPIRAL -> PlayerActivity.Kind.SPIRAL;
			case AREA_SCAN -> PlayerActivity.Kind.AREA_SCAN;
			case TRAIL_SCAN -> PlayerActivity.Kind.TRAIL_SCAN;
			case FINISH -> PlayerActivity.Kind.FINISH;
			case TRAIL_FOLLOW -> PlayerActivity.Kind.TRAIL_FOLLOW;
		};
	}

	private static PlayerActivity.Mode mode(NavTask.Mode mode) {
		return switch (mode) {
			case ELYTRA -> PlayerActivity.Mode.ELYTRA;
			case LOOK -> PlayerActivity.Mode.LOOK;
		};
	}
}
