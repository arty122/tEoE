package com.teoe.map.core;

import java.util.Arrays;
import java.util.Objects;

/**
 * La forma di un'area selezionata sulla mappa (WP-84), in chunk dello spazio della vista: un rettangolo
 * ({@link Rect}, la selezione con {@code Shift} + trascinamento) o un poligono ({@link Polygon}, i vertici messi con
 * {@code Ctrl} + click). Immutabile e Java puro: si passa così com'è ai thread delle azioni (screenshot sul thread di
 * IO, piani sul thread loro).
 * <p>
 * <b>Celle dentro:</b> un chunk (o una cella di {@code 2^shift × 2^shift} chunk, {@link #cellSpans}) è dentro se il suo
 * <b>centro</b> è dentro la forma. Per il poligono vale la regola <b>pari-dispari</b> (un poligono che si incrocia è
 * accettato: le zone coperte due volte sono fuori); un centro esattamente su un lato non orizzontale conta dentro.
 * Il rettangolo ha i suoi chunk, estremi compresi.
 * <p>
 * <b>Righe:</b> {@link #spans} dà gli intervalli di chunk dentro su una riga, ordinati e separati, per scandire per
 * righe senza provare chunk per chunk; {@link #transposed} scambia X e Z (per le colonne).
 */
public sealed interface ChunkShape permits ChunkShape.Rect, ChunkShape.Polygon {
	/** I vertici al massimo di un poligono. */
	int MAX_VERTICES = 64;

	/** Il rettangolo di chunk che contiene tutti i chunk dentro la forma. */
	ChunkRect bounds();

	/** {@code true} per il rettangolo (la selezione con {@code Shift}): le azioni lavorano come prima del WP-84. */
	boolean isRect();

	/** {@code true} se il chunk {@code (cx, cz)} è dentro (il suo centro è dentro la forma). */
	default boolean contains(int cx, int cz) {
		return cellContains(cx, cz, 0);
	}

	/**
	 * Gli intervalli di chunk dentro sulla riga {@code cz}: {@code {da0, a0, da1, a1, …}}, estremi compresi, crescenti
	 * e separati (tra due intervalli almeno un chunk fuori); vuoto se la riga non ha chunk dentro.
	 */
	default int[] spans(int cz) {
		return cellSpans(cz, 0);
	}

	/**
	 * Come {@link #spans}, per le celle di {@code 2^shift × 2^shift} chunk (la cella {@code c} copre i chunk
	 * {@code [c · 2^shift, (c + 1) · 2^shift)}): una cella è dentro se il suo centro è dentro. Serve ai livelli della
	 * piramide (screenshot, griglia delle trail) e, con {@code shift + 3}, alle celle del Nether nell'overlay.
	 *
	 * @param shift da 0 a 30
	 */
	int[] cellSpans(int cellZ, int shift);

	/** {@code true} se la cella {@code (cellX, cellZ)} di {@code 2^shift} chunk è dentro (come {@link #cellSpans}). */
	default boolean cellContains(int cellX, int cellZ, int shift) {
		int[] s = cellSpans(cellZ, shift);
		for (int i = 0; i < s.length; i += 2) {
			if (cellX < s[i]) {
				return false;
			}
			if (cellX <= s[i + 1]) {
				return true;
			}
		}
		return false;
	}

	/** Quanti chunk sono dentro. */
	long chunkCount();

	/** La stessa forma con X e Z scambiati: {@code transposed().spans(cx)} sono gli intervalli di Z della colonna. */
	ChunkShape transposed();

	/** Il rettangolo {@code rect}. */
	static Rect rect(ChunkRect rect) {
		return new Rect(rect);
	}

	/**
	 * Il poligono con i vertici {@code (xs[i], zs[i])}, angoli di chunk nello spazio della vista (il vertice
	 * {@code (x, z)} è l'angolo in alto a sinistra del chunk {@code (x, z)}); l'ultimo si collega al primo.
	 *
	 * @throws IllegalArgumentException con meno di 3 o più di {@link #MAX_VERTICES} vertici, array di lunghezze
	 *                                  diverse o vertici tutti su una riga o una colonna
	 */
	static Polygon polygon(int[] xs, int[] zs) {
		return new Polygon(xs, zs);
	}

	/** La selezione rettangolare: per lei il WP-84 non cambia nulla. */
	record Rect(ChunkRect rect) implements ChunkShape {
		public Rect {
			Objects.requireNonNull(rect, "rect");
		}

		@Override
		public ChunkRect bounds() {
			return rect;
		}

		@Override
		public boolean isRect() {
			return true;
		}

		@Override
		public boolean contains(int cx, int cz) {
			return rect.contains(cx, cz);
		}

		@Override
		public int[] cellSpans(int cellZ, int shift) {
			checkShift(shift);
			// la cella c ha il centro (c + 0,5) · s: dentro se sta in [min, max + 1], in interi col doppio del centro
			long from = firstCell(rect.minX(), shift);
			long to = lastCell(rect.maxX() + 1L, shift);
			long zc = (2L * cellZ + 1) << shift; // il doppio del centro, in chunk
			if (zc < 2L * rect.minZ() || zc > 2L * (rect.maxZ() + 1L) || from > to) {
				return EMPTY;
			}
			return new int[] {(int) from, (int) to};
		}

		/** La prima cella col centro {@code ≥ min}. */
		private static long firstCell(long min, int shift) {
			// (2c + 1) · s ≥ 2 · min  ⇔  c ≥ (2·min − s) / (2s)
			long s = 1L << shift;
			return Math.ceilDiv(2 * min - s, 2 * s);
		}

		/** L'ultima cella col centro {@code ≤ max}. */
		private static long lastCell(long max, int shift) {
			long s = 1L << shift;
			return Math.floorDiv(2 * max - s, 2 * s);
		}

		@Override
		public long chunkCount() {
			return (long) rect.width() * rect.height();
		}

		@Override
		public Rect transposed() {
			return new Rect(new ChunkRect(rect.minZ(), rect.minX(), rect.maxZ(), rect.maxX()));
		}
	}

	/**
	 * Un poligono a vertici interi (angoli di chunk). Pari-dispari sui centri delle celle; il conteggio dei chunk si
	 * calcola la prima volta che serve (una riga alla volta: {@code O(righe · vertici)}).
	 */
	final class Polygon implements ChunkShape {
		private final int[] xs;
		private final int[] zs;
		private final ChunkRect bounds;
		private volatile long count = -1;

		private Polygon(int[] xs, int[] zs) {
			Objects.requireNonNull(xs, "xs");
			Objects.requireNonNull(zs, "zs");
			if (xs.length != zs.length || xs.length < 3 || xs.length > MAX_VERTICES) {
				throw new IllegalArgumentException("poligono con " + xs.length + " e " + zs.length + " vertici");
			}
			this.xs = xs.clone();
			this.zs = zs.clone();
			int minX = Integer.MAX_VALUE;
			int minZ = Integer.MAX_VALUE;
			int maxX = Integer.MIN_VALUE;
			int maxZ = Integer.MIN_VALUE;
			for (int i = 0; i < xs.length; i++) {
				minX = Math.min(minX, xs[i]);
				maxX = Math.max(maxX, xs[i]);
				minZ = Math.min(minZ, zs[i]);
				maxZ = Math.max(maxZ, zs[i]);
			}
			if (minX == maxX || minZ == maxZ) {
				throw new IllegalArgumentException("poligono senza area: vertici tutti su una riga o una colonna");
			}
			// il chunk c ha il centro in c + 0,5: dentro [minX, maxX] solo da minX a maxX − 1
			this.bounds = new ChunkRect(minX, minZ, maxX - 1, maxZ - 1);
		}

		/** Il numero dei vertici. */
		public int size() {
			return xs.length;
		}

		/** La X del vertice {@code i} (angolo di chunk). */
		public int x(int i) {
			return xs[i];
		}

		/** La Z del vertice {@code i} (angolo di chunk). */
		public int z(int i) {
			return zs[i];
		}

		@Override
		public ChunkRect bounds() {
			return bounds;
		}

		@Override
		public boolean isRect() {
			return false;
		}

		/**
		 * Gli intervalli della retta orizzontale alla quota {@code z} (in chunk, reale) che stanno dentro il poligono:
		 * {@code {da0, a0, da1, a1, …}} in chunk, crescenti, estremi compresi (pari-dispari: le intersezioni con i lati
		 * ordinate, a coppie). Un lato conta se ha un estremo sopra la retta e l'altro no (i lati orizzontali non
		 * contano). Per il disegno a ogni riga di schermo e per {@link #cellSpans}.
		 */
		public double[] crossings(double z) {
			double[] c = new double[xs.length];
			int n = 0;
			for (int i = 0, j = xs.length - 1; i < xs.length; j = i++) {
				double zi = zs[i];
				double zj = zs[j];
				if ((zi > z) != (zj > z)) {
					c[n++] = xs[i] + (z - zi) * ((double) xs[j] - xs[i]) / (zj - zi);
				}
			}
			Arrays.sort(c, 0, n);
			return n == c.length ? c : Arrays.copyOf(c, n);
		}

		@Override
		public int[] cellSpans(int cellZ, int shift) {
			checkShift(shift);
			double s = 1L << shift;
			double[] c = crossings((cellZ + 0.5) * s);
			if (c.length == 0) {
				return EMPTY;
			}
			int[] out = new int[c.length];
			int n = 0;
			for (int k = 0; k + 1 < c.length; k += 2) {
				// la cella i ha il centro (i + 0,5) · s: dentro se c[k] ≤ (i + 0,5) · s ≤ c[k + 1]
				double from = Math.ceil(c[k] / s - 0.5);
				double to = Math.floor(c[k + 1] / s - 0.5);
				if (from > to) {
					continue;
				}
				int a = (int) from;
				int b = (int) to;
				if (n > 0 && a <= out[n - 1] + 1L) {
					out[n - 1] = Math.max(out[n - 1], b); // intervalli che si toccano (due intersezioni nello stesso punto)
				} else {
					out[n++] = a;
					out[n++] = b;
				}
			}
			return n == out.length ? out : Arrays.copyOf(out, n);
		}

		@Override
		public long chunkCount() {
			long c = count;
			if (c < 0) {
				c = 0;
				for (int z = bounds.minZ(); z <= bounds.maxZ(); z++) {
					int[] s = spans(z);
					for (int i = 0; i < s.length; i += 2) {
						c += (long) s[i + 1] - s[i] + 1;
					}
				}
				count = c; // calcolo deterministico: due thread al più lo rifanno uguale
			}
			return c;
		}

		@Override
		public Polygon transposed() {
			return new Polygon(zs, xs);
		}

		@Override
		public boolean equals(Object o) {
			return o instanceof Polygon p && Arrays.equals(xs, p.xs) && Arrays.equals(zs, p.zs);
		}

		@Override
		public int hashCode() {
			return 31 * Arrays.hashCode(xs) + Arrays.hashCode(zs);
		}

		@Override
		public String toString() {
			StringBuilder b = new StringBuilder("Polygon[");
			for (int i = 0; i < xs.length; i++) {
				b.append(i == 0 ? "" : " ").append(xs[i]).append(',').append(zs[i]);
			}
			return b.append(']').toString();
		}
	}

	/** Nessun intervallo. */
	int[] EMPTY = new int[0];

	private static void checkShift(int shift) {
		if (shift < 0 || shift > 30) {
			throw new IllegalArgumentException("shift fuori da 0..30: " + shift);
		}
	}
}
