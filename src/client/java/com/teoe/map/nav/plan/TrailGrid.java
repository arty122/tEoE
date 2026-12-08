package com.teoe.map.nav.plan;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.Lod;

import java.util.Arrays;
import java.util.Objects;

/**
 * La griglia booleana delle celle bersaglio del Nether (WP-19), input di {@link TrailLinePlanner}: una cella del
 * livello {@link #level()} copre {@code 2^level × 2^level} chunk del Nether ed è bersaglio se almeno uno di quei chunk
 * ha uno degli stati delle trail ({@code navTrailStates}). Al livello 0 una cella è un chunk.
 * <p>
 * Le coordinate delle celle sono quelle del livello ({@code chunk >> level}, SPEC §5.1); la griglia parte dalla cella
 * {@code (originX, originZ)} ed è larga {@code width × height} celle. Un bit per cella, per righe: al massimo
 * {@value #MAX_CELLS} celle (64 MB). Non thread-safe: si riempie su un thread e si legge dopo.
 * <p>
 * <b>Chunk NEW ed esclusione del bordo</b> (modifica del 2026-10-11, {@code navTrailEdgeExclusion}): con un margine
 * {@code m > 0} la griglia tiene anche un secondo piano di bit, le celle <b>NEW</b> ({@link #setNew}), largo
 * {@code (width + 2m) × (height + 2m)}: le celle bersaglio stanno solo nel rettangolo {@code width × height}, le NEW
 * anche nel margine intorno, così un chunk NEW appena fuori dalla selezione esclude il bordo interno. Il limite
 * {@value #MAX_CELLS} vale per il rettangolo col margine; al limite i due piani occupano 128 MB. {@link
 * #excludeNearNew} toglie dai bersagli le celle entro {@code n} passi (4 vicini) da una cella NEW, prima del planner.
 * <p>
 * <b>Stima dell'angolo</b> (WP-65): {@link #sampleTargets} e {@link #angleClass} sono le sorgenti e lo stato delle celle
 * di {@link TrailAngle#estimate} sulla griglia finale. Il piano NEW qui sopra non serve: esiste solo con un margine, si
 * dilata e si libera con l'esclusione. Per questo le celle NEW del rettangolo hanno un piano loro, sempre presente e mai
 * dilatato ({@link #setSeenNew}): con il massimo di celle i piani occupano 192 MB, con il riempimento dei buchi 6 MB.
 */
public final class TrailGrid {
	/** Il limite di celle della griglia (2^29, ~23.170 × 23.170): 64 MB di bit. */
	public static final long MAX_CELLS = 1L << 29;
	/** Il limite delle parole da 64 bit: le celle più l'arrotondamento di ogni riga. */
	private static final long MAX_WORDS = MAX_CELLS / 64 + 65_536;

	private final int originX;
	private final int originZ;
	private final int level;
	private final int width;
	private final int height;
	private final int wordsPerRow;
	private final long[] bits;
	/** Il margine delle celle NEW intorno alla griglia, in celle; 0 = nessun piano NEW. */
	private final int margin;
	private final int newWidth;
	private final int newWordsPerRow;
	/** Le celle NEW, righe di {@code newWidth} celle a partire da {@code (-margin, -margin)}; {@code null} senza margine. */
	private long[] newBits;
	/** Le celle NEW del rettangolo per la stima dell'angolo (WP-65), righe come {@link #bits}: restano dopo l'esclusione. */
	private final long[] seenNew;

	/**
	 * Una griglia vuota, senza celle NEW.
	 *
	 * @param originX la prima cella in X, in celle del livello
	 * @param originZ la prima cella in Z, in celle del livello
	 * @param level   il livello delle celle, 0..{@link Lod#MAX_LEVEL}
	 * @param width   le celle in X, almeno 1
	 * @param height  le celle in Z, almeno 1
	 * @throws IllegalArgumentException se la griglia non rispetta {@link #fits}
	 */
	public TrailGrid(int originX, int originZ, int level, int width, int height) {
		this(originX, originZ, level, width, height, 0);
	}

	/**
	 * Una griglia vuota con il piano delle celle NEW se {@code margin > 0}.
	 *
	 * @param originX la prima cella in X, in celle del livello
	 * @param originZ la prima cella in Z, in celle del livello
	 * @param level   il livello delle celle, 0..{@link Lod#MAX_LEVEL}
	 * @param width   le celle in X, almeno 1
	 * @param height  le celle in Z, almeno 1
	 * @param margin  il margine delle celle NEW intorno alla griglia, in celle, almeno 0
	 * @throws IllegalArgumentException se la griglia col margine non rispetta {@link #fits}
	 */
	public TrailGrid(int originX, int originZ, int level, int width, int height, int margin) {
		if (level < 0 || level > Lod.MAX_LEVEL) {
			throw new IllegalArgumentException("livello fuori da 0.." + Lod.MAX_LEVEL + ": " + level);
		}
		if (margin < 0) {
			throw new IllegalArgumentException("margine negativo: " + margin);
		}
		if (!fits(width, height) || !fits((long) width + 2L * margin, (long) height + 2L * margin)) {
			throw new IllegalArgumentException("griglia " + width + "×" + height + " (margine " + margin
					+ ") oltre il limite di celle");
		}
		this.originX = originX;
		this.originZ = originZ;
		this.level = level;
		this.width = width;
		this.height = height;
		this.wordsPerRow = (width + 63) >>> 6;
		this.bits = new long[wordsPerRow * height];
		this.seenNew = new long[wordsPerRow * height];
		this.margin = margin;
		this.newWidth = width + 2 * margin;
		this.newWordsPerRow = (newWidth + 63) >>> 6;
		this.newBits = margin > 0 ? new long[newWordsPerRow * (height + 2 * margin)] : null;
	}

	/** La griglia che copre {@code netherRect} (chunk del Nether) al livello {@code level}, vuota. */
	public static TrailGrid covering(ChunkRect netherRect, int level) {
		return covering(netherRect, level, 0);
	}

	/**
	 * La griglia che copre {@code netherRect} (chunk del Nether) al livello {@code level}, vuota, con un margine di
	 * {@code margin} celle per le celle NEW.
	 */
	public static TrailGrid covering(ChunkRect netherRect, int level, int margin) {
		Objects.requireNonNull(netherRect, "netherRect");
		int x0 = netherRect.minX() >> level;
		int z0 = netherRect.minZ() >> level;
		return new TrailGrid(x0, z0, level, (netherRect.maxX() >> level) - x0 + 1,
				(netherRect.maxZ() >> level) - z0 + 1, margin);
	}

	/**
	 * Le celle della griglia che copre {@code netherRect} al livello {@code level} (le celle allineate alla griglia del
	 * livello: ai bordi possono uscire un po' dal rettangolo).
	 */
	public static long cellsCovering(ChunkRect netherRect, int level) {
		long w = (long) (netherRect.maxX() >> level) - (netherRect.minX() >> level) + 1;
		long h = (long) (netherRect.maxZ() >> level) - (netherRect.minZ() >> level) + 1;
		return w * h;
	}

	/**
	 * Il margine in celle del livello {@code level} per un'esclusione di {@code chunks} chunk del Nether:
	 * {@code ceil(chunks / 2^level)} (0 se {@code chunks} è 0).
	 */
	public static int marginCells(int chunks, int level) {
		if (chunks < 0) {
			throw new IllegalArgumentException("esclusione negativa: " + chunks);
		}
		return (chunks + (1 << level) - 1) >> level;
	}

	/** {@code true} se una griglia di {@code width × height} celle rispetta il limite {@value #MAX_CELLS}. */
	public static boolean fits(long width, long height) {
		if (width < 1 || height < 1) {
			return false;
		}
		return width * height <= MAX_CELLS && height * ((width + 63) >>> 6) <= MAX_WORDS;
	}

	public int originX() {
		return originX;
	}

	public int originZ() {
		return originZ;
	}

	public int level() {
		return level;
	}

	/** Il lato di una cella in chunk del Nether: {@code 2^level}. */
	public int cellChunks() {
		return 1 << level;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	/** Segna come bersaglio la cella {@code (x, z)}, relativa all'origine (0..width−1, 0..height−1). */
	public void set(int x, int z) {
		Objects.checkIndex(x, width);
		Objects.checkIndex(z, height);
		bits[z * wordsPerRow + (x >>> 6)] |= 1L << x;
	}

	/** {@code true} se la cella {@code (x, z)}, relativa all'origine, è bersaglio. */
	public boolean get(int x, int z) {
		Objects.checkIndex(x, width);
		Objects.checkIndex(z, height);
		return (bits[z * wordsPerRow + (x >>> 6)] & (1L << x)) != 0;
	}

	/** Il margine delle celle NEW intorno alla griglia, in celle (0 = nessun piano NEW). */
	public int margin() {
		return margin;
	}

	/**
	 * Segna come NEW la cella {@code (x, z)}, relativa all'origine: {@code -margin..width+margin-1},
	 * {@code -margin..height+margin-1}. Nel rettangolo vale anche per la stima dell'angolo ({@link #setSeenNew}).
	 *
	 * @throws IllegalStateException se la griglia non ha il piano NEW (margine 0) o l'esclusione è già stata applicata
	 */
	public void setNew(int x, int z) {
		long[] nb = requireNew();
		int nx = Objects.checkIndex(x + margin, newWidth);
		int nz = Objects.checkIndex(z + margin, height + 2 * margin);
		nb[nz * newWordsPerRow + (nx >>> 6)] |= 1L << nx;
		if (x >= 0 && x < width && z >= 0 && z < height) {
			setSeenNew(x, z);
		}
	}

	/**
	 * Segna la cella {@code (x, z)} del rettangolo come NEW per la stima dell'angolo (WP-65), anche senza piano NEW: a
	 * differenza di {@link #setNew} non conta per l'esclusione del bordo.
	 */
	public void setSeenNew(int x, int z) {
		Objects.checkIndex(x, width);
		Objects.checkIndex(z, height);
		seenNew[z * wordsPerRow + (x >>> 6)] |= 1L << x;
	}

	/**
	 * Lo stato della cella {@code (x, z)}, relativa all'origine, per {@link TrailAngle#estimate} (WP-65): un bersaglio è
	 * {@link TrailAngle#TRAIL}, una cella NEW {@link TrailAngle#OTHER}; il resto, compreso quello che sta fuori dal
	 * rettangolo, {@link TrailAngle#UNKNOWN}.
	 */
	public int angleClass(int x, int z) {
		if (x < 0 || x >= width || z < 0 || z >= height) {
			return TrailAngle.UNKNOWN;
		}
		int i = z * wordsPerRow + (x >>> 6);
		long bit = 1L << x;
		if ((bits[i] & bit) != 0) {
			return TrailAngle.TRAIL;
		}
		return (seenNew[i] & bit) != 0 ? TrailAngle.OTHER : TrailAngle.UNKNOWN;
	}

	/**
	 * Le sorgenti della stima dell'angolo (WP-65): un campione a passo fisso dei bersagli, per righe.
	 *
	 * @param xs      le colonne, relative all'origine
	 * @param zs      le righe, relative all'origine
	 * @param count   le sorgenti: le prime {@code count} voci di {@code xs} e {@code zs}
	 * @param targets i bersagli della griglia
	 */
	public record Sample(int[] xs, int[] zs, int count, long targets) {
	}

	/**
	 * Al più {@code limit} bersagli, uno ogni {@code ceil(bersagli / limit)} nell'ordine per righe: il campione dipende
	 * solo dalla griglia.
	 *
	 * @throws IllegalArgumentException se {@code limit} è minore di 1
	 */
	public Sample sampleTargets(int limit) {
		if (limit < 1) {
			throw new IllegalArgumentException("limite delle sorgenti < 1: " + limit);
		}
		long targets = count();
		long stride = Math.max(1, (targets + limit - 1) / limit);
		int size = (int) ((targets + stride - 1) / stride);
		int[] xs = new int[size];
		int[] zs = new int[size];
		long[] seen = new long[1]; // i bersagli già passati
		int[] taken = new int[1];
		for (int z = 0; z < height; z++) {
			int row = z;
			forEachRun(z, (from, to) -> {
				long first = seen[0];
				seen[0] = first + to - from + 1;
				for (long next = taken[0] * stride; next < seen[0]; next = taken[0] * stride) {
					xs[taken[0]] = from + (int) (next - first);
					zs[taken[0]] = row;
					taken[0]++;
				}
			});
		}
		return new Sample(xs, zs, taken[0], targets);
	}

	/** {@code true} se la cella {@code (x, z)}, relativa all'origine (anche nel margine), è NEW. */
	public boolean isNew(int x, int z) {
		long[] nb = requireNew();
		int nx = Objects.checkIndex(x + margin, newWidth);
		int nz = Objects.checkIndex(z + margin, height + 2 * margin);
		return (nb[nz * newWordsPerRow + (nx >>> 6)] & (1L << nx)) != 0;
	}

	private long[] requireNew() {
		long[] nb = newBits;
		if (nb == null) {
			throw new IllegalStateException(margin == 0 ? "griglia senza celle NEW" : "esclusione già applicata");
		}
		return nb;
	}

	/**
	 * L'esclusione del bordo: toglie dai bersagli ogni cella la cui distanza a 4 vicini (passi N, S, O, E, cioè la
	 * distanza di Manhattan sulla griglia, attraverso qualsiasi cella) dalla cella NEW più vicina è ≤ {@code steps}.
	 * Equivale a una BFS multi-sorgente dalle celle NEW limitata a {@code steps} passi: il piano NEW si dilata
	 * {@code steps} volte di un passo (4 vicini) con operazioni sui bit, riga per riga. Le celle NEW oltre il margine non
	 * si conoscono, quindi {@code steps} oltre {@link #margin()} non vede i NEW più lontani dal rettangolo. Dopo il
	 * piano NEW non serve più e si libera ({@link #setNew}/{@link #isNew} non si usano più). Con {@code steps} 0 o senza
	 * piano NEW non fa nulla.
	 *
	 * @return le celle bersaglio tolte
	 */
	public long excludeNearNew(int steps) {
		if (steps < 0) {
			throw new IllegalArgumentException("passi negativi: " + steps);
		}
		long[] nb = newBits;
		if (nb == null || steps == 0) {
			return 0;
		}
		newBits = null;
		int rows = height + 2 * margin;
		int wpr = newWordsPerRow;
		long lastMask = (newWidth & 63) == 0 ? -1L : (1L << newWidth) - 1;
		long[] prev = new long[wpr];
		long[] cur = new long[wpr];
		for (int step = 0; step < steps; step++) {
			// dilatazione di un passo: riga | riga << 1 | riga >> 1 | riga sopra | riga sotto (valori di prima)
			Arrays.fill(prev, 0);
			System.arraycopy(nb, 0, cur, 0, wpr);
			for (int z = 0; z < rows; z++) {
				int base = z * wpr;
				int below = z + 1 < rows ? base + wpr : -1;
				for (int w = 0; w < wpr; w++) {
					long c = cur[w];
					long left = w > 0 ? cur[w - 1] >>> 63 : 0; // colonna x-1 della parola precedente
					long right = w + 1 < wpr ? cur[w + 1] << 63 : 0; // colonna x+1 della parola successiva
					long d = c | (c << 1) | left | (c >>> 1) | right | prev[w] | (below >= 0 ? nb[below + w] : 0);
					if (w == wpr - 1) {
						d &= lastMask;
					}
					nb[base + w] = d;
				}
				long[] t = prev;
				prev = cur;
				cur = t;
				if (below >= 0) {
					System.arraycopy(nb, below, cur, 0, wpr);
				}
			}
		}
		// i bersagli della riga z sono le colonne margin.. della riga z + margin del piano NEW
		long removed = 0;
		int shift = margin & 63;
		for (int z = 0; z < height; z++) {
			int tb = z * wordsPerRow;
			int nbase = (z + margin) * wpr + (margin >>> 6);
			for (int w = 0; w < wordsPerRow; w++) {
				int i = nbase + w;
				long lo = nb[i] >>> shift;
				long hi = shift != 0 && w + (margin >>> 6) + 1 < wpr ? nb[i + 1] << (64 - shift) : 0;
				long hit = bits[tb + w] & (lo | hi);
				if (hit != 0) {
					removed += Long.bitCount(hit);
					bits[tb + w] &= ~hit;
				}
			}
		}
		return removed;
	}

	/**
	 * Aggiunge le celle presunte del riempimento dei buchi (WP-27, {@link TrailGapFiller}): le OLD presunte diventano
	 * bersagli, le NEW presunte celle NEW (nel piano NEW se c'è, cioè con l'esclusione del bordo, e sempre per la stima
	 * dell'angolo). Va
	 * chiamato prima di {@link #excludeNearNew}. Solo al livello 0 e con le stesse dimensioni della griglia.
	 *
	 * @throws IllegalArgumentException se l'esito non ha le dimensioni della griglia o il livello non è 0
	 */
	public void addFilled(TrailGapFiller.Result fill) {
		addFilled(fill, true, true);
	}

	/**
	 * Come {@link #addFilled(TrailGapFiller.Result)}, con le OLD presunte divise per etichetta (WP-104): quelle
	 * pre-1.12 ({@link TrailGapFiller.Result#genBits}) diventano bersagli solo con {@code genTargets}, le altre solo con
	 * {@code oldTargets}. Una OLD presunta che non diventa bersaglio resta un buco (né bersaglio né NEW).
	 *
	 * @throws IllegalArgumentException se l'esito non ha le dimensioni della griglia o il livello non è 0
	 */
	public void addFilled(TrailGapFiller.Result fill, boolean oldTargets, boolean genTargets) {
		if (level != 0 || fill.width() != width || fill.height() != height) {
			throw new IllegalArgumentException("riempimento " + fill.width() + "×" + fill.height()
					+ " su una griglia " + width + "×" + height + " al livello " + level);
		}
		long[] old = fill.oldBits();
		long[] gen = fill.genBits();
		long[] nb = fill.newBits();
		for (int i = 0; i < bits.length; i++) {
			bits[i] |= (oldTargets ? old[i] & ~gen[i] : 0) | (genTargets ? gen[i] : 0);
			seenNew[i] |= nb[i];
		}
		if (newBits == null) {
			return;
		}
		for (int z = 0; z < height; z++) {
			for (int w = 0; w < wordsPerRow; w++) {
				long word = nb[z * wordsPerRow + w];
				while (word != 0) {
					int x = (w << 6) + Long.numberOfTrailingZeros(word);
					word &= word - 1;
					setNew(x, z);
				}
			}
		}
	}

	/** Una copia indipendente (bersagli e celle NEW), per i test e i benchmark. */
	TrailGrid copy() {
		TrailGrid c = new TrailGrid(originX, originZ, level, width, height, margin);
		System.arraycopy(bits, 0, c.bits, 0, bits.length);
		System.arraycopy(seenNew, 0, c.seenNew, 0, seenNew.length);
		if (newBits != null) {
			System.arraycopy(newBits, 0, c.newBits, 0, newBits.length);
		} else {
			c.newBits = null;
		}
		return c;
	}

	/** Le celle bersaglio. */
	public long count() {
		long n = 0;
		for (long w : bits) {
			n += Long.bitCount(w);
		}
		return n;
	}

	/**
	 * Le serie di celle bersaglio contigue della riga {@code z}, in ordine: per ognuna {@code sink} riceve la prima e
	 * l'ultima colonna (comprese).
	 */
	void forEachRun(int z, RunSink sink) {
		int base = z * wordsPerRow;
		forEachRun(bits, base, base, base + wordsPerRow, width, sink);
	}

	/**
	 * Le serie di bit a 1 contigui delle parole {@code from..to-1} di {@code bits}, in ordine, come colonne contate dalla
	 * parola {@code base} (la parola {@code w} copre le colonne {@code (w - base) * 64 ..+63}); i bit oltre
	 * {@code width} devono essere a 0.
	 */
	static void forEachRun(long[] bits, int base, int from, int to, int width, RunSink sink) {
		int runStart = -1;
		for (int w = from; w < to; w++) {
			long word = bits[w];
			if (runStart < 0 ? word == 0 : word == -1L) {
				continue;
			}
			int x0 = (w - base) << 6;
			// scorre le transizioni della parola
			int bit = 0;
			while (bit < 64) {
				long rest = (runStart < 0 ? word : ~word) >>> bit;
				if (rest == 0) {
					break;
				}
				bit += Long.numberOfTrailingZeros(rest);
				if (runStart < 0) {
					runStart = x0 + bit;
				} else {
					sink.accept(runStart, x0 + bit - 1);
					runStart = -1;
				}
			}
		}
		if (runStart >= 0) {
			sink.accept(runStart, Math.min(width, (to - base) << 6) - 1);
		}
	}

	/** Riceve una serie di celle contigue: prima e ultima colonna. */
	@FunctionalInterface
	interface RunSink {
		void accept(int from, int to);
	}
}
