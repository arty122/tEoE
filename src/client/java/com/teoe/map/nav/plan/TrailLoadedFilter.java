package com.teoe.map.nav.plan;

import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.nav.plan.TrailLinePlanner.Goals;
import com.teoe.map.nav.plan.TrailLinePlanner.Stretches;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Il taglio dei tratti di {@link TrailLinePlanner} sulle zone già caricate in Overworld (WP-66,
 * {@code navTrailSkipLoaded}), in Java puro. Si lavora sui tratti e poi si riordina: una coppia interrotta a metà resta
 * una coppia sul resto, non diventa il goal singolo dell'estremo rimasto.
 * <ol>
 * <li><b>Punti:</b> lungo ogni tratto un punto per chunk, estremi compresi; un goal singolo è un punto solo.</li>
 * <li><b>Coperto:</b> un punto è coperto se i chunk caricati ({@link Chunks}: chunk dell'Overworld con uno stato nei
 * dati della mod) nel disco di raggio R attorno al suo chunk sono almeno il {@value #COVERED_PERCENT}%.</li>
 * <li><b>Taglio:</b> le serie di punti non coperti diventano tratti nuovi: due o più punti sono una coppia, un punto un
 * goal singolo. I goal nuovi stanno sulla linea, nel punto del taglio. Un goal singolo coperto sparisce.</li>
 * <li><b>Parti interne corte:</b> una parte coperta con non coperti ai due lati e meno di {@code gapChunks} punti non
 * taglia: il volo ci passerebbe comunque e si evitano goal in più. Le parti coperte agli estremi si tagliano sempre.</li>
 * </ol>
 * Un tratto senza punti coperti resta identico, con le stesse posizioni esatte. Il risultato dipende solo dall'ingresso.
 * <p>
 * <b>Prestazioni:</b> un punto lontano da ogni tile con dati costa il confronto dei tile attorno; gli altri contano per
 * riga del disco con {@link Long#bitCount} e si fermano appena l'esito è deciso. Non si chiama dal main thread.
 */
public final class TrailLoadedFilter {
	/** La percentuale dei chunk del disco che rende coperto un punto. */
	public static final int COVERED_PERCENT = 10;
	public static final int MIN_RADIUS = 1;
	/** Tiene il disco dentro due tile per asse. */
	public static final int MAX_RADIUS = 32;
	private static final int CHUNK = RowSweepPlanner.CHUNK;

	private TrailLoadedFilter() {
	}

	/** Il raggio R in chunk dell'Overworld per linee distanti {@code gapChunks} chunk: la metà, nei limiti del filtro. */
	public static int radiusFor(int gapChunks) {
		return Math.clamp(gapChunks / 2, MIN_RADIUS, MAX_RADIUS);
	}

	/**
	 * I chunk caricati, un bit per chunk, solo per i tile con almeno un chunk: {@value Lod#TILE_SIZE}² bit (8 KB) per
	 * tile. Si riempie da un thread e si legge dopo, da un altro, con un passaggio ordinato tra i due.
	 */
	public static final class Chunks {
		/** Le parole di un tile: il bit del chunk {@code (x, z)} del tile è il numero {@code z × 256 + x}. */
		public static final int TILE_WORDS = Lod.TILE_SIZE * Lod.TILE_SIZE / Long.SIZE;
		static final int MASK = Lod.TILE_SIZE - 1;

		private final Map<Long, long[]> tiles = new HashMap<>();

		/** Segna il chunk {@code (cx, cz)} dell'Overworld. */
		public void set(int cx, int cz) {
			long[] bits = tiles.computeIfAbsent(key(cx >> Lod.TILE_SHIFT, cz >> Lod.TILE_SHIFT),
					k -> new long[TILE_WORDS]);
			int i = (cz & MASK) << Lod.TILE_SHIFT | cx & MASK;
			bits[i >>> 6] |= 1L << i;
		}

		/** I bit di un tile intero ({@link #TILE_WORDS} parole); l'array non si copia. */
		public void put(int tileX, int tileZ, long[] bits) {
			if (bits.length != TILE_WORDS) {
				throw new IllegalArgumentException("parole di un tile: " + bits.length);
			}
			tiles.put(key(tileX, tileZ), bits);
		}

		/** I tile con almeno un chunk. */
		public int tiles() {
			return tiles.size();
		}

		private long[] tile(int tileX, int tileZ) {
			return tiles.get(key(tileX, tileZ));
		}

		private static long key(int tileX, int tileZ) {
			return (long) tileX << 32 | tileZ & 0xFFFFFFFFL;
		}
	}

	/**
	 * I tile L0 dell'Overworld che servono al taglio di {@code s}: quelli entro {@code radius} chunk per asse da un punto
	 * di un tratto, se {@code present} li accetta ({@code hasTile}), nell'ordine in cui i tratti li incontrano.
	 *
	 * @param s non {@link Stretches#tooMany()}
	 */
	public static List<TileKey> tiles(Stretches s, int radius, Predicate<TileKey> present) {
		checkRadius(radius);
		Objects.requireNonNull(present, "present");
		Goals g = goals(s);
		Set<TileKey> seen = new HashSet<>();
		List<TileKey> out = new ArrayList<>();
		// il riquadro di tile dell'ultimo punto: cambia di rado lungo un tratto
		long last = Long.MIN_VALUE;
		int lastSpan = 0;
		for (int k = 0; k < g.m; k++) {
			double v = g.lineV[k];
			for (int i = g.lineStart[k]; i < g.lineStart[k + 1]; i++) {
				boolean pair = g.kind[i] != TrailLinePlanner.SINGLE;
				double first = g.exactU[i];
				double end = pair ? g.exactU[++i] : first;
				int n = points(first, end, pair);
				for (int p = 0; p < n; p++) {
					double u = point(first, end, p, n);
					int cx = chunk(s.x(u, v));
					int cz = chunk(s.z(u, v));
					int ax = cx - radius >> Lod.TILE_SHIFT;
					int az = cz - radius >> Lod.TILE_SHIFT;
					int bx = cx + radius >> Lod.TILE_SHIFT;
					int bz = cz + radius >> Lod.TILE_SHIFT;
					long corner = (long) ax << 32 | az & 0xFFFFFFFFL;
					int span = (bx - ax) << 1 | bz - az;
					if (corner == last && span == lastSpan) {
						continue;
					}
					last = corner;
					lastSpan = span;
					for (int tz = az; tz <= bz; tz++) {
						for (int tx = ax; tx <= bx; tx++) {
							TileKey key = new TileKey(0, tx, tz);
							if (seen.add(key) && present.test(key)) {
								out.add(key);
							}
						}
					}
				}
			}
		}
		return out;
	}

	/**
	 * Taglia i tratti {@code s} sulle zone caricate di {@code chunks}.
	 *
	 * @param s         i tratti, non {@link Stretches#tooMany()}
	 * @param chunks    i chunk caricati
	 * @param radius    il raggio R in chunk dell'Overworld, {@value #MIN_RADIUS}..{@value #MAX_RADIUS}
	 * @param gapChunks la distanza tra le linee ({@code navRowGap}): una parte coperta interna più corta non taglia
	 * @param maxGoals  oltre questo numero di goal restano solo i conteggi ({@link Stretches#tooMany()})
	 * @return i tratti rimasti, sulle stesse linee
	 */
	public static Stretches cut(Stretches s, Chunks chunks, int radius, int gapChunks, int maxGoals) {
		checkRadius(radius);
		Objects.requireNonNull(chunks, "chunks");
		if (gapChunks < 1) {
			throw new IllegalArgumentException("gapChunks < 1: " + gapChunks);
		}
		Goals in = goals(s);
		Cutter c = new Cutter(s, new Disc(chunks, radius), gapChunks, maxGoals, new Goals(Math.min(in.n, maxGoals), in.m));
		for (int k = 0; k < in.m; k++) {
			c.line(in, k);
		}
		if (c.goals > maxGoals) {
			return new Stretches(s.lines, s.sin, s.cos, c.segments, c.goals, null);
		}
		c.out.trim();
		return new Stretches(s.lines, s.sin, s.cos, c.segments, c.goals, c.out);
	}

	private static Goals goals(Stretches s) {
		if (s.g == null) {
			throw new IllegalArgumentException("tratti oltre il limite dei goal: " + s.goals);
		}
		return s.g;
	}

	private static void checkRadius(int radius) {
		if (radius < MIN_RADIUS || radius > MAX_RADIUS) {
			throw new IllegalArgumentException("raggio fuori da " + MIN_RADIUS + ".." + MAX_RADIUS + ": " + radius);
		}
	}

	/** I punti di un tratto: uno per chunk, a distanza uguale, almeno due in una coppia. */
	private static int points(double first, double last, boolean pair) {
		return pair ? Math.max(2, (int) Math.ceil((last - first) / CHUNK) + 1) : 1;
	}

	/** La {@code u} del punto {@code i} di {@code n}: gli estremi sono esatti, così un tratto intero non cambia. */
	private static double point(double first, double last, int i, int n) {
		return i == n - 1 ? last : first + (last - first) * i / (n - 1);
	}

	private static int chunk(double block) {
		return Math.toIntExact((long) Math.floor(block / CHUNK));
	}

	/** Taglia una linea alla volta e raccoglie i goal rimasti, per linea e per {@code u} crescente. */
	private static final class Cutter {
		final Stretches s;
		final Disc disc;
		final int gapChunks;
		final int maxGoals;
		final Goals out;
		long segments;
		long goals;

		Cutter(Stretches s, Disc disc, int gapChunks, int maxGoals, Goals out) {
			this.s = s;
			this.disc = disc;
			this.gapChunks = gapChunks;
			this.maxGoals = maxGoals;
			this.out = out;
		}

		void line(Goals in, int k) {
			double v = in.lineV[k];
			int before = out.n;
			out.line = out.m;
			for (int i = in.lineStart[k]; i < in.lineStart[k + 1]; i++) {
				boolean pair = in.kind[i] != TrailLinePlanner.SINGLE;
				double first = in.exactU[i];
				stretch(first, pair ? in.exactU[++i] : first, pair, v);
			}
			if (out.n > before) {
				out.lineV[out.m] = v;
				out.lineZ[out.m] = in.lineZ[k];
				out.m++;
				out.lineStart[out.m] = out.n;
			}
		}

		private void stretch(double first, double last, boolean pair, double v) {
			int n = points(first, last, pair);
			int from = -1; // il primo punto non coperto del tratto nuovo
			int to = -1; // l'ultimo
			for (int i = 0; i < n; i++) {
				double u = point(first, last, i, n);
				if (disc.covered(chunk(s.x(u, v)), chunk(s.z(u, v)))) {
					continue;
				}
				if (from >= 0 && i - to - 1 >= gapChunks) {
					emit(first, last, from, to, n);
					from = -1;
				}
				from = from < 0 ? i : from;
				to = i;
			}
			if (from >= 0) {
				emit(first, last, from, to, n);
			}
		}

		private void emit(double first, double last, int from, int to, int n) {
			boolean pair = from != to;
			goals += pair ? 2 : 1;
			segments++;
			if (goals > maxGoals) {
				return; // oltre il limite si contano soltanto
			}
			out.add(point(first, last, from, n), pair ? TrailLinePlanner.FIRST : TrailLinePlanner.SINGLE);
			if (pair) {
				out.add(point(first, last, to, n), TrailLinePlanner.SECOND);
			}
		}
	}

	/** Il disco di raggio R: {@link #covered} conta i chunk caricati riga per riga, sui tile attorno all'ultimo punto. */
	private static final class Disc {
		final Chunks chunks;
		final int radius;
		/** Per ogni riga {@code dz = -R..R} la metà della larghezza: i chunk con {@code dx² + dz² ≤ R²}. */
		final int[] half;
		final int cells;
		/** I chunk caricati che rendono coperto un punto. */
		final int needed;
		// i tile che il disco può toccare, al più 2 × 2
		final long[][] near = new long[4][];
		int tileX = Integer.MIN_VALUE;
		int tileZ = Integer.MIN_VALUE;
		int spanX;
		int spanZ;
		boolean any;

		Disc(Chunks chunks, int radius) {
			this.chunks = chunks;
			this.radius = radius;
			half = new int[2 * radius + 1];
			int total = 0;
			for (int dz = -radius; dz <= radius; dz++) {
				int w = 0;
				while ((w + 1) * (w + 1) + dz * dz <= radius * radius) {
					w++;
				}
				half[dz + radius] = w;
				total += 2 * w + 1;
			}
			cells = total;
			needed = (total * COVERED_PERCENT + 99) / 100;
		}

		boolean covered(int cx, int cz) {
			near(cx, cz);
			if (!any) {
				return false;
			}
			int count = 0;
			int left = cells;
			for (int dz = -radius; dz <= radius; dz++) {
				int w = half[dz + radius];
				count += row(cz + dz, cx - w, cx + w);
				left -= 2 * w + 1;
				if (count >= needed) {
					return true;
				}
				if (count + left < needed) {
					return false;
				}
			}
			return false;
		}

		private void near(int cx, int cz) {
			int ax = cx - radius >> Lod.TILE_SHIFT;
			int az = cz - radius >> Lod.TILE_SHIFT;
			int sx = (cx + radius >> Lod.TILE_SHIFT) - ax;
			int sz = (cz + radius >> Lod.TILE_SHIFT) - az;
			if (ax == tileX && az == tileZ && sx == spanX && sz == spanZ) {
				return;
			}
			tileX = ax;
			tileZ = az;
			spanX = sx;
			spanZ = sz;
			any = false;
			for (int i = 0; i < near.length; i++) {
				int dx = i & 1;
				int dz = i >> 1;
				near[i] = dx <= sx && dz <= sz ? chunks.tile(ax + dx, az + dz) : null;
				any |= near[i] != null;
			}
		}

		/** I chunk caricati della riga {@code z} da {@code x0} a {@code x1}, inclusi. */
		private int row(int z, int x0, int x1) {
			int base = (z & Chunks.MASK) * (Lod.TILE_SIZE / Long.SIZE);
			int line = ((z >> Lod.TILE_SHIFT) - tileZ) << 1;
			int a = (x0 >> Lod.TILE_SHIFT) - tileX;
			int b = (x1 >> Lod.TILE_SHIFT) - tileX;
			if (a == b) {
				return bits(near[line + a], base, x0 & Chunks.MASK, x1 & Chunks.MASK);
			}
			return bits(near[line + a], base, x0 & Chunks.MASK, Chunks.MASK) + bits(near[line + b], base, 0, x1 & Chunks.MASK);
		}

		/** I bit da {@code from} a {@code to}, inclusi, della riga che parte dalla parola {@code base}. */
		private static int bits(long[] tile, int base, int from, int to) {
			if (tile == null) {
				return 0;
			}
			int w0 = base + (from >>> 6);
			int w1 = base + (to >>> 6);
			long head = -1L << from;
			long tail = -1L >>> 63 - (to & 63);
			if (w0 == w1) {
				return Long.bitCount(tile[w0] & head & tail);
			}
			int count = Long.bitCount(tile[w0] & head) + Long.bitCount(tile[w1] & tail);
			for (int w = w0 + 1; w < w1; w++) {
				count += Long.bitCount(tile[w]);
			}
			return count;
		}
	}
}
