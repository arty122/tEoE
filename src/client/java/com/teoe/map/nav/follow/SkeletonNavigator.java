package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Il navigatore "Skeleton" (WP-89, GUIDE §16.7): segue la topologia della trail attorno al giocatore. Porting del
 * navigatore sperimentale del simulatore ({@code sim/exp/skeleton/SkeletonNavigator.java}) con
 * {@code centerGain=1.5;staleBlocks=60}: solo i rami attivi con questi parametri, con le stesse operazioni nello stesso
 * ordine (a parità di ingressi stessi goal, bit per bit; lo verificano gli episodi del simulatore). Dopo la verifica il
 * margine del goal è passato da 80 a 290 blocchi: con quello del simulatore ({@code goalMargin=80}) i goal sono quelli
 * del simulatore. Dal WP-90 margine ({@code goalMargin}) e tolleranza del re-steering ({@code turnTol}) si leggono dal
 * contesto a ogni uso ({@link NavContext#skeletonGoalMargin}, {@link NavContext#skeletonTurnTolerance}): un cambio vale
 * dal calcolo successivo, senza ricreare il navigatore. Il margine è un'opzione della config
 * ({@code navFollowSkeletonGoalMargin}, default 290); la tolleranza lo è stata fino al WP-106, da allora la mod passa
 * sempre {@link #NO_RESTEER} (re-steering spento), mentre il contesto tiene per difetto
 * {@link #DEFAULT_TURN_TOLERANCE}, il valore del simulatore.
 *
 * <p>A ogni analisi (ogni {@link #PERIOD} tick in {@link #isGoalReached}, e a ogni {@link #nextGoal}):
 * <ol>
 * <li>finestra quadrata di lato {@code 2·WIN+1} chunk attorno al giocatore: ogni cella è ignota, nota non trail o
 * trail;</li>
 * <li>componenti connesse (8 vicini) della trail; si parte dalla cella di trail più vicina al giocatore in una
 * componente di almeno {@link #MIN_COMP} celle;</li>
 * <li>trasformata di distanza (chamfer 3-4) dalle celle note non trail e Dijkstra nella componente con costo
 * {@code 1 + CENTER/(1+dt)}: il cammino preferisce il centro della trail;</li>
 * <li>uscite = celle della componente con un vicino cardinale mai visto, raggruppate in cluster (Chebyshev ≤
 * {@link #LINK});</li>
 * <li>direzione di un'uscita: {@link #RADIAL_MIX} · (giocatore → uscita) + il resto della direzione del cammino negli
 * ultimi {@link #BACK_STEPS} passi; peso: buona continuazione {@code exp(KAPPA·(cos φ − 1))} rispetto al verso di lungo
 * periodo per la freschezza {@code exp(−stale/STALE_BLOCKS)} (blocchi volati da quando la cella è arrivata nel
 * registro);</li>
 * <li>direzione voluta: moda dell'istogramma angolare delle uscite ({@link #histogram}), poi la centratura laterale
 * ({@link #CENTER_GAIN}) sul baricentro della componente dentro la vista.</li>
 * </ol>
 * Il goal sta a {@code minGoal(margine)} blocchi dal giocatore lungo la direzione voluta (senza, lungo il verso di
 * lungo periodo): sempre oltre la vista e il raggio del runner. Si rinnova quando la direzione voluta si scosta di più
 * della tolleranza da quella del goal (re-steering) o quando il giocatore gli arriva a meno di
 * {@code minGoal(REFRESH)}: mai entro il raggio del runner. {@link #nextGoal} non restituisce mai {@code null}: con
 * Skeleton non c'è la fine della trail.
 *
 * <p>Differenze dal simulatore (S2 del WP-89): un goal non del navigatore (punto cliccato, goal adottato, navigatore
 * cambiato dall'opzione) finisce con {@link NavContext#arrived}, come Frontier, e non subito; la vista è
 * {@link NavContext#viewRadius} ({@code ≤ 0} = 12) e nella centratura si limita a {@link #WIN}; niente allocazioni
 * nell'analisi (verso, istogramma e stato in campi; lo stato si compone in {@link #status}). Nel Dijkstra il costo di
 * una cella si calcola una volta per analisi e una cella uscita dallo heap con la distanza della sua ultima espansione
 * non si riespande: stessi risultati, ~20% di tempo in meno.
 *
 * <p>Deterministico: nessun numero casuale, iterazioni in ordine di griglia. Solo main thread.
 */
public final class SkeletonNavigator implements TrailNavigator {
	/** Mezzo lato della finestra, in chunk ({@code win}). */
	private static final int WIN = 40;
	/** Tick tra due analisi in {@link #isGoalReached} ({@code period}). */
	private static final int PERIOD = 10;
	/** Blocchi oltre la distanza minima sotto cui il goal si rinnova ({@code refresh}). */
	private static final double REFRESH = 30;
	/** Buona continuazione rispetto al verso di lungo periodo ({@code kappa}). */
	private static final double KAPPA = 6;
	/** Buona continuazione dentro il cluster ({@code kappaIn}). */
	private static final double KAPPA_IN = 3;
	/** Blocchi di volo del verso di lungo periodo ({@code headBlocks}). */
	private static final double HEAD_BLOCKS = 2500;
	/** Blocchi di volo che dimezzano (per e) il peso di un'uscita già vista ({@code staleBlocks}). */
	private static final double STALE_BLOCKS = 60;
	/** Peso del centro della trail nel costo del cammino ({@code center}). */
	private static final double CENTER = 2;
	/** Bonus del cluster e del settore vicini alla scelta di prima ({@code hyst}). */
	private static final double HYST = 1.5;
	/** Celle minime della componente di partenza ({@code minComp}). */
	private static final int MIN_COMP = 10;
	/** Passi del cammino per la direzione di un'uscita ({@code backSteps}). */
	private static final int BACK_STEPS = 6;
	/** Peso della direzione giocatore → uscita ({@code radialMix}). */
	private static final double RADIAL_MIX = 0.5;
	/** Esponente del conteggio di un settore ({@code countExp}). */
	private static final double COUNT_EXP = 0.5;
	/** Gradi entro cui un settore è vicino alla direzione di prima ({@code hystAng}). */
	private static final double HYST_ANG = 20;
	/** Mezza apertura in gradi delle uscite mediate attorno al settore migliore ({@code histHalf}). */
	private static final double HIST_HALF = 30;
	/** Guadagno della centratura laterale ({@code centerGain}). */
	private static final double CENTER_GAIN = 1.5;
	/** Blocchi entro cui stanno tutte le posizioni del giocatore fermo ({@code stuckBlocks}). */
	private static final double STUCK_BLOCKS = 40;
	/** Tick della direzione ruotata dello sblocco ({@code stuckHold}). */
	private static final int STUCK_HOLD = 250;
	/** Distanza di Chebyshev massima tra due uscite dello stesso cluster ({@code link}). */
	private static final int LINK = 3;
	/** Vista in chunk quando non è nota ({@code ExpUtil.viewRadius} del simulatore). */
	static final int DEFAULT_VIEW = 12;
	/** La tolleranza del re-steering del simulatore ({@code turnTol=10}): il default di {@link NavContext} (WP-90). */
	public static final int DEFAULT_TURN_TOLERANCE = 10;
	/** La tolleranza che usa la mod dal WP-106: 180° spegne il re-steering (il coseno non scende mai sotto −1). */
	public static final int NO_RESTEER = 180;
	/**
	 * Blocchi in più sulla distanza minima: il goal accodato è il centro del chunk e il runner misura dal centro del
	 * blocco.
	 */
	static final double QUANTIZE_SLACK = 13;

	private static final int BINS = 36;
	private static final int RING = 128;
	private static final double RING_STEP = 48;
	/** Blocchi tra due passi del contachilometri della freschezza (un giro stretto sul posto non conta). */
	private static final double ODO_STEP = 16;
	/** Posizioni ogni {@value #STUCK_EVERY} tick per riconoscere il giocatore fermo. */
	private static final int STUCK_N = 12;
	private static final int STUCK_EVERY = 25;
	private static final double[] STUCK_TURNS = {40, -40, 80, -80};
	/** Celle viste oltre cui si tolgono le più vecchie. */
	private static final int SEEN_MAX = 400_000;
	/** Cluster ricordati per lo stato: con 120 caratteri al più ne entrano 10. */
	private static final int CLUSTER_INFO = 10;

	// ---- Finestra (riusata) ----
	private final int side = 2 * WIN + 1;
	private final byte[] st;
	private final int[] comp;
	private final int[] compSize;
	private final float[] dt;
	private final float[] dist;
	/** Costo di una cella nel Dijkstra, calcolato una volta per analisi (stessa espressione: stessi float). */
	private final float[] cost;
	/** La distanza con cui una cella è stata espansa ({@code NaN}: mai); una seconda espansione uguale non cambia nulla. */
	private final float[] expanded;
	private final int[] par;
	private final int[] queue;
	private final int[] heap;
	private final int[] exitList;
	private final int[] cluster;
	private final float[] eVx, eVz, eFresh;
	private final double[] bins = new double[BINS];
	private int x0, z0;
	/** La vista dell'ultimo contesto, in chunk (mai ≤ 0). */
	private int viewRadius = DEFAULT_VIEW;

	// ---- Volo ----
	private final double[] stuckX = new double[STUCK_N];
	private final double[] stuckZ = new double[STUCK_N];
	private int stuckHead, stuckCount;
	private int stuckLevel;
	private long stuckUntil = Long.MIN_VALUE;
	private boolean stuckFresh;
	private final double[] ringX = new double[RING];
	private final double[] ringZ = new double[RING];
	private int ringHead, ringCount;
	private double flown;
	private double lastX, lastZ;
	private boolean started;
	private int lastTotal;
	/** Cella di trail → blocchi volati quando è arrivata nel registro. */
	private final Long2FloatOpenHashMap seen = new Long2FloatOpenHashMap();
	private double initHx, initHz;
	private boolean hasInit;
	/** Il verso di lungo periodo dell'ultimo {@link #heading}. */
	private double headX, headZ;
	/** L'esito dell'ultimo {@link #histogram}: direzione (non normalizzata), punteggio, bonus. */
	private double histX, histZ, histScore;
	private boolean histNear;

	// ---- Goal ----
	private GoalSelector.@Nullable Goal lastIssued;
	/** Il versore dell'ultimo goal emesso ({@link #goalDirection}). */
	private double issuedUx, issuedUz;
	private long lastAnalysisTick = Long.MIN_VALUE;
	private boolean hasWant;
	private double wantUx, wantUz;
	private boolean hasPrev;
	private double prevCx, prevCz;
	private boolean hasPrevU;
	private double prevUx, prevUz;

	// ---- Stato dell'ultima analisi (per status) ----
	private static final int S_NONE = 0, S_NO_TRAIL = 1, S_NO_EXIT = 2, S_NO_WEIGHT = 3, S_ZERO = 4, S_OK = 5;
	private int sKind = S_NONE;
	/** L'ultimo goal emesso è lungo il verso di lungo periodo (nessuna direzione voluta). */
	private boolean sHeading;
	private boolean sStuck, sBestHyst, sHist, sHistNear, sLatUsed;
	private int sClusters, sBestSize, sComp, sInfoCount;
	private double sFlown, sBestScore, sHeadDeg, sWantDeg, sHistScore, sLat;
	private final double[] sInfoDeg = new double[CLUSTER_INFO];
	private final double[] sInfoScore = new double[CLUSTER_INFO];
	private final int[] sInfoSize = new int[CLUSTER_INFO];

	public SkeletonNavigator() {
		int n = side * side;
		st = new byte[n];
		comp = new int[n];
		compSize = new int[n + 1];
		dt = new float[n];
		dist = new float[n];
		cost = new float[n];
		expanded = new float[n];
		par = new int[n];
		queue = new int[n];
		heap = new int[n * 8];
		exitList = new int[n];
		cluster = new int[n];
		eVx = new float[n];
		eVz = new float[n];
		eFresh = new float[n];
		seen.defaultReturnValue(Float.NaN);
	}

	@Override
	public String name() {
		return "Skeleton";
	}

	@Override
	public void reset() {
		ringHead = 0;
		ringCount = 0;
		flown = 0;
		started = false;
		seen.clear();
		hasInit = false;
		lastIssued = null;
		lastAnalysisTick = Long.MIN_VALUE;
		hasWant = false;
		hasPrev = false;
		hasPrevU = false;
		sKind = S_NONE;
		sHeading = false;
		stuckHead = 0;
		stuckCount = 0;
		stuckLevel = 0;
		stuckUntil = Long.MIN_VALUE;
		stuckFresh = false;
	}

	/** La vista del contesto in chunk: {@code ≤ 0} (non nota) vale {@value #DEFAULT_VIEW}. */
	static int view(NavContext ctx) {
		return ctx.viewRadius > 0 ? ctx.viewRadius : DEFAULT_VIEW;
	}

	/**
	 * Distanza minima di un goal dal giocatore, in blocchi: oltre il raggio del runner e oltre la vista, più
	 * {@code margin} e lo scarto della quantizzazione al chunk.
	 */
	static double minGoalBlocks(NavContext ctx, int viewRadius, double margin) {
		return Math.max(ctx.reachRadius, 16.0 * viewRadius) + margin + QUANTIZE_SLACK;
	}

	/** Centro del chunk in blocchi. */
	private static double center(int c) {
		return c * 16 + 8.5;
	}

	// ---- Volo e celle viste ----

	private void start(NavContext ctx) {
		started = true;
		lastX = ctx.playerX;
		lastZ = ctx.playerZ;
		long[] all = ctx.log.lastEntries(ctx.trailType, ctx.log.size(ctx.trailType));
		int n = all.length;
		// Le celle del warm-up: vista uniforme lungo ~5.000 blocchi prima dell'avvio, nell'ordine di arrivo.
		for (int i = 0; i < n; i++) {
			seen.put(all[i], (float) (-5000.0 * (n - 1 - i) / Math.max(1, n)));
		}
		lastTotal = ctx.log.totalAdded(ctx.trailType);
		if (n >= 64) {
			// Verso iniziale: centro degli arrivi più nuovi meno centro di arrivi più vecchi (la mezzaluna davanti alla
			// vista contro la scia dietro): robusto anche su trail più larghe della vista, dove l'ordine di arrivo è
			// trasversale.
			int r = Math.max(8, Math.min(256, n / 8));
			int o1 = n - Math.min(n, 3000);
			int o2 = n - Math.min(n, 1500);
			if (o2 - o1 < 8) {
				o1 = 0;
				o2 = Math.max(8, n / 4);
			}
			double ax = 0, az = 0, bx = 0, bz = 0;
			for (int i = o1; i < o2; i++) {
				ax += TrailChunkLog.unpackX(all[i]);
				az += TrailChunkLog.unpackZ(all[i]);
			}
			for (int i = n - r; i < n; i++) {
				bx += TrailChunkLog.unpackX(all[i]);
				bz += TrailChunkLog.unpackZ(all[i]);
			}
			double dx = bx / r - ax / (o2 - o1);
			double dz = bz / r - az / (o2 - o1);
			double l = Math.hypot(dx, dz);
			if (l > 1e-6) {
				initHx = dx / l;
				initHz = dz / l;
				hasInit = true;
			}
		}
		if (!hasInit) {
			double[] d = GoalSelector.computeDirection(ctx.log, ctx.trailType, ctx.directionWindow);
			if (d != null) {
				initHx = d[0];
				initHz = d[1];
				hasInit = true;
			}
		}
		pushRing(ctx.playerX, ctx.playerZ);
	}

	private void pushRing(double x, double z) {
		ringX[ringHead] = x;
		ringZ[ringHead] = z;
		ringHead = (ringHead + 1) % RING;
		ringCount = Math.min(RING, ringCount + 1);
	}

	@Override
	public void onTick(NavContext ctx) {
		viewRadius = view(ctx);
		if (!started) {
			start(ctx);
		}
		double step = Math.hypot(ctx.playerX - lastX, ctx.playerZ - lastZ);
		if (step >= ODO_STEP) {
			flown += step;
			lastX = ctx.playerX;
			lastZ = ctx.playerZ;
		}
		if (ctx.tick % STUCK_EVERY == 0) {
			stuckX[stuckHead] = ctx.playerX;
			stuckZ[stuckHead] = ctx.playerZ;
			stuckHead = (stuckHead + 1) % STUCK_N;
			stuckCount = Math.min(STUCK_N, stuckCount + 1);
			if (stuckCount == STUCK_N && ctx.tick >= stuckUntil) {
				boolean still = true;
				for (int k = 0; k < STUCK_N && still; k++) {
					still = Math.hypot(stuckX[k] - ctx.playerX, stuckZ[k] - ctx.playerZ) < STUCK_BLOCKS;
				}
				if (still) {
					stuckUntil = ctx.tick + STUCK_HOLD;
					stuckLevel++;
					stuckFresh = true;
					stuckCount = 0;
				}
			}
		}
		int last = (ringHead + RING - 1) % RING;
		double dx = ctx.playerX - ringX[last];
		double dz = ctx.playerZ - ringZ[last];
		if (dx * dx + dz * dz >= RING_STEP * RING_STEP) {
			pushRing(ctx.playerX, ctx.playerZ);
		}
		int total = ctx.log.totalAdded(ctx.trailType);
		int added = total - lastTotal;
		lastTotal = total;
		if (added > 0) {
			long[] fresh = ctx.log.lastEntries(ctx.trailType, added);
			float f = (float) flown;
			for (long pos : fresh) {
				seen.put(pos, f);
			}
		}
		if (seen.size() > SEEN_MAX) {
			prune();
		}
	}

	/** Toglie le celle viste più di 20.000 blocchi fa. */
	private void prune() {
		float limit = (float) (flown - 20_000);
		seen.long2FloatEntrySet().removeIf(e -> e.getFloatValue() < limit);
	}

	/**
	 * Verso di lungo periodo ({@link #headX}, {@link #headZ}): spostamento del giocatore negli ultimi
	 * {@link #HEAD_BLOCKS} blocchi di volo, mescolato con il verso iniziale finché l'anello non li copre.
	 */
	private void heading(NavContext ctx) {
		int want = Math.max(1, (int) Math.round(HEAD_BLOCKS / RING_STEP));
		int back = Math.min(ringCount, want);
		int i = (ringHead + RING - back) % RING;
		double dx = ctx.playerX - ringX[i];
		double dz = ctx.playerZ - ringZ[i];
		double l = Math.hypot(dx, dz);
		double t = hasInit ? Math.min(1, (double) back / want) : 1;
		double hx = (l > 1e-6 ? dx / l : 0) * t + (hasInit ? initHx * (1 - t) : 0);
		double hz = (l > 1e-6 ? dz / l : 0) * t + (hasInit ? initHz * (1 - t) : 0);
		double hl = Math.hypot(hx, hz);
		if (hl < 1e-6) {
			headX = hasInit ? initHx : 1;
			headZ = hasInit ? initHz : 0;
			return;
		}
		headX = hx / hl;
		headZ = hz / hl;
	}

	// ---- Contratto del navigatore ----

	@Override
	public boolean isGoalReached(NavContext ctx, GoalSelector.Goal current) {
		viewRadius = view(ctx);
		if (isForeign(current)) {
			return ctx.arrived(current.chunkX(), current.chunkZ());
		}
		if (stuckFresh) {
			stuckFresh = false;
			lastAnalysisTick = Long.MIN_VALUE;
			return true;
		}
		double gx = center(current.chunkX()) - ctx.playerX;
		double gz = center(current.chunkZ()) - ctx.playerZ;
		double gd = Math.hypot(gx, gz);
		if (gd < minGoalBlocks(ctx, viewRadius, REFRESH)) {
			return true;
		}
		if (ctx.tick - lastAnalysisTick < PERIOD) {
			return false;
		}
		analyse(ctx);
		if (!hasWant) {
			return false;
		}
		double cos = (gx * wantUx + gz * wantUz) / gd;
		return cos < Math.cos(Math.toRadians(ctx.skeletonTurnTolerance));
	}

	/** {@code true} se il goal non è stato emesso dal navigatore (punto cliccato, goal adottato, dopo un reset). */
	private boolean isForeign(GoalSelector.Goal current) {
		return lastIssued == null || current.chunkX() != lastIssued.chunkX()
				|| current.chunkZ() != lastIssued.chunkZ();
	}

	@Override
	public GoalSelector.Goal nextGoal(NavContext ctx) {
		viewRadius = view(ctx);
		if (!started) {
			start(ctx);
		}
		if (lastAnalysisTick != ctx.tick) {
			analyse(ctx);
		}
		double ux, uz;
		if (hasWant) {
			ux = wantUx;
			uz = wantUz;
		} else {
			heading(ctx);
			ux = headX;
			uz = headZ;
		}
		double d = minGoalBlocks(ctx, viewRadius, ctx.skeletonGoalMargin);
		// Il goal a d blocchi dal giocatore lungo (ux, uz), mai più vicino della distanza minima senza margine.
		double n = Math.hypot(ux, uz);
		d = Math.max(d, minGoalBlocks(ctx, viewRadius, 0));
		double bx = ctx.playerX + ux / n * d;
		double bz = ctx.playerZ + uz / n * d;
		GoalSelector.Goal g = new GoalSelector.Goal((int) Math.floor(bx) >> 4, (int) Math.floor(bz) >> 4, 0, 0);
		lastIssued = g;
		issuedUx = ux / n;
		issuedUz = uz / n;
		sHeading = !hasWant;
		return g;
	}

	/** Il versore della direzione dell'ultimo goal emesso: la direzione voluta, o il verso di lungo periodo. */
	@Override
	public double @Nullable [] goalDirection() {
		return lastIssued == null ? null : new double[]{issuedUx, issuedUz};
	}

	// ---- Analisi ----

	/** Calcola la direzione voluta ({@link #wantUx}, {@link #wantUz}); {@link #hasWant} falso senza trail. */
	private void analyse(NavContext ctx) {
		lastAnalysisTick = ctx.tick;
		hasWant = false;
		x0 = ctx.playerChunkX - WIN;
		z0 = ctx.playerChunkZ - WIN;
		int n = side * side;
		TrailChunkLog log = ctx.log;
		List<CellState> states = ctx.trailType.states();
		for (int z = 0; z < side; z++) {
			for (int x = 0; x < side; x++) {
				CellState s = log.typeAt(x0 + x, z0 + z);
				st[z * side + x] = s == null ? 0 : states.contains(s) ? (byte) 2 : (byte) 1;
			}
		}
		// Componenti connesse (8 vicini).
		Arrays.fill(comp, 0);
		int labels = 0;
		for (int i = 0; i < n; i++) {
			if (st[i] != 2 || comp[i] != 0) {
				continue;
			}
			labels++;
			int size = 0;
			int qh = 0, qt = 0;
			queue[qt++] = i;
			comp[i] = labels;
			while (qh < qt) {
				int c = queue[qh++];
				size++;
				int cx = c % side, cz = c / side;
				for (int dz = -1; dz <= 1; dz++) {
					for (int dx = -1; dx <= 1; dx++) {
						int nx = cx + dx, nz = cz + dz;
						if ((dx | dz) == 0 || nx < 0 || nz < 0 || nx >= side || nz >= side) {
							continue;
						}
						int j = nz * side + nx;
						if (st[j] == 2 && comp[j] == 0) {
							comp[j] = labels;
							queue[qt++] = j;
						}
					}
				}
			}
			compSize[labels] = size;
		}
		if (labels == 0) {
			sKind = S_NO_TRAIL;
			return;
		}
		// Partenza: la cella di trail più vicina in una componente grande (o in una qualsiasi).
		int start = -1;
		long bestD = Long.MAX_VALUE;
		boolean bestBig = false;
		for (int i = 0; i < n; i++) {
			if (st[i] != 2) {
				continue;
			}
			long dx = i % side - WIN, dz = i / side - WIN;
			long d = dx * dx + dz * dz;
			boolean big = compSize[comp[i]] >= MIN_COMP;
			if (big && !bestBig || big == bestBig && d < bestD) {
				bestD = d;
				start = i;
				bestBig = big;
			}
		}
		int label = comp[start];
		// Trasformata di distanza (chamfer 3-4, in terzi di chunk) dalle celle note non trail.
		final float inf = 1e9f;
		for (int i = 0; i < n; i++) {
			dt[i] = st[i] == 1 ? 0 : inf;
		}
		for (int z = 0; z < side; z++) {
			for (int x = 0; x < side; x++) {
				int i = z * side + x;
				float v = dt[i];
				if (x > 0) v = Math.min(v, dt[i - 1] + 3);
				if (z > 0) {
					v = Math.min(v, dt[i - side] + 3);
					if (x > 0) v = Math.min(v, dt[i - side - 1] + 4);
					if (x < side - 1) v = Math.min(v, dt[i - side + 1] + 4);
				}
				dt[i] = v;
			}
		}
		for (int z = side - 1; z >= 0; z--) {
			for (int x = side - 1; x >= 0; x--) {
				int i = z * side + x;
				float v = dt[i];
				if (x < side - 1) v = Math.min(v, dt[i + 1] + 3);
				if (z < side - 1) {
					v = Math.min(v, dt[i + side] + 3);
					if (x < side - 1) v = Math.min(v, dt[i + side + 1] + 4);
					if (x > 0) v = Math.min(v, dt[i + side - 1] + 4);
				}
				dt[i] = v;
			}
		}
		// Dijkstra nella componente. Lo heap del simulatore riordina le chiavi solo alla spinta, quindi una cella può
		// uscire più volte: riespanderla con la stessa distanza non cambia nulla (le distanze scendono soltanto) e si
		// salta, con lo stesso risultato.
		Arrays.fill(dist, Float.POSITIVE_INFINITY);
		Arrays.fill(par, -1);
		Arrays.fill(expanded, Float.NaN);
		for (int i = 0; i < n; i++) {
			if (comp[i] == label) {
				cost[i] = (float) (1 + CENTER / (1 + Math.min(dt[i], 300f) / 3f));
			}
		}
		int hs = 0;
		dist[start] = 0;
		hs = heapPush(hs, start);
		while (hs > 0) {
			int c = heap[0];
			hs = heapPop(hs);
			if (expanded[c] == dist[c]) {
				continue;
			}
			expanded[c] = dist[c];
			int cx = c % side, cz = c / side;
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					int nx = cx + dx, nz = cz + dz;
					if ((dx | dz) == 0 || nx < 0 || nz < 0 || nx >= side || nz >= side) {
						continue;
					}
					int j = nz * side + nx;
					if (comp[j] != label) {
						continue;
					}
					float nd = dist[c] + cost[j] * ((dx != 0 && dz != 0) ? 1.4142f : 1f);
					if (nd < dist[j]) {
						dist[j] = nd;
						par[j] = c;
						if (hs >= heap.length) {
							continue; // non succede: al più 8 spinte per cella
						}
						hs = heapPush(hs, j);
					}
				}
			}
		}
		// Uscite: celle della componente con un vicino cardinale mai visto.
		int ne = 0;
		for (int i = 0; i < n; i++) {
			if (comp[i] != label || Float.isInfinite(dist[i])) {
				continue;
			}
			int x = i % side, z = i / side;
			if (unknownAt(log, x + 1, z) || unknownAt(log, x - 1, z) || unknownAt(log, x, z + 1)
					|| unknownAt(log, x, z - 1)) {
				exitList[ne++] = i;
			}
		}
		if (ne == 0) {
			sKind = S_NO_EXIT;
			sComp = compSize[label];
			return;
		}
		// Cluster delle uscite (Chebyshev ≤ LINK).
		Arrays.fill(cluster, 0);
		for (int k = 0; k < ne; k++) {
			cluster[exitList[k]] = -1; // uscita senza cluster
		}
		int nc = 0;
		heading(ctx);
		double hx = headX, hz = headZ;
		double px = ctx.playerX, pz = ctx.playerZ;
		double bestScore = -1;
		double bestCx = 0, bestCz = 0, bestVx = 0, bestVz = 0;
		int bestSize = 0;
		boolean bestHyst = false;
		int clusters = 0;
		sInfoCount = 0;
		for (int k = 0; k < ne; k++) {
			int e0 = exitList[k];
			if (cluster[e0] != -1) {
				continue;
			}
			nc++;
			clusters++;
			int qh = 0, qt = 0;
			queue[qt++] = e0;
			cluster[e0] = nc;
			double wmax = 0;
			double sw = 0, scx = 0, scz = 0, svx = 0, svz = 0;
			boolean near = false;
			while (qh < qt) {
				int c = queue[qh++];
				int cx = c % side, cz = c / side;
				// Peso dell'uscita.
				double ex = center(x0 + cx), ez = center(z0 + cz);
				double rx = ex - px, rz = ez - pz;
				double rl = Math.hypot(rx, rz);
				if (rl > 1e-6) {
					rx /= rl;
					rz /= rl;
				}
				int a = c;
				for (int s = 0; s < BACK_STEPS && par[a] >= 0; s++) {
					a = par[a];
				}
				double tx = cx - a % side, tz = cz - a / side;
				double tl = Math.hypot(tx, tz);
				if (tl > 1e-6) {
					tx /= tl;
					tz /= tl;
				} else {
					tx = rx;
					tz = rz;
				}
				double vx = RADIAL_MIX * rx + (1 - RADIAL_MIX) * tx;
				double vz = RADIAL_MIX * rz + (1 - RADIAL_MIX) * tz;
				double vl = Math.hypot(vx, vz);
				double cos = vl > 1e-6 ? (vx * hx + vz * hz) / vl : 0;
				float sf = seen.get(TrailChunkLog.pack(x0 + cx, z0 + cz));
				double stale = Float.isNaN(sf) ? 0 : Math.max(0, flown - sf);
				double fresh = Math.exp(-stale / STALE_BLOCKS);
				eFresh[c] = (float) fresh;
				eVx[c] = (float) (vl > 1e-6 ? vx / vl : 0);
				eVz[c] = (float) (vl > 1e-6 ? vz / vl : 0);
				double w = Math.exp(KAPPA * (cos - 1)) * fresh;
				double wi = Math.exp(KAPPA_IN * (cos - 1)) * fresh;
				sw += w;
				wmax = Math.max(wmax, w);
				scx += w * ex;
				scz += w * ez;
				if (vl > 1e-6) {
					svx += wi * vx / vl;
					svz += wi * vz / vl;
				}
				if (hasPrev && Math.hypot(ex - prevCx, ez - prevCz) < 64) {
					near = true;
				}
				for (int dz = -LINK; dz <= LINK; dz++) {
					for (int dx = -LINK; dx <= LINK; dx++) {
						int nx = cx + dx, nz = cz + dz;
						if ((dx | dz) == 0 || nx < 0 || nz < 0 || nx >= side || nz >= side) {
							continue;
						}
						int j = nz * side + nx;
						if (cluster[j] == -1) {
							cluster[j] = nc;
							queue[qt++] = j;
						}
					}
				}
			}
			double score = wmax * (near ? HYST : 1);
			if (sInfoCount < CLUSTER_INFO) {
				sInfoDeg[sInfoCount] = Math.toDegrees(Math.atan2(svz, svx));
				sInfoScore[sInfoCount] = score;
				sInfoSize[sInfoCount] = qt;
				sInfoCount++;
			}
			if (score > bestScore && sw > 0) {
				bestScore = score;
				bestCx = scx / sw;
				bestCz = scz / sw;
				bestVx = svx;
				bestVz = svz;
				bestSize = qt;
				bestHyst = near;
			}
		}
		if (bestScore <= 0) {
			sKind = S_NO_WEIGHT;
			return;
		}
		double ux = bestVx, uz = bestVz;
		sHist = histogram(ne, hx, hz);
		if (sHist) {
			ux = histX;
			uz = histZ;
			sHistScore = histScore;
			sHistNear = histNear;
		}
		sLatUsed = false;
		// Centratura: la componente laterale (rispetto alla direzione voluta) del baricentro delle celle di trail della
		// componente entro la vista spinge verso il centro della sezione nota della trail.
		double ul0 = Math.hypot(ux, uz);
		if (ul0 > 1e-9) {
			double nx = ux / ul0, nz = uz / ul0;
			double sx = 0, sz = 0;
			int cnt = 0;
			int r = Math.min(viewRadius, WIN);
			for (int dz = -r; dz <= r; dz++) {
				for (int dx = -r; dx <= r; dx++) {
					if (dx * dx + dz * dz > r * r) {
						continue;
					}
					int j = (WIN + dz) * side + (WIN + dx);
					if (comp[j] == label) {
						sx += center(x0 + WIN + dx) - px;
						sz += center(z0 + WIN + dz) - pz;
						cnt++;
					}
				}
			}
			if (cnt > 0) {
				sx /= cnt;
				sz /= cnt;
				double lat = -sx * nz + sz * nx; // componente laterale (normale sinistra = (-nz, nx))
				double k = CENTER_GAIN * lat / (16.0 * viewRadius);
				ux = nx + k * -nz;
				uz = nz + k * nx;
				sLatUsed = true;
				sLat = lat;
			}
		}
		double ul = Math.hypot(ux, uz);
		if (ul < 1e-6) {
			sKind = S_ZERO;
			return;
		}
		if (ctx.tick >= stuckUntil) {
			hasPrevU = true;
			prevUx = ux / ul;
			prevUz = uz / ul;
		}
		wantUx = ux / ul;
		wantUz = uz / ul;
		hasWant = true;
		if (ctx.tick < stuckUntil) {
			double a = Math.toRadians(STUCK_TURNS[(stuckLevel - 1) % STUCK_TURNS.length]);
			double rx = wantUx * Math.cos(a) - wantUz * Math.sin(a);
			double rz = wantUx * Math.sin(a) + wantUz * Math.cos(a);
			wantUx = rx;
			wantUz = rz;
		}
		hasPrev = true;
		prevCx = bestCx;
		prevCz = bestCz;
		sKind = S_OK;
		sStuck = ctx.tick < stuckUntil;
		sFlown = flown;
		sClusters = clusters;
		sBestSize = bestSize;
		sBestScore = bestScore;
		sBestHyst = bestHyst;
		sHeadDeg = Math.toDegrees(Math.atan2(hz, hx));
		sWantDeg = Math.toDegrees(Math.atan2(wantUz, wantUx));
		sComp = compSize[label];
	}

	/**
	 * Direzione per moda angolare: istogramma a {@value #BINS} settori dei versori delle uscite pesati con la
	 * freschezza, lisciato (triangolo di ±2 settori), per la buona continuazione rispetto a {@code (hx, hz)} e il bonus
	 * {@link #HYST} vicino alla direzione voluta prima; la direzione è la media delle uscite entro {@link #HIST_HALF}
	 * gradi dal settore migliore. Esito in {@link #histX}, {@link #histZ}, {@link #histScore}, {@link #histNear};
	 * {@code false} senza pesi.
	 */
	private boolean histogram(int ne, double hx, double hz) {
		Arrays.fill(bins, 0);
		for (int k = 0; k < ne; k++) {
			int c = exitList[k];
			if (eVx[c] == 0 && eVz[c] == 0) {
				continue;
			}
			double a = Math.atan2(eVz[c], eVx[c]);
			int b = Math.floorMod((int) Math.floor((a + Math.PI) / (2 * Math.PI) * BINS), BINS);
			bins[b] += eFresh[c];
		}
		int best = -1;
		double bestS = 0;
		boolean bestH = false;
		for (int b = 0; b < BINS; b++) {
			double sm = 0;
			for (int j = -2; j <= 2; j++) {
				sm += bins[Math.floorMod(b + j, BINS)] * (3 - Math.abs(j)) / 3.0;
			}
			if (sm <= 0) {
				continue;
			}
			double a = -Math.PI + (b + 0.5) * 2 * Math.PI / BINS;
			double ax = Math.cos(a), az = Math.sin(a);
			double cos = ax * hx + az * hz;
			double sc = Math.pow(sm, COUNT_EXP) * Math.exp(KAPPA * (cos - 1));
			boolean near = hasPrevU && ax * prevUx + az * prevUz > Math.cos(Math.toRadians(HYST_ANG));
			if (near) {
				sc *= HYST;
			}
			if (sc > bestS) {
				bestS = sc;
				best = b;
				bestH = near;
			}
		}
		if (best < 0) {
			return false;
		}
		double a = -Math.PI + (best + 0.5) * 2 * Math.PI / BINS;
		double ax = Math.cos(a), az = Math.sin(a);
		double lim = Math.cos(Math.toRadians(HIST_HALF));
		double sx = 0, sz = 0;
		for (int k = 0; k < ne; k++) {
			int c = exitList[k];
			if (eVx[c] * ax + eVz[c] * az >= lim) {
				sx += eFresh[c] * eVx[c];
				sz += eFresh[c] * eVz[c];
			}
		}
		if (Math.hypot(sx, sz) < 1e-9) {
			sx = ax;
			sz = az;
		}
		histX = sx;
		histZ = sz;
		histScore = bestS;
		histNear = bestH;
		return true;
	}

	/** {@code true} se la cella della finestra {@code (x, z)} (anche fuori dalla finestra) non è nel registro. */
	private boolean unknownAt(TrailChunkLog log, int x, int z) {
		if (x < 0 || z < 0 || x >= side || z >= side) {
			return !log.isKnown(x0 + x, z0 + z);
		}
		return st[z * side + x] == 0;
	}

	private int heapPush(int hs, int v) {
		int i = hs++;
		heap[i] = v;
		while (i > 0) {
			int p = (i - 1) >> 1;
			if (dist[heap[p]] <= dist[heap[i]]) {
				break;
			}
			int t = heap[p];
			heap[p] = heap[i];
			heap[i] = t;
			i = p;
		}
		return hs;
	}

	private int heapPop(int hs) {
		hs--;
		heap[0] = heap[hs];
		int i = 0;
		while (true) {
			int l = 2 * i + 1, r = l + 1, m = i;
			if (l < hs && dist[heap[l]] < dist[heap[m]]) m = l;
			if (r < hs && dist[heap[r]] < dist[heap[m]]) m = r;
			if (m == i) break;
			int t = heap[m];
			heap[m] = heap[i];
			heap[i] = t;
			i = m;
		}
		return hs;
	}

	/**
	 * Lo stato dell'ultima analisi, come il simulatore: {@code [h]} se l'ultimo goal è lungo il verso di lungo periodo,
	 * {@code STUCK} durante lo sblocco, contachilometri ({@code fl}), cluster, il migliore con il suo punteggio
	 * ({@code H} = vicino alla scelta di prima), verso di lungo periodo ({@code h}) e direzione voluta ({@code u}) in
	 * gradi, celle della componente, l'istogramma, la centratura laterale ({@code lat}, blocchi) e i primi cluster
	 * ({@code [angolo punteggio n celle]}). Composto solo qui.
	 */
	@Override
	public String status() {
		String prefix = sHeading ? "[h] " : "";
		return switch (sKind) {
			case S_NONE -> prefix;
			case S_NO_TRAIL -> prefix + "nessuna trail nella finestra";
			case S_NO_EXIT -> prefix + "nessuna uscita (comp " + sComp + ")";
			case S_NO_WEIGHT -> prefix + "uscite senza peso";
			case S_ZERO -> prefix + "direzione nulla";
			default -> {
				StringBuilder sb = new StringBuilder(prefix);
				if (sStuck) {
					sb.append("STUCK ");
				}
				sb.append(String.format(Locale.ROOT, "fl %.0f cl %d best %d sc %.2f%s h %.0f° u %.0f° comp %d",
						sFlown, sClusters, sBestSize, sBestScore, sBestHyst ? " H" : "", sHeadDeg, sWantDeg, sComp));
				if (sHist) {
					sb.append(String.format(Locale.ROOT, " hist %.2f%s", sHistScore, sHistNear ? " H" : ""));
				}
				if (sLatUsed) {
					sb.append(String.format(Locale.ROOT, " lat %.0f", sLat));
				}
				int infoStart = sb.length();
				for (int i = 0; i < sInfoCount && sb.length() - infoStart < 120; i++) {
					sb.append(String.format(Locale.ROOT, " [%.0f° %.2f n%d]", sInfoDeg[i], sInfoScore[i],
							sInfoSize[i]));
				}
				yield sb.toString();
			}
		};
	}
}
