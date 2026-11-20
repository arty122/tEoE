package com.teoe.map.nav;

import java.util.List;

/** Aiuti per i test delle code. */
public final class NavTestTasks {
	private NavTestTasks() {
	}

	/**
	 * Le azioni senza colore (WP-74), come escono da {@link NavTask#create}: per confrontare il contenuto di una coda
	 * con le azioni accodate quando il colore non è quello che il test controlla.
	 */
	public static List<NavTask> uncolored(List<NavTask> tasks) {
		return tasks.stream().map(t -> t.withColor(NavTask.NO_COLOR)).toList();
	}
}
