package com.teoe.map.style;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;

/**
 * Gli ultimi chunk comparsi sulla mappa (WP-153), per farli brillare un momento. Un anello di {@link #CAPACITY} voci: al
 * login ne arrivano migliaia e le più vecchie si perdono, è solo un effetto. Java puro, solo main thread (che è anche il
 * render thread).
 */
public final class DiscoveryLog {
	static final int CAPACITY = 1024;
	/** Quanto brilla un chunk. */
	static final long GLOW_NANOS = 1_400_000_000L;

	private static final DiscoveryLog INSTANCE = new DiscoveryLog();

	private final DimKey[] dims = new DimKey[CAPACITY];
	private final CellState[] states = new CellState[CAPACITY];
	private final int[] xs = new int[CAPACITY];
	private final int[] zs = new int[CAPACITY];
	private final long[] times = new long[CAPACITY];
	private int next;
	private int size;

	/** Riceve i chunk che brillano ancora. */
	interface Visitor {
		/** @param age 0 appena arrivato, 1 spento */
		void cell(DimKey dim, int cx, int cz, CellState state, float age);
	}

	DiscoveryLog() {
	}

	public static DiscoveryLog get() {
		return INSTANCE;
	}

	/** Un chunk scritto adesso per la prima volta sulla mappa. */
	public void add(DimKey dim, int cx, int cz, CellState state, long now) {
		dims[next] = dim;
		states[next] = state;
		xs[next] = cx;
		zs[next] = cz;
		times[next] = now;
		next = (next + 1) % CAPACITY;
		size = Math.min(size + 1, CAPACITY);
	}

	/** Dimentica tutto (uscita dal mondo). */
	public void clear() {
		size = 0;
	}

	/** Visita i chunk arrivati da meno di {@link #GLOW_NANOS}, dal più recente. */
	void forEach(long now, Visitor visitor) {
		for (int k = 1; k <= size; k++) {
			int i = Math.floorMod(next - k, CAPACITY);
			long age = now - times[i];
			if (age >= GLOW_NANOS) {
				size = k - 1; // da qui in poi sono tutti più vecchi
				return;
			}
			visitor.cell(dims[i], xs[i], zs[i], states[i], Math.max(0, age) / (float) GLOW_NANOS);
		}
	}
}
