package com.teoe.map.console;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Il registro dei tile cambiati per la console (WP-134), Java puro. Due passi:
 * <ol>
 *   <li>{@link #changed}, dai listener dello storage (anche col lock dello store: solo un inserimento);</li>
 *   <li>{@link #drain}, dai thread della console: passa al registro numerato i soli tile che si possono segnalare
 *   (le aree nascoste le conosce chi chiama).</li>
 * </ol>
 * La pagina tiene l'ultimo numero visto e chiede {@link #since}. Un tile ripetuto conta una volta, con l'ultimo numero. Un
 * numero più vecchio del registro, di prima di un {@link #reset} o di un altro registro → <i>ricarica tutto</i>: per
 * questo i numeri partono da un punto casuale. Thread-safe.
 */
public final class TileChanges {
	/** Tile al massimo nel registro e in attesa. */
	static final int CAPACITY = 4096;

	/** I tile cambiati dopo il numero chiesto e il numero nuovo; con {@code reload} l'elenco è vuoto. */
	public record Since(boolean reload, List<TileRef> tiles, long cursor) {
	}

	private final int capacity;
	private final Set<TileRef> pending = new LinkedHashSet<>();
	private final Map<TileRef, Long> log = new LinkedHashMap<>();
	private long last;
	/** Il numero più vecchio da cui il registro è completo. */
	private long floor;
	/** Cambia a ogni {@link #reset}: un tile controllato prima non entra nel registro dopo. */
	private int resets;

	/** @param start il primo numero (casuale, sotto 2^52: la pagina lo tiene in un {@code Number}) */
	public TileChanges(long start) {
		this(start, CAPACITY);
	}

	TileChanges(long start, int capacity) {
		this.capacity = capacity;
		this.last = start;
		this.floor = start;
	}

	/** Un tile è cambiato. */
	public synchronized void changed(TileRef tile) {
		if (pending.add(tile) && pending.size() > capacity) {
			reset(); // troppi insieme (es. un import): costa meno ricaricare la mappa
		}
	}

	/**
	 * Passa al registro i tile in attesa per cui {@code visible} è vero. {@code visible} gira fuori dal monitor (può
	 * leggere un tile dal disco); un tile che cambia intanto torna in attesa. Al più {@code max} per chiamata.
	 */
	public void drain(int max, Predicate<TileRef> visible) {
		List<TileRef> batch = new ArrayList<>();
		int generation;
		synchronized (this) {
			generation = resets;
			for (Iterator<TileRef> it = pending.iterator(); it.hasNext() && batch.size() < max; ) {
				batch.add(it.next());
				it.remove();
			}
		}
		for (TileRef t : batch) {
			if (visible.test(t)) {
				add(t, generation);
			}
		}
	}

	private synchronized void add(TileRef t, int generation) {
		if (generation != resets) {
			return;
		}
		log.remove(t);
		log.put(t, ++last);
		if (log.size() > capacity) {
			Iterator<Long> it = log.values().iterator();
			floor = it.next();
			it.remove();
		}
	}

	/** I tile cambiati dopo {@code cursor}. */
	public synchronized Since since(long cursor) {
		if (cursor < floor || cursor > last) {
			return new Since(true, List.of(), last);
		}
		List<TileRef> out = new ArrayList<>();
		log.forEach((t, n) -> {
			if (n > cursor) {
				out.add(t);
			}
		});
		return new Since(false, List.copyOf(out), last);
	}

	/** Da adesso chi ha un numero di prima ricarica tutto (aree nascoste, colori o mondo cambiati). */
	public synchronized void reset() {
		pending.clear();
		log.clear();
		floor = ++last;
		resets++;
	}
}
