package com.teoe.map.nav;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.plan.RowSweepPlanner;
import com.teoe.map.nav.plan.SpiralPlanner;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * Costo per frame dei goal di navigazione sulla mappa (WP-77), senza Minecraft: il calcolo di cosa disegnare (linee,
 * quadratini, numeri) e il numero di primitive che ne escono, per code sintetiche di 1, 5 e 20 azioni da 20.000 goal
 * (spirale, scansione d'area a righe, trail), nella vista Nether e nell'overlay (Nether ×8), a zoom vicino, medio,
 * lontano e al massimo zoom-out. Schermo 1920 × 1080 con la GUI ×2 (960 × 540 px della GUI), cursore al centro (il
 * tooltip cerca il goal sotto il cursore a ogni frame), pan di qualche pixel a ogni frame.
 * <p>
 * <b>Prima</b> ({@link Legacy}): una copia dell'algoritmo di {@link NavLayer} prima del WP-77 (posizione di tutti i
 * goal a ogni frame, una linea ritagliata per coppia di goal tenuti, un marker per goal tenuto sullo schermo, ricerca
 * del goal sotto il cursore su tutta la lista), tenuta qui per confrontare le due versioni nella stessa esecuzione.
 * <p>
 * Primitive contate come le chiamate di disegno di {@link NavLayer}: linee (un quad ruotato ciascuna), rettangoli
 * ({@code fill}: 5 per un quadratino, 6 per il goal corrente, 1 per il fondo di un numero) e testi (i numeri, senza il
 * controllo delle sovrapposizioni). {@code @Tag("bench")}: gira con {@code ./gradlew :1.21.11:benchTest --tests
 * com.teoe.map.nav.NavLayerBenchTest}.
 */
@Tag("bench")
class NavLayerBenchTest {
	static final int GOALS = 20_000;
	static final int WIDTH = 960;
	static final int HEIGHT = 540;
	static final double GUI_SCALE = 2;
	static final int WARMUP = 60;
	static final int FRAMES = 300;
	/**
	 * Pixel per chunk delle camere: vicino, il più lontano ancora a L0 della piramide (con la GUI ×2: 0,6 px fisici per
	 * chunk), medio (L1), lontano; il massimo zoom-out è {@link Camera#minPixelsPerChunk()}.
	 */
	static final double[] ZOOMS = {8, 0.3, 0.25, 1 / 32.0, 0};
	static final String[] ZOOM_NAMES = {"vicino", "L0 lontano", "medio", "lontano", "max zoom-out"};

	static final MapView NETHER = new MapView("nether", Component.literal("N"), DimKey.NETHER, List.of());
	static final MapView OVERLAY = new MapView("overlay", Component.literal("O"), DimKey.OVERWORLD, List.of());

	/** Il costo di un frame: primitive. */
	static final class Counts {
		long lines;
		long rects;
		long texts;

		void clear() {
			lines = rects = texts = 0;
		}
	}

	/** Un modo di calcolare un frame. */
	interface Engine {
		String name();

		/** Calcola il frame e lascia le primitive in {@code out}; restituisce qualcosa per non far sparire il calcolo. */
		long frame(NavQueues queues, Set<DimKey> dims, MapView view, Camera cam, double mx, double my, Counts out);
	}

	@Test
	void drawPlanCostPerFrame() {
		List<Engine> engines = engines();
		String[] sets = {"1 spirale", "1 righe", "1 trail", "5 azioni", "20 azioni"};
		for (String set : sets) {
			NavQueues queues = queues(set);
			for (int v = 0; v < 2; v++) {
				MapView view = v == 0 ? NETHER : OVERLAY;
				Set<DimKey> dims = v == 0 ? Set.of(DimKey.NETHER) : Set.of(DimKey.OVERWORLD, DimKey.NETHER);
				double[] center = center(queues, view);
				for (int z = 0; z < ZOOMS.length; z++) {
					for (Engine e : engines) {
						run(e, set, queues, dims, view, center, z);
					}
				}
			}
		}
	}

	/** I motori a confronto: prima del WP-77 e {@link NavDrawPlan} con la sua cache. */
	static List<Engine> engines() {
		return List.of(new Legacy(), new Plan());
	}

	/**
	 * Il piano del WP-77 ({@link NavDrawPlan}) con la cache della geometria riusata tra i frame (una per motore e per
	 * insieme di code: la prima chiamata di ogni scenario calcola la geometria e il livello, poi il riscaldamento).
	 */
	static final class Plan implements Engine {
		private final NavDrawPlan plan = new NavDrawPlan();
		private NavGeometryCache cache = new NavGeometryCache();
		private NavQueues last;

		@Override
		public String name() {
			return "dopo";
		}

		@Override
		public long frame(NavQueues queues, Set<DimKey> dims, MapView view, Camera cam, double mx, double my,
				Counts out) {
			if (queues != last) {
				cache = new NavGeometryCache();
				last = queues;
			}
			plan.compute(queues, dims, view, cam, null, Double.NaN, Double.NaN, cache);
			out.lines += plan.segmentCount();
			NavLayer.Marker prev = null;
			for (NavLayer.Marker m : plan.markers()) {
				out.rects += m.isHeadGoal() ? 6 : 5;
				if (prev == null || !m.sameTask(prev)) {
					out.texts++;
					out.rects++;
				}
				prev = m;
			}
			NavLayer.Marker hovered = NavDrawPlan.hitTest(queues, dims, view, cam, mx, my, cache);
			return plan.markers().size() + (hovered == null ? 0 : hovered.ref().index());
		}
	}

	/** Il primo frame di uno scenario con la cache vuota: geometria e livello di tutte le azioni (WP-77). */
	@Test
	void coldFrameBuildsTheGeometry() {
		for (String set : new String[] {"1 spirale", "20 azioni"}) {
			NavQueues queues = queues(set);
			Camera cam = new Camera();
			cam.setViewport(WIDTH, HEIGHT, GUI_SCALE);
			cam.setPixelsPerChunk(cam.minPixelsPerChunk());
			double[] c = center(queues, OVERLAY);
			cam.centerOn(c[0], c[1]);
			Set<DimKey> dims = Set.of(DimKey.OVERWORLD, DimKey.NETHER);
			double minPpc = cam.minPixelsPerChunk();
			long best = Long.MAX_VALUE;
			long bestLevel = Long.MAX_VALUE;
			for (int run = 0; run < 5; run++) {
				NavGeometryCache cache = new NavGeometryCache();
				cam.setPixelsPerChunk(minPpc);
				long s = System.nanoTime();
				new NavDrawPlan().compute(queues, dims, OVERLAY, cam, null, Double.NaN, Double.NaN, cache);
				best = Math.min(best, System.nanoTime() - s);
				// zoom al livello dopo: la geometria c'è già, si calcola solo il livello nuovo
				cam.setPixelsPerChunk(minPpc * 2);
				s = System.nanoTime();
				new NavDrawPlan().compute(queues, dims, OVERLAY, cam, null, Double.NaN, Double.NaN, cache);
				bestLevel = Math.min(bestLevel, System.nanoTime() - s);
			}
			System.out.printf(Locale.ROOT, "[WP-77] primo frame (geometria e livello) %s, overlay, max zoom-out: %.2f ms;"
					+ " primo frame dopo un cambio di livello (al più NavDrawPlan.LEVEL_BUILD_BUDGET goal): %.2f ms"
					+ " (migliori di 5)%n", set, best / 1e6, bestLevel / 1e6);
		}
	}

	private static void run(Engine e, String set, NavQueues queues, Set<DimKey> dims, MapView view, double[] center,
			int zoom) {
		Camera cam = new Camera();
		cam.setViewport(WIDTH, HEIGHT, GUI_SCALE);
		cam.setPixelsPerChunk(ZOOMS[zoom] == 0 ? cam.minPixelsPerChunk() : ZOOMS[zoom]);
		Counts counts = new Counts();
		long sink = 0;
		long[] nanos = new long[FRAMES];
		for (int f = -WARMUP; f < FRAMES; f++) {
			// pan di qualche pixel a ogni frame, avanti e indietro
			double px = ((f & 15) - 8) * 3 / cam.pixelsPerChunk();
			cam.centerOn(center[0] + px, center[1] + px / 2);
			counts.clear();
			long s = System.nanoTime();
			sink += e.frame(queues, dims, view, cam, WIDTH / 2.0, HEIGHT / 2.0, counts);
			long dt = System.nanoTime() - s;
			if (f >= 0) {
				nanos[f] = dt;
			}
		}
		Arrays.sort(nanos);
		double mean = Arrays.stream(nanos).average().orElse(0) / 1e6;
		System.out.printf(Locale.ROOT,
				"[WP-77] %-8s %-9s %-7s %-12s: %8.3f ms/frame (mediana %.3f, p99 %.3f) | linee %6d, rettangoli %6d, "
						+ "testi %4d (%d)%n",
				e.name(), set, view == NETHER ? "Nether" : "overlay", ZOOM_NAMES[zoom], mean, nanos[FRAMES / 2] / 1e6,
				nanos[FRAMES * 99 / 100] / 1e6, counts.lines, counts.rects, counts.texts, sink & 1);
	}

	/** Il centro del riquadro dei goal della coda del Nether, nello spazio della vista. */
	private static double[] center(NavQueues queues, MapView view) {
		double minX = Double.MAX_VALUE;
		double minZ = Double.MAX_VALUE;
		double maxX = -Double.MAX_VALUE;
		double maxZ = -Double.MAX_VALUE;
		for (NavTask t : queues.get(DimKey.NETHER).tasks()) {
			for (BlockXZ b : t.waypoints()) {
				double[] p = view.toViewSpace(DimKey.NETHER, b.x() / 16.0, b.z() / 16.0);
				minX = Math.min(minX, p[0]);
				minZ = Math.min(minZ, p[1]);
				maxX = Math.max(maxX, p[0]);
				maxZ = Math.max(maxZ, p[1]);
			}
		}
		return new double[] {(minX + maxX) / 2, (minZ + maxZ) / 2};
	}

	// ------------------------------------------------------------------ code sintetiche

	/** Le code di un insieme: tutte le azioni nella coda del Nether, più un goal nella coda dell'Overworld. */
	static NavQueues queues(String set) {
		NavQueues q = new NavQueues();
		switch (set) {
			case "1 spirale" -> q.get(DimKey.NETHER).enqueue(task(0, 0));
			case "1 righe" -> q.get(DimKey.NETHER).enqueue(task(1, 0));
			case "1 trail" -> q.get(DimKey.NETHER).enqueue(task(2, 0));
			case "5 azioni" -> {
				for (int i = 0; i < 5; i++) {
					q.get(DimKey.NETHER).enqueue(task(i % 3, i));
				}
			}
			case "20 azioni" -> {
				for (int i = 0; i < 20; i++) {
					q.get(DimKey.NETHER).enqueue(task(i % 3, i));
				}
			}
			default -> throw new IllegalArgumentException(set);
		}
		q.get(DimKey.OVERWORLD).enqueue(NavTask.create(NavTask.Kind.GOTO, DimKey.OVERWORLD, NavTask.Mode.LOOK, "Vai",
				List.of(new BlockXZ(1000, 1000))));
		return q;
	}

	/**
	 * Un'azione del Nether di circa {@link #GOALS} goal: {@code kind} 0 = spirale (5.000 giri, gap 1 chunk), 1 =
	 * scansione a righe (10.000 × 10.000 chunk, gap 1), 2 = trail (passeggiata con la direzione che cambia piano,
	 * passi di 8 chunk); {@code i} sposta il centro di 3.000 chunk su una griglia di 5 colonne.
	 */
	static NavTask task(int kind, int i) {
		int ox = (i % 5) * 3000 * 16;
		int oz = (i / 5) * 3000 * 16;
		List<BlockXZ> goals = switch (kind) {
			case 0 -> SpiralPlanner.plan(new BlockXZ(ox, oz), GOALS / 4, 1);
			case 1 -> RowSweepPlanner.plan(new ChunkRect(ox / 16 - 5000, oz / 16 - 5000, ox / 16 + 4999, oz / 16 + 4999),
					1, new BlockXZ(ox - 80_000, oz - 80_000));
			default -> trail(new BlockXZ(ox, oz), GOALS, 1000L + i);
		};
		NavTask.Kind k = switch (kind) {
			case 0 -> NavTask.Kind.SPIRAL;
			case 1 -> NavTask.Kind.AREA_SCAN;
			default -> NavTask.Kind.TRAIL_SCAN;
		};
		return NavTask.create(k, DimKey.NETHER, NavTask.Mode.ELYTRA, "bench", goals);
	}

	private static List<BlockXZ> trail(BlockXZ start, int n, long seed) {
		Random r = new Random(seed);
		List<BlockXZ> out = new ArrayList<>(n);
		double x = start.x();
		double z = start.z();
		double a = r.nextDouble() * Math.PI * 2;
		for (int i = 0; i < n; i++) {
			out.add(new BlockXZ((int) Math.round(x), (int) Math.round(z)));
			a += r.nextGaussian() * 0.15;
			x += Math.cos(a) * 128;
			z += Math.sin(a) * 128;
		}
		return out;
	}

	// ------------------------------------------------------------------ prima del WP-77

	/**
	 * L'algoritmo di {@link NavLayer} prima del WP-77 (copia di {@code place}, {@code draw} senza le chiamate di
	 * disegno, {@code nearest} e {@code clip}).
	 */
	static final class Legacy implements Engine {
		static final double MIN_SPACING = 4;
		static final double HIT_RADIUS = 6;
		static final int MARGIN = 16;

		record M(NavQueue.GoalRef ref, DimKey queue, int number, double x, double y) {
			boolean isHeadGoal() {
				return number == 1 && ref.isCurrent();
			}
		}

		@Override
		public String name() {
			return "prima";
		}

		@Override
		public long frame(NavQueues queues, Set<DimKey> dims, MapView view, Camera cam, double mx, double my,
				Counts out) {
			List<M> markers = new ArrayList<>();
			for (NavQueue q : queues.all()) {
				if (dims.contains(q.dim())) {
					place(q.dim(), q.tasks(), view, cam, markers);
				}
			}
			int w = WIDTH;
			int h = HEIGHT;
			M prev = null;
			for (M m : markers) {
				if (!m.isHeadGoal() && prev != null && prev.queue.equals(m.queue)) {
					double[] c = clip(prev.x, prev.y, m.x, m.y, -MARGIN, -MARGIN, w + MARGIN, h + MARGIN);
					if (c != null && Math.hypot(c[2] - c[0], c[3] - c[1]) >= 0.5) {
						out.lines++;
					}
				}
				prev = m;
			}
			List<M> onScreen = new ArrayList<>();
			for (int i = markers.size() - 1; i >= 0; i--) {
				M m = markers.get(i);
				if (m.x < -MARGIN || m.y < -MARGIN || m.x > w + MARGIN || m.y > h + MARGIN) {
					continue;
				}
				onScreen.add(m);
				out.rects += m.isHeadGoal() ? 6 : 5;
			}
			M last = null;
			for (int i = onScreen.size() - 1; i >= 0; i--) {
				M m = onScreen.get(i);
				if (last != null && m.number == last.number && m.queue.equals(last.queue)) {
					continue;
				}
				last = m;
				out.texts++;
				out.rects++;
			}
			M hovered = nearest(markers, mx, my);
			return markers.size() + (hovered == null ? 0 : hovered.ref.index());
		}

		private static void place(DimKey queue, List<NavTask> tasks, MapView view, Camera cam, List<M> out) {
			double min2 = MIN_SPACING * MIN_SPACING;
			for (int n = 0; n < tasks.size(); n++) {
				NavTask t = tasks.get(n);
				double lastX = Double.NaN;
				double lastY = Double.NaN;
				List<BlockXZ> wp = t.waypoints();
				for (int i = t.index(); i < wp.size(); i++) {
					BlockXZ b = wp.get(i);
					double[] pos = view.toViewSpace(t.dim(), b.x() / 16.0, b.z() / 16.0);
					if (pos == null) {
						break;
					}
					double x = cam.chunkToScreenX(pos[0]);
					double y = cam.chunkToScreenZ(pos[1]);
					if (i > t.index()) {
						double dx = x - lastX;
						double dy = y - lastY;
						if (dx * dx + dy * dy < min2) {
							continue;
						}
					}
					out.add(new M(new NavQueue.GoalRef(t, i), queue, n + 1, x, y));
					lastX = x;
					lastY = y;
				}
			}
		}

		private static @Nullable M nearest(List<M> markers, double x, double y) {
			M best = null;
			double bestD2 = HIT_RADIUS * HIT_RADIUS;
			for (M m : markers) {
				double dx = m.x - x;
				double dy = m.y - y;
				double d2 = dx * dx + dy * dy;
				if (d2 < bestD2 || (best == null && d2 == bestD2)) {
					best = m;
					bestD2 = d2;
				}
			}
			return best;
		}

		private static double @Nullable [] clip(double x0, double y0, double x1, double y1, double minX, double minY,
				double maxX, double maxY) {
			double dx = x1 - x0;
			double dy = y1 - y0;
			double[] p = {-dx, dx, -dy, dy};
			double[] q = {x0 - minX, maxX - x0, y0 - minY, maxY - y0};
			double t0 = 0;
			double t1 = 1;
			for (int i = 0; i < 4; i++) {
				if (p[i] == 0) {
					if (q[i] < 0) {
						return null;
					}
				} else {
					double r = q[i] / p[i];
					if (p[i] < 0) {
						t0 = Math.max(t0, r);
					} else {
						t1 = Math.min(t1, r);
					}
					if (t0 > t1) {
						return null;
					}
				}
			}
			return new double[] {x0 + t0 * dx, y0 + t0 * dy, x0 + t1 * dx, y0 + t1 * dy};
		}
	}
}
