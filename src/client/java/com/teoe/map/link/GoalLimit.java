package com.teoe.map.link;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/**
 * Quante richieste si accettano da un'istanza (WP-139) ogni {@value #WINDOW_MILLIS} ms: {@value #MAX_ADDED} azioni da
 * mettere in coda e, contate a parte, {@value #MAX_EDITS} modifiche (WP-147), perché togliere qualche goal di fila è
 * normale. Si conta prima del main thread, perché ogni richiesta eseguita riscrive {@code nav-queue.json}. Java puro, da
 * qualunque thread.
 */
public final class GoalLimit {
	public static final int MAX_ADDED = 10;
	public static final int MAX_EDITS = 30;
	static final long WINDOW_MILLIS = 10_000;

	private final int max;
	/** Id dell'istanza → gli istanti delle richieste ammesse, solo quelli ancora nella finestra. */
	private final Map<Long, ArrayDeque<Long>> admitted = new HashMap<>();

	/** @param max quante richieste per istanza in una finestra */
	public GoalLimit(int max) {
		this.max = max;
	}

	/** @param now millisecondi monotoni */
	public synchronized boolean admit(long instance, long now) {
		admitted.values().removeIf(times -> {
			while (!times.isEmpty() && now - times.peekFirst() >= WINDOW_MILLIS) {
				times.removeFirst();
			}
			return times.isEmpty();
		});
		ArrayDeque<Long> times = admitted.computeIfAbsent(instance, i -> new ArrayDeque<>());
		if (times.size() >= max) {
			return false;
		}
		times.addLast(now);
		return true;
	}
}
