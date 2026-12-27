package com.teoe.map.render;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Colori delle celle per (dimensione, stato) e priorità degli stati per i livelli ≥ 1 (SPEC §7.2). Immutabile e
 * thread-safe: quando cambia la config se ne crea una nuova e la si passa a {@link TileTextureCache#setPalette}.
 * <p>
 * I colori sono ARGB; {@code 0} è trasparente. Le tabelle per la conversione dei tile si calcolano in modo lazy, una
 * volta per dimensione.
 */
public final class ColorPalette {
	public static final int DEFAULT_NEW = 0xB0FF3030;
	public static final int DEFAULT_OLD = 0xB030FF30;
	public static final int DEFAULT_OLD_GEN = 0xB0FFD020;
	/** Azzurro: distinto dal verde di OLD anche nell'overlay (WP-26). */
	public static final int DEFAULT_SOFT_OLD = 0xB040A0FF;
	public static final List<CellState> DEFAULT_PRIORITY = List.of(CellState.NEW, CellState.OLD_GEN,
			CellState.SOFT_OLD, CellState.OLD);

	/** Gli id di stato occupano 4 bit; quelli riservati restano trasparenti. */
	private static final int STATE_IDS = 16;
	private static final int MASKS = 256;
	private static final ColorPalette DEFAULTS = builder().build();

	private final int[] baseColors;
	private final Map<DimKey, int[]> dimColors;
	private final List<CellState> priority;
	private final Map<DimKey, Tables> tables = new ConcurrentHashMap<>();

	private ColorPalette(int[] baseColors, Map<DimKey, int[]> dimColors, List<CellState> priority) {
		this.baseColors = baseColors;
		this.dimColors = dimColors;
		this.priority = priority;
	}

	public static ColorPalette defaults() {
		return DEFAULTS;
	}

	public static Builder builder() {
		return new Builder();
	}

	/** Colore ARGB di uno stato al livello 0; {@code 0} per {@link CellState#EMPTY}. */
	public int colorOf(DimKey dim, CellState s) {
		return colorsOf(dim)[s.id()];
	}

	/** Colore ARGB di una cella di livello ≥ 1: lo stato presente con la priorità più alta; {@code 0} se vuota. */
	public int colorOfMask(DimKey dim, byte mask) {
		return tables(dim).maskArgb[mask & 0xFF];
	}

	/** Priorità completa: contiene tutti gli stati non vuoti. */
	public List<CellState> priority() {
		return priority;
	}

	/** Tabella id di stato (0..15) → colore in formato ABGR di {@code NativeImage}. Non va modificata. */
	int[] stateAbgr(DimKey dim) {
		return tables(dim).stateAbgr;
	}

	/** Tabella bitmask (0..255) → colore in formato ABGR di {@code NativeImage}. Non va modificata. */
	int[] maskAbgr(DimKey dim) {
		return tables(dim).maskAbgr;
	}

	/** ARGB → ABGR e viceversa (ABGR è l'ordine dei pixel di {@code NativeImage}, byte R,G,B,A in memoria little-endian). */
	public static int toAbgr(int argb) {
		return (argb & 0xFF00FF00) | ((argb >>> 16) & 0xFF) | ((argb & 0xFF) << 16);
	}

	private int[] colorsOf(DimKey dim) {
		int[] c = dimColors.get(dim);
		return c != null ? c : baseColors;
	}

	private Tables tables(DimKey dim) {
		return tables.computeIfAbsent(dim, this::buildTables);
	}

	private Tables buildTables(DimKey dim) {
		int[] colors = colorsOf(dim);
		int[] stateAbgr = new int[STATE_IDS];
		for (int id = 0; id < STATE_IDS; id++) {
			stateAbgr[id] = toAbgr(colors[id]);
		}
		int[] maskArgb = new int[MASKS];
		for (int m = 1; m < MASKS; m++) {
			maskArgb[m] = colors[CellState.pick((byte) m, priority).id()];
		}
		int[] maskAbgr = new int[MASKS];
		for (int m = 0; m < MASKS; m++) {
			maskAbgr[m] = toAbgr(maskArgb[m]);
		}
		return new Tables(stateAbgr, maskArgb, maskAbgr);
	}

	private record Tables(int[] stateAbgr, int[] maskArgb, int[] maskAbgr) {
	}

	/**
	 * Completa una priorità parziale (senza duplicati né {@code EMPTY}) con gli stati mancanti, presi nell'ordine di
	 * {@link #DEFAULT_PRIORITY}: ognuno va subito dopo lo stato che lo precede nel default, se presente, altrimenti in
	 * coda. Così una priorità con i soli 3 stati della V1 riceve {@code SOFT_OLD} subito dopo {@code OLD_GEN}
	 * (WP-26): {@code NEW > OLD_GEN > OLD > } diventa {@code NEW > OLD_GEN > SOFT_OLD > OLD}.
	 */
	public static List<CellState> complete(List<CellState> priority) {
		List<CellState> out = new ArrayList<>(priority);
		for (int i = 0; i < DEFAULT_PRIORITY.size(); i++) {
			CellState s = DEFAULT_PRIORITY.get(i);
			if (out.contains(s)) {
				continue;
			}
			int after = i == 0 ? -1 : out.indexOf(DEFAULT_PRIORITY.get(i - 1));
			if (after < 0) {
				out.add(s);
			} else {
				out.add(after + 1, s);
			}
		}
		return out;
	}

	public static final class Builder {
		private final EnumMap<CellState, Integer> base = new EnumMap<>(CellState.class);
		private final Map<DimKey, EnumMap<CellState, Integer>> perDim = new HashMap<>();
		private List<CellState> priority = DEFAULT_PRIORITY;

		private Builder() {
			base.put(CellState.NEW, DEFAULT_NEW);
			base.put(CellState.OLD, DEFAULT_OLD);
			base.put(CellState.OLD_GEN, DEFAULT_OLD_GEN);
			base.put(CellState.SOFT_OLD, DEFAULT_SOFT_OLD);
		}

		/** Colore di uno stato per tutte le dimensioni senza un colore specifico. */
		public Builder color(CellState s, int argb) {
			base.put(checkState(s), argb);
			return this;
		}

		/** Colore di uno stato per una sola dimensione. */
		public Builder color(DimKey dim, CellState s, int argb) {
			perDim.computeIfAbsent(Objects.requireNonNull(dim), d -> new EnumMap<>(CellState.class)).put(checkState(s), argb);
			return this;
		}

		/**
		 * Ordine di priorità per i livelli ≥ 1. Gli stati non elencati vengono completati con {@link #complete}, così
		 * ogni bit presente ha un colore.
		 */
		public Builder priority(List<CellState> priority) {
			for (CellState s : priority) {
				checkState(s);
			}
			if (priority.stream().distinct().count() != priority.size()) {
				throw new IllegalArgumentException("Stati duplicati nella priorità: " + priority);
			}
			this.priority = List.copyOf(priority);
			return this;
		}

		public ColorPalette build() {
			int[] baseColors = toArray(base, null);
			Map<DimKey, int[]> dims = new HashMap<>();
			perDim.forEach((dim, colors) -> dims.put(dim, toArray(colors, baseColors)));
			return new ColorPalette(baseColors, Map.copyOf(dims), List.copyOf(complete(priority)));
		}

		private static int[] toArray(Map<CellState, Integer> colors, int[] fallback) {
			int[] out = fallback == null ? new int[STATE_IDS] : fallback.clone();
			colors.forEach((s, argb) -> out[s.id()] = argb);
			return out;
		}

		private static CellState checkState(CellState s) {
			if (Objects.requireNonNull(s) == CellState.EMPTY) {
				throw new IllegalArgumentException("EMPTY non ha colore: è sempre trasparente");
			}
			return s;
		}
	}
}
