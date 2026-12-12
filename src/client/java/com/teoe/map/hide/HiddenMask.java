package com.teoe.map.hide;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.Lod;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * L'insieme delle aree nascoste di un mondo (WP-108), Java puro e <b>immutabile</b>: si costruisce sul main thread a
 * ogni cambio ({@link #of}) e si legge da qualsiasi thread (render, tile, IO dello screenshot).
 * <p>
 * <b>Domanda unica:</b> {@link #hidesCell} = la cella di {@code 2^level × 2^level} chunk di {@code dim} <b>tocca</b> un'area
 * nascosta, cioè almeno un chunk dentro l'area ({@link ChunkShape}: centro dentro) cade nella cella. A L0 della stessa
 * dimensione è esattamente "il chunk è dentro"; ai livelli sopra il buco si allarga al più fino al bordo della cella
 * (nessuna fuga di dati a zoom lontano).
 * <p>
 * <b>Overworld e Nether collegati:</b> un'area dell'Overworld nasconde anche il Nether, dove la cella di livello
 * {@code L} del Nether è la cella di livello {@code L + 3} dell'Overworld (un chunk del Nether copre 8 × 8 chunk
 * dell'Overworld); un'area del Nether nasconde anche l'Overworld con la stessa forma e i vertici ×8 (esatta). End e
 * dimensioni custom non sono collegati.
 * <p>
 * <b>Prestazioni:</b> nessun limite al numero di aree. Per ogni dimensione le aree stanno in un indice ordinato per
 * la prima riga ({@code bounds().minZ()}): una domanda guarda solo quelle che possono toccare la sua fascia di righe
 * (ricerca binaria, poi i {@code bounds()}), più quelle più alte di {@value #TALL_ROWS} righe, sempre guardate. Solo
 * per le aree che toccano davvero il rettangolo si segue la forma riga per riga ({@code O(righe × vertici)}).
 */
public final class HiddenMask {
	/** Nessuna area nascosta. */
	public static final HiddenMask EMPTY = new HiddenMask(List.of());
	/** Un'area più alta di queste righe di chunk sta nella lista delle alte, guardata sempre. */
	static final int TALL_ROWS = 4096;
	private static final int OVERWORLD_TO_NETHER_SHIFT = 3;

	private final List<HiddenArea> areas;
	/** Per dimensione della domanda, i gruppi di forme con lo stesso shift in più. */
	private final Map<DimKey, Group[]> groups;

	private HiddenMask(List<HiddenArea> areas) {
		this.areas = areas;
		Map<DimKey, Map<Integer, List<ChunkShape>>> byDim = new HashMap<>();
		for (HiddenArea a : areas) {
			add(byDim, a.dim(), 0, a.shape());
			if (a.dim().equals(DimKey.OVERWORLD)) {
				add(byDim, DimKey.NETHER, OVERWORLD_TO_NETHER_SHIFT, a.shape());
			} else if (a.dim().isNether()) {
				add(byDim, DimKey.OVERWORLD, 0, scaled(a.shape(), 8));
			}
		}
		Map<DimKey, Group[]> out = new HashMap<>();
		byDim.forEach((dim, shifts) -> out.put(dim, shifts.entrySet().stream()
				.map(e -> new Group(e.getKey(), e.getValue())).toArray(Group[]::new)));
		this.groups = Map.copyOf(out);
	}

	/** L'insieme delle sole aree con {@link HiddenArea#hidden()} di {@code all}. */
	public static HiddenMask of(Collection<HiddenArea> all) {
		List<HiddenArea> hidden = new ArrayList<>(all.size());
		for (HiddenArea a : all) {
			if (a.hidden()) {
				hidden.add(a);
			}
		}
		return hidden.isEmpty() ? EMPTY : new HiddenMask(List.copyOf(hidden));
	}

	/** Le aree nascoste. */
	public List<HiddenArea> areas() {
		return areas;
	}

	public boolean isEmpty() {
		return areas.isEmpty();
	}

	/** Le aree di questo insieme che non sono in {@code since} (le aree nuove o cambiate da allora). */
	public HiddenMask addedSince(HiddenMask since) {
		if (areas.isEmpty() || since == this) {
			return EMPTY;
		}
		Set<HiddenArea> old = new HashSet<>(since.areas);
		List<HiddenArea> added = new ArrayList<>();
		for (HiddenArea a : areas) {
			if (!old.contains(a)) {
				added.add(a);
			}
		}
		return added.isEmpty() ? EMPTY : added.size() == areas.size() ? this : new HiddenMask(List.copyOf(added));
	}

	/**
	 * {@code true} se la cella {@code (cellX, cellZ)} di livello {@code level} (da 0 a {@value Lod#MAX_LEVEL}) di
	 * {@code dim} tocca un'area nascosta (della stessa dimensione o collegata).
	 */
	public boolean hidesCell(DimKey dim, int level, int cellX, int cellZ) {
		Group[] gs = groups.get(dim);
		if (gs == null) {
			return false;
		}
		for (Group g : gs) {
			int s = level + g.extraShift;
			long x0 = (long) cellX << s;
			long z0 = (long) cellZ << s;
			long x1 = x0 + (1L << s) - 1;
			long z1 = z0 + (1L << s) - 1;
			for (int i = g.from(z0), end = g.to(z1); i < end; i++) {
				if (HiddenMask.touches(g.shapes[i], x0, z0, x1, z1)) {
					return true;
				}
			}
			for (int i : g.tall) {
				if (HiddenMask.touches(g.shapes[i], x0, z0, x1, z1)) {
					return true;
				}
			}
		}
		return false;
	}

	/** {@code true} se il blocco {@code (x, z)} di {@code dim} sta in un chunk nascosto (per i marker). */
	public boolean hidesBlock(DimKey dim, int x, int z) {
		return hidesCell(dim, 0, x >> 4, z >> 4);
	}

	/**
	 * Le celle nascoste del tile {@code (tileX, tileZ)} di livello {@code level} di {@code dim}: {@code null} se nessuna
	 * (il caso normale), altrimenti una bitmask di {@code 256 × 256} bit con il bit {@code Lod.cellIndex} acceso per le
	 * celle nascoste ({@link #isHidden}).
	 */
	public long @Nullable [] maskTile(DimKey dim, int level, int tileX, int tileZ) {
		return maskCells(dim, level, tileX << Lod.TILE_SHIFT, tileZ << Lod.TILE_SHIFT, Lod.TILE_SIZE, Lod.TILE_SIZE);
	}

	/**
	 * Come {@link #maskTile} per il rettangolo di {@code width × height} celle di livello {@code level} che parte dalla
	 * cella {@code (cellX0, cellZ0)}: bit {@code (z − cellZ0) · width + (x − cellX0)}; {@code null} se nessuna cella è
	 * nascosta.
	 */
	public long @Nullable [] maskCells(DimKey dim, int level, int cellX0, int cellZ0, int width, int height) {
		if (width <= 0 || height <= 0) {
			throw new IllegalArgumentException("rettangolo vuoto: " + width + " × " + height);
		}
		Group[] gs = groups.get(dim);
		if (gs == null) {
			return null;
		}
		long[] bits = null;
		for (Group g : gs) {
			int s = level + g.extraShift;
			long x0 = (long) cellX0 << s;
			long z0 = (long) cellZ0 << s;
			long x1 = ((long) cellX0 + width << s) - 1;
			long z1 = ((long) cellZ0 + height << s) - 1;
			for (int i = g.from(z0), end = g.to(z1); i < end; i++) {
				if (g.intersects(i, x0, z0, x1, z1)) {
					bits = mark(bits, g.shapes[i], x0, z0, x1, z1, s, width, height);
				}
			}
			for (int i : g.tall) {
				if (g.intersects(i, x0, z0, x1, z1)) {
					bits = mark(bits, g.shapes[i], x0, z0, x1, z1, s, width, height);
				}
			}
		}
		return bits;
	}

	/** {@code true} se il bit {@code index} di una bitmask di {@link #maskCells} è acceso; {@code null} = nessuno. */
	public static boolean isHidden(long @Nullable [] bits, int index) {
		return bits != null && (bits[index >>> 6] & 1L << index) != 0;
	}

	// ------------------------------------------------------------------ interno

	private static void add(Map<DimKey, Map<Integer, List<ChunkShape>>> byDim, DimKey dim, int extraShift,
			ChunkShape shape) {
		byDim.computeIfAbsent(dim, d -> new HashMap<>()).computeIfAbsent(extraShift, s -> new ArrayList<>()).add(shape);
	}

	/** La forma con i vertici ×{@code f} (il rettangolo di chunk {@code [f·min, f·max + f − 1]}). */
	static ChunkShape scaled(ChunkShape shape, int f) {
		if (shape instanceof ChunkShape.Polygon p) {
			int[] xs = new int[p.size()];
			int[] zs = new int[p.size()];
			for (int i = 0; i < xs.length; i++) {
				xs[i] = p.x(i) * f;
				zs[i] = p.z(i) * f;
			}
			return ChunkShape.polygon(xs, zs);
		}
		ChunkRect r = shape.bounds();
		return ChunkShape.rect(new ChunkRect(r.minX() * f, r.minZ() * f, r.maxX() * f + f - 1, r.maxZ() * f + f - 1));
	}

	/**
	 * Accende in {@code bits} (creata se {@code null}) le celle di {@code 2^s} chunk del rettangolo di chunk
	 * {@code [x0, x1] × [z0, z1]} (allineato alle celle) che contengono un chunk dentro {@code shape}.
	 */
	private static long @Nullable [] mark(long @Nullable [] bits, ChunkShape shape, long x0, long z0, long x1, long z1,
			int s, int width, int height) {
		ChunkRect b = shape.bounds();
		int ax0 = (int) Math.max(x0, b.minX());
		int ax1 = (int) Math.min(x1, b.maxX());
		int az0 = (int) Math.max(z0, b.minZ());
		int az1 = (int) Math.min(z1, b.maxZ());
		if (shape.isRect()) {
			int c0 = (int) (ax0 - x0 >> s);
			int c1 = (int) (ax1 - x0 >> s);
			int r1 = (int) (az1 - z0 >> s);
			for (int r = (int) (az0 - z0 >> s); r <= r1; r++) {
				bits = setRange(bits, width, height, r * width + c0, r * width + c1);
			}
			return bits;
		}
		for (int z = az0; z <= az1; z++) {
			int[] spans = shape.spans(z);
			int row = (int) (z - z0 >> s) * width;
			for (int k = 0; k < spans.length; k += 2) {
				int a = Math.max(spans[k], ax0);
				int e = Math.min(spans[k + 1], ax1);
				if (a <= e) {
					bits = setRange(bits, width, height, row + (int) (a - x0 >> s), row + (int) (e - x0 >> s));
				}
			}
		}
		return bits;
	}

	/** Accende i bit da {@code from} a {@code to} compresi. */
	private static long[] setRange(long @Nullable [] bits, int width, int height, int from, int to) {
		if (bits == null) {
			bits = new long[(int) (((long) width * height + 63) >>> 6)];
		}
		int w0 = from >>> 6;
		int w1 = to >>> 6;
		long first = -1L << from;
		long last = -1L >>> (63 - (to & 63));
		if (w0 == w1) {
			bits[w0] |= first & last;
			return bits;
		}
		bits[w0] |= first;
		for (int w = w0 + 1; w < w1; w++) {
			bits[w] = -1L;
		}
		bits[w1] |= last;
		return bits;
	}

	/** {@code true} se {@code shape} ha almeno un chunk dentro il rettangolo {@code [x0, x1] × [z0, z1]}. */
	private static boolean touches(ChunkShape shape, long x0, long z0, long x1, long z1) {
		ChunkRect b = shape.bounds();
		long ax0 = Math.max(x0, b.minX());
		long ax1 = Math.min(x1, b.maxX());
		long az0 = Math.max(z0, b.minZ());
		long az1 = Math.min(z1, b.maxZ());
		if (ax0 > ax1 || az0 > az1) {
			return false;
		}
		if (shape.isRect()) {
			return true;
		}
		for (int z = (int) az0; z <= az1; z++) {
			int[] spans = shape.spans(z);
			for (int k = 0; k < spans.length; k += 2) {
				if (spans[k] <= ax1 && spans[k + 1] >= ax0) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Le forme che rispondono alle domande su una dimensione con lo stesso shift in più: la cella di livello {@code L}
	 * della dimensione della domanda copre {@code 2^(L + extraShift)} chunk dello spazio delle forme.
	 * <p>
	 * Le forme basse (al più {@value #TALL_ROWS} righe) sono ordinate per la prima riga: quelle che possono toccare le
	 * righe {@code [z0, z1]} hanno la prima riga in {@code [z0 − maxRows + 1, z1]}, un intervallo di indici
	 * ({@link #from}, {@link #to}). Le alte stanno in {@link #tall}, dopo le basse.
	 */
	private static final class Group {
		final int extraShift;
		final ChunkShape[] shapes;
		final int[] minX;
		final int[] minZ;
		final int[] maxX;
		final int[] maxZ;
		/** Quante forme basse: gli indici da 0 a {@code low − 1}, per {@code minZ} crescente. */
		final int low;
		/** Le righe della forma bassa più alta. */
		final int maxRows;
		/** Gli indici delle forme alte. */
		final int[] tall;

		Group(int extraShift, List<ChunkShape> list) {
			this.extraShift = extraShift;
			List<ChunkShape> lows = new ArrayList<>(list.size());
			List<ChunkShape> talls = new ArrayList<>();
			int rows = 1;
			for (ChunkShape shape : list) {
				ChunkRect b = shape.bounds();
				if (b.height() > TALL_ROWS) {
					talls.add(shape);
				} else {
					lows.add(shape);
					rows = Math.max(rows, b.height());
				}
			}
			lows.sort((a, b) -> Integer.compare(a.bounds().minZ(), b.bounds().minZ()));
			this.low = lows.size();
			this.maxRows = rows;
			List<ChunkShape> all = new ArrayList<>(lows);
			all.addAll(talls);
			this.shapes = all.toArray(ChunkShape[]::new);
			int n = shapes.length;
			minX = new int[n];
			minZ = new int[n];
			maxX = new int[n];
			maxZ = new int[n];
			for (int i = 0; i < n; i++) {
				ChunkRect b = shapes[i].bounds();
				minX[i] = b.minX();
				minZ[i] = b.minZ();
				maxX[i] = b.maxX();
				maxZ[i] = b.maxZ();
			}
			tall = new int[n - low];
			for (int i = 0; i < tall.length; i++) {
				tall[i] = low + i;
			}
		}

		/** Il primo indice delle forme basse che possono toccare la riga {@code z0} o le successive. */
		int from(long z0) {
			return lowerBound(z0 - maxRows + 1);
		}

		/** Uno dopo l'ultimo indice delle forme basse con la prima riga {@code ≤ z1}. */
		int to(long z1) {
			return z1 == Long.MAX_VALUE ? low : lowerBound(z1 + 1);
		}

		/** Il primo indice delle forme basse con {@code minZ ≥ z}. */
		private int lowerBound(long z) {
			int lo = 0;
			int hi = low;
			while (lo < hi) {
				int mid = (lo + hi) >>> 1;
				if (minZ[mid] < z) {
					lo = mid + 1;
				} else {
					hi = mid;
				}
			}
			return lo;
		}

		/** {@code true} se il rettangolo che contiene la forma {@code i} tocca {@code [x0, x1] × [z0, z1]}. */
		boolean intersects(int i, long x0, long z0, long x1, long z1) {
			return maxX[i] >= x0 && minX[i] <= x1 && maxZ[i] >= z0 && minZ[i] <= z1;
		}
	}
}
