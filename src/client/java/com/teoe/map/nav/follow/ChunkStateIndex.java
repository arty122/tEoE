package com.teoe.map.nav.follow;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

import java.util.Arrays;

/**
 * L'indice spaziale del {@link TrailChunkLog}: posizione del chunk → valore 1..3 (la coda), 0 = assente. A regioni di
 * {@value #SIDE} × {@value #SIDE} chunk con 2 bit per chunk (8 {@code long} per regione, in un unico array), una mappa
 * regione → posizione nell'array e una piccola cache delle regioni lette ({@value #CACHE} posti a indirizzamento
 * diretto): i navigatori leggono soprattutto vicini (4 vicini, anelli della penalità, celle a ±d lungo un angolo), in
 * poche regioni, quindi la maggior parte delle letture non tocca la mappa. Con una mappa {@code long → byte} il calcolo di un goal con 65.536 voci dense
 * richiedeva ~4 ms (GUIDE §18). Le regioni vuote tornano libere.
 * <p>
 * Non thread-safe (main thread, come il registro).
 */
final class ChunkStateIndex {
	static final int SHIFT = 4;
	static final int SIDE = 1 << SHIFT;
	private static final int MASK = SIDE - 1;
	/** {@code long} per regione: {@code SIDE² × 2} bit. */
	private static final int WORDS = SIDE * SIDE * 2 / 64;
	private static final long NO_KEY = Long.MIN_VALUE;
	/** I posti della cache delle regioni (potenza di 2). */
	static final int CACHE = 64;

	private final Long2IntOpenHashMap regions = new Long2IntOpenHashMap();
	private long[] bits = new long[WORDS * 64];
	private int[] counts = new int[64];
	private int used;
	private final IntArrayList free = new IntArrayList();
	private int size;

	/** Le chiavi delle regioni in cache ({@link #NO_KEY} = posto vuoto) e le loro posizioni ({@code -1} = assente). */
	private final long[] cacheKeys = new long[CACHE];
	private final int[] cacheRegions = new int[CACHE];

	ChunkStateIndex() {
		regions.defaultReturnValue(-1);
		Arrays.fill(cacheKeys, NO_KEY);
	}

	/** Le posizioni nell'indice. */
	int size() {
		return size;
	}

	/** Il valore del chunk, {@code 0} se non c'è. */
	int get(int cx, int cz) {
		int r = region(cx, cz);
		if (r < 0) {
			return 0;
		}
		int bit = bit(cx, cz);
		return (int) (bits[r * WORDS + (bit >>> 6)] >>> (bit & 63)) & 3;
	}

	/** I bit pari di una riga: un bit per chunk (il bit basso dei suoi 2). */
	private static final long EVEN = 0x5555_5555L;
	private static final int ROW_BITS = SIDE * 2;

	/**
	 * La frontiera dei chunk con valore {@code value}: per ogni regione {@code r} e riga {@code z} della regione,
	 * {@code out[r × SIDE + z]} ha il bit {@code 2x} acceso se il chunk {@code (x, z)} della regione ha valore
	 * {@code value} e almeno uno dei 4 vicini cardinali assente (anche nelle regioni accanto). Calcolata sui bit, una
	 * riga alla volta: per la frontiera di {@code GoalSelector}, che poi controlla ogni voce con {@link #inMask}.
	 */
	int[] frontier(int value) {
		int[] out = new int[used * SIDE];
		long[] keys = regions.keySet().toLongArray();
		for (long key : keys) {
			int r = regions.get(key);
			int rx = (int) (key >> 32);
			int rz = (int) key;
			int west = regionAt(rx - 1, rz);
			int east = regionAt(rx + 1, rz);
			int north = regionAt(rx, rz - 1);
			int south = regionAt(rx, rz + 1);
			for (int z = 0; z < SIDE; z++) {
				long row = row(r, z);
				long hit = switch (value) {
					case 1 -> row & ~(row >>> 1);
					case 2 -> ~row & (row >>> 1);
					default -> row & (row >>> 1);
				} & EVEN;
				if (hit == 0) {
					continue;
				}
				long known = known(row);
				long w = ((known << 2) | (west < 0 ? 0 : known(row(west, z)) >>> (ROW_BITS - 2))) & EVEN;
				long e = ((known >>> 2) | (east < 0 ? 0 : (known(row(east, z)) & 1) << (ROW_BITS - 2))) & EVEN;
				long n = z > 0 ? known(row(r, z - 1)) : north < 0 ? 0 : known(row(north, SIDE - 1));
				long s = z < MASK ? known(row(r, z + 1)) : south < 0 ? 0 : known(row(south, 0));
				out[r * SIDE + z] = (int) (hit & ~(w & e & n & s));
			}
		}
		return out;
	}

	/** {@code true} se il chunk {@code (cx, cz)}, nella regione {@code r} (da {@link #put}), è acceso in {@code mask}. */
	static boolean inMask(int[] mask, int r, int cx, int cz) {
		return ((mask[r * SIDE + (cz & MASK)] >>> ((cx & MASK) << 1)) & 1) != 0;
	}

	/** La riga {@code z} della regione {@code r}: 2 bit per chunk, chunk {@code x} ai bit {@code 2x, 2x + 1}. */
	private long row(int r, int z) {
		long word = bits[r * WORDS + (z >>> 1)];
		return (z & 1) == 0 ? word & 0xFFFF_FFFFL : word >>> 32;
	}

	/** Un bit (pari) per chunk presente. */
	private static long known(long row) {
		return (row | (row >>> 1)) & EVEN;
	}

	/** La regione delle coordinate di regione {@code (rx, rz)}; {@code -1} se non c'è. */
	private int regionAt(int rx, int rz) {
		return regions.get(((long) rx << 32) | (rz & 0xFFFF_FFFFL));
	}

	/**
	 * Imposta il valore {@code 1..3} di un chunk assente.
	 *
	 * @return la regione del chunk, valida finché il chunk resta nell'indice (una regione si libera solo vuota)
	 */
	int put(int cx, int cz, int value) {
		int r = region(cx, cz);
		if (r < 0) {
			r = allocate(regionKey(cx, cz));
		}
		int bit = bit(cx, cz);
		int w = r * WORDS + (bit >>> 6);
		long old = (bits[w] >>> (bit & 63)) & 3;
		if (old != 0) {
			throw new IllegalStateException("chunk già nell'indice: " + cx + ", " + cz);
		}
		bits[w] |= (long) value << (bit & 63);
		counts[r]++;
		size++;
		return r;
	}

	/** Toglie il chunk, se c'è. */
	void remove(int cx, int cz) {
		int r = region(cx, cz);
		if (r < 0) {
			return;
		}
		int bit = bit(cx, cz);
		int w = r * WORDS + (bit >>> 6);
		if (((bits[w] >>> (bit & 63)) & 3) == 0) {
			return;
		}
		bits[w] &= ~(3L << (bit & 63));
		size--;
		if (--counts[r] == 0) {
			long key = regionKey(cx, cz);
			regions.remove(key);
			free.add(r);
			cacheKeys[slot(key)] = NO_KEY;
		}
	}

	void clear() {
		regions.clear();
		Arrays.fill(bits, 0, used * WORDS, 0);
		Arrays.fill(counts, 0, used, 0);
		used = 0;
		free.clear();
		size = 0;
		Arrays.fill(cacheKeys, NO_KEY);
	}

	private int region(int cx, int cz) {
		long key = regionKey(cx, cz);
		int s = slot(key);
		if (cacheKeys[s] != key) {
			cacheKeys[s] = key;
			cacheRegions[s] = regions.get(key);
		}
		return cacheRegions[s];
	}

	private static int slot(long key) {
		return (int) (key ^ (key >>> 29) ^ (key >>> 32) * 7) & (CACHE - 1);
	}

	private int allocate(long key) {
		int r;
		if (!free.isEmpty()) {
			r = free.popInt();
		} else {
			r = used++;
			if (r >= counts.length) {
				counts = Arrays.copyOf(counts, counts.length * 2);
				bits = Arrays.copyOf(bits, counts.length * WORDS);
			}
		}
		regions.put(key, r);
		int s = slot(key);
		cacheKeys[s] = key;
		cacheRegions[s] = r;
		return r;
	}

	private static long regionKey(int cx, int cz) {
		return ((long) (cx >> SHIFT) << 32) | ((cz >> SHIFT) & 0xFFFF_FFFFL);
	}

	private static int bit(int cx, int cz) {
		return (((cz & MASK) << SHIFT) | (cx & MASK)) << 1;
	}
}
