package com.teoe.map.pin;

import com.teoe.map.core.DimKey;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * Indice spaziale dei pin (WP-79), Java puro e immutabile: i pin di ogni dimensione raggruppati in celle di
 * {@link #INDEX_CELL} × {@link #INDEX_CELL} chunk. Lo costruisce {@link PinStore#index()} dopo ogni modifica e lo usano
 * il disegno e l'hit-test, così il costo dipende dai pin vicini allo schermo e non dal totale. {@link PinDrawPlan} ne
 * costruisce altri, con i soli pin tenuti dal diradamento e celle di lato adatto allo zoom.
 * <p>
 * <b>Ordine:</b> ogni pin ha un numero d'ordine, la sua posizione nella lista da cui l'indice è costruito (la lista
 * dello store, in ordine di inserimento: il numero più alto è il più recente). Le query restituiscono i numeri
 * d'ordine crescenti, cioè dal più vecchio al più recente (l'ordine di disegno).
 * <p>
 * <b>Query:</b> rettangolo di chunk con gli estremi compresi; il costo è il minimo tra le celle del rettangolo e le
 * celle non vuote della dimensione (uno zoom molto lontano non scorre milioni di celle vuote), più i pin delle celle
 * toccate. Costruzione in O(n) con tabelle di tipi primitivi (niente boxing).
 */
public final class PinIndex {
	/** Lato di una cella dell'indice dello store, in chunk. */
	public static final int INDEX_CELL = 64;
	/** {@code log2(INDEX_CELL)}. */
	static final int DEFAULT_SHIFT = 6;
	/** Lato massimo di una cella: {@code 2^MAX_SHIFT} chunk. */
	static final int MAX_SHIFT = 26;
	/** Un indice senza pin. */
	public static final PinIndex EMPTY = new PinIndex(List.of(), d -> DEFAULT_SHIFT);

	private final List<Pin> pins;
	private final int[] chunkX;
	private final int[] chunkZ;
	private final Map<DimKey, Cells> dims = new HashMap<>();

	/**
	 * Le celle non vuote di una dimensione: la cella {@code c} (chiave {@code keys[c]}) ha i numeri d'ordine
	 * {@code members[start[c] .. start[c + 1])}, crescenti.
	 */
	private static final class Cells {
		final int shift;
		final LongIntTable table;
		final long[] keys;
		final int[] start;
		final int[] members;

		Cells(int shift, LongIntTable table, long[] keys, int[] start, int[] members) {
			this.shift = shift;
			this.table = table;
			this.keys = keys;
			this.start = start;
			this.members = members;
		}
	}

	private PinIndex(List<Pin> list, ToIntFunction<DimKey> shiftOf) {
		pins = List.copyOf(list);
		int n = pins.size();
		chunkX = new int[n];
		chunkZ = new int[n];
		Map<DimKey, PinIndex.IntList> byDim = new LinkedHashMap<>();
		for (int i = 0; i < n; i++) {
			Pin p = pins.get(i);
			chunkX[i] = p.chunkX();
			chunkZ[i] = p.chunkZ();
			byDim.computeIfAbsent(p.dim(), d -> new IntList()).add(i);
		}
		for (Map.Entry<DimKey, IntList> e : byDim.entrySet()) {
			int shift = Math.max(0, Math.min(MAX_SHIFT, shiftOf.applyAsInt(e.getKey())));
			dims.put(e.getKey(), build(e.getValue(), shift));
		}
	}

	/** Le celle dei pin {@code orders} (crescenti): conteggio per cella, posizioni, riempimento. */
	private Cells build(IntList orders, int shift) {
		int m = orders.size();
		LongIntTable table = new LongIntTable(m);
		int[] cellOf = new int[m];
		IntList counts = new IntList();
		long[] keys = new long[Math.min(m, 16)];
		for (int i = 0; i < m; i++) {
			int o = orders.get(i);
			long key = key(chunkX[o] >> shift, chunkZ[o] >> shift);
			int c = table.get(key);
			if (c < 0) {
				c = counts.size();
				table.put(key, c);
				counts.add(0);
				if (c == keys.length) {
					keys = Arrays.copyOf(keys, keys.length * 2);
				}
				keys[c] = key;
			}
			cellOf[i] = c;
			counts.set(c, counts.get(c) + 1);
		}
		int cells = counts.size();
		int[] start = new int[cells + 1];
		for (int c = 0; c < cells; c++) {
			start[c + 1] = start[c] + counts.get(c);
		}
		int[] fill = Arrays.copyOf(start, cells);
		int[] members = new int[m];
		for (int i = 0; i < m; i++) {
			members[fill[cellOf[i]]++] = orders.get(i); // in ordine: crescenti dentro la cella
		}
		return new Cells(shift, table, Arrays.copyOf(keys, cells), start, members);
	}

	/** L'indice dei pin di {@code pins}, nell'ordine della lista (l'ultimo è il più recente), con celle di 64 chunk. */
	public static PinIndex of(List<Pin> pins) {
		return pins.isEmpty() ? EMPTY : new PinIndex(pins, d -> DEFAULT_SHIFT);
	}

	/** Come {@link #of(List)}, con celle di {@code 2^shiftOf(dim)} chunk per dimensione (entro 1..2^26). */
	static PinIndex of(List<Pin> pins, ToIntFunction<DimKey> shiftOf) {
		return new PinIndex(pins, shiftOf);
	}

	/** Tutti i pin, in ordine. */
	public List<Pin> all() {
		return pins;
	}

	public int size() {
		return pins.size();
	}

	/** Il pin con il numero d'ordine {@code order}. */
	public Pin pin(int order) {
		return pins.get(order);
	}

	/** Il numero di celle non vuote della dimensione {@code dim} (per i test). */
	int cellCount(DimKey dim) {
		Cells c = dims.get(dim);
		return c == null ? 0 : c.keys.length;
	}

	/**
	 * I numeri d'ordine dei pin di {@code dim} nei chunk {@code [minCx, maxCx] × [minCz, maxCz]} (estremi compresi),
	 * crescenti. Un rettangolo vuoto ({@code min > max}) non dà nulla.
	 */
	public int[] query(DimKey dim, int minCx, int minCz, int maxCx, int maxCz) {
		Cells cells = dims.get(dim);
		if (cells == null || minCx > maxCx || minCz > maxCz) {
			return new int[0];
		}
		int shift = cells.shift;
		int cx0 = minCx >> shift;
		int cz0 = minCz >> shift;
		int cx1 = maxCx >> shift;
		int cz1 = maxCz >> shift;
		IntList out = new IntList();
		long inRect = ((long) cx1 - cx0 + 1) * ((long) cz1 - cz0 + 1);
		boolean sorted = true;
		if (inRect <= cells.keys.length) {
			for (int cz = cz0; cz <= cz1; cz++) {
				for (int cx = cx0; cx <= cx1; cx++) {
					int c = cells.table.get(key(cx, cz));
					if (c >= 0) {
						collect(cells, c, minCx, minCz, maxCx, maxCz, cx == cx0 || cx == cx1 || cz == cz0 || cz == cz1,
								out);
					}
				}
			}
			sorted = inRect == 1;
		} else {
			for (int c = 0; c < cells.keys.length; c++) {
				long k = cells.keys[c];
				int cx = (int) (k >> 32);
				int cz = (int) k;
				if (cx < cx0 || cx > cx1 || cz < cz0 || cz > cz1) {
					continue;
				}
				collect(cells, c, minCx, minCz, maxCx, maxCz, cx == cx0 || cx == cx1 || cz == cz0 || cz == cz1, out);
			}
			sorted = cells.keys.length == 1;
		}
		int[] result = out.toArray();
		if (!sorted) {
			Arrays.sort(result);
		}
		return result;
	}

	/** Come {@link #query(DimKey, int, int, int, int)}, come lista di pin (per i test e le letture semplici). */
	public List<Pin> pinsIn(DimKey dim, int minCx, int minCz, int maxCx, int maxCz) {
		int[] orders = query(dim, minCx, minCz, maxCx, maxCz);
		List<Pin> out = new ArrayList<>(orders.length);
		for (int o : orders) {
			out.add(pins.get(o));
		}
		return out;
	}

	private void collect(Cells cells, int c, int minCx, int minCz, int maxCx, int maxCz, boolean border,
			IntList out) {
		int from = cells.start[c];
		int to = cells.start[c + 1];
		if (!border) { // una cella tutta dentro il rettangolo
			out.addAll(cells.members, from, to);
			return;
		}
		for (int i = from; i < to; i++) {
			int o = cells.members[i];
			int cx = chunkX[o];
			int cz = chunkZ[o];
			if (cx >= minCx && cx <= maxCx && cz >= minCz && cz <= maxCz) {
				out.add(o);
			}
		}
	}

	private static long key(int cellX, int cellZ) {
		return ((long) cellX << 32) | (cellZ & 0xFFFFFFFFL);
	}

	/** Lista di {@code int} che cresce, senza boxing. */
	static final class IntList {
		private int[] data = new int[8];
		private int size;

		void add(int v) {
			if (size == data.length) {
				data = Arrays.copyOf(data, size * 2);
			}
			data[size++] = v;
		}

		void addAll(int[] values, int from, int to) {
			int len = to - from;
			if (size + len > data.length) {
				data = Arrays.copyOf(data, Math.max(data.length * 2, size + len));
			}
			System.arraycopy(values, from, data, size, len);
			size += len;
		}

		void set(int i, int v) {
			data[i] = v;
		}

		int size() {
			return size;
		}

		int get(int i) {
			return data[i];
		}

		int[] toArray() {
			return Arrays.copyOf(data, size);
		}
	}

	/** Tabella a indirizzamento aperto {@code long → int} (valori ≥ 0), senza boxing. Non si toglie nulla. */
	static final class LongIntTable {
		private final long[] keys;
		private final int[] values;
		private final int mask;

		LongIntTable(int expected) {
			int cap = Integer.highestOneBit(Math.max(8, expected) * 2 - 1) << 1;
			keys = new long[cap];
			values = new int[cap];
			Arrays.fill(values, -1);
			mask = cap - 1;
		}

		private int slot(long key) {
			long h = key * 0x9E3779B97F4A7C15L;
			return (int) (h ^ (h >>> 32)) & mask;
		}

		/** Il valore di {@code key}, o −1. */
		int get(long key) {
			for (int i = slot(key); values[i] >= 0; i = (i + 1) & mask) {
				if (keys[i] == key) {
					return values[i];
				}
			}
			return -1;
		}

		/** Mette {@code value} (≥ 0) per {@code key}; restituisce il valore di prima, o −1. */
		int put(long key, int value) {
			int i = slot(key);
			for (; values[i] >= 0; i = (i + 1) & mask) {
				if (keys[i] == key) {
					int old = values[i];
					values[i] = value;
					return old;
				}
			}
			keys[i] = key;
			values[i] = value;
			return -1;
		}
	}
}
