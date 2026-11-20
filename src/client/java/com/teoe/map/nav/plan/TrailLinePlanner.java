package com.teoe.map.nav.plan;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimTransform;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Il planner di <i>Carica in OW le trail del Nether</i>: linee parallele perpendicolari alla trail ("rispecchiamento",
 * SPEC §15.5, WP-23, WP-65), in Java puro. Input: la griglia delle celle bersaglio del Nether ({@link TrailGrid}, già
 * filtrata dall'esclusione del bordo), la distanza tra le linee {@code gapChunks} (chunk dell'Overworld,
 * {@code navRowGap}), l'angolo della trail θ (stimato da {@code nav.TrailScanJob}, convenzione di {@link TrailAngle}) e
 * la partenza in blocchi dell'Overworld. Una cella della griglia è un quadrato di {@code 2^L × 2^L} chunk del Nether,
 * cioè {@code cellOw = 2^L × 128} blocchi dell'Overworld di lato.
 * <ol>
 * <li><b>Sistema ruotato:</b> {@code u} corre lungo le linee, direzione {@code d = (sin θ, cos θ)}, e {@code v} lungo la
 * trail, direzione {@code n = (−cos θ, sin θ)}: è la direzione {@code (cos θ, −sin θ)} di {@link TrailAngle} presa
 * nell'altro verso, così a θ = {@value #HORIZONTAL}° {@code u} è X, {@code v} è Z e le linee sono le orizzontali del
 * WP-23, goal per goal. Una rotazione non cambia le distanze.</li>
 * <li><b>Linee:</b> la prima passa per il centro del bersaglio con la {@code v} minima, le successive ogni
 * {@code gapChunks × 16} blocchi di {@code v}, finché una linea può ancora toccare un bersaglio.</li>
 * <li><b>Cosa vede una linea:</b> solo le celle bersaglio che <b>attraversa</b>, in ordine, passando da una cella alla
 * successiva per un lato ({@link Walker}): anche una cella toccata di striscio su un angolo. Una cella che nessuna
 * linea attraversa non dà goal (con {@code gap} 12 le linee distano 192 blocchi e le celle del Nether 128). Nessun altro
 * filtro: niente dilatazione e niente rumore.</li>
 * <li><b>Goal:</b> le serie di celle bersaglio contigue lungo la linea (nessun buco) danno una <b>coppia</b> di goal
 * agli estremi (il punto medio del tratto di linea dentro la prima e l'ultima cella, che a 90° è il centro X della
 * cella); una cella isolata dà un goal solo.</li>
 * <li><b>Ordine</b> (WP-30): il percorso aperto più corto trovato da {@link TrailLineTour}, con le coppie
 * inseparabili, nel sistema {@code (u, v)} arrotondato ai blocchi ({@code TrailLineTour} lavora su interi e non sa
 * dell'angolo: per lui e per {@link Order} "X" è {@code u} e "Z" è {@code v}). Il punto di partenza è il
 * nearest-neighbour: si parte dal goal più vicino alla partenza, poi si aggiunge ogni volta il goal libero più vicino
 * all'ultimo inserito (distanza euclidea esatta, in interi); se è l'estremo di una coppia lo segue subito l'altro
 * estremo. A parità di distanza vince la Z minore, poi la X minore. Poi la serpentina per linee, se più corta, e il
 * miglioramento locale (2-opt con inversione del verso e Or-opt). Il risultato è deterministico e mai più lungo del
 * nearest-neighbour. A fine ordine ogni goal torna in X e Z dalla sua posizione esatta e si arrotonda una volta sola:
 * un goal dista al più mezzo blocco per asse dal punto esatto, e {@link Plan#length} e {@link Plan#baselineLength},
 * misurate in {@code (u, v)}, differiscono di poco dalla lunghezza dei waypoint (TRAIL_PLANNER §4.5); a 90° mai.</li>
 * </ol>
 * <b>Prestazioni:</b> si leggono solo le celle attraversate, mai matrici, una per una anche se vuote: il conteggio su
 * 20.000² celle costa secondi, non più millisecondi (GUIDE §18). I goal si contano prima di crearli: oltre
 * {@code maxGoals} si rinuncia prima dell'ordinamento. L'ordinamento usa un
 * indice spaziale per linea (goal ordinati per X, ricerca binaria) con i goal liberi e le linee non vuote tenuti da
 * puntatori "successivo libero" compressi (union-find); la ricerca si allarga linea per linea dalla Z del punto,
 * alternando sopra e sotto in ordine di distanza, e si ferma quando la distanza in Z supera la migliore trovata. Il
 * miglioramento usa liste di vicini trovate allo stesso modo e si salta oltre
 * {@value TrailLineTour#MAX_IMPROVE_STRETCHES} tratti. Non si chiama dal main thread.
 * <p>
 * <b>Due fasi</b> (WP-66): {@link #stretches} trova linee e tratti, {@link #order} li mette in ordine; in mezzo
 * {@link TrailLoadedFilter} può tagliare i tratti che passano su zone già caricate in Overworld. {@link #plan} fa le due
 * fasi di seguito.
 */
public final class TrailLinePlanner {
	/** L'angolo della trail con cui le linee sono orizzontali, il ripiego senza stima. */
	public static final int HORIZONTAL = 90;
	private static final int CHUNK = RowSweepPlanner.CHUNK;
	/** Il limite pratico della lunghezza di un array Java. */
	private static final long MAX_ARRAY = Integer.MAX_VALUE - 8;

	/** Tipo di un goal: singolo, primo estremo di una coppia (l'altro è il successivo), secondo estremo (il precedente). */
	static final byte SINGLE = 0;
	static final byte FIRST = 1;
	static final byte SECOND = 2;

	private TrailLinePlanner() {
	}

	/**
	 * Il risultato del planner a linee.
	 *
	 * @param waypoints i goal in blocchi dell'Overworld, nell'ordine; vuoto se non ci sono bersagli o se i goal sono
	 *                  più di {@code maxGoals} ({@link #tooMany()})
	 * @param lines     le linee tracciate, dalla prima all'ultima (anche quelle senza goal)
	 * @param segments  i tratti: coppie più goal singoli
	 * @param goals     i goal trovati (anche quando sono troppi e non si ordinano)
	 * @param length    la lunghezza del percorso in blocchi, dalla partenza all'ultimo goal (0 senza waypoint),
	 *                  misurata nel sistema ruotato
	 * @param baselineLength la lunghezza in blocchi, dalla partenza, dell'ordine nearest-neighbour (WP-23), per il
	 *                  confronto nel log (0 senza waypoint), misurata nel sistema ruotato
	 */
	public record Plan(List<BlockXZ> waypoints, int lines, long segments, long goals, double length,
			double baselineLength) {
		public Plan {
			waypoints = List.copyOf(waypoints);
		}

		/** {@code true} se non c'è nulla da percorrere. */
		public boolean isEmpty() {
			return goals == 0;
		}

		/** {@code true} se i goal superavano il limite e non sono stati ordinati. */
		public boolean tooMany() {
			return goals > waypoints.size();
		}

		/** Il guadagno sul nearest-neighbour in percentuale (0 senza waypoint). */
		public double gainPercent() {
			return baselineLength > 0 ? 100 * (baselineLength - length) / baselineLength : 0;
		}
	}

	/**
	 * I tratti di una selezione, prima dell'ordine (WP-66): i goal per linea nel sistema ruotato, con le posizioni esatte.
	 * Oltre il limite dei goal restano solo i conteggi ({@link #tooMany()}). Immutabile dopo la costruzione.
	 */
	public static final class Stretches {
		final int lines;
		final double sin;
		final double cos;
		final long segments;
		final long goals;
		/** I goal; {@code null} se sono troppi. */
		final Goals g;

		Stretches(int lines, double sin, double cos, long segments, long goals, Goals g) {
			this.lines = lines;
			this.sin = sin;
			this.cos = cos;
			this.segments = segments;
			this.goals = goals;
			this.g = g;
		}

		/** Le linee tracciate, anche quelle senza goal. */
		public int lines() {
			return lines;
		}

		/** I tratti: coppie più goal singoli. */
		public long segments() {
			return segments;
		}

		/** I goal trovati, anche quando sono troppi. */
		public long goals() {
			return goals;
		}

		/** {@code true} se non c'è nessun goal. */
		public boolean isEmpty() {
			return goals == 0;
		}

		/** {@code true} se i goal superavano il limite: ci sono solo i conteggi. */
		public boolean tooMany() {
			return g == null;
		}

		/** La somma delle lunghezze delle coppie in blocchi (0 con {@link #tooMany()}). */
		public double length() {
			double sum = 0;
			for (int i = 0; g != null && i < g.n; i++) {
				if (g.kind[i] == FIRST) {
					sum += g.exactU[i + 1] - g.exactU[i];
				}
			}
			return sum;
		}

		/** La X in blocchi, non arrotondata, del punto {@code (u, v)}. */
		double x(double u, double v) {
			return sin * u - cos * v;
		}

		/** La Z in blocchi, non arrotondata, del punto {@code (u, v)}. */
		double z(double u, double v) {
			return cos * u + sin * v;
		}
	}

	/** Come {@link #plan(TrailGrid, int, BlockXZ, int)} senza limite dei goal. */
	public static Plan plan(TrailGrid grid, int gapChunks, BlockXZ start) {
		return plan(grid, gapChunks, start, Integer.MAX_VALUE);
	}

	/** Come {@link #plan(TrailGrid, int, BlockXZ, int, int)} con le linee orizzontali. */
	public static Plan plan(TrailGrid grid, int gapChunks, BlockXZ start, int maxGoals) {
		return plan(grid, gapChunks, start, maxGoals, HORIZONTAL);
	}

	/**
	 * Il percorso a linee perpendicolari alla trail sulle trail di {@code grid}.
	 *
	 * @param grid      le celle bersaglio del Nether (esclusione del bordo già applicata)
	 * @param gapChunks la distanza tra le linee in chunk dell'Overworld, almeno 1
	 * @param start     la partenza in blocchi dell'Overworld
	 * @param maxGoals  oltre questo numero di goal si rinuncia prima dell'ordinamento ({@link Plan#tooMany()})
	 * @param degrees   l'angolo θ della trail in gradi, 0..179 (convenzione di {@link TrailAngle})
	 * @throws IllegalArgumentException se {@code gapChunks} è minore di 1 o {@code degrees} è fuori da 0..179
	 * @throws ArithmeticException      se un goal esce dall'intervallo di {@code int}
	 */
	public static Plan plan(TrailGrid grid, int gapChunks, BlockXZ start, int maxGoals, int degrees) {
		Objects.requireNonNull(start, "start");
		return order(stretches(grid, gapChunks, maxGoals, degrees), start);
	}

	/**
	 * Linee e tratti delle trail di {@code grid}, senza ordine (WP-66).
	 *
	 * @param grid      le celle bersaglio del Nether (esclusione del bordo già applicata)
	 * @param gapChunks la distanza tra le linee in chunk dell'Overworld, almeno 1
	 * @param maxGoals  oltre questo numero di goal restano solo i conteggi ({@link Stretches#tooMany()})
	 * @param degrees   l'angolo θ della trail in gradi, 0..179 (convenzione di {@link TrailAngle})
	 * @throws IllegalArgumentException se {@code gapChunks} è minore di 1 o {@code degrees} è fuori da 0..179
	 * @throws ArithmeticException      se un goal esce dall'intervallo di {@code int}
	 */
	public static Stretches stretches(TrailGrid grid, int gapChunks, int maxGoals, int degrees) {
		Objects.requireNonNull(grid, "grid");
		if (gapChunks < 1) {
			throw new IllegalArgumentException("gapChunks < 1: " + gapChunks);
		}
		if (degrees < 0 || degrees >= 180) {
			throw new IllegalArgumentException("angolo fuori da 0..179: " + degrees);
		}
		long cellOw = (long) CHUNK * DimTransform.SCALE << grid.level();
		// esatti sugli assi: a 90° il sistema ruotato è X e Z, senza arrotondamenti
		double sin = degrees == 0 ? 0 : degrees == 90 ? 1 : StrictMath.sin(StrictMath.toRadians(degrees));
		double cos = degrees == 0 ? 1 : degrees == 90 ? 0 : StrictMath.cos(StrictMath.toRadians(degrees));
		Extent extent = new Extent(cellOw, sin, cos);
		for (int r = 0; r < grid.height(); r++) {
			extent.row = r;
			grid.forEachRun(r, extent);
		}
		if (extent.min > extent.max) {
			return new Stretches(0, sin, cos, 0, 0, new Goals(0, 0));
		}
		long step = (long) gapChunks * CHUNK;
		double v0 = extent.min;
		double end = extent.max + cellOw / 2.0 * (Math.abs(sin) + Math.abs(cos));
		int lines = Math.toIntExact((long) Math.ceil((end - v0) / step));
		Walker walker = new Walker(grid, cellOw, sin, cos);

		// 1. si contano goal e tratti
		RunCounter counter = new RunCounter();
		int filledLines = 0;
		for (int k = 0; k < lines; k++) {
			long before = counter.goals;
			walker.walk(v0 + (double) k * step, counter);
			filledLines += counter.goals > before ? 1 : 0;
		}
		long goals = counter.goals;
		long segments = counter.segments;
		if (goals > Math.min(maxGoals, MAX_ARRAY)) {
			return new Stretches(lines, sin, cos, segments, goals, null);
		}

		// 2. i goal, per linea (solo le linee con goal) e per u crescente, nel sistema ruotato del mondo
		double ox = grid.originX() * (double) cellOw;
		double oz = grid.originZ() * (double) cellOw;
		double originU = sin * ox + cos * oz;
		double originV = sin * oz - cos * ox;
		Goals g = new Goals((int) goals, filledLines);
		for (int k = 0; k < lines; k++) {
			double v = v0 + (double) k * step;
			int before = g.n;
			g.line = g.m;
			walker.walk(v, (first, last, pair) -> {
				g.add(originU + first, pair ? FIRST : SINGLE);
				if (pair) {
					g.add(originU + last, SECOND);
				}
			});
			if (g.n > before) {
				g.lineV[g.m] = originV + v;
				g.lineZ[g.m] = block(originV + v);
				g.m++;
				g.lineStart[g.m] = g.n;
			}
		}
		return new Stretches(lines, sin, cos, segments, goals, g);
	}

	/**
	 * Il percorso sui tratti {@code s} (WP-66): l'ordine e il ritorno in X e Z. Con {@link Stretches#tooMany()} un piano
	 * senza waypoint con i soli conteggi ({@link Plan#tooMany()}).
	 *
	 * @param s     i tratti, da {@link #stretches} o da {@link TrailLoadedFilter#cut}
	 * @param start la partenza in blocchi dell'Overworld
	 */
	public static Plan order(Stretches s, BlockXZ start) {
		Objects.requireNonNull(start, "start");
		Goals g = s.g;
		if (g == null || g.n == 0) {
			return new Plan(List.of(), s.lines, s.segments, s.goals, 0, 0);
		}
		double sin = s.sin;
		double cos = s.cos;

		// 3. l'ordine: nearest-neighbour, poi serpentina e miglioramento (WP-30)
		int[] z = new int[g.n];
		boolean[] pair = new boolean[g.n];
		for (int i = 0; i < g.n; i++) {
			z[i] = g.z(i);
			pair[i] = g.kind[i] == FIRST;
		}
		double startU = sin * start.x() + cos * start.z();
		double startV = sin * start.z() - cos * start.x();
		TrailLineTour.Result r = new TrailLineTour(g.x, z, g.lineStart, g.m, pair, startU, startV)
				.run(new Order(g).run(new BlockXZ(block(startU), block(startV))));

		// 4. di nuovo in X e Z, dalla posizione esatta del goal
		List<BlockXZ> waypoints = new ArrayList<>(g.n);
		for (int i : r.order()) {
			double u = g.exactU[i];
			double v = g.lineV[g.lineOf[i]];
			waypoints.add(new BlockXZ(block(sin * u - cos * v), block(cos * u + sin * v)));
		}
		return new Plan(waypoints, s.lines, s.segments, s.goals, r.length(), r.baselineLength());
	}

	/** {@code value} arrotondato al blocco. */
	private static int block(double value) {
		return Math.toIntExact(Math.round(value));
	}

	/** La {@code v} minima e massima dei centri dei bersagli, relativa all'origine: bastano gli estremi delle serie. */
	private static final class Extent implements TrailGrid.RunSink {
		final double cell;
		final double sin;
		final double cos;
		int row;
		double min = Double.POSITIVE_INFINITY;
		double max = Double.NEGATIVE_INFINITY;

		Extent(long cell, double sin, double cos) {
			this.cell = cell;
			this.sin = sin;
			this.cos = cos;
		}

		@Override
		public void accept(int from, int to) {
			double z = sin * (row + 0.5) * cell;
			double a = z - cos * (from + 0.5) * cell;
			double b = z - cos * (to + 0.5) * cell;
			min = Math.min(min, Math.min(a, b));
			max = Math.max(max, Math.max(a, b));
		}
	}

	/** Riceve le serie di celle bersaglio di una linea, per {@code u} crescente. */
	@FunctionalInterface
	private interface LineSink {
		/**
		 * @param first la {@code u} del goal nella prima cella, relativa all'origine della griglia
		 * @param last  la {@code u} del goal nell'ultima cella
		 * @param pair  {@code true} se le celle sono più di una; altrimenti {@code first == last}
		 */
		void accept(double first, double last, boolean pair);
	}

	/**
	 * L'attraversamento esatto della griglia lungo una linea (Amanatides-Woo): dalla cella d'ingresso si passa ogni volta
	 * al lato che la linea incontra per primo, quindi si visitano tutte le celle attraversate e si passa sempre per un
	 * lato, mai in diagonale. Una linea che passa esattamente per l'incrocio di quattro celle (entro {@link #TIE} blocchi:
	 * a 45° e 135° succede alla prima, che parte da un centro) visita prima la cella a lato in X, con un tratto vuoto. I
	 * prossimi lati si ricalcolano dall'indice della cella, senza accumulare errori. Le celle sono semiaperte come le
	 * righe del WP-23: una linea sul confine tra due righe sta nella riga con l'indice maggiore.
	 */
	private static final class Walker {
		/** In blocchi: due lati più vicini di così sono un incrocio. */
		private static final double TIE = 1e-6;

		final TrailGrid grid;
		final double cell;
		final double sin;
		final double cos;
		/** {@code 1 / sin} e {@code 1 / cos}: una divisione per cella costava più del resto del passo. */
		final double invSin;
		final double invCos;

		Walker(TrailGrid grid, long cell, double sin, double cos) {
			this.grid = grid;
			this.cell = cell;
			this.sin = sin;
			this.cos = cos;
			this.invSin = 1 / sin;
			this.invCos = 1 / cos;
		}

		/** Passa a {@code sink} le serie di celle bersaglio della linea a distanza {@code v} dall'origine della griglia. */
		void walk(double v, LineSink sink) {
			int width = grid.width();
			int height = grid.height();
			double sizeX = width * cell;
			double sizeZ = height * cell;
			// i punti della linea sono (px + u·sin, pz + u·cos); sin è ≥ 0: X non decresce mai
			double px = -cos * v;
			double pz = sin * v;
			double in = Double.NEGATIVE_INFINITY;
			double out = Double.POSITIVE_INFINITY;
			if (sin > 0) {
				in = -px / sin;
				out = (sizeX - px) / sin;
			} else if (px < 0 || px >= sizeX) {
				return;
			}
			if (cos != 0) {
				double a = -pz / cos;
				double b = (sizeZ - pz) / cos;
				in = Math.max(in, Math.min(a, b));
				out = Math.min(out, Math.max(a, b));
			} else if (pz < 0 || pz >= sizeZ) {
				return;
			}
			if (in >= out) {
				return;
			}
			int col = Math.clamp((long) Math.floor((px + in * sin) / cell), 0, width - 1);
			int row = Math.clamp((long) Math.floor((pz + in * cos) / cell), 0, height - 1);
			int rowStep = cos > 0 ? 1 : -1;
			int rowSide = cos > 0 ? 1 : 0;
			double nextX = sin > 0 ? ((col + 1) * cell - px) * invSin : Double.POSITIVE_INFINITY;
			double nextZ = cos != 0 ? ((row + rowSide) * cell - pz) * invCos : Double.POSITIVE_INFINITY;
			double u = in;
			int cells = 0;
			double first = 0;
			double last = 0;
			while (true) {
				boolean alongX = nextX <= nextZ + TIE;
				double exit = Math.max(u, Math.min(alongX ? nextX : nextZ, out));
				if (grid.get(col, row)) {
					last = (u + exit) / 2;
					first = cells == 0 ? last : first;
					cells++;
				} else if (cells > 0) {
					sink.accept(first, last, cells > 1);
					cells = 0;
				}
				if (exit >= out) {
					break;
				}
				u = exit;
				if (alongX) {
					if (++col == width) {
						break;
					}
					nextX = ((col + 1) * cell - px) * invSin;
				} else {
					row += rowStep;
					if (row < 0 || row == height) {
						break;
					}
					nextZ = ((row + rowSide) * cell - pz) * invCos;
				}
			}
			if (cells > 0) {
				sink.accept(first, last, cells > 1);
			}
		}
	}

	/** Conta goal (2 per serie, 1 per cella isolata) e tratti delle serie ricevute. */
	private static final class RunCounter implements LineSink {
		long goals;
		long segments;

		@Override
		public void accept(double first, double last, boolean pair) {
			goals += pair ? 2 : 1;
			segments++;
		}
	}

	/**
	 * I goal: per ognuno X, tipo e linea; le linee con goal in ordine di Z, ognuna con i suoi goal per X crescente. X e Z
	 * sono {@code u} e {@code v} arrotondati ai blocchi, per l'ordine; {@link #exactU} e {@link #lineV} le posizioni
	 * esatte, per tornare in X e Z.
	 */
	static final class Goals {
		int[] x;
		double[] exactU;
		byte[] kind;
		int[] lineOf;
		final int[] lineZ;
		final double[] lineV;
		/** I goal della linea {@code k} sono {@code lineStart[k] .. lineStart[k + 1] - 1}. */
		final int[] lineStart;
		int n;
		int m;
		/** La linea che si sta riempiendo. */
		int line;

		Goals(int goals, int lines) {
			x = new int[goals];
			exactU = new double[goals];
			kind = new byte[goals];
			lineOf = new int[goals];
			lineZ = new int[lines];
			lineV = new double[lines];
			lineStart = new int[lines + 1];
		}

		void add(double u, byte k) {
			if (n == x.length) {
				grow();
			}
			x[n] = block(u);
			exactU[n] = u;
			kind[n] = k;
			lineOf[n] = line;
			n++;
		}

		/** Solo in un taglio ({@link TrailLoadedFilter}): {@link TrailLinePlanner#stretches} conosce già il numero. */
		private void grow() {
			resize(Math.max(16, x.length * 2));
		}

		/** A fine taglio: {@link TrailLineTour} conta i goal dalla lunghezza di {@link #x}. */
		void trim() {
			resize(n);
		}

		private void resize(int size) {
			x = Arrays.copyOf(x, size);
			exactU = Arrays.copyOf(exactU, size);
			kind = Arrays.copyOf(kind, size);
			lineOf = Arrays.copyOf(lineOf, size);
		}

		int z(int i) {
			return lineZ[lineOf[i]];
		}
	}

	/**
	 * Il nearest-neighbour con le coppie inseparabili (il punto di partenza dell'ordine, WP-23). I goal liberi si trovano con puntatori compressi: {@code next[i]}
	 * porta al primo goal libero ≥ {@code i}, {@code prev[i + 1]} all'ultimo libero ≤ {@code i}; lo stesso per le linee
	 * con almeno un goal libero.
	 */
	private static final class Order {
		final Goals g;
		final int[] next;
		final int[] prev;
		final int[] alive;
		final int[] nextLine;
		final int[] prevLine;
		// la migliore candidata della ricerca in corso
		int best;
		long bestD;
		int bestX;
		int bestZ;

		Order(Goals g) {
			this.g = g;
			int n = g.n;
			int m = g.m;
			next = new int[n + 1];
			prev = new int[n + 1];
			for (int i = 0; i <= n; i++) {
				next[i] = i;
				prev[i] = i;
			}
			alive = new int[m];
			nextLine = new int[m + 1];
			prevLine = new int[m + 1];
			for (int k = 0; k <= m; k++) {
				nextLine[k] = k;
				prevLine[k] = k;
				if (k < m) {
					alive[k] = g.lineStart[k + 1] - g.lineStart[k];
				}
			}
		}

		/** Gli indici dei goal nell'ordine. */
		int[] run(BlockXZ start) {
			int[] out = new int[g.n];
			int o = 0;
			int cur = nearest(start.x(), start.z());
			while (cur >= 0) {
				take(cur);
				out[o++] = cur;
				byte k = g.kind[cur];
				if (k != SINGLE) {
					cur = k == FIRST ? cur + 1 : cur - 1;
					take(cur);
					out[o++] = cur;
				}
				cur = nearest(g.x[cur], g.z(cur));
			}
			return out;
		}

		private void take(int i) {
			next[i] = i + 1;
			prev[i + 1] = i;
			int k = g.lineOf[i];
			if (--alive[k] == 0) {
				nextLine[k] = k + 1;
				prevLine[k + 1] = k;
			}
		}

		/**
		 * Il goal libero più vicino a {@code (px, pz)}, oppure -1 se non ce ne sono. Le linee non vuote si visitano in
		 * ordine di distanza in Z (alternando sopra e sotto), finché quella distanza supera la migliore trovata.
		 */
		int nearest(int px, int pz) {
			best = -1;
			bestD = Long.MAX_VALUE;
			int m = g.m;
			int lo = lowerBound(g.lineZ, 0, m, pz);
			int down = find(nextLine, lo); // Z crescente
			int up = find(prevLine, lo) - 1; // Z decrescente
			while (true) {
				long dDown = down < m ? (long) g.lineZ[down] - pz : Long.MAX_VALUE;
				long dUp = up >= 0 ? (long) pz - g.lineZ[up] : Long.MAX_VALUE;
				long dz = Math.min(dDown, dUp);
				if (dz == Long.MAX_VALUE || dz * dz > bestD) {
					return best;
				}
				if (dDown <= dUp) {
					scan(down, px, pz);
					down = find(nextLine, down + 1);
				} else {
					scan(up, px, pz);
					up = find(prevLine, up) - 1;
				}
			}
		}

		/** I due goal liberi della linea {@code k} più vicini a {@code px}, a destra e a sinistra. */
		private void scan(int k, int px, int pz) {
			int s = g.lineStart[k];
			int e = g.lineStart[k + 1];
			int p = lowerBound(g.x, s, e, px);
			int right = find(next, p);
			if (right < e) {
				consider(right, px, pz);
			}
			int left = find(prev, p) - 1; // l'ultimo libero ≤ p − 1
			if (left >= s) {
				consider(left, px, pz);
			}
		}

		private void consider(int i, int px, int pz) {
			int x = g.x[i];
			int z = g.z(i);
			long dx = (long) x - px;
			long dz = (long) z - pz;
			long d = dx * dx + dz * dz;
			if (d < bestD || d == bestD && (z < bestZ || z == bestZ && x < bestX)) {
				best = i;
				bestD = d;
				bestX = x;
				bestZ = z;
			}
		}

		/** La radice di {@code i} (l'elemento che punta a sé stesso), comprimendo il cammino. */
		private static int find(int[] link, int i) {
			int r = i;
			while (link[r] != r) {
				r = link[r];
			}
			while (link[i] != r) {
				int t = link[i];
				link[i] = r;
				i = t;
			}
			return r;
		}
	}

	/** Il primo indice in {@code from..to-1} con {@code a[i] >= key} ({@code a} crescente), {@code to} se non c'è. */
	private static int lowerBound(int[] a, int from, int to, int key) {
		int lo = from;
		int hi = to;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (a[mid] < key) {
				lo = mid + 1;
			} else {
				hi = mid;
			}
		}
		return lo;
	}
}
