package com.teoe.map.nav.plan;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Objects;
import java.util.stream.IntStream;

/**
 * Il riempimento dei buchi delle trail del Nether (WP-27): porting dello script dell'operatore
 * {@code ContinueRiversDirect} ({@code docs/reference/trailfill/}), con lo stesso risultato. Java puro.
 * <p>
 * Ingresso: le celle del livello 0 di una selezione ({@link Cells}): buco ({@link #EMPTY}, mai visto), sorgente
 * {@link #OLD} ({@code OLD}, {@code SOFT_OLD}), sorgente {@link #OLD_GEN} ({@code OLD_GEN}, WP-104: per angolo,
 * distanza e ponte è una OLD come le altre) o sorgente {@link #NEW}. Passi:
 * <ol>
 * <li><b>Area da coprire</b> ({@link #area}): chiusura morfologica delle celle note con un disco di raggio
 * {@code navTrailFillRadius} (WP-57, default {@value #DEFAULT_RADIUS} come lo script; dilatazione poi erosione, come
 * se fuori dal rettangolo ci fosse il padding vuoto dello script), poi il riempimento delle zone vuote non collegate
 * al bordo (4 vicini).</li>
 * <li><b>Angolo delle trail</b> ({@link #estimateAngle}), sempre stimato: "continuità per direzione".</li>
 * <li><b>Riempimento</b>: ogni buco dell'area prende la classe della cella nota più vicina con
 * {@code d² = lungo² + (ANISOTROPY × perp)²} rispetto all'angolo; a parità vince la cella nota che viene prima per
 * righe ({@code z}, poi {@code x}), come il {@code <} stretto dello script. Le celle note non cambiano.</li>
 * </ol>
 * <b>Modalità</b> ({@link Mode}, WP-103, {@code navTrailFillMode}): {@link Mode#GLOBAL} è il riempimento qui sopra, con
 * l'angolo stimato per tutta la selezione; {@link Mode#PER_HOLE} dà a ogni buco l'angolo stimato nella finestra
 * attorno a lui ({@link #holeAngles}) e dopo il riempimento applica il <b>ponte</b> ({@link #bridge}): una OLD presunta
 * resta tale solo se lungo qualche direzione ha una cella OLD nota da entrambe le parti. Porting della variante
 * {@code perBuco} con il ponte a {@value #BRIDGE_DISTANCE} chunk dell'esperimento {@code sim/exp/fill}, con lo stesso
 * risultato.
 * La ricerca del più vicino ({@link #nearest}) va ad anelli crescenti attorno al buco e si ferma quando nessuna cella
 * più lontana può battere la migliore trovata; oltre {@value #RING_LIMIT} anelli (buchi grandi) continua su una
 * piramide delle celle note ({@link Index}), saltando i blocchi il cui minimo esatto della distanza supera la migliore.
 * Stesso risultato del confronto con tutte le celle note ({@link #nearestFull}), pareggi compresi, molto più veloce.
 * Le righe si elaborano in parallelo nel pool comune (ogni cella è indipendente: il risultato è deterministico).
 * <p>
 * <b>Pre-1.12</b> (WP-104): una OLD presunta la cui cella nota più vicina (quella che le ha dato la classe) è
 * {@link #OLD_GEN} è anche una OLD_GEN presunta ({@link Result#genBits}). Le OLD presunte e le NEW presunte sono le
 * stesse di quando {@code OLD_GEN} entrava come {@link #OLD}: cambia solo l'etichetta.
 * <p>
 * Le celle generate (OLD e NEW <i>presunte</i>) stanno solo nel {@link Result}: non si scrivono mai nello storage.
 */
public final class TrailGapFiller {
	/**
	 * Il raggio di default in chunk del disco della chiusura ({@code r} dello script): canali larghi meno di ~2r si
	 * coprono. Dal WP-57 il raggio si sceglie con {@code navTrailFillRadius}, {@value #MIN_RADIUS}..{@value #MAX_RADIUS}.
	 */
	public static final int DEFAULT_RADIUS = 14;
	public static final int MIN_RADIUS = 1;
	/** Il raggio massimo: le distanze per riga della chiusura stanno in un {@code byte} (al più {@code r + 1}). */
	public static final int MAX_RADIUS = 64;
	/** Il peso della distanza perpendicolare alle trail ({@code xw} dello script). */
	public static final double ANISOTROPY = 3.0;
	/**
	 * Il limite di celle (chunk del Nether) di una selezione con il riempimento: oltre, l'azione si rifiuta. Fissato con
	 * {@code TrailGapFillerBenchTest} (GUIDE §18): 2^24 = 4096 × 4096.
	 */
	public static final long MAX_FILL_CELLS = 1L << 24;
	/** Le classi delle celle. */
	public static final byte EMPTY = 0;
	public static final byte OLD = 1;
	public static final byte NEW = 2;
	/**
	 * Una OLD generata prima della 1.12 (WP-104): per il riempimento è una {@link #OLD} (angolo, distanza, ponte),
	 * in più dà l'etichetta pre-1.12 alle OLD presunte di cui è la cella nota più vicina. Solo in {@link Cells#set} e
	 * {@link Cells#get}: dentro, la classe è {@link #OLD} con un bit a parte.
	 */
	public static final byte OLD_GEN = 3;
	/** Il passo degli angoli provati dalla stima, in gradi (0, 5, …, 175): quello di {@link TrailAngle} (WP-47). */
	public static final int ANGLE_STEP = TrailAngle.STEP;
	/** Le distanze in chunk a cui la stima guarda la continuità di una trail: quelle di {@link TrailAngle}. */
	static final int[] ANGLE_DISTANCES = TrailAngle.DISTANCES;
	/** Margine relativo del limite inferiore della ricerca ad anelli contro gli arrotondamenti di {@code d}. */
	private static final double BOUND_SLACK = 1e-9;
	/**
	 * {@link Mode#PER_HOLE}: le distanze in chunk a cui si guarda la continuità propria di una cella OLD (2, 4, …, 20),
	 * da entrambe le parti.
	 */
	static final int[] OWN_DISTANCES = {2, 4, 6, 8, 10, 12, 14, 16, 18, 20};
	/** {@link Mode#PER_HOLE}: il raggio in celle della finestra quadrata in cui si sommano le continuità proprie. */
	static final int HOLE_WINDOW = 12;
	/** {@link Mode#PER_HOLE}: le coppie note minime nella finestra perché il suo angolo valga. */
	static final int HOLE_MIN_PAIRS = 8;
	/** {@link Mode#PER_HOLE}: fin dove (chunk) il ponte cerca la prima cella nota da ciascuna parte del buco. */
	static final int BRIDGE_DISTANCE = 60;
	/** Le righe di un blocco della stima per buco: ogni blocco ricalcola {@code 2 × HOLE_WINDOW} righe attorno. */
	private static final int HOLE_BLOCK_ROWS = 128;
	private static final int[][] OWN_X = new int[TrailAngle.ANGLES][OWN_DISTANCES.length];
	private static final int[][] OWN_Z = new int[TrailAngle.ANGLES][OWN_DISTANCES.length];
	private static final int[][] BRIDGE_X = new int[TrailAngle.ANGLES][BRIDGE_DISTANCE];
	private static final int[][] BRIDGE_Z = new int[TrailAngle.ANGLES][BRIDGE_DISTANCE];

	static {
		for (int a = 0; a < TrailAngle.ANGLES; a++) {
			double rad = Math.toRadians(a * ANGLE_STEP);
			double ux = Math.cos(rad);
			double uz = -Math.sin(rad);
			for (int k = 0; k < OWN_DISTANCES.length; k++) {
				OWN_X[a][k] = (int) Math.round(ux * OWN_DISTANCES[k]);
				OWN_Z[a][k] = (int) Math.round(uz * OWN_DISTANCES[k]);
			}
			for (int k = 0; k < BRIDGE_DISTANCE; k++) {
				BRIDGE_X[a][k] = (int) Math.round(ux * (k + 1));
				BRIDGE_Z[a][k] = (int) Math.round(uz * (k + 1));
			}
		}
	}

	/** Come si sceglie l'angolo della distanza dei buchi (WP-103, {@code navTrailFillMode}). */
	public enum Mode {
		/** Un angolo per tutta la selezione ({@link #estimateAngle}): il riempimento del WP-27. */
		GLOBAL,
		/** L'angolo di ogni buco stimato nella finestra attorno a lui, poi il ponte. */
		PER_HOLE
	}

	private TrailGapFiller() {
	}

	/** Le celle di ingresso, per righe ({@code z}, poi {@code x}), tutte {@link #EMPTY} all'inizio. Non thread-safe. */
	public static final class Cells {
		private final int width;
		private final int height;
		private final byte[] cls;
		/** Le celle {@link #OLD_GEN} (WP-104), un bit per cella in ordine di indice; la loro classe in {@link #cls} è OLD. */
		private final long[] gen;

		/**
		 * @throws IllegalArgumentException se il rettangolo è vuoto o oltre {@link Integer#MAX_VALUE} celle
		 */
		public Cells(int width, int height) {
			if (width < 1 || height < 1 || (long) width * height > Integer.MAX_VALUE - 8) {
				throw new IllegalArgumentException("celle " + width + "×" + height + " non valide");
			}
			this.width = width;
			this.height = height;
			this.cls = new byte[width * height];
			this.gen = new long[(width * height + 63) >>> 6];
		}

		public int width() {
			return width;
		}

		public int height() {
			return height;
		}

		/**
		 * Imposta la classe della cella {@code (x, z)}: {@link #EMPTY}, {@link #OLD}, {@link #OLD_GEN} (WP-104) o
		 * {@link #NEW}.
		 */
		public void set(int x, int z, byte c) {
			Objects.checkIndex(x, width);
			Objects.checkIndex(z, height);
			if (c != EMPTY && c != OLD && c != NEW && c != OLD_GEN) {
				throw new IllegalArgumentException("classe sconosciuta: " + c);
			}
			int i = z * width + x;
			cls[i] = c == OLD_GEN ? OLD : c;
			if (c == OLD_GEN) {
				gen[i >>> 6] |= 1L << i;
			} else {
				gen[i >>> 6] &= ~(1L << i);
			}
		}

		public byte get(int x, int z) {
			Objects.checkIndex(x, width);
			Objects.checkIndex(z, height);
			int i = z * width + x;
			return isGen(gen, i) ? OLD_GEN : cls[i];
		}
	}

	/**
	 * L'angolo stimato delle trail.
	 *
	 * @param degrees l'angolo in gradi, 0..175 a passi di {@value #ANGLE_STEP}: 0 = lungo X, 90 = lungo Z, 45 = "/" e
	 *                135 = "\" come appaiono sulla mappa (Z verso il basso)
	 * @param hits    le coppie OLD–OLD contate a quell'angolo
	 * @param pairs   le coppie con entrambe le celle note contate a quell'angolo
	 */
	public record Angle(int degrees, long hits, long pairs) {
		/** La frazione di coppie OLD–OLD: quanto la trail "continua" in quella direzione. */
		public double continuity() {
			return pairs == 0 ? 0 : (double) hits / pairs;
		}
	}

	/**
	 * L'esito di un riempimento: le celle OLD e NEW presunte, un bit per cella per righe di {@link #wordsPerRow()}
	 * parole (lo stesso formato dei bersagli di {@link TrailGrid} al livello 0). {@code oldBits} sono tutte le OLD
	 * presunte, pre-1.12 comprese; {@code genBits} (WP-104) quelle tra loro che sono pre-1.12 ({@link #OLD_GEN}), un
	 * sottoinsieme di {@code oldBits} con lo stesso formato. Immutabile dopo la creazione: si può leggere da qualsiasi
	 * thread.
	 *
	 * @param width  le celle in X
	 * @param height le celle in Z
	 * @param angle  l'angolo usato; {@code null} se non c'era nessuna coppia nota per stimarlo (niente riempimento)
	 * @param area    le celle dell'area da coprire (note e buchi)
	 * @param nanos   la durata del riempimento
	 * @param mode    la modalità (WP-103)
	 * @param bridged le OLD presunte diventate NEW per il ponte ({@link Mode#PER_HOLE}; 0 con {@link Mode#GLOBAL})
	 * @param genBits  le OLD presunte pre-1.12 (WP-104), dentro {@code oldBits}
	 * @param genCount quante sono, comprese in {@code oldCount}
	 */
	public record Result(int width, int height, @Nullable Angle angle, long area, long[] oldBits, long[] newBits,
			long oldCount, long newCount, long nanos, Mode mode, long bridged, long[] genBits, long genCount) {
		/** Un esito senza OLD presunte pre-1.12. */
		public Result(int width, int height, @Nullable Angle angle, long area, long[] oldBits, long[] newBits,
				long oldCount, long newCount, long nanos, Mode mode, long bridged) {
			this(width, height, angle, area, oldBits, newBits, oldCount, newCount, nanos, mode, bridged,
					new long[oldBits.length], 0);
		}

		/** Un esito di {@link Mode#GLOBAL}. */
		public Result(int width, int height, @Nullable Angle angle, long area, long[] oldBits, long[] newBits,
				long oldCount, long newCount, long nanos) {
			this(width, height, angle, area, oldBits, newBits, oldCount, newCount, nanos, Mode.GLOBAL, 0);
		}

		public int wordsPerRow() {
			return (width + 63) >>> 6;
		}

		/** {@code true} se la cella {@code (x, z)} è una OLD presunta (anche pre-1.12). */
		public boolean isOld(int x, int z) {
			return bit(oldBits, x, z);
		}

		/** {@code true} se la cella {@code (x, z)} è una OLD presunta pre-1.12 (WP-104). */
		public boolean isOldGen(int x, int z) {
			return bit(genBits, x, z);
		}

		/** {@code true} se la cella {@code (x, z)} è una NEW presunta. */
		public boolean isNew(int x, int z) {
			return bit(newBits, x, z);
		}

		/** {@code true} se non c'è nessuna cella presunta. */
		public boolean isEmpty() {
			return oldCount == 0 && newCount == 0;
		}

		private boolean bit(long[] bits, int x, int z) {
			Objects.checkIndex(x, width);
			Objects.checkIndex(z, height);
			return (bits[z * wordsPerRow() + (x >>> 6)] & (1L << x)) != 0;
		}
	}

	/** Il riempimento con il raggio di default ({@value #DEFAULT_RADIUS}) e l'angolo stimato. */
	public static Result fill(Cells cells) {
		return fill(cells, DEFAULT_RADIUS);
	}

	/**
	 * Il riempimento con il raggio {@code radius} ({@value #MIN_RADIUS}..{@value #MAX_RADIUS}) e l'angolo stimato
	 * ({@link #estimateAngle}); nessuna coppia nota → nessuna cella presunta.
	 */
	public static Result fill(Cells cells, int radius) {
		return fill(cells, radius, Mode.GLOBAL);
	}

	/**
	 * Il riempimento con il raggio {@code radius} ({@value #MIN_RADIUS}..{@value #MAX_RADIUS}) nella modalità
	 * {@code mode} (WP-103). L'angolo globale ({@link #estimateAngle}) si stima in entrambe: nessuna coppia nota →
	 * nessuna cella presunta; con {@link Mode#PER_HOLE} è l'angolo dei buchi senza una finestra valida.
	 */
	public static Result fill(Cells cells, int radius, Mode mode) {
		checkRadius(radius);
		Objects.requireNonNull(mode, "mode");
		long t0 = System.nanoTime();
		Angle angle = estimateAngle(cells);
		if (angle == null) {
			int wpr = (cells.width + 63) >>> 6;
			long[] none = new long[wpr * cells.height];
			return new Result(cells.width, cells.height, null, 0, none, none, 0, 0, System.nanoTime() - t0, mode, 0,
					none, 0);
		}
		return fill(cells, radius, angle, mode, t0);
	}

	/**
	 * Il riempimento con il raggio di default e un angolo dato in gradi (per i test e il confronto con lo script).
	 */
	public static Result fillAtAngle(Cells cells, int degrees) {
		return fill(cells, DEFAULT_RADIUS, new Angle(degrees, 0, 0), Mode.GLOBAL, System.nanoTime());
	}

	/** {@code true} se la cella di indice {@code i} è {@link #OLD_GEN} nei bit {@code gen} di {@link Cells}. */
	private static boolean isGen(long[] gen, int i) {
		return (gen[i >>> 6] & (1L << i)) != 0;
	}

	private static void checkRadius(int radius) {
		if (radius < MIN_RADIUS || radius > MAX_RADIUS) {
			throw new IllegalArgumentException("raggio fuori da " + MIN_RADIUS + ".." + MAX_RADIUS + ": " + radius);
		}
	}

	private static Result fill(Cells cells, int radius, Angle angle, Mode mode, long t0) {
		int w = cells.width;
		int h = cells.height;
		byte[] cls = cells.cls;
		boolean[] area = area(cells, radius);
		long areaCount = 0;
		for (boolean b : area) {
			if (b) {
				areaCount++;
			}
		}
		int wpr = (w + 63) >>> 6;
		long[] oldBits = new long[wpr * h];
		long[] newBits = new long[wpr * h];
		long[] genBits = new long[wpr * h];
		long[] gen = cells.gen;
		Index ix = new Index(cls, w, h);
		Metric global = new Metric(angle.degrees());
		// PER_HOLE: l'angolo di ogni buco (indice 0..35) e una metrica per angolo
		byte[] holeAngle = mode == Mode.PER_HOLE ? holeAngles(cls, w, h, area, angle.degrees() / ANGLE_STEP) : null;
		Metric[] metrics = new Metric[TrailAngle.ANGLES];
		for (int a = 0; a < metrics.length; a++) {
			metrics[a] = new Metric(a * ANGLE_STEP);
		}
		// ogni riga scrive solo le sue parole: nessuna condivisione tra i thread
		IntStream.range(0, h).parallel().forEach(z -> {
			int base = z * wpr;
			for (int x = 0; x < w; x++) {
				int i = z * w + x;
				if (!area[i] || cls[i] != EMPTY) {
					continue;
				}
				int best = nearest(ix, x, z, holeAngle == null ? global : metrics[holeAngle[i]]);
				if (best >= 0) {
					long[] target = cls[best] == OLD ? oldBits : newBits;
					target[base + (x >>> 6)] |= 1L << x;
					if (isGen(gen, best)) {
						genBits[base + (x >>> 6)] |= 1L << x;
					}
				}
			}
		});
		long bridged = mode == Mode.PER_HOLE ? bridge(cls, w, h, oldBits, newBits) : 0;
		// le OLD presunte tolte dal ponte non sono più nemmeno pre-1.12
		for (int i = 0; i < genBits.length; i++) {
			genBits[i] &= oldBits[i];
		}
		return new Result(w, h, angle, areaCount, oldBits, newBits, count(oldBits), count(newBits),
				System.nanoTime() - t0, mode, bridged, genBits, count(genBits));
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Angolo per buco e ponte (WP-103)

	/**
	 * L'angolo (indice 0..35, gradi / {@value #ANGLE_STEP}) di ogni buco dell'area, {@code global} per le altre celle.
	 * Per ogni angolo la <i>continuità propria</i> di ogni cella OLD nota: le celle a {@link #OWN_DISTANCES} lungo
	 * l'angolo, da entrambe le parti, dentro la griglia; {@code pairs} quelle note, {@code hits} quelle OLD. Le due
	 * somme nella finestra quadrata di raggio {@value #HOLE_WINDOW} attorno al buco (tagliata ai bordi) danno la sua
	 * continuità a quell'angolo; vince la più alta, strettamente (a parità l'angolo più piccolo), tra le finestre con
	 * almeno {@value #HOLE_MIN_PAIRS} coppie; nessuna → {@code global}. Confronti esatti sui conteggi
	 * ({@code h·P > H·p}; una finestra ha al più {@code 25² × 20} coppie: stanno in uno {@code short}).
	 * <p>
	 * Un angolo alla volta, per blocchi di {@value #HOLE_BLOCK_ROWS} righe in parallelo: ogni blocco calcola le somme
	 * per riga delle righe che gli servono e le fa scorrere in verticale. Memoria: 5 byte per cella più i blocchi.
	 */
	static byte[] holeAngles(byte[] cls, int w, int h, boolean[] area, int global) {
		int n = w * h;
		byte[] best = new byte[n];
		short[] bestHits = new short[n];
		short[] bestPairs = new short[n]; // 0 = nessuna finestra valida finora
		Arrays.fill(best, (byte) global);
		int blocks = (h + HOLE_BLOCK_ROWS - 1) / HOLE_BLOCK_ROWS;
		for (int a = 0; a < TrailAngle.ANGLES; a++) {
			int angle = a;
			IntStream.range(0, blocks).parallel().forEach(b -> holeBlock(cls, w, h, area, angle, b * HOLE_BLOCK_ROWS,
					Math.min(h, (b + 1) * HOLE_BLOCK_ROWS), best, bestHits, bestPairs));
		}
		return best;
	}

	/** {@link #holeAngles} per l'angolo {@code a} sulle righe {@code [z0, z1)}. */
	private static void holeBlock(byte[] cls, int w, int h, boolean[] area, int a, int z0, int z1, byte[] best,
			short[] bestHits, short[] bestPairs) {
		int r = HOLE_WINDOW;
		int r0 = Math.max(0, z0 - r);
		int r1 = Math.min(h, z1 + r); // righe [r0, r1) delle somme per riga
		int rows = r1 - r0;
		short[] rowHits = new short[rows * w];
		short[] rowPairs = new short[rows * w];
		byte[] ownHits = new byte[w];
		byte[] ownPairs = new byte[w];
		for (int zz = r0; zz < r1; zz++) {
			ownRow(cls, w, h, a, zz, ownHits, ownPairs);
			int base = (zz - r0) * w;
			// somma scorrevole su [x − r, x + r] tagliata alla riga
			int sh = 0;
			int sp = 0;
			for (int x = 0; x < Math.min(w, r); x++) {
				sh += ownHits[x];
				sp += ownPairs[x];
			}
			for (int x = 0; x < w; x++) {
				int in = x + r;
				if (in < w) {
					sh += ownHits[in];
					sp += ownPairs[in];
				}
				int out = x - r - 1;
				if (out >= 0) {
					sh -= ownHits[out];
					sp -= ownPairs[out];
				}
				rowHits[base + x] = (short) sh;
				rowPairs[base + x] = (short) sp;
			}
		}
		int[] colHits = new int[w];
		int[] colPairs = new int[w];
		// colonne della finestra di z0: righe [z0 − r, z0 + r] tagliate
		for (int zz = Math.max(0, z0 - r); zz <= Math.min(h - 1, z0 + r); zz++) {
			addRow(rowHits, rowPairs, (zz - r0) * w, w, colHits, colPairs, 1);
		}
		for (int z = z0; z < z1; z++) {
			if (z > z0) {
				int in = z + r;
				if (in < h) {
					addRow(rowHits, rowPairs, (in - r0) * w, w, colHits, colPairs, 1);
				}
				int out = z - r - 1;
				if (out >= 0) {
					addRow(rowHits, rowPairs, (out - r0) * w, w, colHits, colPairs, -1);
				}
			}
			int base = z * w;
			for (int x = 0; x < w; x++) {
				int i = base + x;
				int p = colPairs[x];
				if (!area[i] || cls[i] != EMPTY || p < HOLE_MIN_PAIRS) {
					continue;
				}
				int hh = colHits[x];
				int bp = bestPairs[i];
				if (bp == 0 || hh * bp > bestHits[i] * p) {
					best[i] = (byte) a;
					bestHits[i] = (short) hh;
					bestPairs[i] = (short) p;
				}
			}
		}
	}

	private static void addRow(short[] rowHits, short[] rowPairs, int base, int w, int[] colHits, int[] colPairs,
			int sign) {
		for (int x = 0; x < w; x++) {
			colHits[x] += sign * rowHits[base + x];
			colPairs[x] += sign * rowPairs[base + x];
		}
	}

	/** La continuità propria all'angolo {@code a} delle celle della riga {@code z} (0 per le celle non OLD). */
	private static void ownRow(byte[] cls, int w, int h, int a, int z, byte[] hits, byte[] pairs) {
		int[] ox = OWN_X[a];
		int[] oz = OWN_Z[a];
		for (int x = 0; x < w; x++) {
			int hh = 0;
			int pp = 0;
			if (cls[z * w + x] == OLD) {
				for (int k = 0; k < ox.length; k++) {
					for (int sgn = -1; sgn <= 1; sgn += 2) {
						int xx = x + sgn * ox[k];
						int zz = z + sgn * oz[k];
						if (xx < 0 || zz < 0 || xx >= w || zz >= h) {
							continue;
						}
						byte c = cls[zz * w + xx];
						if (c != EMPTY) {
							pp++;
							if (c == OLD) {
								hh++;
							}
						}
					}
				}
			}
			hits[x] = (byte) hh;
			pairs[x] = (byte) pp;
		}
	}

	/**
	 * Il ponte: ogni OLD presunta di {@code oldBits} resta tale solo se, lungo almeno uno dei 36 angoli, la prima cella
	 * nota da ciascuna delle due parti (passi arrotondati {@code 1..}{@value #BRIDGE_DISTANCE}, attraversando solo buchi)
	 * è OLD; altrimenti passa in {@code newBits}. Uscire dalla griglia o non trovare celle note conta come "non OLD".
	 *
	 * @return le OLD presunte diventate NEW
	 */
	static long bridge(byte[] cls, int w, int h, long[] oldBits, long[] newBits) {
		int wpr = (w + 63) >>> 6;
		return IntStream.range(0, h).parallel().mapToLong(z -> {
			long moved = 0;
			int base = z * wpr;
			for (int wi = 0; wi < wpr; wi++) {
				long word = oldBits[base + wi];
				long drop = 0;
				while (word != 0) {
					int bit = Long.numberOfTrailingZeros(word);
					word &= word - 1;
					int x = (wi << 6) + bit;
					if (!bridged(cls, w, h, x, z)) {
						drop |= 1L << bit;
					}
				}
				if (drop != 0) {
					oldBits[base + wi] &= ~drop;
					newBits[base + wi] |= drop;
					moved += Long.bitCount(drop);
				}
			}
			return moved;
		}).sum();
	}

	/** {@code true} se il buco {@code (x, z)} ha una cella OLD nota da entrambe le parti lungo qualche angolo. */
	static boolean bridged(byte[] cls, int w, int h, int x, int z) {
		for (int a = 0; a < TrailAngle.ANGLES; a++) {
			if (side(cls, w, h, x, z, a, 1) && side(cls, w, h, x, z, a, -1)) {
				return true;
			}
		}
		return false;
	}

	/** {@code true} se la prima cella nota da {@code (x, z)} verso {@code sgn} lungo l'angolo {@code a} è OLD. */
	private static boolean side(byte[] cls, int w, int h, int x, int z, int a, int sgn) {
		int[] sx = BRIDGE_X[a];
		int[] sz = BRIDGE_Z[a];
		for (int k = 0; k < sx.length; k++) {
			int xx = x + sgn * sx[k];
			int zz = z + sgn * sz[k];
			if (xx < 0 || zz < 0 || xx >= w || zz >= h) {
				return false;
			}
			byte c = cls[zz * w + xx];
			if (c != EMPTY) {
				return c == OLD;
			}
		}
		return false;
	}

	private static long count(long[] bits) {
		long n = 0;
		for (long b : bits) {
			n += Long.bitCount(b);
		}
		return n;
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Area da coprire

	/**
	 * L'area da coprire, per righe: la chiusura delle celle note con un disco di raggio {@code r} (gli offset
	 * {@code dx² + dz² ≤ r²}), poi il riempimento delle zone vuote non collegate al bordo (4 vicini). Stesso risultato
	 * dello script, in tempo lineare per ogni riga del disco: una cella è nella dilatazione se per qualche {@code dz}
	 * la cella nota più vicina sulla riga {@code z + dz} dista al più {@code floor(sqrt(r² − dz²))} in X; nell'erosione
	 * se per ogni {@code dz} la cella non dilatata (o fuori dal rettangolo col padding) più vicina dista di più.
	 */
	static boolean[] area(Cells cells) {
		return area(cells, DEFAULT_RADIUS);
	}

	/** Come {@link #area(Cells)} con il raggio {@code r} ({@value #MIN_RADIUS}..{@value #MAX_RADIUS}). */
	static boolean[] area(Cells cells, int r) {
		checkRadius(r);
		int w = cells.width;
		int h = cells.height;
		int pad = r + 2;
		int pw = w + 2 * pad;
		int ph = h + 2 * pad;
		int[] halfWidth = new int[r + 1];
		for (int dz = 0; dz <= r; dz++) {
			int hw = 0;
			while ((hw + 1) * (hw + 1) <= r * r - dz * dz) {
				hw++;
			}
			halfWidth[dz] = hw;
		}
		// 1) dilatazione sul rettangolo col padding
		byte[] dist = new byte[pw * ph];
		boolean[] known = new boolean[pw * ph];
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				known[(z + pad) * pw + x + pad] = cells.cls[z * w + x] != EMPTY;
			}
		}
		rowDistances(known, pw, ph, r + 1, false, dist);
		boolean[] dilated = new boolean[pw * ph];
		for (int z = 0; z < ph; z++) {
			for (int x = 0; x < pw; x++) {
				boolean hit = false;
				for (int dz = -r; dz <= r && !hit; dz++) {
					int zz = z + dz;
					hit = zz >= 0 && zz < ph && dist[zz * pw + x] <= halfWidth[Math.abs(dz)];
				}
				dilated[z * pw + x] = hit;
			}
		}
		// 2) erosione, solo sulle celle del rettangolo: fuori dal rettangolo col padding conta come vuoto
		rowDistances(dilated, pw, ph, r + 1, true, dist);
		boolean[] closed = new boolean[w * h];
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				int pz = z + pad;
				int px = x + pad;
				boolean keep = true;
				for (int dz = -r; dz <= r && keep; dz++) {
					int zz = pz + dz;
					keep = zz >= 0 && zz < ph && dist[zz * pw + px] > halfWidth[Math.abs(dz)];
				}
				closed[z * w + x] = keep;
			}
		}
		fillHoles(closed, w, h);
		return closed;
	}

	/**
	 * Per ogni cella la distanza in X dalla cella più vicina della stessa riga con {@code set[i] != invert} (con
	 * {@code invert} le celle fuori dalla riga contano come trovate), al massimo {@code cap}.
	 */
	private static void rowDistances(boolean[] set, int w, int h, int cap, boolean invert, byte[] out) {
		int outside = invert ? 0 : cap; // la distanza della colonna -1 (e w) da sé: trovata solo con invert
		for (int z = 0; z < h; z++) {
			int base = z * w;
			int d = outside;
			for (int x = 0; x < w; x++) {
				d = set[base + x] != invert ? 0 : Math.min(cap, d + 1);
				out[base + x] = (byte) d;
			}
			d = outside;
			for (int x = w - 1; x >= 0; x--) {
				d = set[base + x] != invert ? 0 : Math.min(cap, d + 1);
				if (d < out[base + x]) {
					out[base + x] = (byte) d;
				}
			}
		}
	}

	/** Riempie le zone vuote non collegate al bordo (4 vicini), come {@code fillHoles} dello script. */
	private static void fillHoles(boolean[] m, int w, int h) {
		boolean[] outside = new boolean[w * h];
		IntStack stack = new IntStack();
		for (int x = 0; x < w; x++) {
			seed(m, outside, stack, x);
			seed(m, outside, stack, (h - 1) * w + x);
		}
		for (int z = 0; z < h; z++) {
			seed(m, outside, stack, z * w);
			seed(m, outside, stack, z * w + w - 1);
		}
		while (!stack.isEmpty()) {
			int i = stack.pop();
			int x = i % w;
			int z = i / w;
			if (x + 1 < w) {
				seed(m, outside, stack, i + 1);
			}
			if (x > 0) {
				seed(m, outside, stack, i - 1);
			}
			if (z + 1 < h) {
				seed(m, outside, stack, i + w);
			}
			if (z > 0) {
				seed(m, outside, stack, i - w);
			}
		}
		for (int i = 0; i < m.length; i++) {
			if (!outside[i]) {
				m[i] = true;
			}
		}
	}

	private static void seed(boolean[] m, boolean[] outside, IntStack stack, int i) {
		if (!m[i] && !outside[i]) {
			outside[i] = true;
			stack.push(i);
		}
	}

	/** Una pila di interi che cresce raddoppiando. */
	private static final class IntStack {
		private int[] items = new int[1024];
		private int size;

		void push(int v) {
			if (size == items.length) {
				items = Arrays.copyOf(items, size * 2);
			}
			items[size++] = v;
		}

		int pop() {
			return items[--size];
		}

		boolean isEmpty() {
			return size == 0;
		}
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Ricerca della cella nota più vicina

	/** La distanza anisotropa dello script per un angolo in gradi. */
	static final class Metric {
		final double ux;
		final double uy;
		final double xw2;
		/** Il fattore del limite inferiore {@code d ≥ factor × (dx² + dz²)}, con un margine per gli arrotondamenti. */
		final double factor;

		Metric(int degrees) {
			double rad = Math.toRadians(degrees);
			this.ux = Math.cos(rad);
			this.uy = -Math.sin(rad); // la Z cresce verso il basso: l'angolo si capovolge
			this.xw2 = ANISOTROPY * ANISOTROPY;
			this.factor = Math.min(1.0, xw2) * (1 - BOUND_SLACK);
		}

		/** {@code d²} dello spostamento {@code (dx, dz)}: stessa espressione dello script, stessi arrotondamenti. */
		double distance(int idx, int idz) {
			double dx = idx;
			double dy = idz;
			double along = dx * ux + dy * uy;
			double perp = -dx * uy + dy * ux;
			return along * along + xw2 * perp * perp;
		}

		/**
		 * Un limite inferiore di {@code d} sugli spostamenti del rettangolo {@code [dx0, dx1] × [dz0, dz1]}: il minimo
		 * della forma quadratica sul rettangolo continuo (se contiene l'origine −1, altrimenti il minimo sui quattro lati),
		 * ridotto di un margine contro gli arrotondamenti. Nessuna cella del rettangolo ha {@code d} minore o uguale.
		 */
		double lowerBound(int dx0, int dz0, int dx1, int dz1) {
			if (dx0 <= 0 && dx1 >= 0 && dz0 <= 0 && dz1 >= 0) {
				return -1;
			}
			double min = Math.min(
					Math.min(segment(dx0, dz0, 1, 0, dx1 - dx0), segment(dx0, dz1, 1, 0, dx1 - dx0)),
					Math.min(segment(dx0, dz0, 0, 1, dz1 - dz0), segment(dx1, dz0, 0, 1, dz1 - dz0)));
			return min * (1 - BOUND_SLACK) - BOUND_SLACK;
		}

		/** Il minimo della forma sul segmento {@code a + t·e}, {@code t ∈ [0, len]}. */
		private double segment(double ax, double az, double ex, double ez, double len) {
			double au = ax * ux + az * uy;
			double an = -ax * uy + az * ux;
			double eu = ex * ux + ez * uy;
			double en = -ex * uy + ez * ux;
			double q = eu * eu + xw2 * en * en;
			double t = Math.clamp(-(au * eu + xw2 * an * en) / q, 0, len);
			double va = au + t * eu;
			double vn = an + t * en;
			return va * va + xw2 * vn * vn;
		}
	}

	/**
	 * L'indice della cella nota più vicina a {@code (x, z)} ({@code -1} se non ce n'è nessuna): prima gli anelli
	 * ({@link #nearestRing}) fino a {@value #RING_LIMIT}, che risolvono i buchi stretti; se non bastano (buchi grandi,
	 * es. l'interno mai visto di un perimetro esplorato) la ricerca sulla piramide ({@link #nearestPyramid}), partendo
	 * dalla migliore trovata. Stesso risultato di {@link #nearestFull}, pareggi compresi.
	 */
	static int nearest(Index ix, int x, int z, Metric m) {
		Search s = new Search();
		if (nearestRing(ix.cls, ix.w, ix.h, x, z, m, RING_LIMIT, s)) {
			return s.bestIdx;
		}
		nearestPyramid(ix, x, z, m, s);
		return s.bestIdx;
	}

	/** Come {@link #nearest(Index, int, int, Metric)}, costruendo l'indice (per i test). */
	static int nearest(byte[] cls, int w, int h, int x, int z, Metric m) {
		return nearest(new Index(cls, w, h), x, z, m);
	}

	/** Gli anelli oltre cui si passa alla piramide. */
	static final int RING_LIMIT = 16;

	/** La migliore cella trovata da una ricerca. */
	static final class Search {
		double best = Double.POSITIVE_INFINITY;
		int bestIdx = -1;

		void offer(double d, int i) {
			if (d < best || (d == best && i < bestIdx)) {
				best = d;
				bestIdx = i;
			}
		}
	}

	/**
	 * La ricerca ad anelli quadrati di raggio {@code k} crescente, fino a {@code maxRings}: dopo l'anello {@code k} ogni
	 * cella non vista ha {@code dx² + dz² ≥ (k + 1)²}, quindi {@code d ≥ factor × (k + 1)²}; ci si ferma quando questo
	 * supera strettamente la migliore (nessun pareggio possibile). A parità di {@code d} vince l'indice più piccolo.
	 *
	 * @return {@code true} se la ricerca è completa (trovata la più vicina o vista tutta la griglia)
	 */
	static boolean nearestRing(byte[] cls, int w, int h, int x, int z, Metric m, int maxRings, Search s) {
		double best = s.best;
		int bestIdx = s.bestIdx;
		int maxK = Math.max(Math.max(x, w - 1 - x), Math.max(z, h - 1 - z));
		boolean done = false;
		int k = 0;
		for (; k <= Math.min(maxK, maxRings); k++) {
			int z0 = z - k;
			int z1 = z + k;
			int x0 = Math.max(0, x - k);
			int x1 = Math.min(w - 1, x + k);
			// righe in alto e in basso dell'anello
			for (int side = 0; side < (k == 0 ? 1 : 2); side++) {
				int zz = side == 0 ? z0 : z1;
				if (zz < 0 || zz >= h) {
					continue;
				}
				int row = zz * w;
				for (int xx = x0; xx <= x1; xx++) {
					int i = row + xx;
					if (cls[i] != EMPTY) {
						double d = m.distance(xx - x, zz - z);
						if (d < best || (d == best && i < bestIdx)) {
							best = d;
							bestIdx = i;
						}
					}
				}
			}
			// colonne a sinistra e a destra, senza gli angoli
			if (k > 0) {
				int zs = Math.max(0, z0 + 1);
				int ze = Math.min(h - 1, z1 - 1);
				for (int side = 0; side < 2; side++) {
					int xx = side == 0 ? x - k : x + k;
					if (xx < 0 || xx >= w) {
						continue;
					}
					for (int zz = zs; zz <= ze; zz++) {
						int i = zz * w + xx;
						if (cls[i] != EMPTY) {
							double d = m.distance(xx - x, zz - z);
							if (d < best || (d == best && i < bestIdx)) {
								best = d;
								bestIdx = i;
							}
						}
					}
				}
			}
			if (bestIdx >= 0 && m.factor * (double) (k + 1) * (k + 1) > best) {
				done = true;
				break;
			}
		}
		s.best = best;
		s.bestIdx = bestIdx;
		return done || k > maxK;
	}

	/**
	 * La piramide delle celle note: al livello {@code l} una cella vale per il blocco di {@code 2^l × 2^l} celle e dice
	 * se contiene almeno una cella nota. Immutabile dopo la costruzione.
	 */
	static final class Index {
		final byte[] cls;
		final int w;
		final int h;
		final boolean[][] occupied;
		final int[] lw;
		final int[] lh;
		final int top;

		Index(byte[] cls, int w, int h) {
			this.cls = cls;
			this.w = w;
			this.h = h;
			int levels = 1;
			while ((w - 1) >> (levels - 1) > 0 || (h - 1) >> (levels - 1) > 0) {
				levels++;
			}
			this.top = levels - 1;
			occupied = new boolean[levels][];
			lw = new int[levels];
			lh = new int[levels];
			lw[0] = w;
			lh[0] = h;
			occupied[0] = new boolean[w * h];
			for (int i = 0; i < cls.length; i++) {
				occupied[0][i] = cls[i] != EMPTY;
			}
			for (int l = 1; l < levels; l++) {
				int pw = lw[l - 1];
				int ph = lh[l - 1];
				int cw = (pw + 1) >> 1;
				int ch = (ph + 1) >> 1;
				lw[l] = cw;
				lh[l] = ch;
				boolean[] prev = occupied[l - 1];
				boolean[] cur = new boolean[cw * ch];
				for (int z = 0; z < ph; z++) {
					for (int x = 0; x < pw; x++) {
						if (prev[z * pw + x]) {
							cur[(z >> 1) * cw + (x >> 1)] = true;
						}
					}
				}
				occupied[l] = cur;
			}
		}
	}

	/**
	 * La ricerca esatta sulla piramide, in profondità con i figli in ordine di limite inferiore: un blocco si salta se
	 * il minimo di {@code d} sul suo rettangolo ({@link Metric#lowerBound}, con un margine contro gli arrotondamenti)
	 * supera strettamente la migliore, quindi nessuna cella del blocco può vincere né pareggiare. Parte da {@code s}.
	 */
	static void nearestPyramid(Index ix, int x, int z, Metric m, Search s) {
		descend(ix, ix.top, 0, 0, x, z, m, s);
	}

	private static void descend(Index ix, int level, int bx, int bz, int x, int z, Metric m, Search s) {
		if (level == 0) {
			int i = bz * ix.w + bx;
			if (ix.cls[i] != EMPTY) {
				s.offer(m.distance(bx - x, bz - z), i);
			}
			return;
		}
		int cl = level - 1;
		int cw = ix.lw[cl];
		int ch = ix.lh[cl];
		boolean[] occ = ix.occupied[cl];
		// i figli occupati con il loro limite inferiore, in ordine crescente (al più 4: ordinamento per inserimento)
		double[] lbs = new double[4];
		int[] kids = new int[4];
		int n = 0;
		for (int dz = 0; dz < 2; dz++) {
			int cz = (bz << 1) + dz;
			if (cz >= ch) {
				continue;
			}
			for (int dx = 0; dx < 2; dx++) {
				int cx = (bx << 1) + dx;
				if (cx >= cw || !occ[cz * cw + cx]) {
					continue;
				}
				int x0 = cx << cl;
				int z0 = cz << cl;
				int x1 = Math.min(ix.w - 1, x0 + (1 << cl) - 1);
				int z1 = Math.min(ix.h - 1, z0 + (1 << cl) - 1);
				double lb = m.lowerBound(x0 - x, z0 - z, x1 - x, z1 - z);
				int j = n++;
				while (j > 0 && lbs[j - 1] > lb) {
					lbs[j] = lbs[j - 1];
					kids[j] = kids[j - 1];
					j--;
				}
				lbs[j] = lb;
				kids[j] = (dz << 1) | dx;
			}
		}
		for (int j = 0; j < n; j++) {
			if (s.bestIdx >= 0 && lbs[j] > s.best) {
				return; // i successivi hanno un limite ancora più alto
			}
			descend(ix, cl, (bx << 1) + (kids[j] & 1), (bz << 1) + (kids[j] >> 1), x, z, m, s);
		}
	}

	/** La cella nota più vicina confrontando tutte le celle note in ordine di riga, come lo script (riferimento). */
	static int nearestFull(byte[] cls, int w, int h, int x, int z, Metric m) {
		double best = Double.MAX_VALUE;
		int bestIdx = -1;
		for (int i = 0; i < cls.length; i++) {
			if (cls[i] == EMPTY) {
				continue;
			}
			double d = m.distance(i % w - x, i / w - z);
			if (d < best) {
				best = d;
				bestIdx = i;
			}
		}
		return bestIdx;
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Stima dell'angolo

	/**
	 * L'angolo delle trail, "continuità per direzione": per ogni angolo θ = 0, 5, …, 175 gradi e ogni distanza
	 * {@code d} di {@link #ANGLE_DISTANCES}, da ogni cella OLD si guardano le celle a {@code ±d} lungo θ (offset
	 * arrotondati, {@link Math#round}); contano solo quelle <b>note</b> (i buchi hanno la direzione delle righe di volo
	 * e falserebbero la stima). Vince l'angolo con la frazione più alta di coppie OLD–OLD sulle coppie note; a parità
	 * l'angolo più piccolo. {@code null} se a nessun angolo c'è una coppia nota. Conteggi sui bit, riga per riga; costanti
	 * e offset di {@link TrailAngle}, che fa lo stesso conto cella per cella con sorgenti scelte (WP-47).
	 */
	public static @Nullable Angle estimateAngle(Cells cells) {
		int w = cells.width;
		int h = cells.height;
		int wpr = (w + 63) >>> 6;
		long[] old = new long[wpr * h];
		long[] known = new long[wpr * h];
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				byte c = cells.cls[z * w + x];
				if (c != EMPTY) {
					known[z * wpr + (x >>> 6)] |= 1L << x;
					if (c == OLD) {
						old[z * wpr + (x >>> 6)] |= 1L << x;
					}
				}
			}
		}
		Angle best = null;
		for (int a = 0; a < TrailAngle.ANGLES; a++) {
			int t = a * ANGLE_STEP;
			long hits = 0;
			long pairs = 0;
			for (int k = 0; k < ANGLE_DISTANCES.length; k++) {
				int ox = TrailAngle.offsetX(a, k);
				int oz = TrailAngle.offsetZ(a, k);
				// da OLD in p verso p + o e verso p − o (= da p' verso OLD in p' + o)
				hits += 2 * pairs(old, old, wpr, h, ox, oz);
				pairs += pairs(old, known, wpr, h, ox, oz) + pairs(known, old, wpr, h, ox, oz);
			}
			if (pairs > 0 && (best == null || hits * best.pairs() > best.hits() * pairs)) {
				best = new Angle(t, hits, pairs);
			}
		}
		return best;
	}

	/** Le celle {@code p} con {@code a(p)} e {@code b(p + (ox, oz))}, con {@code p + o} dentro la griglia. */
	static long pairs(long[] a, long[] b, int wpr, int h, int ox, int oz) {
		long n = 0;
		for (int z = Math.max(0, -oz); z < Math.min(h, h - oz); z++) {
			int ab = z * wpr;
			int bb = (z + oz) * wpr;
			for (int wi = 0; wi < wpr; wi++) {
				long av = a[ab + wi];
				if (av != 0) {
					n += Long.bitCount(av & bitsAt(b, bb, wpr, (wi << 6) + ox));
				}
			}
		}
		return n;
	}

	/** I 64 bit della riga che partono dalla colonna {@code pos} (0 fuori dalla riga). */
	private static long bitsAt(long[] bits, int base, int wpr, int pos) {
		int wi = Math.floorDiv(pos, 64);
		int sh = Math.floorMod(pos, 64);
		long lo = wi >= 0 && wi < wpr ? bits[base + wi] : 0;
		if (sh == 0) {
			return lo;
		}
		long hi = wi + 1 >= 0 && wi + 1 < wpr ? bits[base + wi + 1] : 0;
		return (lo >>> sh) | (hi << (64 - sh));
	}
}
