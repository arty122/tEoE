package com.teoe.map.session;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;

/**
 * Finestra di tempo degli old chunk "caricati da poco" (WP-26, WP-29, GUIDE §7): per ogni chunk classificato OLD in
 * questa sessione e ancora caricato, l'istante della classificazione e il numero di segnali dei fluidi ricevuti. Il
 * chunk passa la soglia quando riceve almeno {@code minSignals} segnali entro {@link #WINDOW_NANOS} dalla
 * classificazione.
 * <p>
 * Java puro, usata solo dal main thread. Le voci si tolgono all'unload del chunk, al cambio di level, a finestra
 * scaduta e dopo un upgrade riuscito, quindi le mappe non superano il numero di chunk caricati.
 */
final class RecentOldWindow {
	/** Finestra dopo la classificazione OLD: costante di 3 s (WP-29, prima opzione {@code recentOldWindowSec}). */
	static final long WINDOW_NANOS = 3_000_000_000L;
	/**
	 * Segnali (pacchetti con un fluido che scorre) che servono nella finestra: costante 2 (fino al WP-45 opzione della
	 * config, WP-29). Contro gli eventi isolati: un chunk che si assesta ne manda di più in pochi secondi.
	 */
	static final int MIN_SIGNALS = 2;

	private final Long2LongOpenHashMap classifiedAt = new Long2LongOpenHashMap();
	private final Long2IntOpenHashMap signals = new Long2IntOpenHashMap();

	/** Il chunk è stato classificato OLD all'istante {@code nanos} ({@link System#nanoTime()}): conteggio da zero. */
	void classified(int cx, int cz, long nanos) {
		long key = key(cx, cz);
		classifiedAt.put(key, nanos);
		signals.remove(key);
	}

	/**
	 * Un segnale dei fluidi (un pacchetto) per il chunk all'istante {@code nowNanos}: lo conta e dice se il chunk ha
	 * raggiunto {@code minSignals} segnali entro la finestra. Un chunk non registrato non conta; una voce scaduta si
	 * toglie e la finestra non si riapre.
	 */
	boolean signal(int cx, int cz, long nowNanos, int minSignals) {
		long key = key(cx, cz);
		if (!classifiedAt.containsKey(key)) {
			return false;
		}
		if (nowNanos - classifiedAt.get(key) > WINDOW_NANOS) {
			remove(key);
			return false;
		}
		return signals.addTo(key, 1) + 1 >= minSignals;
	}

	void remove(int cx, int cz) {
		remove(key(cx, cz));
	}

	void clear() {
		classifiedAt.clear();
		signals.clear();
	}

	int size() {
		return classifiedAt.size();
	}

	private void remove(long key) {
		classifiedAt.remove(key);
		signals.remove(key);
	}

	private static long key(int cx, int cz) {
		return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
	}
}
