package com.teoe.map.nav;

import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavGeometryCache.Geometry;
import com.teoe.map.nav.NavGeometryCache.Level;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Cosa disegna il {@link NavLayer} in un frame (WP-77): le linee e i marker dei goal delle code, funzione pura di code,
 * vista e camera. Java puro; {@link NavLayer} lo disegna e basta. Un'istanza per layer, riusata a ogni frame (niente
 * allocazioni per goal: solo un {@link NavLayer.Marker} per goal disegnato); non thread-safe (render thread).
 * <p>
 * <b>Per azione</b> (code nell'ordine di {@link NavQueues#DIMS}, azioni in ordine di coda), dalla geometria in cache
 * ({@link NavGeometryCache}) al livello di dettaglio dello zoom:
 * <ul>
 * <li>un'azione col riquadro fuori dallo schermo (più {@link #MARGIN}) non si guarda; dentro un'azione si saltano i
 * blocchi di goal e di tratti col riquadro fuori dallo schermo;</li>
 * <li>goal tenuti: il goal corrente (il primo goal rimasto) e i goal tenuti del livello dopo di lui, tranne quelli a meno
 * di {@link NavLayer#MIN_SPACING} px del livello dal goal corrente; l'ultimo goal è sempre tenuto;</li>
 * <li>linea: (giocatore o ultimo goal dell'azione prima →) goal corrente → tratti del livello, ritagliati allo schermo
 * più il margine; un tratto che attraversa lo schermo con gli estremi fuori si disegna;</li>
 * <li><b>modalità compatta</b>: con più di {@link #COMPACT_MARKERS} goal tenuti sullo schermo l'azione è una sola linea
 * del suo colore, opaca, con i soli marker del goal corrente (il primo goal rimasto: per la testa il goal corrente
 * grande) e dell'ultimo goal; il numero dell'azione va sul primo dei due che si vede. <i>Finisci qui</i> e trail
 * follower non sono mai compatti (i loro goal sono tutti marker).</li>
 * </ul>
 * <b>Hit-test</b> ({@link #hitTest}): il goal tenuto più vicino al cursore entro {@link NavLayer#HIT_RADIUS}, anche in
 * modalità compatta (dove i goal tenuti non si vedono), guardando solo i blocchi vicini al cursore; a pari distanza il
 * primo nell'ordine delle code, che si disegna più in alto.
 */
final class NavDrawPlan {
	/**
	 * Sopra questi goal tenuti sullo schermo un'azione si disegna compatta (150 nella prima versione del WP-77: le azioni
	 * grandi erano quasi sempre compatte, alzata su richiesta dell'operatore).
	 */
	static final int COMPACT_MARKERS = 1000;
	/** Alpha della linea del percorso; in modalità compatta la linea è opaca. */
	static final int LINE_ALPHA = 0x90;
	/** Margine fuori dallo schermo, in pixel della GUI, entro cui marker e linee si disegnano ancora. */
	static final int MARGIN = 16;
	/** Sotto questa lunghezza, in pixel della GUI, un tratto ritagliato non si disegna. */
	static final double MIN_LINE = 0.5;
	/**
	 * Goal oltre i quali in un frame non si calcolano altri livelli di dettaglio: dopo un cambio di zoom le azioni
	 * rimaste si disegnano per qualche frame col livello già pronto più vicino (con 20 azioni da 20.000 goal un livello
	 * nuovo costa ~10 ms in tutto, 2–3 ms per frame così).
	 */
	static final int LEVEL_BUILD_BUDGET = 100_000;

	private double[] seg = new double[256];
	private int[] segColor = new int[64];
	private int segCount;
	private final List<NavLayer.Marker> markers = new ArrayList<>();
	private double[] prev = new double[64];
	private final List<NavTask> compact = new ArrayList<>();
	/** Le posizioni in {@code kept} dei goal tenuti sullo schermo dell'azione in corso. */
	private int[] onScreen = new int[COMPACT_MARKERS + 2];

	// rettangolo del frame: schermo in pixel della GUI e spazio della vista, con il margine
	private double minSX;
	private double minSY;
	private double maxSX;
	private double maxSY;
	private double minVX;
	private double minVZ;
	private double maxVX;
	private double maxVZ;

	/** I tratti da disegnare, già ritagliati: {@code x0, y0, x1, y1} in pixel della GUI per tratto. */
	double[] segments() {
		return seg;
	}

	/** Il colore ARGB del tratto {@code i}. */
	int segmentColor(int i) {
		return segColor[i];
	}

	int segmentCount() {
		return segCount;
	}

	/**
	 * I marker da disegnare, nell'ordine delle code (il primo è il più in alto: si disegnano dall'ultimo al primo). Vale
	 * fino al prossimo {@link #compute}.
	 */
	List<NavLayer.Marker> markers() {
		return markers;
	}

	/**
	 * Lo schermo del goal tenuto prima del marker {@code i} nella stessa coda ({@code {x, y}}, {@code NaN} per il primo
	 * goal della coda), per la freccia del trail follower.
	 */
	double prevX(int i) {
		return prev[2 * i];
	}

	double prevY(int i) {
		return prev[2 * i + 1];
	}

	/** Le azioni disegnate in modalità compatta in questo frame. */
	List<NavTask> compactTasks() {
		return compact;
	}

	/**
	 * Calcola il frame.
	 *
	 * @param playerDim la dimensione del giocatore, {@code null} senza giocatore
	 * @param playerX   il giocatore sullo schermo, {@code NaN} se non c'è o non si mostra nella vista
	 */
	void compute(NavQueues queues, Set<DimKey> dims, MapView view, Camera cam, @Nullable DimKey playerDim,
			double playerX, double playerY, NavGeometryCache cache) {
		segCount = 0;
		markers.clear();
		compact.clear();
		cache.sweep();
		long now = cache.now();
		int level = NavGeometryCache.levelFor(cam.pixelsPerChunk());
		int budget = LEVEL_BUILD_BUDGET;
		setRect(cam);
		for (NavQueue q : queues.all()) {
			if (!dims.contains(q.dim())) {
				continue;
			}
			List<NavTask> tasks = q.tasks();
			boolean hasPrev = false;
			double prevEndX = 0;
			double prevEndY = 0;
			for (int n = 0; n < tasks.size(); n++) {
				NavTask t = tasks.get(n);
				if (t.finished()) {
					continue;
				}
				Geometry g = cache.get(t, view);
				if (g == null) {
					break; // la dimensione della coda non si mostra in questa vista
				}
				int s = t.index();
				double sx = cam.chunkToScreenX(g.x[s]);
				double sy = cam.chunkToScreenZ(g.z[s]);
				boolean visible = g.maxX >= minVX && g.minX <= maxVX && g.maxZ >= minVZ && g.minZ <= maxVZ;
				// un'azione fuori dallo schermo non chiede nemmeno il livello: restano le linee verso il goal corrente
				Level lv = null;
				int p = 0;
				if (visible) {
					int builds = g.levelBuilds;
					lv = g.level(level, now, budget > 0);
					if (g.levelBuilds != builds) {
						budget -= g.size();
					}
					p = firstKeptAfterCurrent(g, lv, s);
				}
				boolean allMarkers = t.kind() == NavTask.Kind.FINISH || t.kind() == NavTask.Kind.TRAIL_FOLLOW;
				boolean currentOnScreen = onScreen(sx, sy);
				int count = visible ? keptOnScreen(g, lv, p, cam, currentOnScreen ? 1 : 0, allMarkers) : 0;
				boolean isCompact = !allMarkers && count < 0;
				if (isCompact) {
					compact.add(t);
				}
				int color = NavLayer.colorOf(t);
				int lineColor = ((isCompact ? 0xFF : LINE_ALPHA) << 24) | (color & 0xFFFFFF);

				// linea: dal giocatore (testa della coda della sua dimensione) o dall'azione prima, poi i tratti
				if (n == 0) {
					if (q.dim().equals(playerDim) && !Double.isNaN(playerX)) {
						addSegment(playerX, playerY, sx, sy, lineColor);
					}
				} else if (hasPrev) {
					addSegment(prevEndX, prevEndY, sx, sy, lineColor);
				}
				if (visible) {
					addTaskSegments(g, lv, s, sx, sy, cam, lineColor);
				}

				// marker: il goal corrente, poi i goal tenuti sullo schermo (o in compatta l'ultimo)
				double fromX = n > 0 && hasPrev ? prevEndX : Double.NaN;
				double fromY = n > 0 && hasPrev ? prevEndY : Double.NaN;
				if (currentOnScreen) {
					addMarker(t, s, q.dim(), n + 1, sx, sy, fromX, fromY);
				}
				if (isCompact) {
					int last = g.size() - 1;
					double lx = cam.chunkToScreenX(g.x[last]);
					double ly = cam.chunkToScreenZ(g.z[last]);
					if (last != s && onScreen(lx, ly)) {
						int before = lv.keptCount - 2 >= p ? lv.kept[lv.keptCount - 2] : s;
						addMarker(t, last, q.dim(), n + 1, lx, ly, cam.chunkToScreenX(g.x[before]),
								cam.chunkToScreenZ(g.z[before]));
					}
				} else {
					for (int c = 0; c < count; c++) {
						int k = onScreen[c];
						int i = lv.kept[k];
						int before = k > p ? lv.kept[k - 1] : s;
						addMarker(t, i, q.dim(), n + 1, cam.chunkToScreenX(g.x[i]), cam.chunkToScreenZ(g.z[i]),
								cam.chunkToScreenX(g.x[before]), cam.chunkToScreenZ(g.z[before]));
					}
				}
				int last = g.size() - 1;
				prevEndX = cam.chunkToScreenX(g.x[last]);
				prevEndY = cam.chunkToScreenZ(g.z[last]);
				hasPrev = true;
			}
		}
	}

	/**
	 * Il goal tenuto più vicino a {@code (guiX, guiY)} entro {@link NavLayer#HIT_RADIUS} (anche in modalità compatta), o
	 * {@code null}; a pari distanza il primo nell'ordine delle code. Guarda solo le azioni e i blocchi di goal tenuti col
	 * riquadro vicino al cursore.
	 */
	static NavLayer.@Nullable Marker hitTest(NavQueues queues, Set<DimKey> dims, MapView view, Camera cam,
			double guiX, double guiY, NavGeometryCache cache) {
		int level = NavGeometryCache.levelFor(cam.pixelsPerChunk());
		long now = cache.now();
		double r = NavLayer.HIT_RADIUS / cam.pixelsPerChunk();
		double cx = cam.screenToChunkX(guiX);
		double cz = cam.screenToChunkZ(guiY);
		Hit hit = new Hit(guiX, guiY);
		for (NavQueue q : queues.all()) {
			if (!dims.contains(q.dim())) {
				continue;
			}
			List<NavTask> tasks = q.tasks();
			for (int n = 0; n < tasks.size(); n++) {
				NavTask t = tasks.get(n);
				if (t.finished()) {
					continue;
				}
				Geometry g = cache.get(t, view);
				if (g == null) {
					break;
				}
				if (g.maxX < cx - r || g.minX > cx + r || g.maxZ < cz - r || g.minZ > cz + r) {
					continue;
				}
				Level lv = g.level(level, now, false); // il livello del frame disegnato (o il più vicino pronto)
				int s = t.index();
				hit.check(t, s, q.dim(), n + 1, cam.chunkToScreenX(g.x[s]), cam.chunkToScreenZ(g.z[s]));
				int p = firstKeptAfterCurrent(g, lv, s);
				for (int k = p; k < lv.keptCount; ) {
					int b = k / NavGeometryCache.BLOCK;
					int end = Math.min(lv.keptCount, (b + 1) * NavGeometryCache.BLOCK);
					double[] box = lv.keptBoxes;
					if (box[4 * b + 2] < cx - r || box[4 * b] > cx + r || box[4 * b + 3] < cz - r
							|| box[4 * b + 1] > cz + r) {
						k = end;
						continue;
					}
					for (; k < end; k++) {
						int i = lv.kept[k];
						hit.check(t, i, q.dim(), n + 1, cam.chunkToScreenX(g.x[i]), cam.chunkToScreenZ(g.z[i]));
					}
				}
			}
		}
		return hit.marker();
	}

	/**
	 * Tutti i goal tenuti delle code (anche fuori dallo schermo e in modalità compatta), nell'ordine delle code: quelli
	 * che l'hit-test può trovare. Per i test.
	 */
	static List<NavLayer.Marker> kept(NavQueues queues, Set<DimKey> dims, MapView view, Camera cam,
			NavGeometryCache cache) {
		List<NavLayer.Marker> out = new ArrayList<>();
		int level = NavGeometryCache.levelFor(cam.pixelsPerChunk());
		for (NavQueue q : queues.all()) {
			if (!dims.contains(q.dim())) {
				continue;
			}
			List<NavTask> tasks = q.tasks();
			for (int n = 0; n < tasks.size(); n++) {
				NavTask t = tasks.get(n);
				if (t.finished()) {
					continue;
				}
				Geometry g = cache.get(t, view);
				if (g == null) {
					break;
				}
				Level lv = g.level(level, cache.now());
				int s = t.index();
				out.add(new NavLayer.Marker(new NavQueue.GoalRef(t, s), q.dim(), n + 1, cam.chunkToScreenX(g.x[s]),
						cam.chunkToScreenZ(g.z[s])));
				for (int k = firstKeptAfterCurrent(g, lv, s); k < lv.keptCount; k++) {
					int i = lv.kept[k];
					out.add(new NavLayer.Marker(new NavQueue.GoalRef(t, i), q.dim(), n + 1,
							cam.chunkToScreenX(g.x[i]), cam.chunkToScreenZ(g.z[i])));
				}
			}
		}
		return out;
	}

	/**
	 * La posizione in {@code lv.kept} del primo goal tenuto dopo il goal corrente {@code s}, saltando quelli a meno di
	 * {@link NavLayer#MIN_SPACING} px del livello da {@code s} (i goal tenuti si contano dal primo goal dell'azione, non
	 * da quello corrente); l'ultimo goal resta sempre.
	 */
	private static int firstKeptAfterCurrent(Geometry g, Level lv, int s) {
		int p = lv.firstKeptAfter(s);
		double min2 = NavLayer.MIN_SPACING * NavLayer.MIN_SPACING;
		while (p < lv.keptCount - 1) {
			int i = lv.kept[p];
			double dx = (g.x[i] - g.x[s]) * lv.scale;
			double dz = (g.z[i] - g.z[s]) * lv.scale;
			if (dx * dx + dz * dz >= min2) {
				break;
			}
			p++;
		}
		return p;
	}

	/**
	 * I goal tenuti dopo il goal corrente (da {@code p} in {@code lv.kept}) sullo schermo, messi in {@link #onScreen};
	 * {@code -1} appena con i {@code already} già contati (il goal corrente) sono più di {@link #COMPACT_MARKERS}
	 * (modalità compatta), salvo con {@code all}.
	 */
	private int keptOnScreen(Geometry g, Level lv, int p, Camera cam, int already, boolean all) {
		int count = 0;
		int limit = COMPACT_MARKERS - already;
		for (int k = p; k < lv.keptCount; ) {
			int b = k / NavGeometryCache.BLOCK;
			int end = Math.min(lv.keptCount, (b + 1) * NavGeometryCache.BLOCK);
			if (!boxVisible(lv.keptBoxes, b)) {
				k = end;
				continue;
			}
			for (; k < end; k++) {
				int i = lv.kept[k];
				if (onScreen(cam.chunkToScreenX(g.x[i]), cam.chunkToScreenZ(g.z[i]))) {
					if (count >= limit && !all) {
						return -1;
					}
					if (count == onScreen.length) {
						onScreen = Arrays.copyOf(onScreen, count * 2);
					}
					onScreen[count++] = k;
				}
			}
		}
		return count;
	}

	/**
	 * I tratti dell'azione dal goal corrente in poi: il tratto in cui sta il goal corrente parte da lui, gli altri come
	 * sono; i blocchi di tratti fuori dallo schermo si saltano.
	 */
	private void addTaskSegments(Geometry g, Level lv, int s, double sx, double sy, Camera cam, int color) {
		int j = lv.firstSegmentEndingAfter(s);
		if (j < lv.segCount && lv.segA[j] < s) {
			int b = lv.segB[j];
			addSegment(sx, sy, cam.chunkToScreenX(g.x[b]), cam.chunkToScreenZ(g.z[b]), color);
			j++;
		}
		while (j < lv.segCount) {
			int blk = j / NavGeometryCache.BLOCK;
			int end = Math.min(lv.segCount, (blk + 1) * NavGeometryCache.BLOCK);
			if (!boxVisible(lv.segBoxes, blk)) {
				j = end;
				continue;
			}
			for (; j < end; j++) {
				int a = lv.segA[j];
				int b = lv.segB[j];
				double ax = g.x[a];
				double az = g.z[a];
				double bx = g.x[b];
				double bz = g.z[b];
				if (Math.max(ax, bx) < minVX || Math.min(ax, bx) > maxVX || Math.max(az, bz) < minVZ
						|| Math.min(az, bz) > maxVZ) {
					continue;
				}
				addSegment(cam.chunkToScreenX(ax), cam.chunkToScreenZ(az), cam.chunkToScreenX(bx),
						cam.chunkToScreenZ(bz), color);
			}
		}
	}

	private void setRect(Camera cam) {
		minSX = -MARGIN;
		minSY = -MARGIN;
		maxSX = cam.width() + MARGIN;
		maxSY = cam.height() + MARGIN;
		minVX = cam.screenToChunkX(minSX);
		maxVX = cam.screenToChunkX(maxSX);
		minVZ = cam.screenToChunkZ(minSY);
		maxVZ = cam.screenToChunkZ(maxSY);
	}

	private boolean onScreen(double x, double y) {
		return x >= minSX && y >= minSY && x <= maxSX && y <= maxSY;
	}

	private boolean boxVisible(double[] boxes, int b) {
		int o = 4 * b;
		return boxes[o + 2] >= minVX && boxes[o] <= maxVX && boxes[o + 3] >= minVZ && boxes[o + 1] <= maxVZ;
	}

	private void addMarker(NavTask t, int index, DimKey queue, int number, double x, double y, double fromX,
			double fromY) {
		int i = markers.size();
		markers.add(new NavLayer.Marker(new NavQueue.GoalRef(t, index), queue, number, x, y));
		if (2 * i + 2 > prev.length) {
			prev = Arrays.copyOf(prev, prev.length * 2);
		}
		prev[2 * i] = fromX;
		prev[2 * i + 1] = fromY;
	}

	/** Un tratto ritagliato allo schermo più il margine; niente se è tutto fuori o più corto di {@link #MIN_LINE}. */
	private void addSegment(double x0, double y0, double x1, double y1, int color) {
		if (4 * segCount + 4 > seg.length) {
			seg = Arrays.copyOf(seg, seg.length * 2);
		}
		if (segCount == segColor.length) {
			segColor = Arrays.copyOf(segColor, segColor.length * 2);
		}
		int o = 4 * segCount;
		if (!clipInto(x0, y0, x1, y1, minSX, minSY, maxSX, maxSY, seg, o)) {
			return;
		}
		double dx = seg[o + 2] - seg[o];
		double dy = seg[o + 3] - seg[o + 1];
		if (dx * dx + dy * dy < MIN_LINE * MIN_LINE) {
			return;
		}
		segColor[segCount++] = color;
	}

	/**
	 * Ritaglia il segmento {@code (x0, y0) → (x1, y1)} al rettangolo {@code [minX, maxX] × [minY, maxY]}
	 * (Liang–Barsky) e scrive {@code x0, y0, x1, y1} ritagliati in {@code out} da {@code o}.
	 *
	 * @return {@code false} se il segmento è tutto fuori ({@code out} non si tocca)
	 */
	static boolean clipInto(double x0, double y0, double x1, double y1, double minX, double minY, double maxX,
			double maxY, double[] out, int o) {
		double dx = x1 - x0;
		double dy = y1 - y0;
		double t0 = 0;
		double t1 = 1;
		for (int i = 0; i < 4; i++) {
			double p = switch (i) {
				case 0 -> -dx;
				case 1 -> dx;
				case 2 -> -dy;
				default -> dy;
			};
			double q = switch (i) {
				case 0 -> x0 - minX;
				case 1 -> maxX - x0;
				case 2 -> y0 - minY;
				default -> maxY - y0;
			};
			if (p == 0) {
				if (q < 0) {
					return false;
				}
			} else {
				double r = q / p;
				if (p < 0) {
					t0 = Math.max(t0, r);
				} else {
					t1 = Math.min(t1, r);
				}
				if (t0 > t1) {
					return false;
				}
			}
		}
		out[o] = x0 + t0 * dx;
		out[o + 1] = y0 + t0 * dy;
		out[o + 2] = x0 + t1 * dx;
		out[o + 3] = y0 + t1 * dy;
		return true;
	}

	/** Il goal migliore dell'hit-test finora, senza allocare un marker per candidato. */
	private static final class Hit {
		private final double x;
		private final double y;
		private double bestD2 = NavLayer.HIT_RADIUS * NavLayer.HIT_RADIUS;
		private @Nullable NavTask task;
		private int index;
		private @Nullable DimKey queue;
		private int number;
		private double mx;
		private double my;

		Hit(double x, double y) {
			this.x = x;
			this.y = y;
		}

		void check(NavTask t, int i, DimKey q, int n, double sx, double sy) {
			double dx = sx - x;
			double dy = sy - y;
			double d2 = dx * dx + dy * dy;
			if (d2 < bestD2 || (task == null && d2 == bestD2)) {
				bestD2 = d2;
				task = t;
				index = i;
				queue = q;
				number = n;
				mx = sx;
				my = sy;
			}
		}

		NavLayer.@Nullable Marker marker() {
			return task == null ? null : new NavLayer.Marker(new NavQueue.GoalRef(task, index), queue, number, mx, my);
		}
	}
}
