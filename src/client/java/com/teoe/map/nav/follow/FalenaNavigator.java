package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import it.unimi.dsi.fastutil.longs.Long2FloatMap;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Il navigatore "Falena" (WP-133, GUIDE §16.7): percezione attiva, come una falena che risale una scia di odore ("surge and cast"). Una macchina a
 * stati sopra un modello esplicito della trail: asse {@code (ax, az)}, scarto {@code c} del centro dal giocatore e
 * mezza larghezza {@code w}, stimati <b>solo dai contatti con gli orli</b>, mai dallo spostamento del giocatore.
 * <ul>
 * <li><b>SLANCIO</b>: lungo l'asse, verso un orlo alla volta; toccato l'orlo (o arrivati dove doveva essere) si va
 * verso l'altro. Ogni contatto è una misura di un filtro di Kalman su (c, pendenza, w). Un orlo più in fuori
 * dell'atteso è un lato che si apre (incrocio, bivio) e non è una misura: l'asse non cambia. Se la trail è stretta
 * rispetto alla vista si vedono i due orli insieme: niente deriva, si punta all'uscita che continua l'asse. Finché la
 * larghezza è ignota si va a cercare prima un orlo, poi l'altro. Un giro attorno a un muro che porta lontano dalla fascia
 * non cambia il modello: si rientra a 45°.</li>
 * <li><b>CURVA</b>: davanti c'è un orlo di traverso. Si segue quell'orlo (l'esterno della curva) dal lato aperto,
 * finché è dritto per un tratto: quella è la direzione nuova. Vale anche per la punta di un tornante. Se l'orlo
 * riporta lungo la fascia della trail già fatta, il lato è un vicolo e si prova l'altro.</li>
 * <li><b>RITORNO</b>: due o tre direzioni di fila senza trail dove il modello la dava: si torna all'ultimo punto del volo
 * sulla trail e da lì si segue l'orlo davanti, la seconda volta dall'altra parte, poi si passa ai lanci.</li>
 * <li><b>LANCIO</b>: nessuno dei due lati dell'orlo porta avanti, o non c'è trail nota: si va all'uscita mai vista più
 * vicina e recente; se non ce ne sono, oscillazioni di ampiezza crescente attorno all'ultimo punto sulla trail.</li>
 * </ul>
 * Unità interne: chunk, con il centro della cella {@code (x, z)} in {@code (x, z)}. Il lato {@code +1} è quello di
 * {@code n = (−az, ax)}.
 *
 * <p><b>Goal.</b> La direzione si sceglie una volta per goal. Il goal sta a {@code minGoalBlocks(}{@link #MARGIN}{@code )}
 * blocchi dal giocatore, sempre oltre la vista e il raggio del runner, e si sostituisce quando il giocatore gli arriva a
 * meno di {@code minGoalBlocks(}{@link #REFRESH}{@code )}: ogni direzione dura {@code MARGIN − REFRESH} = 220 blocchi, e
 * il modello conta su questa lunghezza ({@link #TRATTA}), quindi il margine non è un'opzione. {@link #nextGoal} non
 * restituisce mai {@code null}: come Skeleton, Falena non riconosce la fine della trail.
 *
 * <p><b>Porting</b> del navigatore sperimentale del simulatore ({@code sim/exp/falena} con la base {@code sim/exp/base5},
 * "giro dei cinque" del 2026-12-26) con i parametri di default, stesse operazioni nello stesso ordine: a parità di
 * ingressi stessi goal, lo verificano gli episodi del simulatore. Solo nella mod: un goal non del navigatore (punto
 * cliccato, goal adottato) finisce con {@link NavContext#arrived} e il volo si conta da lì; la vista si rilegge a ogni
 * tick; dopo uno spostamento di {@link #JUMP} blocchi tra due tick (volo a mano in pausa, teletrasporto) si riparte dal
 * registro; le celle viste più vecchie si dimenticano oltre {@link #SEEN_MAX}. Solo main thread.
 */
public final class FalenaNavigator implements TrailNavigator {
	private enum Stato { SLANCIO, CURVA, LANCIO, RITORNO }

	/** Semilato della mappa locale letta a ogni direzione. */
	private static final int RAGGIO = 48;
	private static final int LATO = 2 * RAGGIO + 1;
	private static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
	private static final int[] DZ = {0, 0, 1, -1, 1, -1, 1, -1};
	/** Tratto dritto dell'orlo esterno (chunk) che chiude una curva, e lo scarto massimo dalla corda. */
	private static final int DRITTO = 20;
	private static final double SCARTO = 2.5;
	private static final int MAX_CURVA = 8;
	/** Angolo del rientro da lontano (gradi). */
	private static final double RIENTRO_LONTANO = 45;
	/**
	 * Direzioni di fila senza trail prima di tornare all'ultimo punto buono: dove il modello la dà sotto il giocatore, e
	 * quando si sa di essere di lato (un giro attorno a un muro).
	 */
	private static final int MAX_SMENTITE = 2;
	private static final int MAX_LONTANO = 3;
	/** Direzioni al più per tornarci: dietro un muro può non essere raggiungibile. */
	private static final int MAX_RITORNO = 8;
	/** Direzioni di fila su una trail fuori dalla fascia prima di credere a quella. */
	private static final int MAX_ALTRA = 6;
	/** Direzioni spese al più per trovare un orlo. */
	private static final int MAX_ESPLORA = 14;
	/** Lanci di fila prima di tornare all'ultimo asse buono. */
	private static final int MAX_LANCI = 6;

	/** Blocchi oltre la distanza minima (vista e raggio) a cui si mette il goal, e sotto cui si rinnova. */
	private static final double MARGIN = 250;
	private static final double REFRESH = 30;
	/** Chunk volati per direzione. */
	private static final double TRATTA = (MARGIN - REFRESH) / 16;
	/** Pendenza massima della deriva dentro la trail, e di quella per rientrare da fuori (gradi). */
	private static final double DERIVA = 20;
	private static final double RIENTRO = 33;
	/** Un orlo più in fuori dell'atteso di tanti chunk è un lato aperto. */
	private static final double APERTURA = 5;

	/** Blocchi tra due punti del percorso (un giro stretto sul posto non conta come volo). */
	private static final double RING_STEP = 16;
	/** Blocchi di volo del verso usato quando manca una direzione. */
	private static final double HEAD_BLOCKS = 600;
	/** Spostamento tra due tick oltre cui il modello non vale più. */
	private static final double JUMP = 256;
	/** Celle viste oltre cui si tolgono quelle di più di {@link #SEEN_KEEP} blocchi di volo fa. */
	private static final int SEEN_MAX = 400_000;
	private static final double SEEN_KEEP = 20_000;
	/** Sblocco come Skeleton: fermo entro {@code STUCK_BLOCKS} per 12 campioni, goal ruotato per {@code STUCK_HOLD} tick. */
	private static final int STUCK_N = 12;
	private static final int STUCK_EVERY = 25;
	private static final double STUCK_BLOCKS = 40;
	private static final int STUCK_HOLD = 250;
	private static final double[] STUCK_TURNS = {40, -40, 80, -80};

	// ---- Volo e celle viste
	/** La vista dell'ultimo contesto, in chunk. */
	private int viewRadius = SkeletonNavigator.DEFAULT_VIEW;
	private boolean started;
	private double flown;
	private double lastX, lastZ;
	private int lastTotal;
	/** Cella di trail → {@link #flown} al suo primo arrivo (negativo per il warm-up). Resta anche se esce dal registro. */
	private final Long2FloatOpenHashMap seen = new Long2FloatOpenHashMap();
	/** Posizioni del giocatore dall'avvio, una ogni {@link #RING_STEP} blocchi ({@code pathN} valide). */
	private double[] pathX = new double[1024];
	private double[] pathZ = new double[1024];
	private int pathN;
	/** Verso iniziale, dal warm-up (versore). */
	private double initHx = 1, initHz;
	private final double[] stuckX = new double[STUCK_N];
	private final double[] stuckZ = new double[STUCK_N];
	private int stuckHead, stuckCount, stuckLevel;
	private long stuckUntil = Long.MIN_VALUE;
	/** Serve un goal nuovo subito: giocatore fermo, o spostato di {@link #JUMP}. */
	private boolean renew;

	// ---- Goal
	private GoalSelector.@Nullable Goal lastIssued;
	/** Il versore dell'ultimo goal emesso. */
	private double issuedUx, issuedUz;
	/** Come si è scelta l'ultima direzione: lo scrive {@link #steer}, finisce in {@link #status}. */
	private String note = "";
	private String goalNote = "";

	// ---- Modello della trail (relativo al giocatore dell'ultima direzione)
	private double ax, az;
	private double c, w;
	/** Pendenza del centro sull'asse, misurata nell'ultima tratta e poi assorbita dall'asse. */
	private double pendenza;
	/** Stazione media dell'ultimo {@link #contatto}. */
	private double stazione;
	/** Covarianza di (c, pendenza, w). */
	private final double[][] cov = new double[3][3];
	private double px, pz;
	private boolean avviato;
	private int lato;
	/** La larghezza è nota: si sono toccati i due orli. Prima si esplora, un lato alla volta. */
	private boolean misurata;
	/** Orli toccati prima di conoscere la larghezza: scarto dal giocatore di {−, +}, NaN se non ancora. */
	private final double[] toccati = new double[2];
	/** Direzioni spese a esplorare il lato corrente. */
	private int esplorate;
	/** Arrivi di fila dove l'orlo doveva essere, senza trovarlo. */
	private int aperti;
	/** Direzioni di fila fuori dalla fascia della trail. */
	private int esule;
	/** Ultimo punto del volo sulla trail, e il percorso già guardato per trovarlo. */
	private double buonoX, buonoZ;
	private int guardati;
	private int tratteRitorno;
	/** Punti buoni a cui si è già dovuti tornare. */
	private final List<double[]> persi = new ArrayList<>();
	/** Senso escluso alla prossima curva (0 nessuno), e l'ultimo scelto da solo. */
	private int vietato;
	private int scelto;
	/** Lunghezza dell'orlo su cui era presa la tangente {@code (tx, tz)}. */
	private int lungoPrima;
	/** Estremo dell'orlo seguito alla direzione prima, e direzioni di fila senza che avanzi. */
	private double ultimoFx, ultimoFz;
	private int fermo;

	// ---- Stato
	private Stato stato;
	/** Senso della curva: +1 verso {@code n}; l'orlo seguito è dall'altra parte. */
	private int senso;
	private int[] orlo;
	private int[] fronte;
	private double tx, tz;
	private double a0x, a0z;
	private int tratteCurva;
	private int tratteIndietro;
	private int lanci;
	/** Lanci di fila senza ritrovare la trail. */
	private int diFila;
	/** Dove porta l'oscillazione in corso. */
	private double[] bersaglio;
	/** Asse già percorso: {@code x, z, ax, az} del centro, un punto per direzione. */
	private final List<double[]> fatta = new ArrayList<>();
	/** Estremi di orlo che riportano indietro. */
	private final List<double[]> vicoli = new ArrayList<>();
	/** Uscite già tentate con un lancio. */
	private final List<double[]> tentate = new ArrayList<>();

	// ---- Mappa locale: 0 ignota, 1 NEW, 2 trail
	private final byte[] mappa = new byte[LATO * LATO];
	private final int[] coda = new int[LATO * LATO];
	private final int[] dist = new int[LATO * LATO];
	private final int[] padre = new int[LATO * LATO];
	private int x0, z0;

	public FalenaNavigator() {
		seen.defaultReturnValue(Float.NaN);
		clear();
	}

	@Override
	public String name() {
		return "Falena";
	}

	// ---- Contratto del navigatore

	@Override
	public void reset() {
		started = false;
		flown = 0;
		seen.clear();
		pathN = 0;
		initHx = 1;
		initHz = 0;
		stuckHead = 0;
		stuckCount = 0;
		stuckLevel = 0;
		stuckUntil = Long.MIN_VALUE;
		renew = false;
		lastIssued = null;
		note = "";
		goalNote = "";
		clear();
	}

	/** Prima del primo goal del navigatore non conta niente: il registro contiene già tutto quello che serve. */
	@Override
	public void onTick(NavContext ctx) {
		viewRadius = SkeletonNavigator.view(ctx);
		if (!started) {
			return;
		}
		if (Math.hypot(ctx.playerX - lastX, ctx.playerZ - lastZ) >= JUMP) {
			reset();
			renew = true;
			return;
		}
		advance(ctx);
	}

	@Override
	public boolean isGoalReached(NavContext ctx, GoalSelector.Goal current) {
		if (renew) {
			renew = false;
			return true;
		}
		if (lastIssued == null || current.chunkX() != lastIssued.chunkX() || current.chunkZ() != lastIssued.chunkZ()) {
			return ctx.arrived(current.chunkX(), current.chunkZ()); // punto cliccato o goal adottato
		}
		double gx = current.chunkX() * 16 + 8.5 - ctx.playerX;
		double gz = current.chunkZ() * 16 + 8.5 - ctx.playerZ;
		return Math.hypot(gx, gz) < SkeletonNavigator.minGoalBlocks(ctx, viewRadius, REFRESH);
	}

	@Override
	public GoalSelector.Goal nextGoal(NavContext ctx) {
		viewRadius = SkeletonNavigator.view(ctx);
		if (!started) {
			start(ctx);
			advance(ctx);
			renew = false;
		}
		note = "";
		double[] d = steer(ctx);
		double l = Math.hypot(d[0], d[1]);
		boolean ok = l > 1e-9 && Double.isFinite(l);
		double[] u = ok ? new double[]{d[0] / l, d[1] / l} : heading(ctx);
		boolean stuck = ctx.tick < stuckUntil;
		if (stuck) {
			double a = Math.toRadians(STUCK_TURNS[(stuckLevel - 1) % STUCK_TURNS.length]);
			u = new double[]{u[0] * Math.cos(a) - u[1] * Math.sin(a), u[0] * Math.sin(a) + u[1] * Math.cos(a)};
		}
		double n = Math.hypot(u[0], u[1]);
		double dist = SkeletonNavigator.minGoalBlocks(ctx, viewRadius, MARGIN);
		double bx = ctx.playerX + u[0] / n * dist;
		double bz = ctx.playerZ + u[1] / n * dist;
		GoalSelector.Goal g = new GoalSelector.Goal((int) Math.floor(bx) >> 4, (int) Math.floor(bz) >> 4, 0, 0);
		lastIssued = g;
		issuedUx = u[0] / n;
		issuedUz = u[1] / n;
		goalNote = (stuck ? "STUCK " : "") + (ok ? "" : "[heading] ") + note;
		return g;
	}

	@Override
	public double @Nullable [] goalDirection() {
		return lastIssued == null ? null : new double[]{issuedUx, issuedUz};
	}

	@Override
	public String status() {
		return goalNote;
	}

	// ---- Volo e celle viste

	/** Celle e verso iniziali dal registro (il warm-up), come Skeleton. */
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
		boolean init = false;
		if (n >= 64) {
			// Centro degli arrivi più nuovi meno centro di arrivi più vecchi.
			int r = Math.max(8, Math.min(256, n / 8));
			int o1 = n - Math.min(n, 3000);
			int o2 = n - Math.min(n, 1500);
			if (o2 - o1 < 8) {
				o1 = 0;
				o2 = Math.max(8, n / 4);
			}
			double ox = 0, oz = 0, bx = 0, bz = 0;
			for (int i = o1; i < o2; i++) {
				ox += TrailChunkLog.unpackX(all[i]);
				oz += TrailChunkLog.unpackZ(all[i]);
			}
			for (int i = n - r; i < n; i++) {
				bx += TrailChunkLog.unpackX(all[i]);
				bz += TrailChunkLog.unpackZ(all[i]);
			}
			double dx = bx / r - ox / (o2 - o1);
			double dz = bz / r - oz / (o2 - o1);
			double l = Math.hypot(dx, dz);
			if (l > 1e-6) {
				initHx = dx / l;
				initHz = dz / l;
				init = true;
			}
		}
		if (!init) {
			double[] d = GoalSelector.computeDirection(ctx.log, ctx.trailType, ctx.directionWindow);
			if (d != null) {
				initHx = d[0];
				initHz = d[1];
			}
		}
		pushPath(ctx.playerX, ctx.playerZ);
	}

	private void pushPath(double x, double z) {
		if (pathN == pathX.length) {
			pathX = Arrays.copyOf(pathX, pathN * 2);
			pathZ = Arrays.copyOf(pathZ, pathN * 2);
		}
		pathX[pathN] = x;
		pathZ[pathN++] = z;
	}

	/** Un tick di volo: percorso, giocatore fermo, celle di trail arrivate nel registro. */
	private void advance(NavContext ctx) {
		double step = Math.hypot(ctx.playerX - lastX, ctx.playerZ - lastZ);
		if (step >= RING_STEP) {
			flown += step;
			lastX = ctx.playerX;
			lastZ = ctx.playerZ;
			pushPath(lastX, lastZ);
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
					renew = true;
					stuckCount = 0;
				}
			}
		}
		int total = ctx.log.totalAdded(ctx.trailType);
		int added = total - lastTotal;
		lastTotal = total;
		if (added > 0) {
			for (long pos : ctx.log.lastEntries(ctx.trailType, added)) {
				// Una cella uscita dal registro e ricaricata tiene l'età del primo arrivo: rivederla non la fa nuova.
				seen.putIfAbsent(pos, (float) flown);
			}
		}
		if (seen.size() > SEEN_MAX) {
			float limit = (float) (flown - SEEN_KEEP);
			seen.long2FloatEntrySet().removeIf(e -> e.getFloatValue() < limit);
		}
	}

	/** Verso dello spostamento degli ultimi {@link #HEAD_BLOCKS} blocchi, mescolato al verso iniziale all'avvio. */
	private double[] heading(NavContext ctx) {
		int want = (int) Math.round(HEAD_BLOCKS / RING_STEP);
		int back = Math.min(pathN, want);
		double hx = 0, hz = 0;
		if (back > 0) {
			hx = ctx.playerX - pathX[pathN - back];
			hz = ctx.playerZ - pathZ[pathN - back];
			double l = Math.hypot(hx, hz);
			if (l > 1e-6) {
				hx /= l;
				hz /= l;
			}
		}
		double t = Math.min(1, (double) back / want);
		hx = hx * t + initHx * (1 - t);
		hz = hz * t + initHz * (1 - t);
		double l = Math.hypot(hx, hz);
		return l < 1e-6 ? new double[]{initHx, initHz} : new double[]{hx / l, hz / l};
	}

	/** 0 ignota, 1 nota non trail (NEW), 2 trail. */
	private static int cell(NavContext ctx, int cx, int cz) {
		CellState s = ctx.log.typeAt(cx, cz);
		return s == null ? 0 : ctx.trailType.states().contains(s) ? 2 : 1;
	}

	/** Blocchi volati da quando la cella di trail è arrivata; 0 se non è mai arrivata. */
	private double age(int cx, int cz) {
		float f = seen.get(TrailChunkLog.pack(cx, cz));
		return Float.isNaN(f) ? 0 : Math.max(0, flown - f);
	}

	// ---- Direzione

	private void clear() {
		avviato = false;
		stato = Stato.SLANCIO;
		lato = 1;
		senso = 0;
		orlo = null;
		fronte = null;
		tratteCurva = 0;
		tratteIndietro = 0;
		lanci = 0;
		bersaglio = null;
		diFila = 0;
		misurata = false;
		Arrays.fill(toccati, Double.NaN);
		esplorate = 0;
		aperti = 0;
		esule = 0;
		fermo = 0;
		guardati = 0;
		persi.clear();
		vietato = 0;
		scelto = 0;
		lungoPrima = 0;
		fatta.clear();
		vicoli.clear();
		tentate.clear();
	}

	/** La direzione voluta, in chunk (non normalizzata). */
	private double[] steer(NavContext ctx) {
		double nx = ctx.playerX / 16 - 0.5;
		double nz = ctx.playerZ / 16 - 0.5;
		if (!avviato) {
			px = nx;
			pz = nz;
			asseIniziale();
			leggi(ctx);
			avvia();
		} else {
			double diLato = (nx - px) * -az + (nz - pz) * ax;
			c -= diLato;
			toccati[0] -= diLato;
			toccati[1] -= diLato;
			px = nx;
			pz = nz;
			leggi(ctx);
		}
		for (int i = pathN - 1; i >= guardati; i--) {
			double x = pathX[i] / 16 - 0.5, z = pathZ[i] / 16 - 0.5;
			if (guardati == 0 || suTrail(x, z)) {
				buonoX = x;
				buonoZ = z;
				break;
			}
		}
		guardati = pathN;
		return switch (stato) {
			case RITORNO -> ritorno();
			case SLANCIO -> slancio();
			case CURVA -> curva();
			case LANCIO -> dopoLancio();
		};
	}

	// ---- SLANCIO

	/**
	 * L'asse di partenza: la retta delle celle viste negli ultimi 200 chunk di warm-up (meno sensibile alle ondulazioni
	 * del verso della base, che usa due baricentri), se è davvero una retta e sta entro 30° da quel verso.
	 */
	private void asseIniziale() {
		ax = initHx;
		az = initHz;
		double sx = 0, sz = 0, xx = 0, zz = 0, xz = 0;
		int n = 0;
		for (Long2FloatMap.Entry e : seen.long2FloatEntrySet()) {
			if (e.getFloatValue() > -3200) {
				double x = TrailChunkLog.unpackX(e.getLongKey()) - px, z = TrailChunkLog.unpackZ(e.getLongKey()) - pz;
				sx += x;
				sz += z;
				xx += x * x;
				zz += z * z;
				xz += x * z;
				n++;
			}
		}
		if (n < 100) {
			return;
		}
		double a = xx / n - sx / n * sx / n, b = xz / n - sx / n * sz / n, d = zz / n - sz / n * sz / n;
		double ang = 0.5 * Math.atan2(2 * b, a - d);
		double ux = Math.cos(ang), uz = Math.sin(ang);
		double coseno = ux * initHx + uz * initHz;
		double largo = Math.sqrt(Math.max(0, a * uz * uz - 2 * b * ux * uz + d * ux * ux));
		if (Math.abs(coseno) > 0.87 && largo < 5 + 0.5 * viewRadius) {
			ax = Math.signum(coseno) * ux;
			az = Math.signum(coseno) * uz;
		}
	}

	/** Larghezza e centro dal warm-up se i due orli si vedono, altrimenti ipotesi larghe che i contatti correggono. */
	private void avvia() {
		avviato = true;
		double[] larghezze = new double[61];
		int n = 0;
		for (int s = -60; s <= 0; s++) {
			double su = transizione(s, 1, 0);
			double giu = transizione(s, -1, 0);
			if (!Double.isNaN(su) && !Double.isNaN(giu) && su > giu) {
				larghezze[n++] = (su - giu) / 2;
			}
		}
		c = 0;
		if (n >= 15) {
			Arrays.sort(larghezze, 0, n);
			w = larghezze[n / 2];
			misurata = true;
			incerto(3, 0.08, 1);
		} else {
			w = viewRadius + 4;
			incerto(4, 0.08, 6);
		}
		for (int k = 20; k >= 1; k--) {
			fatta.add(new double[]{px - ax * TRATTA * k, pz - az * TRATTA * k, ax, az});
		}
	}

	private void incerto(double sdCentro, double sdPendenza, double sdLarghezza) {
		for (double[] r : cov) {
			Arrays.fill(r, 0);
		}
		cov[0][0] = sdCentro * sdCentro;
		cov[1][1] = sdPendenza * sdPendenza;
		cov[2][2] = sdLarghezza * sdLarghezza;
	}

	private double[] slancio() {
		if (!misurata) {
			esplora();
			if (!misurata) {
				return vai(false, lato * Math.tan(Math.toRadians(DERIVA)) * TRATTA);
			}
		}
		predici();
		boolean[] tocco = {misura(-1), false, misura(1)};
		ruota(Math.max(-0.14, Math.min(0.14, Math.atan(pendenza))));
		registra();
		if (sottile()) {
			return stretta();
		}
		double fuoriCentro = Math.max(0, w - viewRadius + 1.5);
		String evento = "";
		if (tocco[0] || tocco[2]) {
			aperti = 0;
		}
		if (tocco[lato + 1]) {
			lato = -lato;
			evento = "tocco ";
		} else if (lato * c + fuoriCentro < 1.5) {
			// L'orlo non c'è: un lato aperto, che non allarga la trail. Solo se manca quattro volte di fila, da tutte e due
			// le parti, la larghezza era stimata per difetto.
			lato = -lato;
			evento = "aperto ";
			if (stato(px, pz) == 2 && ++aperti >= 4) {
				aperti = 0;
				w += 1.5;
			}
		}
		boolean lontano = Math.abs(c) > w + (stato(px, pz) == 1 ? 2.5 : 4);
		note += String.format(Locale.ROOT, "SLANCIO asse %.0f c %.1f w %.1f±%.1f lato %d %s%s%s", gradi(ax, az), c, w,
				Math.sqrt(cov[2][2]), lato, tocco[0] ? "[-]" : "", tocco[2] ? "[+]" : "", evento);
		return vai(lontano, lontano ? c : c + lato * fuoriCentro);
	}

	/** Tiene la fascia percorsa; tre direzioni di fila che la rifanno al contrario girano l'asse. */
	private void registra() {
		if (!suTrail(px, pz)) {
			return;
		}
		if (!indietro(px - az * c + ax * 10, pz + ax * c + az * 10, ax, az, -0.94)) {
			tratteIndietro = 0;
			fatta.add(new double[]{px - az * c, pz + ax * c, ax, az});
		} else if (++tratteIndietro >= 3) {
			vicoli.add(new double[]{px, pz});
			ax = -ax;
			az = -az;
			c = -c;
			lato = -lato;
			double t = toccati[0];
			toccati[0] = -toccati[1];
			toccati[1] = -t;
			tratteIndietro = 0;
			note = "INVERTO ";
		}
	}

	/** Larghezza ignota: si va verso un lato finché se ne tocca l'orlo, poi verso l'altro; i due orli danno centro e w. */
	private void esplora() {
		w = viewRadius + 4;
		for (int l = -1; l <= 1; l += 2) {
			double t = contatto(l, 0);
			if (!Double.isNaN(t)) {
				toccati[(l + 1) / 2] = t;
			}
		}
		boolean giu = !Double.isNaN(toccati[0]), su = !Double.isNaN(toccati[1]);
		if (giu && su && toccati[1] - toccati[0] > 1) {
			misurata = true;
			w = (toccati[1] - toccati[0]) / 2;
			c = (toccati[1] + toccati[0]) / 2;
			incerto(3, 0.08, 3);
			return;
		}
		if (++esplorate > MAX_ESPLORA) {
			// Troppo lontano per essere lo stesso orlo: si dimentica quello noto e si ricomincia dall'altra parte.
			Arrays.fill(toccati, Double.NaN);
			su = false;
			giu = false;
			esplorate = 0;
			lato = -lato;
		} else if (lato > 0 ? su : giu) {
			lato = -lato;
			esplorate = 0;
		}
		// Un solo orlo noto: il centro sta almeno a una mezza larghezza minima da lì.
		c = su ? toccati[1] - w : giu ? toccati[0] + w : 0;
		registra();
		note += String.format(Locale.ROOT, "ESPLORO asse %.0f orli %.1f %.1f lato %d ", gradi(ax, az),
				toccati[0], toccati[1], lato);
	}

	/**
	 * La direzione con scarto laterale voluto {@code voluto}, se il terreno noto la permette; {@code lontano}: fuori dalla
	 * fascia della trail (un giro attorno a un muro, un ramo laterale), si rientra e basta.
	 */
	private double[] vai(boolean lontano, double voluto) {
		boolean fuori = stato(px, pz) == 1;
		int[] e = fuori && !lontano ? orloVicino(false) : null;
		double pende = lontano ? RIENTRO_LONTANO : fuori || Math.abs(c) > w ? RIENTRO : DERIVA;
		double limite = Math.tan(Math.toRadians(pende)) * TRATTA;
		double d = Math.max(-limite, Math.min(limite, voluto));
		note += String.format(Locale.ROOT, "%sd %.1f", lontano ? "lontano " : "", d);
		if (lontano || fuori && e == null) {
			if (fuori && ++esule > (lontano ? MAX_LONTANO : MAX_SMENTITE)) {
				return ritorno();
			}
			if (!fuori && ++esule > MAX_ALTRA) {
				// Si è su una trail da troppo per credere ancora all'altra: si riparte da questa.
				esule = 0;
				misurata = false;
				Arrays.fill(toccati, Double.NaN);
				c = 0;
			}
			return verso(d);
		}
		esule = 0;
		if (fuori) {
			double[] n = interno(e);
			if (n[0] * ax + n[1] * az < -0.45) {
				return entraInCurva(e);
			}
			// Fuori di lato: si rientra dalla parte della trail, anche se il centro stimato dice altro.
			double dentro = Math.signum(n[1] * ax - n[0] * az);
			return verso(dentro * Math.max(5, dentro * d));
		}
		if (aperta(d)) {
			return verso(d);
		}
		double alt = Math.tan(Math.toRadians(30)) * TRATTA;
		double scelta = Double.NaN;
		for (double t : new double[]{0, -Math.signum(d) * limite, -alt, alt}) {
			if (aperta(t) && (Double.isNaN(scelta) || Math.abs(t - d) < Math.abs(scelta - d))) {
				scelta = t;
			}
		}
		if (Double.isNaN(scelta) && Math.abs(c) > w / 2) {
			// Chiuso davanti, ma il centro è di lato: prima di credere a una curva si guarda lì.
			for (double g : new double[]{45, 60}) {
				double t = Math.signum(c) * Math.tan(Math.toRadians(g)) * TRATTA;
				if (Double.isNaN(scelta) && aperta(t)) {
					scelta = t;
				}
			}
		}
		if (!Double.isNaN(scelta)) {
			note += String.format(Locale.ROOT, " devio %.1f", scelta);
			return verso(scelta);
		}
		e = orloVicino(true);
		return e == null ? verso(d) : entraInCurva(e);
	}

	private double[] verso(double d) {
		return new double[]{ax * TRATTA - az * d, az * TRATTA + ax * d};
	}

	/** Il filtro avanza di una tratta: il centro ondeggia, l'asse e la larghezza cambiano piano. */
	private void predici() {
		pendenza = 0;
		double l = TRATTA;
		// Il centro in s = 0 avanza con la pendenza: la sua incertezza ne eredita la parte.
		cov[0][0] += 2 * l * cov[0][1] + l * l * cov[1][1] + 4;
		cov[0][1] += l * cov[1][1];
		cov[0][2] += l * cov[1][2];
		cov[1][0] = cov[0][1];
		cov[2][0] = cov[0][2];
		cov[1][1] += 0.02 * 0.02;
		cov[2][2] += 0.04;
	}

	/** L'orlo del lato visto nell'ultima tratta: scarto mediano dal giocatore, NaN se non c'è. */
	private double contatto(int l, double atteso) {
		double[] e = new double[(int) TRATTA + viewRadius + 1];
		double sommaS = 0;
		int n = 0;
		for (int s = -(int) TRATTA; s <= viewRadius; s++) {
			double t = transizione(s, l, atteso);
			// Solo orli di lato: uno di traverso (la fine davanti) non dice dove sta il centro.
			if (!Double.isNaN(t) && Math.abs(versoAsse(s, t)) < 0.6) {
				e[n++] = t;
				sommaS += s;
			}
		}
		if (n < 3) {
			return Double.NaN;
		}
		Arrays.sort(e, 0, n);
		stazione = sommaS / n;
		return e[n / 2];
	}

	/** Un contatto aggiorna il modello. {@code true} = contatto valido. */
	private boolean misura(int l) {
		boolean lontano = Math.abs(c) > w + 4;
		double t = contatto(l, c + l * w);
		if (Double.isNaN(t)) {
			return false;
		}
		double s = stazione;
		double[] h = {1, s, l};
		double[] ph = new double[3];
		double var = 6;
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				ph[i] += cov[i][j] * h[j];
			}
		}
		for (int i = 0; i < 3; i++) {
			var += h[i] * ph[i];
		}
		double scarto = t - (c + pendenza * s + l * w);
		// Più in fuori dell'atteso è un lato aperto; da lontano anche più in dentro: è l'orlo di un'altra trail.
		if ((lontano ? Math.abs(scarto) : l * scarto) > Math.max(APERTURA, 2 * Math.sqrt(var))) {
			return false;
		}
		c += ph[0] / var * scarto;
		pendenza += ph[1] / var * scarto;
		w = Math.max(0.5, w + ph[2] / var * scarto);
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				cov[i][j] -= ph[i] * ph[j] / var;
			}
		}
		return true;
	}

	/** Quanto l'orlo alla stazione {@code s}, lato {@code t}, guarda lungo l'asse: 0 di lato, −1 chiude davanti. */
	private double versoAsse(double s, double t) {
		double[] n = interno(new int[]{(int) Math.round(px + ax * s - az * t), (int) Math.round(pz + az * s + ax * t)});
		return n[0] * ax + n[1] * az;
	}

	/**
	 * Alla stazione {@code s} lungo l'asse, il passaggio trail → NEW andando verso il lato {@code l}, il più vicino a
	 * {@code atteso}; NaN se non se ne vede.
	 */
	private double transizione(double s, int l, double atteso) {
		double best = Double.NaN;
		int fine = (int) Math.min(RAGGIO, 2 * w + 14);
		for (int k = -fine; k < fine; k++) {
			if (lungo(s, l * k) == 2 && lungo(s, l * (k + 1)) == 1 && lungo(s, l * (k + 2)) != 2) {
				double t = l * (k + 0.5);
				if (Double.isNaN(best) || Math.abs(t - atteso) < Math.abs(best - atteso)) {
					best = t;
				}
			}
		}
		return best;
	}

	/** Trail stretta: si punta all'uscita (trail nota con un vicino ignoto) che continua meglio l'asse. */
	private double[] stretta() {
		double[] best = null;
		double costo = Double.MAX_VALUE;
		for (int i = 0; i < mappa.length; i++) {
			if (!uscita(i)) {
				continue;
			}
			double x = x0 + i % LATO, z = z0 + i / LATO;
			double eta = age((int) x, (int) z) / 16;
			double s = (x - px) * ax + (z - pz) * az;
			double[] t = fuoriDa(x, z);
			double coseno = t[0] * ax + t[1] * az;
			// L'asse cambia solo se davanti manca la trail: prima le uscite che lo continuano.
			boolean avanti = coseno > 0.45 && s > -TRATTA - viewRadius;
			if (eta > 40) {
				continue;
			}
			double k = (avanti ? 0 : 1000) + eta + 10 * (1 - coseno) + 0.3 * Math.hypot(x - px, z - pz)
					+ 40 * quanti(tentate, x, z);
			if (k < costo) {
				costo = k;
				best = new double[]{x, z, t[0], t[1], avanti ? 1 : 0};
			}
		}
		if (best != null) {
			// La punta della trail è larga più celle: conta la media di quelle vicine alla migliore.
			double[] m = new double[4];
			int n = 0;
			for (int i = 0; i < mappa.length; i++) {
				double x = x0 + i % LATO, z = z0 + i / LATO;
				if (uscita(i) && Math.hypot(x - best[0], z - best[1]) < 4 && age((int) x, (int) z) < 16 * TRATTA) {
					double[] t = fuoriDa(x, z);
					m[0] += x;
					m[1] += z;
					m[2] += t[0];
					m[3] += t[1];
					n++;
				}
			}
			if (n > 0 && Math.hypot(m[2], m[3]) > 0.5 * n) {
				double l = Math.hypot(m[2], m[3]);
				best = new double[]{m[0] / n, m[1] / n, m[2] / l, m[3] / l, best[4]};
			}
		}
		note = String.format(Locale.ROOT, "%sSLANCIO stretta asse %.0f c %.1f w %.1f", note, gradi(ax, az), c, w);
		if (best == null) {
			return lancio();
		}
		if (best[4] == 0) {
			riparti(best[2], best[3], 0);
			c = -(best[0] - px) * az + (best[1] - pz) * ax;
			note += " CURVA";
		}
		if (cov[1][1] > 0.01) {
			// Asse appena preso da una curva: lo raddrizza la trail che si vede.
			ruota(0.5 * Math.atan2(ax * best[3] - az * best[2], ax * best[2] + az * best[3]));
		}
		double mx = best[2] + ax, mz = best[3] + az;
		double m = Math.hypot(mx, mz);
		double resto = Math.max(3, TRATTA - Math.hypot(best[0] - px, best[1] - pz));
		note += String.format(Locale.ROOT, " uscita %.0f,%.0f t %.0f costo %.1f", best[0] - px, best[1] - pz,
				gradi(best[2], best[3]), costo);
		return new double[]{best[0] - px + mx / m * resto, best[1] - pz + mz / m * resto};
	}

	// ---- RITORNO

	/** Indietro all'ultimo punto del volo sulla trail: insistere in avanti senza vederla porta solo più lontano. */
	private double[] ritorno() {
		boolean arrivato = suTrail(px, pz) || stato == Stato.RITORNO && ++tratteRitorno > MAX_RITORNO;
		if (!arrivato) {
			int[] e = orloVicino(false);
			arrivato = stato == Stato.RITORNO && e != null && Math.hypot(e[0] - px, e[1] - pz) < 6;
		}
		if (!arrivato) {
			tratteRitorno = stato == Stato.RITORNO ? tratteRitorno : 0;
			stato = Stato.RITORNO;
			note += String.format(Locale.ROOT, " | RITORNO a %.0f,%.0f", buonoX - px, buonoZ - pz);
			return new double[]{buonoX - px, buonoZ - pz};
		}
		stato = Stato.SLANCIO;
		esule = 0;
		diFila = 0;
		int volte = 0;
		for (double[] q : persi) {
			volte += Math.hypot(q[0] - buonoX, q[1] - buonoZ) < 15 ? 1 : 0;
		}
		persi.add(new double[]{buonoX, buonoZ});
		note += " | TORNATO " + volte;
		int[] e = orloVicino(true);
		if (volte < 2 && e != null) {
			// Dove si era persa c'è un orlo davanti: lo si segue, la seconda volta dall'altra parte.
			vietato = volte == 0 ? 0 : scelto;
			return entraInCurva(e);
		}
		if (volte < 4) {
			return lancio();
		}
		persi.clear();
		tentate.clear();
		lato = -lato;
		return slancio();
	}

	// ---- CURVA

	private double[] entraInCurva(int[] e) {
		stato = Stato.CURVA;
		fronte = e;
		orlo = e;
		senso = 0;
		tratteCurva = 0;
		lungoPrima = 0;
		fermo = 0;
		a0x = ax;
		a0z = az;
		tx = ax;
		tz = az;
		double[] d = curva();
		vietato = 0;
		return d;
	}

	/** Segue l'orlo esterno dal lato {@link #senso}. */
	private double[] curva() {
		tratteCurva++;
		for (int giro = 0; giro < 3; giro++) {
			int[] e = orloDi(orlo);
			if (e == null) {
				break;
			}
			Braccio piu = braccio(e, 1);
			Braccio meno = braccio(e, -1);
			boolean noPiu = chiuso(piu) || vietato > 0;
			boolean noMeno = chiuso(meno) || vietato < 0;
			if (senso == 0) {
				if (noPiu && noMeno) {
					break;
				}
				double vPiu = noPiu ? -9 : voto(piu, 1);
				double vMeno = noMeno ? -9 : voto(meno, -1);
				senso = vPiu >= vMeno ? 1 : -1;
				scelto = senso;
				Braccio b = senso > 0 ? piu : meno;
				ultimoFx = b.fx;
				ultimoFz = b.fz;
				note += String.format(Locale.ROOT, " | CURVA + %.0f v %.1f, - %.0f v %.1f", gradi(piu.tx, piu.tz), vPiu,
						gradi(meno.tx, meno.tz), vMeno);
			} else if ((senso > 0 ? noPiu : noMeno) || bloccato(senso > 0 ? piu : meno)) {
				Braccio b = senso > 0 ? piu : meno;
				fermo = 0;
				lungoPrima = 0;
				vicoli.add(new double[]{b.fx, b.fz});
				note += String.format(Locale.ROOT, " | vicolo %.0f,%.0f", b.fx - px, b.fz - pz);
				senso = 0;
				orlo = fronte;
				tx = a0x;
				tz = a0z;
				continue;
			}
			return segui(senso > 0 ? piu : meno);
		}
		note += " | nessun lato";
		return lancio();
	}

	/** Tre direzioni di fila senza che l'orlo seguito avanzi, e il giocatore fuori: da questa parte non si passa. */
	private boolean bloccato(Braccio b) {
		boolean uguale = tratteCurva > 1 && Math.hypot(b.fx - ultimoFx, b.fz - ultimoFz) < 3;
		fermo = uguale ? fermo + 1 : 0;
		ultimoFx = b.fx;
		ultimoFz = b.fz;
		return fermo >= 3 && stato(px, pz) == 1;
	}

	private double[] segui(Braccio b) {
		double inX = -senso * b.tz, inZ = senso * b.tx;
		double avanzo = (b.fx - px) * b.tx + (b.fz - pz) * b.tz;
		double girato = senso * Math.toDegrees(Math.atan2(tx * b.tz - tz * b.tx, tx * b.tx + tz * b.tz));
		note += String.format(Locale.ROOT, " | CURVA senso %d F %.0f,%.0f t %.0f lungo %d", senso, b.fx - px, b.fz - pz,
				gradi(b.tx, b.tz), b.lungo);
		double fuoriDi = -((px - b.fx) * inX + (pz - b.fz) * inZ);
		if (fermo == 1 && avanzo < -4 && avanzo > -16 && fuoriDi > 0 && fuoriDi < 10 && stato(px, pz) == 1) {
			// L'estremo è appena dietro e non avanza: più avanti l'orlo è rientrato oltre la vista.
			note += " rientro";
			return new double[]{b.tx * 0.5 + inX * 0.87, b.tz * 0.5 + inZ * 0.87};
		}
		// Da fuori non si chiude mai la curva: si torna all'estremo noto.
		boolean perso = (avanzo < -4 || fermo >= 3) && stato(px, pz) == 2;
		if (tratteCurva > 1 && (girato < -30 && stato(px, pz) == 2 || perso) || b.dritto || tratteCurva > MAX_CURVA) {
			double nx = b.tx, nz = b.tz;
			if (nx * a0x + nz * a0z > 0.91) {
				// L'orlo è tornato lungo l'asse di prima: era un'ondulazione, non una curva.
				nx = a0x;
				nz = a0z;
			} else if (girato < -30 && !b.dritto && lungoPrima >= 8) {
				// L'orlo scappa verso fuori: è un lato che si apre, non la curva.
				nx = tx;
				nz = tz;
			}
			riparti(nx, nz, senso);
			// Il centro sta a mezza larghezza dall'orlo seguito.
			c = -(b.fx + inX * w - px) * az + (b.fz + inZ * w - pz) * ax;
			if (!misurata) {
				toccati[senso > 0 ? 0 : 1] = c - senso * w;
			}
			note += String.format(Locale.ROOT, " fine asse %.0f c %.1f", gradi(ax, az), c);
			double limite = Math.tan(Math.toRadians(RIENTRO)) * TRATTA;
			return verso(Math.max(-limite, Math.min(limite, c)));
		}
		tx = b.tx;
		tz = b.tz;
		lungoPrima = b.lungo;
		orlo = new int[]{b.codaX, b.codaZ};
		double dentro = Math.min(w, viewRadius - 2);
		double resto = Math.max(3, TRATTA - Math.hypot(b.fx - px, b.fz - pz));
		return new double[]{b.fx - px + b.tx * resto + inX * dentro, b.fz - pz + b.tz * resto + inZ * dentro};
	}

	/** Torna allo slancio con un asse nuovo; {@code verso} è il lato da cui cominciare la deriva. */
	private void riparti(double nx, double nz, int verso) {
		double l = Math.hypot(nx, nz);
		ax = nx / l;
		az = nz / l;
		stato = Stato.SLANCIO;
		tratteIndietro = 0;
		if (verso != 0) {
			lato = verso;
		}
		incerto(3, 0.17, Math.sqrt(cov[2][2]));
		Arrays.fill(toccati, Double.NaN);
		esplorate = 0;
		esule = 0;
	}

	/** Quanto un lato promette: in avanti sì, all'indietro no; un lato senza orlo dove era atteso è aperto. */
	private double voto(Braccio b, int l) {
		double v = 1.5 * (b.tx * a0x + b.tz * a0z);
		int visti = 0, aperti = 0;
		for (int s = -(int) TRATTA; s <= 0; s++) {
			double sx = (fronte[0] - px) * ax + (fronte[1] - pz) * az + s;
			if (!Double.isNaN(transizione(sx, l, c + l * w))) {
				visti++;
			}
			if (cov[2][2] <= 4 && lungo(sx, c + l * (w + 3)) == 2) {
				aperti++;
			}
		}
		return v + (aperti >= 3 ? 1 : 0) - (visti >= 3 && aperti < 3 ? 1 : 0) - 0.3 * Math.signum(c) * l;
	}

	private boolean chiuso(Braccio b) {
		return vicino(vicoli, b.fx, b.fz) || indietro(b.fx + b.tx * 8, b.fz + b.tz * 8, b.tx, b.tz, -0.8);
	}

	/** Un estremo dell'orlo noto: la cella, la tangente, quanto è lungo e la cella da cui riprenderlo alla prossima. */
	private record Braccio(double fx, double fz, double tx, double tz, int lungo, boolean dritto, int codaX, int codaZ) {
	}

	/** L'orlo da {@code e} nel verso che tiene la trail dal lato {@code l}, fino a dove è noto. */
	private Braccio braccio(int[] e, int l) {
		double[] n = interno(e);
		double ux = l * n[1], uz = -l * n[0];
		int start = indice(e[0], e[1]);
		Arrays.fill(dist, -1);
		dist[start] = 0;
		padre[start] = -1;
		int testa = 0, fine = 0;
		coda[fine++] = start;
		int ultimo = start;
		while (testa < fine) {
			int i = coda[testa++];
			int x = i % LATO, z = i / LATO;
			if (dist[i] > dist[ultimo]) {
				ultimo = i;
			}
			for (int k = 0; k < 8; k++) {
				int xx = x + DX[k], zz = z + DZ[k];
				if (xx < 1 || zz < 1 || xx >= LATO - 1 || zz >= LATO - 1) {
					continue;
				}
				int j = zz * LATO + xx;
				if (dist[j] >= 0 || !bordo(j)) {
					continue;
				}
				// Solo il braccio voluto: vicino alla partenza si scarta l'altra metà.
				double d = (xx + x0 - e[0]) * ux + (zz + z0 - e[1]) * uz;
				if (dist[i] < 4 && d < 0) {
					continue;
				}
				dist[j] = dist[i] + 1;
				padre[j] = i;
				coda[fine++] = j;
			}
		}
		int lungo = dist[ultimo];
		int fx = x0 + ultimo % LATO, fz = z0 + ultimo / LATO;
		double tgx = ux, tgz = uz;
		int dietro = ultimo;
		for (int k = 0; k < 8 && padre[dietro] >= 0; k++) {
			dietro = padre[dietro];
		}
		if (lungo >= 3) {
			tgx = fx - (x0 + dietro % LATO);
			tgz = fz - (z0 + dietro / LATO);
			double m = Math.hypot(tgx, tgz);
			if (m < 1) {
				tgx = ux;
				tgz = uz;
			} else {
				tgx /= m;
				tgz /= m;
			}
		}
		// Dritto: gli ultimi DRITTO chunk dell'orlo stanno vicino alla loro corda, che allora dà la tangente.
		boolean dritto = false;
		int ancora = ultimo;
		for (int k = 0; k < DRITTO + 5 && padre[ancora] >= 0; k++) {
			ancora = padre[ancora];
		}
		if (lungo >= DRITTO) {
			double qx = x0 + ancora % LATO, qz = z0 + ancora / LATO;
			double m = Math.hypot(fx - qx, fz - qz);
			dritto = m > DRITTO * 0.7;
			for (int i = ultimo; i != ancora && dritto; i = padre[i]) {
				double d = ((x0 + i % LATO - qx) * (fz - qz) - (z0 + i / LATO - qz) * (fx - qx)) / m;
				dritto = Math.abs(d) <= SCARTO;
			}
			if (dritto) {
				tgx = (fx - qx) / m;
				tgz = (fz - qz) / m;
			}
		}
		return new Braccio(fx, fz, tgx, tgz, lungo, dritto, x0 + ancora % LATO, z0 + ancora / LATO);
	}

	// ---- LANCIO

	/** Verso l'uscita mai vista più vicina e recente; senza uscite si oscilla attorno all'ultimo punto sulla trail. */
	private double[] lancio() {
		stato = Stato.LANCIO;
		if (++diFila > MAX_LANCI && stato(px, pz) == 1) {
			// Nessuna uscita porta da qualche parte.
			return ritorno();
		}
		double[] best = null;
		double costo = Double.MAX_VALUE;
		for (int i = 0; i < mappa.length; i++) {
			if (!uscita(i)) {
				continue;
			}
			double x = x0 + i % LATO, z = z0 + i / LATO;
			double d = Math.hypot(x - px, z - pz);
			double k = d + 0.5 * age((int) x, (int) z) / 16 + 40 * quanti(tentate, x, z);
			if (k >= costo || d < 3) {
				continue;
			}
			double[] t = fuoriDa(x, z);
			// Sulla stretta un'uscita è davvero mai vista; sulla larga può essere il fianco della trail già fatta.
			if (sottile() || !indietro(x, z, t[0], t[1], -0.8)) {
				costo = k;
				best = new double[]{x, z, t[0], t[1]};
			}
		}
		if (best != null) {
			tx = best[2];
			tz = best[3];
			tentate.add(new double[]{best[0], best[1]});
			double resto = Math.max(4, TRATTA - Math.hypot(best[0] - px, best[1] - pz));
			note += String.format(Locale.ROOT, " | LANCIO uscita %.0f,%.0f t %.0f costo %.1f", best[0] - px, best[1] - pz,
					gradi(tx, tz), costo);
			return new double[]{best[0] - px + tx * resto, best[1] - pz + tz * resto};
		}
		if (bersaglio == null || Math.hypot(bersaglio[0] - px, bersaglio[1] - pz) < 0.6 * TRATTA) {
			lanci++;
			double ampio = TRATTA * ((lanci + 1) / 2) * (lanci % 2 == 0 ? -1 : 1) * (senso == 0 ? lato : senso);
			bersaglio = new double[]{buonoX + ax * 6 - az * ampio, buonoZ + az * 6 + ax * ampio};
		}
		tx = bersaglio[0] - px;
		tz = bersaglio[1] - pz;
		note += String.format(Locale.ROOT, " | LANCIO %d verso %.0f,%.0f", lanci, tx, tz);
		double m = Math.max(1e-6, Math.hypot(tx, tz));
		tx /= m;
		tz /= m;
		return new double[]{tx, tz};
	}

	/** Arrivati con un lancio: sulla trail si riparte nel verso del lancio, altrimenti se ne fa un altro. */
	private double[] dopoLancio() {
		if (!ritrovata()) {
			return lancio();
		}
		lanci = 0;
		bersaglio = null;
		diFila = 0;
		riparti(tx, tz, 0);
		c = 0;
		note = "RIPRESA ";
		return slancio();
	}

	/** Sulla trail larga il giocatore ci sta sopra; quella stretta basta averne viste celle nuove nell'ultima tratta. */
	private boolean ritrovata() {
		if (!sottile()) {
			return stato(px, pz) == 2;
		}
		int nuove = 0;
		for (int i = 0; i < mappa.length; i++) {
			nuove += mappa[i] == 2 && age(x0 + i % LATO, z0 + i / LATO) < 16 * TRATTA ? 1 : 0;
		}
		return nuove >= 3;
	}

	/** Il punto è sulla trail; quella stretta basta averla vicina. */
	private boolean suTrail(double x, double z) {
		int raggio = sottile() ? viewRadius / 2 : 0;
		for (int dz = -raggio; dz <= raggio; dz++) {
			for (int dx = -raggio; dx <= raggio; dx++) {
				if (stato(x + dx, z + dz) == 2) {
					return true;
				}
			}
		}
		return false;
	}

	/** I due orli si vedono insieme dal centro. */
	private boolean sottile() {
		return w + 1.5 <= viewRadius && cov[2][2] <= 2.5;
	}

	// ---- Mappa locale e attrezzi

	/** Copia i dintorni; le macchie di trail troppo piccole per essere la trail diventano NEW. */
	private void leggi(NavContext ctx) {
		x0 = (int) Math.round(px) - RAGGIO;
		z0 = (int) Math.round(pz) - RAGGIO;
		for (int z = 0; z < LATO; z++) {
			for (int x = 0; x < LATO; x++) {
				boolean vista = seen.containsKey(TrailChunkLog.pack(x0 + x, z0 + z));
				mappa[z * LATO + x] = (byte) (vista ? 2 : cell(ctx, x0 + x, z0 + z));
			}
		}
		double soglia = avviato ? Math.min(60, Math.max(12, 6 * w)) : 12;
		Arrays.fill(dist, -1);
		for (int i = 0; i < mappa.length; i++) {
			if (mappa[i] != 2 || dist[i] >= 0) {
				continue;
			}
			int testa = 0, fine = 0;
			coda[fine++] = i;
			dist[i] = 0;
			while (testa < fine) {
				int q = coda[testa++];
				for (int k = 0; k < 8; k++) {
					int x = q % LATO + DX[k], z = q / LATO + DZ[k];
					int j = z * LATO + x;
					if (x >= 0 && z >= 0 && x < LATO && z < LATO && mappa[j] == 2 && dist[j] < 0) {
						dist[j] = 0;
						coda[fine++] = j;
					}
				}
			}
			// Una macchia vista per intero deve essere grande; a una che continua oltre il visto basta meno.
			double minimo = soglia;
			for (int k = 0; k < fine && minimo == soglia; k++) {
				minimo = uscita(coda[k]) ? Math.max(12, soglia / 3) : soglia;
			}
			for (int k = 0; k < fine && fine < minimo; k++) {
				mappa[coda[k]] = 1;
			}
		}
	}

	private int indice(int x, int z) {
		return (z - z0) * LATO + x - x0;
	}

	private int stato(double x, double z) {
		int i = (int) Math.round(x) - x0, j = (int) Math.round(z) - z0;
		return i < 0 || j < 0 || i >= LATO || j >= LATO ? 0 : mappa[j * LATO + i];
	}

	/** La cella a {@code s} chunk lungo l'asse e {@code t} di lato dal giocatore. */
	private int lungo(double s, double t) {
		return stato(px + ax * s - az * t, pz + az * s + ax * t);
	}

	private boolean vicino(int i, int valore) {
		return mappa[i + 1] == valore || mappa[i - 1] == valore || mappa[i + LATO] == valore || mappa[i - LATO] == valore;
	}

	private boolean interna(int i) {
		int x = i % LATO, z = i / LATO;
		return x > 0 && z > 0 && x < LATO - 1 && z < LATO - 1;
	}

	private boolean bordo(int i) {
		return mappa[i] == 2 && interna(i) && vicino(i, 1);
	}

	private boolean uscita(int i) {
		return mappa[i] == 2 && interna(i) && vicino(i, 0);
	}

	/** La direzione della tratta con deriva {@code d} non finisce contro NEW già visto (3 raggi, almeno 2 liberi). */
	private boolean aperta(double d) {
		double[] v = verso(d);
		double l = Math.hypot(v[0], v[1]);
		double ux = v[0] / l, uz = v[1] / l;
		int chiusi = 0;
		for (int r = -1; r <= 1; r++) {
			int ultimo = 0;
			for (int k = 1; k <= TRATTA; k++) {
				int s = stato(px + ux * k - uz * r, pz + uz * k + ux * r);
				ultimo = s == 0 ? ultimo : s;
			}
			chiusi += ultimo == 1 ? 1 : 0;
		}
		return chiusi < 2;
	}

	/** La cella di orlo più vicina al giocatore; {@code davanti}: solo quelle oltre il giocatore lungo l'asse. */
	private int[] orloVicino(boolean davanti) {
		return orloPiuVicino(px, pz, davanti);
	}

	/** La cella stessa se è ancora un orlo, altrimenti la più vicina a lei. */
	private int[] orloDi(int[] e) {
		return orloPiuVicino(e[0], e[1], false);
	}

	private int[] orloPiuVicino(double x, double z, boolean davanti) {
		double best = 20 * 20;
		int[] out = null;
		for (int i = 0; i < mappa.length; i++) {
			double dx = x0 + i % LATO - x, dz = z0 + i / LATO - z;
			double d = dx * dx + dz * dz;
			if (d < best && bordo(i) && (!davanti || dx * ax + dz * az > 0)) {
				best = d;
				out = new int[]{x0 + i % LATO, z0 + i / LATO};
			}
		}
		return out;
	}

	/** Verso l'interno della trail in una cella di orlo (versore). */
	private double[] interno(int[] e) {
		double tX = 0, tZ = 0, nX = 0, nZ = 0;
		int nt = 0, nn = 0;
		for (int dz = -3; dz <= 3; dz++) {
			for (int dx = -3; dx <= 3; dx++) {
				int s = stato(e[0] + dx, e[1] + dz);
				if (s == 2) {
					tX += dx;
					tZ += dz;
					nt++;
				} else if (s == 1) {
					nX += dx;
					nZ += dz;
					nn++;
				}
			}
		}
		double x = tX / nt - nX / nn, z = tZ / nt - nZ / nn;
		double l = Math.hypot(x, z);
		return l < 1e-6 ? new double[]{-ax, -az} : new double[]{x / l, z / l};
	}

	/** Il verso in cui la trail nota attorno a {@code (x, z)} finisce lì (versore). */
	private double[] fuoriDa(double x, double z) {
		double sx = 0, sz = 0;
		for (int dz = -7; dz <= 7; dz++) {
			for (int dx = -7; dx <= 7; dx++) {
				if (stato(x + dx, z + dz) == 2) {
					sx -= dx;
					sz -= dz;
				}
			}
		}
		double l = Math.hypot(sx, sz);
		return l < 1e-6 ? new double[]{ax, az} : new double[]{sx / l, sz / l};
	}

	/** Il punto è nella fascia della trail già fatta e la direzione la ripercorre al contrario. */
	private boolean indietro(double x, double z, double ux, double uz, double coseno) {
		for (double[] f : fatta) {
			double dx = x - f[0], dz = z - f[1];
			if (ux * f[2] + uz * f[3] < coseno && Math.abs(dx * f[2] + dz * f[3]) <= TRATTA * 0.65
					&& Math.abs(dz * f[2] - dx * f[3]) <= w + 6) {
				return true;
			}
		}
		return false;
	}

	private static boolean vicino(List<double[]> punti, double x, double z) {
		return quanti(punti, x, z) > 0;
	}

	/** Quanti punti della lista stanno entro 6 chunk. */
	private static int quanti(List<double[]> punti, double x, double z) {
		int n = 0;
		for (double[] v : punti) {
			n += Math.hypot(x - v[0], z - v[1]) < 6 ? 1 : 0;
		}
		return n;
	}

	private void ruota(double a) {
		double x = ax * Math.cos(a) - az * Math.sin(a);
		az = ax * Math.sin(a) + az * Math.cos(a);
		ax = x;
	}

	private static double gradi(double x, double z) {
		return Math.toDegrees(Math.atan2(z, x));
	}
}
