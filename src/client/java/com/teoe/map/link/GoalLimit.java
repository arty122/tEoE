package com.teoe.map.link;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/**
 * Quanti goal si accettano da un'istanza (WP-139): al più {@value #MAX} ogni {@value #WINDOW_MILLIS} ms. Si conta prima
 * del main thread, perché ogni goal accodato riscrive {@code nav-queue.json}. Java puro, da qualunque thread.
 */
public final class GoalLimit {
	static final int MAX = 10;
	static final long WINDOW_MILLIS = 10_000;

	/** Id dell'istanza → gli istanti dei goal ammessi, solo quelli ancora nella finestra. */
	private final Map<Long, ArrayDeque<Long>> admitted = new HashMap<>();

	/** @param now millisecondi monotoni */
	public synchronized boolean admit(long instance, long now) {
		admitted.values().removeIf(times -> {
			while (!times.isEmpty() && now - times.peekFirst() >= WINDOW_MILLIS) {
				times.removeFirst();
			}
			return times.isEmpty();
		});
		ArrayDeque<Long> times = admitted.computeIfAbsent(instance, i -> new ArrayDeque<>());
		if (times.size() >= MAX) {
			return false;
		}
		times.addLast(now);
		return true;
	}
}
