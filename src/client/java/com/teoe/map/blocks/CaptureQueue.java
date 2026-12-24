package com.teoe.map.blocks;

import it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;

/**
 * I chunk caricati da catturare (WP-127): quelli di un'area nuova, appena c'è posto, e quelli con blocchi cambiati, dopo
 * {@value #UPDATE_DELAY_TICKS} tick dal primo cambio (così un chunk si rifà al massimo una volta al secondo e i cambi
 * vicini contano una volta). Senza classi di Minecraft; le chiavi sono quelle di {@code compat.Chunks}. Main thread.
 */
final class CaptureQueue {
	/** Un secondo. */
	static final int UPDATE_DELAY_TICKS = 20;

	/** Da rifare: solo la prima riga (è cambiato il chunk a nord) o tutto il chunk. */
	static final int NONE = 0;
	static final int FIRST_ROW = 1;
	static final int FULL = 2;

	private final LongLinkedOpenHashSet added = new LongLinkedOpenHashSet();
	/** In ordine di scadenza: {@code tick di scadenza · 4 + cosa rifare}. */
	private final Long2LongLinkedOpenHashMap changed = new Long2LongLinkedOpenHashMap();
	private long polled;

	/** Un chunk di un'area nuova. */
	void add(long chunk) {
		added.add(chunk);
	}

	/** Blocchi cambiati al tick {@code now}: {@link #FIRST_ROW} o {@link #FULL}. La scadenza resta quella del primo. */
	void change(long chunk, int what, long now) {
		long old = changed.get(chunk); // 0 se manca
		changed.put(chunk, old == 0 ? (now + UPDATE_DELAY_TICKS) << 2 | what : old | what);
	}

	/** Toglie il chunk e dice cosa restava da rifare. */
	int take(long chunk) {
		int what = (int) changed.remove(chunk) & 3;
		if (added.remove(chunk)) {
			what = FULL;
		}
		return (what & FULL) != 0 ? FULL : what;
	}

	/** Toglie il prossimo chunk pronto ({@link #polled()}) e dice cosa rifare; {@link #NONE} se non ce ne sono. */
	int poll(long now) {
		if (!changed.isEmpty() && changed.get(changed.firstLongKey()) >> 2 <= now) {
			polled = changed.firstLongKey();
		} else if (!added.isEmpty()) {
			polled = added.firstLong();
		} else {
			return NONE;
		}
		return take(polled);
	}

	long polled() {
		return polled;
	}

	int size() {
		return added.size() + changed.size();
	}

	void clear() {
		added.clear();
		changed.clear();
	}
}
