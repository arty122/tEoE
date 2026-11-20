package com.teoe.map.nav.plan;

import java.util.Arrays;
import java.util.SplittableRandom;

/**
 * L'ordine dei goal di {@link TrailLinePlanner} (WP-30), in Java puro: un percorso aperto il più corto possibile dalla
 * partenza all'ultimo goal, con le coppie inseparabili. Un <i>tratto</i> è una coppia (due goal sulla stessa linea,
 * percorribile nei due versi) o un goal singolo; il costo è la somma delle distanze euclidee tra goal consecutivi più
 * quella dalla partenza al primo. La lunghezza interna delle coppie è fissa: si minimizzano i trasferimenti.
 * <ol>
 * <li><b>Costruzione:</b> due candidati, si tiene il più corto (a parità il nearest-neighbour): l'ordine
 * nearest-neighbour di {@link TrailLinePlanner} (ricevuto già fatto) e la <b>serpentina per linee</b> (linee in ordine
 * di Z, ognuna percorsa tutta nel verso alternato; delle quattro varianti, dall'alto o dal basso e con il primo verso
 * verso destra o verso sinistra, la più corta).</li>
 * <li><b>Miglioramento locale</b> (fino a {@value #MAX_IMPROVE_STRETCHES} tratti): tre mosse, guidate da liste dei
 * {@value #NEIGHBOURS} goal più vicini a ogni goal (di altri tratti):
 * <ul>
 * <li><b>2-opt con inversione del verso:</b> invertire i tratti {@code i..j} capovolge l'ordine e il verso di ognuno e
 * cambia solo i due trasferimenti agli estremi; si prova quando il nuovo trasferimento da un estremo di un tratto
 * va verso uno dei suoi vicini ed è più corto di quello attuale;</li>
 * <li><b>inversione di una coppia</b> (il 2-opt con {@code i == j});</li>
 * <li><b>Or-opt:</b> spostare una catena di 1..{@value #MAX_CHAIN} tratti consecutivi accanto a un vicino di uno dei
 * suoi estremi, nei due versi (è la mossa che rimette al suo posto il tratto lasciato indietro).</li>
 * </ul>
 * I tratti da esaminare stanno in una coda (all'inizio tutti, nell'ordine del percorso): un tratto senza mosse utili
 * esce dalla coda e ci rientra solo quando una mossa cambia un trasferimento accanto a lui (<i>don't-look bits</i>). Per
 * ogni tratto si applica la mossa migliore, se accorcia il percorso di più di {@value #EPS} blocchi. Limite:
 * {@value #MAX_PASSES} esami per tratto in media.</li>
 * <li><b>Ricerca locale iterata:</b> la ricerca locale si ferma in un minimo locale; {@value #KICKS_PER_STRETCH}
 * volte per tratto (al più {@value #MAX_KICKS}) si scambiano due blocchi consecutivi di tratti presi a caso, si
 * ripete la ricerca locale attorno e si tiene il risultato solo se è più corto, altrimenti si annulla tutto. Seme
 * fisso e nessun limite di tempo: il risultato dipende solo dall'ingresso. Sulle trail delle immagini di prova porta il
 * taglio dei trasferimenti dal 15% circa della sola ricerca locale al 25% circa (TRAIL_PLANNER §4.3).</li>
 * <li><b>Garanzia:</b> se per arrotondamento il risultato fosse più lungo del nearest-neighbour, si torna a quello.</li>
 * </ol>
 * Oltre {@value #MAX_IMPROVE_STRETCHES} tratti (solo nei bench: in coda entrano al più 20.000 goal) si fa solo la
 * costruzione. Non si chiama dal main thread.
 */
final class TrailLineTour {
	/** I goal più vicini guardati da ogni goal nelle mosse. */
	static final int NEIGHBOURS = 8;
	/** La catena più lunga spostata dall'Or-opt. */
	static final int MAX_CHAIN = 3;
	/** Esami per tratto in media, al massimo. */
	static final int MAX_PASSES = 50;
	/** Oltre questo numero di tratti niente miglioramento, solo la costruzione. */
	static final int MAX_IMPROVE_STRETCHES = 200_000;
	/** Il guadagno minimo (blocchi) di una mossa, contro gli arrotondamenti. */
	static final double EPS = 1e-7;
	/** Perturbazioni della ricerca locale iterata per tratto... */
	static final int KICKS_PER_STRETCH = 20;
	/** ...ma al più queste. */
	static final int MAX_KICKS = 10_000;
	/** Il blocco più lungo scambiato da una perturbazione. */
	static final int KICK_SEGMENT = 30;
	/** Esami per tratto spostato nella ricerca locale dopo una perturbazione. */
	static final int KICK_BUDGET = 16;
	/** Il seme fisso delle perturbazioni. */
	private static final long SEED = 0x5EED_30L;
	/** Il goal fittizio della partenza. */
	private static final int START = -1;

	/** L'esito: l'ordine dei goal e le lunghezze (dalla partenza, in blocchi). */
	record Result(int[] order, double length, double baselineLength) {
	}

	// i goal, per linea e per X crescente
	private final int[] x;
	private final int[] z;
	private final int[] lineStart;
	private final int lines;
	private final double sx;
	private final double sz;
	// i tratti: goal sinistro e destro (uguali per un singolo); il tratto di ogni goal
	private final int n;
	private final int[] left;
	private final int[] right;
	private final int[] stretchOf;
	// il percorso: tratto in ogni posizione, posizione e verso (1 = da destra a sinistra) di ogni tratto
	private int[] seq;
	private int[] pos;
	private byte[] rev;
	// le liste dei vicini: per il goal g, nb[g·K .. g·K + K − 1] (−1 = nessuno) e le distanze
	private int[] nb;
	private double[] nd;
	// la coda dei tratti da esaminare
	private int[] queue;
	private boolean[] queued;
	private int head;
	private int size;
	// la mossa migliore dell'esame in corso
	private double bestDelta;
	private int moveKind;
	private int moveA;
	private int moveB;
	private int moveC;
	private boolean moveRev;

	private static final int NONE = 0;
	private static final int REVERSE = 1;
	private static final int OR_OPT = 2;
	private static final int SWAP = 3;
	// il registro delle mosse che annullano una perturbazione: tipo, tre parametri, verso
	private static final int UNDO_STRIDE = 5;
	private int[] undo = new int[64 * UNDO_STRIDE];
	private int undoSize;
	private boolean recording;
	/** La variazione di lunghezza dall'inizio della perturbazione in corso. */
	private double gain;

	/**
	 * @param x         la X di ogni goal
	 * @param z         la Z di ogni goal
	 * @param lineStart i goal della linea {@code k} sono {@code lineStart[k] .. lineStart[k + 1] − 1}, per X crescente
	 * @param lines     le linee con goal
	 * @param pair      per ogni goal {@code true} se è il primo estremo di una coppia (l'altro è il successivo)
	 * @param sx        la X della partenza
	 * @param sz        la Z della partenza
	 */
	TrailLineTour(int[] x, int[] z, int[] lineStart, int lines, boolean[] pair, double sx, double sz) {
		this.x = x;
		this.z = z;
		this.lineStart = lineStart;
		this.lines = lines;
		this.sx = sx;
		this.sz = sz;
		int goals = x.length;
		stretchOf = new int[goals];
		int count = 0;
		for (int i = 0; i < goals; i++) {
			count++;
			if (pair[i]) {
				i++;
			}
		}
		n = count;
		left = new int[n];
		right = new int[n];
		for (int i = 0, t = 0; i < goals; i++, t++) {
			left[t] = i;
			stretchOf[i] = t;
			if (pair[i]) {
				i++;
				stretchOf[i] = t;
			}
			right[t] = i;
		}
	}

	/**
	 * L'ordine più corto trovato a partire dal nearest-neighbour {@code nearest} (indici dei goal, coppie consecutive).
	 */
	Result run(int[] nearest) {
		double baseline = length(nearest);
		int[] best = nearest;
		double bestLength = baseline;
		for (int v = 0; v < 4; v++) {
			int[] s = serpentine((v & 1) == 0, (v & 2) == 0);
			double l = length(s);
			if (l < bestLength) {
				best = s;
				bestLength = l;
			}
		}
		if (n > 1 && n <= MAX_IMPROVE_STRETCHES) {
			load(best);
			improve();
			int[] improved = goalOrder();
			double l = length(improved);
			if (l < bestLength) {
				best = improved;
				bestLength = l;
			}
		}
		return new Result(best, bestLength, baseline);
	}

	/** La lunghezza in blocchi dell'ordine {@code order}, dalla partenza. */
	double length(int[] order) {
		double sum = 0;
		int prev = START;
		for (int g : order) {
			sum += dist(prev, g);
			prev = g;
		}
		return sum;
	}

	/** La serpentina per linee: dalla prima linea ({@code top}) o dall'ultima, primo verso verso destra o no. */
	int[] serpentine(boolean top, boolean firstToRight) {
		int[] out = new int[x.length];
		int o = 0;
		boolean toRight = firstToRight;
		for (int kk = 0; kk < lines; kk++) {
			int k = top ? kk : lines - 1 - kk;
			int s = lineStart[k];
			int e = lineStart[k + 1];
			if (toRight) {
				for (int i = s; i < e; i++) {
					out[o++] = i;
				}
			} else {
				for (int i = e - 1; i >= s; i--) {
					out[o++] = i;
				}
			}
			toRight = !toRight;
		}
		return out;
	}

	// ------------------------------------------------------------------ percorso

	private void load(int[] order) {
		seq = new int[n];
		pos = new int[n];
		rev = new byte[n];
		int p = 0;
		for (int i = 0; i < order.length; i++) {
			int g = order[i];
			int t = stretchOf[g];
			seq[p] = t;
			pos[t] = p++;
			if (left[t] != right[t]) {
				rev[t] = (byte) (g == left[t] ? 0 : 1);
				i++; // l'altro estremo
			}
		}
	}

	private int[] goalOrder() {
		int[] out = new int[x.length];
		int o = 0;
		for (int p = 0; p < n; p++) {
			int t = seq[p];
			out[o++] = in(t);
			if (left[t] != right[t]) {
				out[o++] = out(t);
			}
		}
		return out;
	}

	/** Il goal da cui si entra nel tratto {@code t}. */
	private int in(int t) {
		return rev[t] == 0 ? left[t] : right[t];
	}

	/** Il goal da cui si esce dal tratto {@code t}. */
	private int out(int t) {
		return rev[t] == 0 ? right[t] : left[t];
	}

	/** Il goal da cui si esce dal tratto in posizione {@code p}; la partenza per {@code p == −1}. */
	private int outAt(int p) {
		return p < 0 ? START : out(seq[p]);
	}

	private double dist(int a, int b) {
		double ax = a < 0 ? sx : x[a];
		double az = a < 0 ? sz : z[a];
		double bx = b < 0 ? sx : x[b];
		double bz = b < 0 ? sz : z[b];
		double dx = bx - ax;
		double dz = bz - az;
		return Math.sqrt(dx * dx + dz * dz);
	}

	// ------------------------------------------------------------------ vicini

	/**
	 * Per ogni goal i {@value #NEIGHBOURS} goal più vicini di altri tratti (a parità l'indice minore), con la stessa
	 * ricerca per linee di {@link TrailLinePlanner}: linee in ordine di distanza in Z, su ognuna verso destra e verso
	 * sinistra dalla X del goal, finché la distanza supera la peggiore delle liste piene.
	 */
	private void neighbours() {
		int goals = x.length;
		int k = NEIGHBOURS;
		nb = new int[goals * k];
		nd = new double[goals * k];
		Arrays.fill(nb, -1);
		long[] bd = new long[k];
		int[] bg = new int[k];
		int[] lineOf = new int[goals];
		for (int l = 0; l < lines; l++) {
			Arrays.fill(lineOf, lineStart[l], lineStart[l + 1], l);
		}
		for (int g = 0; g < goals; g++) {
			int cnt = 0;
			int up = lineOf[g];
			int down = up + 1;
			while (true) {
				long dUp = up >= 0 ? (long) z[g] - z[lineStart[up]] : Long.MAX_VALUE;
				long dDown = down < lines ? (long) z[lineStart[down]] - z[g] : Long.MAX_VALUE;
				long dz = Math.min(dUp, dDown);
				if (dz == Long.MAX_VALUE || cnt == k && dz * dz > bd[k - 1]) {
					break;
				}
				int line;
				if (dUp <= dDown) {
					line = up--;
				} else {
					line = down++;
				}
				long dz2 = dz * dz;
				int s = lineStart[line];
				int e = lineStart[line + 1];
				int p = lowerBound(x, s, e, x[g]);
				for (int i = p; i < e; i++) {
					long dx = (long) x[i] - x[g];
					long d = dx * dx + dz2;
					if (cnt == k && d > bd[k - 1]) {
						break;
					}
					if (stretchOf[i] != stretchOf[g]) {
						cnt = insert(bd, bg, cnt, d, i);
					}
				}
				for (int i = p - 1; i >= s; i--) {
					long dx = (long) x[g] - x[i];
					long d = dx * dx + dz2;
					if (cnt == k && d > bd[k - 1]) {
						break;
					}
					if (stretchOf[i] != stretchOf[g]) {
						cnt = insert(bd, bg, cnt, d, i);
					}
				}
			}
			for (int j = 0; j < cnt; j++) {
				nb[g * k + j] = bg[j];
				nd[g * k + j] = Math.sqrt((double) bd[j]);
			}
		}
	}

	/** Inserisce {@code (d, g)} nella lista ordinata per distanza e indice; torna la nuova lunghezza. */
	private static int insert(long[] bd, int[] bg, int cnt, long d, int g) {
		int k = bd.length;
		int i = cnt;
		while (i > 0 && (bd[i - 1] > d || bd[i - 1] == d && bg[i - 1] > g)) {
			i--;
		}
		if (i >= k) {
			return cnt;
		}
		int last = Math.min(cnt, k - 1);
		System.arraycopy(bd, i, bd, i + 1, last - i);
		System.arraycopy(bg, i, bg, i + 1, last - i);
		bd[i] = d;
		bg[i] = g;
		return Math.min(cnt + 1, k);
	}

	// ------------------------------------------------------------------ miglioramento

	private void improve() {
		neighbours();
		queue = new int[n];
		queued = new boolean[n];
		head = 0;
		size = 0;
		for (int p = 0; p < n; p++) {
			push(seq[p]);
		}
		localSearch((long) MAX_PASSES * n);
		clearQueue();
		if (n >= 3) {
			perturb((int) Math.min(MAX_KICKS, (long) KICKS_PER_STRETCH * n));
		}
	}

	/** Esamina i tratti della coda finché si svuota, al più {@code budget} esami. */
	private void localSearch(long budget) {
		while (size > 0 && budget-- > 0) {
			int t = queue[head];
			head = head + 1 == n ? 0 : head + 1;
			size--;
			queued[t] = false;
			examine(t);
		}
	}

	private void clearQueue() {
		while (size > 0) {
			queued[queue[head]] = false;
			head = head + 1 == n ? 0 : head + 1;
			size--;
		}
	}

	/**
	 * La ricerca locale iterata: {@code kicks} volte si scambiano due blocchi consecutivi di 1..{@value #KICK_SEGMENT}
	 * tratti scelti a caso ({@code A B C D → A C B D}, la "double bridge" di un percorso aperto), si riparte con la
	 * ricerca locale dai tratti ai bordi (al più {@value #KICK_BUDGET} esami per tratto spostato) e si tiene il
	 * risultato solo se il percorso è più corto di prima; altrimenti si annullano lo scambio e le mosse, in ordine
	 * inverso. Il generatore ha un seme fisso: il risultato è deterministico.
	 */
	private void perturb(int kicks) {
		SplittableRandom rnd = new SplittableRandom(SEED);
		int maxSeg = Math.max(1, Math.min(KICK_SEGMENT, n / 2));
		for (int it = 0; it < kicks; it++) {
			int l1 = 1 + rnd.nextInt(maxSeg);
			int l2 = 1 + rnd.nextInt(maxSeg);
			if (l1 + l2 > n) {
				continue;
			}
			int i = rnd.nextInt(n - l1 - l2 + 1);
			undoSize = 0;
			recording = true;
			gain = swapDelta(i, l1, l2);
			swapBlocks(i, l1, l2);
			record(SWAP, i, l2, l1, false);
			pushAt(i - 1);
			pushAt(i);
			pushAt(i + l2 - 1);
			pushAt(i + l2);
			pushAt(i + l1 + l2 - 1);
			pushAt(i + l1 + l2);
			localSearch((long) KICK_BUDGET * (l1 + l2));
			clearQueue();
			recording = false;
			if (gain >= -EPS) {
				for (int k = undoSize - UNDO_STRIDE; k >= 0; k -= UNDO_STRIDE) {
					switch (undo[k]) {
						case REVERSE -> reverse(undo[k + 1], undo[k + 2]);
						case OR_OPT -> moveChain(undo[k + 1], undo[k + 2], undo[k + 3], undo[k + 4] == 1);
						default -> swapBlocks(undo[k + 1], undo[k + 2], undo[k + 3]);
					}
				}
				clearQueue();
			}
		}
	}

	/** Durante una perturbazione registra la mossa che annulla quella appena fatta. */
	private void record(int kind, int a, int b, int c, boolean reversed) {
		if (!recording) {
			return;
		}
		if (undoSize + UNDO_STRIDE > undo.length) {
			undo = Arrays.copyOf(undo, undo.length * 2);
		}
		undo[undoSize++] = kind;
		undo[undoSize++] = a;
		undo[undoSize++] = b;
		undo[undoSize++] = c;
		undo[undoSize++] = reversed ? 1 : 0;
	}

	/** La variazione di lunghezza scambiando i blocchi {@code i .. i+l1−1} e {@code i+l1 .. i+l1+l2−1}. */
	private double swapDelta(int i, int l1, int l2) {
		int a = outAt(i - 1);
		int b0 = in(seq[i]);
		int b1 = out(seq[i + l1 - 1]);
		int c0 = in(seq[i + l1]);
		int c1 = out(seq[i + l1 + l2 - 1]);
		double delta = dist(a, c0) + dist(c1, b0) - dist(a, b0) - dist(b1, c0);
		if (i + l1 + l2 < n) {
			int d = in(seq[i + l1 + l2]);
			delta += dist(b1, d) - dist(c1, d);
		}
		return delta;
	}

	/** Scambia i blocchi {@code i .. i+l1−1} e {@code i+l1 .. i+l1+l2−1}, senza cambiare i versi. */
	private void swapBlocks(int i, int l1, int l2) {
		int[] b = Arrays.copyOfRange(seq, i, i + l1);
		System.arraycopy(seq, i + l1, seq, i, l2);
		System.arraycopy(b, 0, seq, i + l2, l1);
		for (int p = i; p < i + l1 + l2; p++) {
			pos[seq[p]] = p;
		}
	}

	private void push(int t) {
		if (!queued[t]) {
			queued[t] = true;
			int tail = head + size;
			queue[tail >= n ? tail - n : tail] = t;
			size++;
		}
	}

	private void pushAt(int p) {
		if (p >= 0 && p < n) {
			push(seq[p]);
		}
	}

	/** Cerca la mossa migliore che coinvolge il tratto {@code t} e, se accorcia il percorso, la applica. */
	private void examine(int t) {
		bestDelta = -EPS;
		moveKind = NONE;
		int p = pos[t];
		if (left[t] != right[t]) {
			considerReverse(p, p);
		}
		twoOptAfter(p);
		twoOptBefore(p);
		for (int len = 1; len <= MAX_CHAIN && p + len <= n; len++) {
			orOpt(p, p + len - 1);
		}
		switch (moveKind) {
			case REVERSE -> {
				reverse(moveA, moveB);
				record(REVERSE, moveA, moveB, 0, false);
				gain += bestDelta;
				pushAt(moveA - 1);
				pushAt(moveA);
				pushAt(moveB);
				pushAt(moveB + 1);
			}
			case OR_OPT -> {
				int len = moveB - moveA + 1;
				moveChain(moveA, moveB, moveC, moveRev);
				gain += bestDelta;
				// la mossa inversa riporta la catena tra le posizioni di prima
				if (moveC > moveB) {
					record(OR_OPT, moveC - len, moveC - 1, moveA, moveRev);
				} else {
					record(OR_OPT, moveC, moveC + len - 1, moveB + 1, moveRev);
				}
			}
			default -> {
				return;
			}
		}
		push(t);
	}

	/** Il guadagno di invertire le posizioni {@code i..j}. */
	private void considerReverse(int i, int j) {
		int a = outAt(i - 1);
		int b = in(seq[i]);
		int c = out(seq[j]);
		double delta = dist(a, c) - dist(a, b);
		if (j + 1 < n) {
			int d = in(seq[j + 1]);
			delta += dist(b, d) - dist(c, d);
		}
		if (delta < bestDelta) {
			bestDelta = delta;
			moveKind = REVERSE;
			moveA = i;
			moveB = j;
		}
	}

	/**
	 * 2-opt dall'uscita del tratto in posizione {@code p}: nuovo trasferimento verso l'uscita di un tratto in posizione
	 * {@code j > p}, invertendo {@code p + 1 .. j}.
	 */
	private void twoOptAfter(int p) {
		if (p + 1 >= n) {
			return;
		}
		int a = out(seq[p]);
		double d1 = dist(a, in(seq[p + 1]));
		for (int k = a * NEIGHBOURS, e = k + NEIGHBOURS; k < e && nb[k] >= 0 && nd[k] < d1; k++) {
			int c = nb[k];
			int tc = stretchOf[c];
			int j = pos[tc];
			if (j > p && c == out(tc)) {
				considerReverse(p + 1, j);
			}
		}
	}

	/**
	 * 2-opt dall'ingresso del tratto in posizione {@code p}: nuovo trasferimento verso l'ingresso di un tratto in
	 * posizione {@code q < p}, invertendo {@code q .. p − 1}.
	 */
	private void twoOptBefore(int p) {
		if (p == 0) {
			return;
		}
		int b = in(seq[p]);
		double d1 = dist(outAt(p - 1), b);
		for (int k = b * NEIGHBOURS, e = k + NEIGHBOURS; k < e && nb[k] >= 0 && nd[k] < d1; k++) {
			int c = nb[k];
			int tc = stretchOf[c];
			int q = pos[tc];
			if (q < p && c == in(tc)) {
				considerReverse(q, p - 1);
			}
		}
	}

	/** Or-opt della catena {@code i..j}: inserita accanto a un vicino di uno dei suoi estremi, nei due versi. */
	private void orOpt(int i, int j) {
		int first = in(seq[i]);
		int last = out(seq[j]);
		int before = outAt(i - 1);
		double gain = dist(before, first);
		if (j + 1 < n) {
			int after = in(seq[j + 1]);
			gain += dist(last, after) - dist(before, after);
		}
		if (gain <= EPS) {
			return;
		}
		for (int end = 0; end < 2; end++) {
			int e = end == 0 ? first : last;
			for (int k = e * NEIGHBOURS, ke = k + NEIGHBOURS; k < ke && nb[k] >= 0 && nd[k] < gain; k++) {
				int c = nb[k];
				int tc = stretchOf[c];
				int q = pos[tc];
				if (q >= i && q <= j) {
					continue;
				}
				if (c == out(tc)) {
					// dopo il tratto q: c → e; con e = first nel verso attuale, con e = last al contrario
					considerInsert(i, j, q + 1, end == 1, gain);
				}
				if (c == in(tc)) {
					// prima del tratto q: e → c; con e = last nel verso attuale, con e = first al contrario
					considerInsert(i, j, q, end == 0, gain);
				}
			}
		}
	}

	/** Il guadagno di spostare la catena {@code i..j} tra le posizioni {@code at − 1} e {@code at}. */
	private void considerInsert(int i, int j, int at, boolean reversed, double gain) {
		if (at == i || at == j + 1) {
			return;
		}
		int a = outAt(at - 1);
		int first = reversed ? out(seq[j]) : in(seq[i]);
		int last = reversed ? in(seq[i]) : out(seq[j]);
		double cost = dist(a, first);
		if (at < n) {
			int b = in(seq[at]);
			cost += dist(last, b) - dist(a, b);
		}
		double delta = cost - gain;
		if (delta < bestDelta) {
			bestDelta = delta;
			moveKind = OR_OPT;
			moveA = i;
			moveB = j;
			moveC = at;
			moveRev = reversed;
		}
	}

	private void reverse(int i, int j) {
		for (int a = i, b = j; a <= b; a++, b--) {
			int ta = seq[a];
			int tb = seq[b];
			seq[a] = tb;
			seq[b] = ta;
			pos[tb] = a;
			pos[ta] = b;
			rev[ta] ^= 1;
			if (a != b) {
				rev[tb] ^= 1;
			}
		}
	}

	/** Sposta la catena {@code i..j} tra le posizioni {@code at − 1} e {@code at} (indici prima dello spostamento). */
	private void moveChain(int i, int j, int at, boolean reversed) {
		int len = j - i + 1;
		int[] chain = Arrays.copyOfRange(seq, i, j + 1);
		int start;
		if (at > j) {
			System.arraycopy(seq, j + 1, seq, i, at - j - 1);
			start = at - len;
			for (int p = i; p < start; p++) {
				pos[seq[p]] = p;
			}
			pushAt(i - 1);
			pushAt(i);
		} else {
			System.arraycopy(seq, at, seq, at + len, i - at);
			start = at;
			for (int p = at + len; p <= j; p++) {
				pos[seq[p]] = p;
			}
			pushAt(j);
			pushAt(j + 1);
		}
		for (int c = 0; c < len; c++) {
			int t = reversed ? chain[len - 1 - c] : chain[c];
			seq[start + c] = t;
			pos[t] = start + c;
			if (reversed) {
				rev[t] ^= 1;
			}
		}
		pushAt(start - 1);
		for (int p = start; p < start + len; p++) {
			pushAt(p);
		}
		pushAt(start + len);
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
