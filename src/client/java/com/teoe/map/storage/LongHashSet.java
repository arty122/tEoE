package com.teoe.map.storage;

import java.util.Arrays;

/**
 * Insieme di {@code long} a indirizzamento aperto (sondaggio lineare, cancellazione con backward shift), senza boxing.
 * Lo slot vuoto è {@code 0}; la chiave 0 è gestita a parte. Non thread-safe.
 */
final class LongHashSet {
	private static final float LOAD_FACTOR = 0.5f;

	private long[] keys;
	private int mask;
	private int size;
	private boolean hasZero;
	private int resizeAt;

	LongHashSet() {
		this(16);
	}

	LongHashSet(int expected) {
		int cap = Integer.highestOneBit(Math.max(8, (int) (expected / LOAD_FACTOR)) - 1) << 1;
		allocate(cap);
	}

	/** Coppia di {@code int} in un {@code long}: {@code x} nei 32 bit alti. */
	static long pack(int x, int z) {
		return ((long) x << 32) | (z & 0xFFFF_FFFFL);
	}

	static int unpackX(long key) {
		return (int) (key >> 32);
	}

	static int unpackZ(long key) {
		return (int) key;
	}

	int size() {
		return size;
	}

	boolean contains(long key) {
		if (key == 0) {
			return hasZero;
		}
		long[] k = keys;
		for (int i = slot(key); ; i = (i + 1) & mask) {
			long cur = k[i];
			if (cur == 0) {
				return false;
			}
			if (cur == key) {
				return true;
			}
		}
	}

	/** @return true se la chiave non c'era */
	boolean add(long key) {
		if (key == 0) {
			if (hasZero) {
				return false;
			}
			hasZero = true;
			size++;
			return true;
		}
		long[] k = keys;
		int i = slot(key);
		for (; ; i = (i + 1) & mask) {
			long cur = k[i];
			if (cur == 0) {
				break;
			}
			if (cur == key) {
				return false;
			}
		}
		k[i] = key;
		if (++size > resizeAt) {
			rehash(keys.length << 1);
		}
		return true;
	}

	/** @return true se la chiave c'era */
	boolean remove(long key) {
		if (key == 0) {
			if (!hasZero) {
				return false;
			}
			hasZero = false;
			size--;
			return true;
		}
		long[] k = keys;
		int i = slot(key);
		for (; ; i = (i + 1) & mask) {
			long cur = k[i];
			if (cur == 0) {
				return false;
			}
			if (cur == key) {
				break;
			}
		}
		// Backward shift: riporta indietro gli elementi successivi della stessa sequenza di sondaggio.
		int hole = i;
		for (int j = (hole + 1) & mask; ; j = (j + 1) & mask) {
			long cur = k[j];
			if (cur == 0) {
				break;
			}
			int ideal = slot(cur);
			boolean movable = hole <= j ? (ideal <= hole || ideal > j) : (ideal <= hole && ideal > j);
			if (movable) {
				k[hole] = cur;
				hole = j;
			}
		}
		k[hole] = 0;
		size--;
		return true;
	}

	void clear() {
		Arrays.fill(keys, 0);
		hasZero = false;
		size = 0;
	}

	long[] toArray() {
		long[] out = new long[size];
		int n = 0;
		if (hasZero) {
			out[n++] = 0;
		}
		for (long key : keys) {
			if (key != 0) {
				out[n++] = key;
			}
		}
		return out;
	}

	private int slot(long key) {
		long h = key * 0x9E37_79B9_7F4A_7C15L;
		return (int) (h ^ (h >>> 32)) & mask;
	}

	private void allocate(int capacity) {
		keys = new long[capacity];
		mask = capacity - 1;
		resizeAt = (int) (capacity * LOAD_FACTOR);
	}

	private void rehash(int capacity) {
		long[] old = keys;
		allocate(capacity);
		for (long key : old) {
			if (key != 0) {
				int i = slot(key);
				while (keys[i] != 0) {
					i = (i + 1) & mask;
				}
				keys[i] = key;
			}
		}
	}
}
