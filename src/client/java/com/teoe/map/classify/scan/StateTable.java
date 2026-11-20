package com.teoe.map.classify.scan;

/**
 * Flag di {@link BlockSets} per ogni stato del blocco, indicizzati per id dello stato (l'ordine del registro globale
 * degli stati, quello del palette globale). Immutabile; si costruisce una volta e poi le regole leggono solo array,
 * senza ricerche nel registro.
 */
public final class StateTable {
	private final int[] flags;
	/** Per ogni bit dei flag, quanti stati lo hanno (serve per il palette globale). */
	private final int[] countByBit = new int[Integer.SIZE];

	/** @param flags flag per id dello stato; l'array viene copiato */
	public StateTable(int[] flags) {
		this.flags = flags.clone();
		for (int f : this.flags) {
			while (f != 0) {
				countByBit[Integer.numberOfTrailingZeros(f)]++;
				f &= f - 1;
			}
		}
	}

	/** Numero di stati del registro: è anche la lunghezza del palette globale. */
	public int size() {
		return flags.length;
	}

	/** Flag dello stato; {@code 0} per un id fuori dal registro. */
	public int flags(int stateId) {
		return stateId >= 0 && stateId < flags.length ? flags[stateId] : 0;
	}

	/** Lo stato ha almeno uno dei flag di {@code mask}. */
	public boolean has(int stateId, int mask) {
		return (flags(stateId) & mask) != 0;
	}

	/** Quanti stati del registro hanno il flag {@code flag} (un solo bit). */
	public int countWith(int flag) {
		if (Integer.bitCount(flag) != 1) {
			throw new IllegalArgumentException("Serve un solo flag: " + flag);
		}
		return countByBit[Integer.numberOfTrailingZeros(flag)];
	}
}
