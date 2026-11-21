package com.teoe.map.nav;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import org.jetbrains.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * La geometria dei goal delle azioni di navigazione nello spazio di una vista, calcolata una volta e tenuta finché
 * l'azione resta in coda (WP-77). Java puro, non thread-safe: render thread (una per {@link NavLayer}, condivisa da
 * mappa e minimappa; il menu e la rotellina la usano dal main thread del client, che è lo stesso).
 * <p>
 * <b>Chiave:</b> la lista dei waypoint per identità. {@link NavTask} è immutabile e l'avanzamento, il colore e gli altri
 * {@code with…} ne creano una copia con la <b>stessa</b> lista ({@code List.copyOf} di una lista immutabile la
 * restituisce com'è): la geometria dei goal rimasti si riusa senza ricalcolarla. Togliere un goal
 * ({@link NavTask#withoutGoal}) crea una lista nuova, quindi una geometria nuova. La geometria ricorda anche lo spazio
 * della vista (×1, o ×8 per il Nether nell'overlay): se cambia si ricalcola.
 * <p>
 * <b>Contenuto</b> ({@link Geometry}): posizione di ogni goal nello spazio della vista, in chunk (array di
 * {@code double}, niente oggetti per goal), e il riquadro che li contiene. Per livello di dettaglio, al bisogno
 * ({@link Level}): i goal tenuti, i tratti della linea tra i goal tenuti (allineati uniti, doppioni tolti) e i riquadri
 * di blocchi di {@link #BLOCK} goal tenuti e di {@link #BLOCK} tratti consecutivi.
 * <p>
 * <b>Livelli</b> ({@link #levelFor(Camera)}): al livello L0 della piramide dei tile ({@link Camera#level()}) uno solo,
 * {@link #ALL}, con <b>tutti</b> i goal; più lontano uno per potenza di 2 dei pixel per chunk, il livello {@code L} vale
 * per gli zoom con {@code 2^(L-1) < pixel per chunk ≤ 2^L}. Al livello {@code L} si tiene un goal se dista almeno
 * {@link NavLayer#MIN_SPACING} px dall'ultimo tenuto della stessa azione a {@code 2^L} pixel per chunk (la regola di
 * prima del WP-77, che però cambiava a ogni frame dello zoom e valeva anche a L0): allo zoom attuale i goal tenuti
 * distano quindi da metà a tutto {@code MIN_SPACING}. Il primo e l'ultimo goal sono sempre tenuti. I goal tenuti si
 * contano dal primo goal dell'azione, non dal goal corrente: così non cambiano quando l'azione avanza (il goal corrente
 * si aggiunge al frame, {@link NavDrawPlan}). Ogni geometria tiene al massimo {@link #MAX_LEVELS} livelli, gli ultimi
 * usati.
 * <p>
 * <b>Pulizia:</b> {@link #sweep} toglie le geometrie non usate da {@link #STALE_SWEEPS} passate (azioni finite,
 * annullate o tolte dalla coda).
 */
final class NavGeometryCache {
	/** Goal tenuti, e tratti, per blocco con riquadro. */
	static final int BLOCK = 64;
	/** I livelli tenuti per geometria. */
	static final int MAX_LEVELS = 4;
	/** Il livello più basso (zoom più lontano) e il più alto: oltre si usa il limite. */
	static final int MIN_LEVEL = -16;
	static final int MAX_LEVEL = 6;
	/**
	 * Il livello con tutti i goal, per lo zoom a L0 della piramide: non dipende dallo zoom (tratti uniti e doppioni
	 * guardati alla scala di {@link #MAX_LEVEL}, cioè solo quelli che coincidono davvero).
	 */
	static final int ALL = MAX_LEVEL + 1;
	/** Distanza massima, in pixel del livello, di un goal dalla retta di un tratto perché il tratto lo comprenda. */
	static final double COLLINEAR_TOLERANCE = 0.25;
	/** Ogni quante chiamate di {@link #sweep} si puliscono le geometrie. */
	private static final int SWEEP_EVERY = 256;
	/** Le passate senza uso dopo cui una geometria si toglie. */
	static final int STALE_SWEEPS = 2;

	private final Map<List<BlockXZ>, Geometry> geometries = new IdentityHashMap<>();
	private long clock;
	private int sweeps;

	/** Le geometrie in cache (test). */
	int size() {
		return geometries.size();
	}

	/** L'orologio della cache: le chiamate di {@link #sweep}. */
	long now() {
		return clock;
	}

	/**
	 * La geometria dei goal di {@code t} nello spazio di {@code view}, dalla cache se c'è (stessa lista di waypoint e
	 * stesso spazio della vista); {@code null} se la dimensione dell'azione non si mostra nella vista.
	 */
	@Nullable Geometry get(NavTask t, MapView view) {
		double[] o = view.toViewSpace(t.dim(), 0, 0);
		double[] u = view.toViewSpace(t.dim(), 1, 1);
		if (o == null || u == null) {
			return null;
		}
		double sx = u[0] - o[0];
		double sz = u[1] - o[1];
		List<BlockXZ> wp = t.waypoints();
		Geometry g = geometries.get(wp);
		if (g == null || !g.sameSpace(o[0], o[1], sx, sz)) {
			g = new Geometry(wp, o[0], o[1], sx, sz);
			geometries.put(wp, g);
		}
		g.lastUsed = clock;
		return g;
	}

	/**
	 * Un frame: avanza l'orologio della cache e ogni {@link #SWEEP_EVERY} chiamate toglie le geometrie non usate nelle
	 * ultime {@link #STALE_SWEEPS} passate.
	 */
	void sweep() {
		clock++;
		if (++sweeps < SWEEP_EVERY) {
			return;
		}
		sweeps = 0;
		long limit = clock - (long) SWEEP_EVERY * STALE_SWEEPS;
		Iterator<Geometry> it = geometries.values().iterator();
		while (it.hasNext()) {
			if (it.next().lastUsed < limit) {
				it.remove();
			}
		}
	}

	/**
	 * Il livello di dettaglio per lo zoom di {@code cam}: {@link #ALL} (tutti i goal) a L0 della piramide dei tile, se no
	 * {@link #levelFor(double)}.
	 */
	static int levelFor(Camera cam) {
		return cam.level() == 0 ? ALL : levelFor(cam.pixelsPerChunk());
	}

	/** Il livello di dettaglio per {@code pixelsPerChunk}: il più piccolo {@code L} con {@code 2^L ≥ pixelsPerChunk}. */
	static int levelFor(double pixelsPerChunk) {
		if (!(pixelsPerChunk > 0)) {
			return MIN_LEVEL;
		}
		int l = Math.getExponent(pixelsPerChunk);
		if (pixelsPerChunk > Math.scalb(1.0, l)) {
			l++;
		}
		return Math.clamp(l, MIN_LEVEL, MAX_LEVEL);
	}

	/**
	 * Le posizioni dei goal di un'azione nello spazio di una vista, in chunk: {@code x = ox + sx · blocco / 16}, lo
	 * stesso valore di {@link MapView#toViewSpace} (le scale sono potenze di 2: il prodotto è esatto).
	 */
	static final class Geometry {
		final double[] x;
		final double[] z;
		final double minX;
		final double minZ;
		final double maxX;
		final double maxZ;
		private final double ox;
		private final double oz;
		private final double sx;
		private final double sz;
		private final Level[] levels = new Level[MAX_LEVELS];
		long lastUsed;
		/** Quante volte si sono calcolati i livelli (test). */
		int levelBuilds;

		Geometry(List<BlockXZ> wp, double ox, double oz, double sx, double sz) {
			this.ox = ox;
			this.oz = oz;
			this.sx = sx;
			this.sz = sz;
			int n = wp.size();
			x = new double[n];
			z = new double[n];
			double minX = Double.POSITIVE_INFINITY;
			double minZ = Double.POSITIVE_INFINITY;
			double maxX = Double.NEGATIVE_INFINITY;
			double maxZ = Double.NEGATIVE_INFINITY;
			for (int i = 0; i < n; i++) {
				BlockXZ b = wp.get(i);
				double gx = ox + sx * (b.x() / 16.0);
				double gz = oz + sz * (b.z() / 16.0);
				x[i] = gx;
				z[i] = gz;
				minX = Math.min(minX, gx);
				minZ = Math.min(minZ, gz);
				maxX = Math.max(maxX, gx);
				maxZ = Math.max(maxZ, gz);
			}
			this.minX = minX;
			this.minZ = minZ;
			this.maxX = maxX;
			this.maxZ = maxZ;
		}

		int size() {
			return x.length;
		}

		boolean sameSpace(double ox, double oz, double sx, double sz) {
			return this.ox == ox && this.oz == oz && this.sx == sx && this.sz == sz;
		}

		/** Il livello {@code level}, calcolato al primo uso; si tengono gli ultimi {@link #MAX_LEVELS} usati. */
		Level level(int level, long now) {
			return level(level, now, true);
		}

		/**
		 * Il livello {@code level}; se non è ancora calcolato e {@code mayBuild} è falso, il livello già calcolato più
		 * vicino (si calcola comunque se non ce n'è nessuno). Così un cambio di zoom con tante azioni grandi calcola i
		 * livelli nuovi in più frame ({@link NavDrawPlan#LEVEL_BUILD_BUDGET}).
		 */
		Level level(int level, long now, boolean mayBuild) {
			int oldest = 0;
			Level nearest = null;
			for (int i = 0; i < levels.length; i++) {
				Level l = levels[i];
				if (l != null && l.level == level) {
					l.lastUsed = now;
					return l;
				}
				if (l == null) {
					oldest = i;
					break;
				}
				// al posto di un livello diradato non si usa quello con tutti i goal (troppi da lontano)
				boolean candidate = l.level != ALL || level == ALL;
				if (candidate && (nearest == null || Math.abs(l.level - level) < Math.abs(nearest.level - level))) {
					nearest = l;
				}
				if (l.lastUsed < levels[oldest].lastUsed) {
					oldest = i;
				}
			}
			if (!mayBuild && nearest != null) {
				nearest.lastUsed = now;
				return nearest;
			}
			Level l = new Level(this, level);
			l.lastUsed = now;
			levels[oldest] = l;
			levelBuilds++;
			return l;
		}
	}

	/**
	 * Un livello di dettaglio di una geometria: i goal tenuti ({@link #kept}, indici crescenti, il primo e l'ultimo
	 * goal sempre; tutti a {@link #ALL}), i tratti della linea tra goal tenuti consecutivi e i riquadri dei blocchi.
	 * <p>
	 * <b>Tratti</b> ({@link #segA}, {@link #segB}: indici dei goal agli estremi, crescenti): un tratto unisce goal tenuti
	 * consecutivi; più tratti allineati (ogni goal entro {@link #COLLINEAR_TOLERANCE} px del livello dalla retta del primo,
	 * sempre in avanti) diventano uno solo, come le righe di una scansione d'area. Di due tratti con gli estremi negli
	 * stessi pixel del livello (in qualsiasi verso) si tiene solo l'ultimo: si disegnerebbero uguali (le spire di una
	 * spirale da lontano). Si tiene l'ultimo perché quando l'azione avanza i tratti prima del goal corrente non si
	 * disegnano più e quello che resta deve coprire anche i doppioni tolti.
	 */
	static final class Level {
		final int level;
		/** Pixel per chunk del livello, {@code 2^level} ({@code 2^MAX_LEVEL} per {@link #ALL}). */
		final double scale;
		/** Distanza minima, in pixel del livello, tra due goal tenuti: {@link NavLayer#MIN_SPACING}, 0 per {@link #ALL}. */
		final double spacing;
		final int[] kept;
		final int keptCount;
		final int[] segA;
		final int[] segB;
		final int segCount;
		/** I riquadri dei blocchi di {@link #BLOCK} goal tenuti, nello spazio della vista: minX, minZ, maxX, maxZ. */
		final double[] keptBoxes;
		/** I riquadri dei blocchi di {@link #BLOCK} tratti. */
		final double[] segBoxes;
		long lastUsed;

		Level(Geometry g, int level) {
			this.level = level;
			this.scale = Math.scalb(1.0, Math.min(level, MAX_LEVEL));
			this.spacing = level == ALL ? 0 : NavLayer.MIN_SPACING;
			int n = g.size();
			double[] x = g.x;
			double[] z = g.z;

			// goal tenuti: almeno spacing px dall'ultimo tenuto a 2^level px per chunk (tutti con 0); primo e ultimo sempre
			int[] k = new int[n];
			int kc = 0;
			k[kc++] = 0;
			double min2 = spacing * spacing;
			int last = 0;
			for (int i = 1; i < n; i++) {
				double dx = (x[i] - x[last]) * scale;
				double dz = (z[i] - z[last]) * scale;
				if (dx * dx + dz * dz >= min2) {
					k[kc++] = i;
					last = i;
				}
			}
			if (k[kc - 1] != n - 1) {
				k[kc++] = n - 1;
			}
			this.kept = trim(k, kc);
			this.keptCount = kc;

			// tratti tra goal tenuti consecutivi, allineati uniti
			int[] a = new int[Math.max(1, kc - 1)];
			int[] b = new int[a.length];
			int sc = 0;
			int p = 0;
			while (p < kc - 1) {
				int start = kept[p];
				int end = kept[p + 1];
				double ux = (x[end] - x[start]) * scale;
				double uz = (z[end] - z[start]) * scale;
				double len = Math.sqrt(ux * ux + uz * uz);
				int q = p + 1;
				if (len > 0) {
					ux /= len;
					uz /= len;
					double along = len;
					while (q < kc - 1) {
						int next = kept[q + 1];
						double vx = (x[next] - x[start]) * scale;
						double vz = (z[next] - z[start]) * scale;
						double t = vx * ux + vz * uz;
						double off = Math.abs(vx * uz - vz * ux);
						if (t <= along || off > COLLINEAR_TOLERANCE) {
							break;
						}
						along = t;
						q++;
					}
				}
				a[sc] = start;
				b[sc] = kept[q];
				sc++;
				p = q;
			}

			// doppioni (stessi pixel del livello agli estremi): si tiene l'ultimo
			// (tabella a indirizzamento aperto sugli estremi impacchettati: niente oggetti per tratto)
			long[] keyA = new long[sc];
			long[] keyB = new long[sc];
			int mask = Integer.highestOneBit(Math.max(2, sc) * 2) * 2 - 1;
			int[] table = new int[mask + 1]; // 0 = vuota, altrimenti posizione del tratto + 1
			boolean[] drop = new boolean[sc];
			int dropped = 0;
			for (int i = sc - 1; i >= 0; i--) {
				long ka = pack(x[a[i]], z[a[i]]);
				long kb = pack(x[b[i]], z[b[i]]);
				if (ka > kb) { // senza verso
					long tmp = ka;
					ka = kb;
					kb = tmp;
				}
				keyA[i] = ka;
				keyB[i] = kb;
				int h = (int) (mix(ka * 0x9E3779B97F4A7C15L + kb) & mask);
				boolean dup = false;
				while (table[h] != 0) {
					int o = table[h] - 1;
					if (keyA[o] == ka && keyB[o] == kb) {
						dup = true;
						break;
					}
					h = (h + 1) & mask;
				}
				if (dup) {
					drop[i] = true;
					dropped++;
				} else {
					table[h] = i + 1;
				}
			}
			int count = sc - dropped;
			int[] sa = new int[count];
			int[] sb = new int[count];
			int j = 0;
			for (int i = 0; i < sc; i++) {
				if (!drop[i]) {
					sa[j] = a[i];
					sb[j] = b[i];
					j++;
				}
			}
			this.segA = sa;
			this.segB = sb;
			this.segCount = count;

			this.keptBoxes = new double[blocks(kc) * 4];
			for (int i = 0; i < kc; i++) {
				extend(keptBoxes, i / BLOCK, i % BLOCK == 0, x[kept[i]], z[kept[i]]);
			}
			this.segBoxes = new double[blocks(count) * 4];
			for (int i = 0; i < count; i++) {
				extend(segBoxes, i / BLOCK, i % BLOCK == 0, x[sa[i]], z[sa[i]]);
				extend(segBoxes, i / BLOCK, false, x[sb[i]], z[sb[i]]);
			}
		}

		/**
		 * Il pixel del livello del punto {@code (vx, vz)} della vista, impacchettato: 32 bit per asse (al livello più alto,
		 * 64 px per chunk, il Nether ×8 al bordo del mondo arriva a ~10^9 px, dentro un {@code int}).
		 */
		private long pack(double vx, double vz) {
			long px = (long) Math.floor(vx * scale);
			long pz = (long) Math.floor(vz * scale);
			return (px << 32) | (pz & 0xFFFFFFFFL);
		}

		/** Il mescolamento finale di SplitMix64, per la tabella dei doppioni. */
		private static long mix(long v) {
			v = (v ^ (v >>> 30)) * 0xBF58476D1CE4E5B9L;
			v = (v ^ (v >>> 27)) * 0x94D049BB133111EBL;
			return v ^ (v >>> 31);
		}

		/** La posizione in {@link #kept} del primo goal tenuto con indice maggiore di {@code index}. */
		int firstKeptAfter(int index) {
			int lo = 0;
			int hi = keptCount;
			while (lo < hi) {
				int mid = (lo + hi) >>> 1;
				if (kept[mid] <= index) {
					lo = mid + 1;
				} else {
					hi = mid;
				}
			}
			return lo;
		}

		/** La posizione del primo tratto che finisce dopo il goal {@code index}. */
		int firstSegmentEndingAfter(int index) {
			int lo = 0;
			int hi = segCount;
			while (lo < hi) {
				int mid = (lo + hi) >>> 1;
				if (segB[mid] <= index) {
					lo = mid + 1;
				} else {
					hi = mid;
				}
			}
			return lo;
		}

		private static int blocks(int count) {
			return (count + BLOCK - 1) / BLOCK;
		}

		private static void extend(double[] boxes, int block, boolean first, double x, double z) {
			int o = block * 4;
			if (first) {
				boxes[o] = boxes[o + 2] = x;
				boxes[o + 1] = boxes[o + 3] = z;
			} else {
				boxes[o] = Math.min(boxes[o], x);
				boxes[o + 1] = Math.min(boxes[o + 1], z);
				boxes[o + 2] = Math.max(boxes[o + 2], x);
				boxes[o + 3] = Math.max(boxes[o + 3], z);
			}
		}

		private static int[] trim(int[] a, int n) {
			if (a.length == n) {
				return a;
			}
			int[] out = new int[n];
			System.arraycopy(a, 0, out, 0, n);
			return out;
		}
	}
}
