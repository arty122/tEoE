package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Il registro cronologico dei chunk di una dimensione (WP-47): porting di {@code ChunkCache} + {@code CircularQueue}
 * del prototipo dell'operatore ({@code docs/reference/trailfollower/}), senza Minecraft.
 * <p>
 * Per ognuno di {@link CellState#NEW}, {@link CellState#OLD} e {@link CellState#OLD_GEN} una <b>coda circolare</b>
 * delle posizioni in ordine di arrivo, con capacità {@link #capacity()} per stato: piena, esce la voce più vecchia, che
 * lascia anche l'indice. L'<b>indice spaziale</b> ({@link ChunkStateIndex}: posizione → stato, senza boxing, a
 * regioni con la cache dell'ultima letta) contiene solo le voci delle code:
 * <i>noto</i> vuol dire "nel registro", non nei tile (GUIDE §16.7). Una posizione già nel registro, di qualsiasi stato,
 * si ignora: l'ordine resta quello del primo arrivo; una posizione espulsa può rientrare come nuova.
 * {@link CellState#OLD_RECENT} entra nella coda {@code OLD}.
 * <p>
 * Il <b>numero di arrivo</b> (WP-63): ogni voce ha un numero crescente comune a tutte le code, quindi due code si possono
 * leggere <b>fuse</b> nell'ordine di arrivo senza una terza coda ({@link #forEachFrontier}, {@link #lastEntries}: è la
 * lettura di {@link GoalSelector.TrailType#BOTH}). È un {@code long}: non si consuma mai, anche se riparte a ogni
 * caricamento dopo il massimo letto ({@link #restore}). Dentro una coda i numeri sono sempre crescenti; contano solo per
 * l'ordine, quindi possono esserci buchi.
 * <p>
 * Il <b>contatore totale</b> per stato ({@link #totalAdded}) conta le aggiunte dalla creazione o dall'ultimo
 * {@link #restore}: dopo il caricamento riparte dal numero di voci lette, come nel prototipo.
 * <p>
 * Non thread-safe: si modifica e si legge dal main thread (GUIDE §3); {@link TrailLogs} prende la fotografia da
 * scrivere sotto il suo lock.
 */
public final class TrailChunkLog {
	/** Gli stati del registro, nell'ordine delle code (e del file, {@link TrailLogFile}). */
	public static final List<CellState> STATES = List.of(CellState.NEW, CellState.OLD, CellState.OLD_GEN);
	/** La seconda coda di una trail di una coda sola: sempre vuota. */
	private static final Ring NO_RING = new Ring(0);

	private final int capacity;
	private final Ring[] rings = new Ring[STATES.size()];
	/** Posizione → indice della coda + 1 ({@code 0} = non nota). */
	private final ChunkStateIndex index = new ChunkStateIndex();
	private final int[] total = new int[STATES.size()];
	/** Il numero di arrivo della prossima voce. */
	private long nextArrival;
	/** Aumenta a ogni modifica: chi salva scrive solo se è cambiato. */
	private long changes;
	/**
	 * L'ultima direzione calcolata ({@link GoalSelector#computeDirection}) con la chiave del calcolo: Predictive la chiede
	 * due volte per goal sullo stesso registro.
	 */
	long directionChanges = -1;
	Object directionKey;
	double[] direction;

	/**
	 * @param capacity le voci per stato ({@code navFollowLogSize})
	 * @throws IllegalArgumentException se {@code capacity < 1}
	 */
	public TrailChunkLog(int capacity) {
		if (capacity < 1) {
			throw new IllegalArgumentException("capacità " + capacity);
		}
		this.capacity = capacity;
		for (int i = 0; i < rings.length; i++) {
			rings[i] = new Ring(capacity);
		}
	}

	/** Due {@code int} in un {@code long}: {@code cx} nei 32 bit alti. */
	public static long pack(int cx, int cz) {
		return ((long) cx << 32) | (cz & 0xFFFF_FFFFL);
	}

	public static int unpackX(long pos) {
		return (int) (pos >> 32);
	}

	public static int unpackZ(long pos) {
		return (int) pos;
	}

	/** La coda di {@code state}: {@code OLD_RECENT} va in quella di {@code OLD}. */
	static int slotOf(CellState state) {
		return switch (state) {
			case NEW -> 0;
			case OLD, OLD_RECENT -> 1;
			case OLD_GEN -> 2;
			case EMPTY -> throw new IllegalArgumentException("stato EMPTY nel registro");
		};
	}

	public int capacity() {
		return capacity;
	}

	/**
	 * Registra l'arrivo del chunk {@code (cx, cz)} con lo stato del classificatore.
	 *
	 * @return {@code true} se la voce è entrata; {@code false} se la posizione era già nel registro
	 * @throws IllegalArgumentException con {@link CellState#EMPTY}
	 */
	public boolean add(CellState state, int cx, int cz) {
		boolean added = add(slotOf(state), pack(cx, cz), nextArrival);
		if (added) {
			nextArrival++;
		}
		return added;
	}

	private boolean add(int slot, long pos, long arrival) {
		int x = unpackX(pos);
		int z = unpackZ(pos);
		if (index.get(x, z) != 0) {
			return false;
		}
		Ring ring = rings[slot];
		if (ring.size == capacity) {
			long oldest = ring.oldest();
			index.remove(unpackX(oldest), unpackZ(oldest));
		}
		ring.push(pos, arrival, index.put(x, z, slot + 1));
		total[slot]++;
		changes++;
		return true;
	}

	/** Lo stato del chunk nel registro ({@code OLD_RECENT} è registrato come {@code OLD}); {@code null} se non c'è. */
	public @Nullable CellState typeAt(int cx, int cz) {
		int v = index.get(cx, cz);
		return v == 0 ? null : STATES.get(v - 1);
	}

	/** La coda dello stato del chunk ({@code 0} NEW, {@code 1} OLD, {@code 2} OLD_GEN), {@code -1} se non c'è. */
	int slotAt(int cx, int cz) {
		return index.get(cx, cz) - 1;
	}

	/** {@code true} se il chunk è nel registro, di qualsiasi stato. */
	public boolean isKnown(int cx, int cz) {
		return index.get(cx, cz) != 0;
	}

	/** Una voce della frontiera ({@link #forEachFrontier}). */
	@FunctionalInterface
	interface FrontierVisitor {
		/**
		 * @param pos  la voce, impacchettata con {@link #pack}
		 * @param rank il suo posto nella trail, dalla più vecchia ({@code 0}); con una coda sola l'indice della coda
		 */
		void accept(long pos, int rank);
	}

	/**
	 * Le voci della trail {@code type} con almeno uno dei 4 vicini cardinali non nel registro (frontiera), dalla più
	 * vecchia alla più nuova. Stesso risultato di 4 {@link #isKnown} per voce, molto più veloce
	 * ({@link ChunkStateIndex#frontier}, GUIDE §18). Con due code si fondono per numero di arrivo le sole voci della
	 * frontiera, che sono poche; il rango nella fusione viene dalla ricerca nell'altra coda, senza percorrerla.
	 */
	void forEachFrontier(GoalSelector.TrailType type, FrontierVisitor visitor) {
		List<CellState> states = type.states();
		int first = slotOf(states.getFirst());
		Ring a = rings[first];
		int[] fa = a.entriesIn(index.frontier(first + 1));
		if (states.size() == 1) {
			for (int i : fa) {
				visitor.accept(a.get(i), i);
			}
			return;
		}
		int second = slotOf(states.get(1));
		Ring b = rings[second];
		int[] fb = b.entriesIn(index.frontier(second + 1));
		int i = 0;
		int j = 0;
		int beforeA = 0;
		int beforeB = 0;
		while (i < fa.length || j < fb.length) {
			if (j == fb.length || i < fa.length && a.arrival(fa[i]) < b.arrival(fb[j])) {
				beforeB = b.countBefore(a.arrival(fa[i]), beforeB);
				visitor.accept(a.get(fa[i]), fa[i] + beforeB);
				i++;
			} else {
				beforeA = a.countBefore(b.arrival(fb[j]), beforeA);
				visitor.accept(b.get(fb[j]), fb[j] + beforeA);
				j++;
			}
		}
	}

	/**
	 * Le ultime {@code count} voci della trail {@code type} (o tutte, se sono meno), dalla più vecchia alla più nuova,
	 * impacchettate con {@link #pack}. Con due code è la fine della fusione per numero di arrivo: costa {@code count}
	 * passi, non la dimensione delle code.
	 */
	public long[] lastEntries(GoalSelector.TrailType type, int count) {
		List<CellState> states = type.states();
		Ring a = rings[slotOf(states.getFirst())];
		Ring b = states.size() > 1 ? rings[slotOf(states.get(1))] : NO_RING;
		int i = a.size;
		int j = b.size;
		long[] out = new long[Math.max(0, Math.min(count, i + j))];
		for (int n = out.length - 1; n >= 0; n--) {
			if (j == 0 || i > 0 && a.arrival(i - 1) > b.arrival(j - 1)) {
				out[n] = a.get(--i);
			} else {
				out[n] = b.get(--j);
			}
		}
		return out;
	}

	/** Le voci nella coda di {@code state}. */
	public int size(CellState state) {
		return rings[slotOf(state)].size;
	}

	/** Le voci della trail {@code type}: la somma delle sue code. */
	public int size(GoalSelector.TrailType type) {
		int n = 0;
		for (CellState s : type.states()) {
			n += size(s);
		}
		return n;
	}

	/** Le voci nel registro, di tutti gli stati. */
	public int size() {
		return index.size();
	}

	/**
	 * La voce {@code i} della coda di {@code state} ({@code 0} = la più vecchia), impacchettata con {@link #pack}.
	 *
	 * @throws IndexOutOfBoundsException fuori da {@code 0..size(state) - 1}
	 */
	public long entry(CellState state, int i) {
		return rings[slotOf(state)].get(i);
	}

	/** Le aggiunte alla coda di {@code state} dalla creazione o dall'ultimo {@link #restore}. */
	public int totalAdded(CellState state) {
		return total[slotOf(state)];
	}

	/** Le aggiunte alla trail {@code type}: la somma dei contatori delle sue code. */
	public int totalAdded(GoalSelector.TrailType type) {
		int n = 0;
		for (CellState s : type.states()) {
			n += totalAdded(s);
		}
		return n;
	}

	/** Un numero che cambia a ogni modifica del registro. */
	public long changes() {
		return changes;
	}

	/** Le voci delle code con i loro numeri di arrivo. */
	public Snapshot snapshot() {
		long[][] entries = new long[rings.length][];
		long[][] arrivals = new long[rings.length][];
		for (int s = 0; s < rings.length; s++) {
			Ring r = rings[s];
			long[] a = new long[r.size];
			long[] n = new long[r.size];
			for (int i = 0; i < a.length; i++) {
				int k = r.at(i);
				a[i] = r.items[k];
				n[i] = r.arrivals[k];
			}
			entries[s] = a;
			arrivals[s] = n;
		}
		return new Snapshot(entries, arrivals);
	}

	/** Svuota il registro ({@code /teoemap wipe}); i contatori e i numeri di arrivo ripartono da zero. */
	public void clear() {
		for (Ring r : rings) {
			r.clear();
		}
		index.clear();
		Arrays.fill(total, 0);
		nextArrival = 0;
		changes++;
	}

	/**
	 * Il caricamento dal file: prima le voci del file ({@code fromFile}, come {@link #snapshot()}; di ogni stato solo le
	 * ultime {@link #capacity()}) con i loro numeri di arrivo, poi quelle arrivate nel frattempo, nel loro ordine e senza
	 * duplicati: i loro numeri si spostano tutti dopo il massimo letto, così l'ordine tra le code resta. I contatori totali
	 * ripartono dal numero di voci entrate; il numero di arrivo continua dopo l'ultimo assegnato.
	 */
	public void restore(Snapshot fromFile) {
		Snapshot meanwhile = snapshot();
		for (Ring r : rings) {
			r.clear();
		}
		index.clear();
		Arrays.fill(total, 0);
		long base = 0;
		for (int s = 0; s < rings.length; s++) {
			long[] a = fromFile.entries[s];
			long[] n = fromFile.arrivals[s];
			for (int i = Math.max(0, a.length - capacity); i < a.length; i++) {
				add(s, a[i], n[i]);
			}
			if (a.length > 0) {
				base = Math.max(base, n[a.length - 1] + 1);
			}
		}
		for (int s = 0; s < rings.length; s++) {
			long[] a = meanwhile.entries[s];
			long[] n = meanwhile.arrivals[s];
			for (int i = 0; i < a.length; i++) {
				add(s, a[i], base + n[i]);
			}
		}
		nextArrival += base;
		changes++;
	}

	/**
	 * La fotografia delle code, per stato nell'ordine di {@link #STATES}, dalla voce più vecchia alla più nuova.
	 *
	 * @param entries  le voci, impacchettate con {@link #pack}
	 * @param arrivals i numeri di arrivo delle voci, stessa forma; dentro una coda crescenti
	 */
	public record Snapshot(long[][] entries, long[][] arrivals) {
		/** @throws IllegalArgumentException se non c'è una lista per stato o le due forme sono diverse */
		public Snapshot {
			if (entries.length != STATES.size() || arrivals.length != STATES.size()) {
				throw new IllegalArgumentException("servono " + STATES.size() + " liste, non " + entries.length);
			}
			for (int s = 0; s < entries.length; s++) {
				if (entries[s].length != arrivals[s].length) {
					throw new IllegalArgumentException("voci e numeri di arrivo diversi: " + STATES.get(s));
				}
			}
		}

		/**
		 * Le code senza numeri di arrivo (un file versione 1, {@link TrailLogFile}): i numeri si assegnano nell'ordine di
		 * {@code entries}, una coda dopo l'altra. Tra due code l'ordine è quindi approssimato, finché quelle voci restano
		 * nel registro.
		 */
		public static Snapshot inOrder(long[][] entries) {
			long[][] arrivals = new long[entries.length][];
			long next = 0;
			for (int s = 0; s < entries.length; s++) {
				arrivals[s] = new long[entries[s].length];
				for (int i = 0; i < arrivals[s].length; i++) {
					arrivals[s][i] = next++;
				}
			}
			return new Snapshot(entries, arrivals);
		}
	}

	/**
	 * Coda circolare di posizioni ({@code CircularQueue} del prototipo, senza oggetti), con la regione dell'indice di
	 * ogni voce ({@link ChunkStateIndex#put}) e il suo numero di arrivo.
	 */
	private static final class Ring {
		private final long[] items;
		private final int[] regions;
		private final long[] arrivals;
		private int front;
		private int size;

		Ring(int capacity) {
			items = new long[capacity];
			regions = new int[capacity];
			arrivals = new long[capacity];
		}

		long oldest() {
			return items[front];
		}

		/** Aggiunge in fondo; piena, toglie prima la più vecchia. */
		void push(long pos, long arrival, int region) {
			if (size == items.length) {
				front = front + 1 == items.length ? 0 : front + 1;
				size--;
			}
			int rear = front + size;
			int k = rear >= items.length ? rear - items.length : rear;
			items[k] = pos;
			regions[k] = region;
			arrivals[k] = arrival;
			size++;
		}

		long get(int i) {
			return items[at(i)];
		}

		long arrival(int i) {
			return arrivals[at(i)];
		}

		/** Le voci con numero di arrivo sotto {@code arrival}, sapendo che sono almeno {@code from}. */
		int countBefore(long arrival, int from) {
			int lo = from;
			int hi = size;
			while (lo < hi) {
				int mid = (lo + hi) >>> 1;
				if (arrival(mid) < arrival) {
					lo = mid + 1;
				} else {
					hi = mid;
				}
			}
			return lo;
		}

		/**
		 * Gli indici delle voci accese in {@code mask} ({@link ChunkStateIndex#frontier}), in ordine crescente. Le voci di
		 * una regione senza bit accesi, quasi tutte, si scartano senza guardare la posizione (GUIDE §18).
		 */
		int[] entriesIn(int[] mask) {
			boolean[] lit = new boolean[mask.length / ChunkStateIndex.SIDE];
			for (int m = 0; m < mask.length; m++) {
				if (mask[m] != 0) {
					lit[m / ChunkStateIndex.SIDE] = true;
				}
			}
			int[] out = new int[16];
			int n = 0;
			for (int i = 0; i < size; i++) {
				int k = at(i);
				int region = regions[k];
				if (lit[region] && ChunkStateIndex.inMask(mask, region, unpackX(items[k]), unpackZ(items[k]))) {
					if (n == out.length) {
						out = Arrays.copyOf(out, n * 2);
					}
					out[n++] = i;
				}
			}
			return Arrays.copyOf(out, n);
		}

		/** La posizione nell'array della voce {@code i}. */
		int at(int i) {
			Objects.checkIndex(i, size);
			int k = front + i;
			return k >= items.length ? k - items.length : k;
		}

		void clear() {
			front = 0;
			size = 0;
		}
	}
}
