package com.teoe.map.importer;

import com.teoe.map.core.CellState;

import org.jetbrains.annotations.Nullable;

/**
 * Dai segnali di XaeroPlus allo stato di tEoE, per un chunk (WP-98). Java puro.
 * <p>
 * Segnali (un bit ciascuno, da {@link XaeroPlusSource.Database#signal()}): {@link #N} nuovo (Palette NewChunks),
 * {@link #I} analizzato e non nuovo (Palette NewChunks, inverso), {@link #G} generazione vecchia (OldChunks, e OldBiomes
 * solo in Overworld). Esito, vince la prima riga vera:
 * <ol>
 *   <li>N e G → scartato (dati contraddittori);</li>
 *   <li>N e I → scartato (possibile col <i>rescan</i> di XaeroPlus);</li>
 *   <li>N → {@link CellState#NEW};</li>
 *   <li>G → {@link CellState#OLD_GEN};</li>
 *   <li>I → {@link CellState#OLD};</li>
 *   <li>altrimenti niente.</li>
 * </ol>
 * {@link CellState#SOFT_OLD} non si produce mai: XaeroPlus non ha il segnale dei fluidi.
 */
public final class XaeroPlusMerge {
	/** Nuovo (Palette NewChunks). */
	public static final int N = 1;
	/** Analizzato, non nuovo (Palette NewChunks, inverso). */
	public static final int I = 2;
	/** Generazione vecchia (OldChunks, OldBiomes). */
	public static final int G = 4;

	private XaeroPlusMerge() {
	}

	/** L'esito di un chunk. */
	public enum Outcome {
		NONE(null),
		NEW(CellState.NEW),
		OLD_GEN(CellState.OLD_GEN),
		OLD(CellState.OLD),
		/** Nuovo e di generazione vecchia: scartato. */
		DISCARD_NEW_OLD_GEN(null),
		/** Nuovo e non nuovo: scartato. */
		DISCARD_NEW_INVERSE(null);

		private final @Nullable CellState state;

		Outcome(@Nullable CellState state) {
			this.state = state;
		}

		/** Lo stato da scrivere; {@code null} per niente e per gli scartati. */
		public @Nullable CellState state() {
			return state;
		}
	}

	private static final Outcome[] TABLE = new Outcome[8];

	static {
		for (int s = 0; s < TABLE.length; s++) {
			TABLE[s] = compute(s);
		}
	}

	/** L'esito dei segnali {@code signals} (OR di {@link #N}, {@link #I}, {@link #G}; gli altri bit si ignorano). */
	public static Outcome outcome(int signals) {
		return TABLE[signals & 7];
	}

	private static Outcome compute(int s) {
		boolean n = (s & N) != 0;
		boolean i = (s & I) != 0;
		boolean g = (s & G) != 0;
		if (n && g) {
			return Outcome.DISCARD_NEW_OLD_GEN;
		}
		if (n && i) {
			return Outcome.DISCARD_NEW_INVERSE;
		}
		if (n) {
			return Outcome.NEW;
		}
		if (g) {
			return Outcome.OLD_GEN;
		}
		if (i) {
			return Outcome.OLD;
		}
		return Outcome.NONE;
	}
}
