package com.teoe.map.draw;

import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavLayer;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * La geometria delle forme disegnate (WP-95) sullo schermo, in pixel della GUI. Java puro: niente disegno, solo
 * tratti, rettangoli e strisce già ritagliati allo schermo, più l'hit-test del tasto destro. WP-97: il bordo di 1 px di
 * rettangoli e cerchi ({@link Area}, {@link #rectArea}, {@link #circleArea}) e il contorno di segmenti e rette
 * ({@link #outline}).
 * <p>
 * <b>Celle nella vista:</b> la cella {@code i} di una forma copre {@code [i * k, (i + 1) * k)} chunk dello spazio della
 * vista, con {@code k} = {@link #scale} = {@code cell / 16} chunk della dimensione della forma portati nella vista
 * ({@link MapView#toViewSpace}): 1 per una forma di 16 blocchi nella sua vista, 8 per il Nether nell'overlay, 1 anche
 * per una forma del Nether con celle di 2 blocchi nell'overlay (i chunk dell'Overworld su cui è stata disegnata) e 1/8
 * per la stessa forma nella vista Nether.
 * <p>
 * Tutto si calcola in {@code double} e si ritaglia allo schermo prima di passare agli interi e ai {@code float} della
 * GUI (una forma può essere grande milioni di pixel).
 */
public final class DrawingGeometry {
	/** Distanza in più dalla linea (oltre metà dello spessore) entro cui il tasto destro la colpisce. */
	static final double LINE_HIT_PX = 3;
	/** Sotto questo lato (pixel) un rettangolo o un cerchio è "piccolo": si colpisce anche {@link #SMALL_MARGIN_PX} fuori. */
	static final int SMALL_PX = 6;
	static final int SMALL_MARGIN_PX = 2;
	/** Margine del ritaglio fuori dallo schermo, in pixel, oltre metà dello spessore delle linee. */
	private static final double CLIP_MARGIN = 2;

	private DrawingGeometry() {
	}

	/** Un tratto a schermo, in pixel della GUI. */
	public record Line(double x0, double y0, double x1, double y1) {
	}

	/**
	 * Chunk della vista per cella di una forma di {@code dim} con celle di {@code cell} blocchi; 0 se la vista non mostra
	 * {@code dim} (la forma non si disegna).
	 */
	public static double scale(DimKey dim, int cell, MapView view) {
		if (!view.shows(dim)) {
			return 0;
		}
		double[] unit = view.toViewSpace(dim, 1, 1);
		return unit == null ? 0 : cell / 16.0 * unit[0];
	}

	/** {@link #scale} della forma {@code d}. */
	public static double scale(Drawing d, MapView view) {
		return scale(d.dim(), d.cell(), view);
	}

	/**
	 * Il tratto di un segmento (dal centro della cella A al centro della B) o di una retta (la linea per i due centri,
	 * allungata oltre lo schermo) di spessore {@code width}, ritagliato allo schermo {@code w × h} più un margine;
	 * {@code null} se fuori dallo schermo o con A = B.
	 */
	public static @Nullable Line line(DrawingKind kind, double k, int ax, int az, int bx, int bz, int width,
			Camera cam, int w, int h) {
		Line l = unclipped(kind, k, ax, az, bx, bz, cam, w, h);
		if (l == null) {
			return null;
		}
		double m = CLIP_MARGIN + width / 2.0;
		double[] c = NavLayer.clip(l.x0(), l.y0(), l.x1(), l.y1(), -m, -m, w + m, h + m);
		return c == null ? null : new Line(c[0], c[1], c[2], c[3]);
	}

	/** I due centri a schermo; per la retta allungati oltre lo schermo. {@code null} con A = B. */
	private static @Nullable Line unclipped(DrawingKind kind, double k, int ax, int az, int bx, int bz, Camera cam,
			int w, int h) {
		if (ax == bx && az == bz) {
			return null;
		}
		double x0 = cam.chunkToScreenX((ax + 0.5) * k);
		double y0 = cam.chunkToScreenZ((az + 0.5) * k);
		double x1 = cam.chunkToScreenX((bx + 0.5) * k);
		double y1 = cam.chunkToScreenZ((bz + 0.5) * k);
		if (kind != DrawingKind.LINE) {
			return new Line(x0, y0, x1, y1);
		}
		double dx = x1 - x0;
		double dy = y1 - y0;
		double len = Math.hypot(dx, dy);
		if (len == 0) {
			return null; // due celle diverse sotto lo stesso punto (non succede con k > 0)
		}
		// Da A, in entrambe le direzioni, oltre ogni punto dello schermo.
		double reach = Math.hypot(x0 - w / 2.0, y0 - h / 2.0) + Math.hypot(w, h) + 2 * CLIP_MARGIN + Drawing.MAX_WIDTH;
		double ux = dx / len * reach;
		double uy = dy / len * reach;
		return new Line(x0 - ux, y0 - uy, x0 + ux, y0 + uy);
	}

	/**
	 * Il rettangolo delle celle da A a B (estremi compresi) a schermo, {@code {x0, y0, x1, y1}} (fine esclusa),
	 * almeno 1 × 1 px e ritagliato allo schermo più 1 px; {@code null} se fuori.
	 */
	public static int @Nullable [] rect(double k, int ax, int az, int bx, int bz, Camera cam, int w, int h) {
		int[] xs = span(cam.chunkToScreenX((double) Math.min(ax, bx) * k),
				cam.chunkToScreenX((Math.max(ax, bx) + 1.0) * k), w);
		int[] zs = span(cam.chunkToScreenZ((double) Math.min(az, bz) * k),
				cam.chunkToScreenZ((Math.max(az, bz) + 1.0) * k), h);
		return xs == null || zs == null ? null : new int[] {xs[0], zs[0], xs[1], zs[1]};
	}

	/**
	 * I bordi interi {@code {a, b}} da {@code s0} a {@code s1} sullo schermo: arrotondati al pixel (come i bordi dei
	 * chunk), almeno 1 px, ritagliati a {@code [-1, limit + 1]}; {@code null} se fuori.
	 */
	static int @Nullable [] span(double s0, double s1, int limit) {
		return clip(rawSpan(s0, s1), limit);
	}

	/**
	 * I bordi interi {@code {a, b}} da {@code s0} a {@code s1} senza ritaglio (WP-97: servono al bordo delle aree, che
	 * guarda anche le righe fuori dallo schermo): arrotondati al pixel, almeno 1 px.
	 */
	static long[] rawSpan(double s0, double s1) {
		long a = Math.round(s0);
		long b = Math.round(s1);
		if (b - a < 1) {
			a = (long) Math.floor((s0 + s1) / 2);
			b = a + 1;
		}
		return new long[] {a, b};
	}

	/** {@code s} ritagliato a {@code [-1, limit + 1]}, come i riempimenti; {@code null} se fuori. */
	private static int @Nullable [] clip(long[] s, int limit) {
		long a = Math.max(s[0], -1);
		long b = Math.min(s[1], limit + 1L);
		return a >= b ? null : new int[] {(int) a, (int) b};
	}

	/** Il quadrato del raggio del cerchio, in celle: la distanza tra i centri di A e B (intera al quadrato). */
	static long radiusSquared(int ax, int az, int bx, int bz) {
		long dx = (long) bx - ax;
		long dz = (long) bz - az;
		return dx * dx + dz * dz;
	}

	/** {@code floor(sqrt(v))} esatto per {@code v >= 0}. */
	static long isqrt(long v) {
		long r = (long) Math.sqrt((double) v);
		while (r * r > v) {
			r--;
		}
		while ((r + 1) * (r + 1) <= v) {
			r++;
		}
		return r;
	}

	/** {@code true} se la cella {@code (i, j)} sta nel cerchio di centro A e raggio fino al centro di B. */
	public static boolean inCircle(long i, long j, int ax, int az, int bx, int bz) {
		long di = i - ax;
		long dj = j - az;
		return di * di + dj * dj <= radiusSquared(ax, az, bx, bz);
	}

	/**
	 * Il riempimento del cerchio a schermo, come strisce {@code {x0, y0, x1, y1}} (fine esclusa) ritagliate allo
	 * schermo: una per riga di celle, dalla prima all'ultima cella della riga dentro il cerchio; con righe più basse di 1
	 * px una per riga di pixel (la riga di celle al centro del pixel), quindi mai più strisce dell'altezza dello schermo;
	 * un cerchio più piccolo di 1 px è 1 × 1 px. È il {@link Area#fill} di {@link #circleArea}.
	 */
	public static List<int[]> circleStrips(double k, int ax, int az, int bx, int bz, Camera cam, int w, int h) {
		return circleArea(k, ax, az, bx, bz, cam, w, h).fill();
	}

	/**
	 * Un'area a schermo (WP-97): riempimento e bordo di 1 px, come rettangoli {@code {x0, y0, x1, y1}} (fine esclusa) da
	 * passare a {@code fill}, il bordo dopo il riempimento.
	 *
	 * @param fill   il riempimento, ritagliato a {@code [-1, w + 1] × [-1, h + 1]}
	 * @param border il bordo: i pixel più esterni della forma (dentro: la forma non si allarga), lungo il contorno delle
	 *               celle (a scalini per il cerchio), ritagliato allo schermo {@code [0, w) × [0, h)}, quindi dove la
	 *               forma esce dallo schermo non c'è bordo. Nessun pixel in due rettangoli; al più qualche rettangolo per
	 *               striscia del riempimento
	 */
	public record Area(List<int[]> fill, List<int[]> border) {
	}

	/**
	 * Il rettangolo delle celle da A a B (come {@link #rect}) con il suo bordo (WP-97): i quattro lati di 1 px dentro il
	 * rettangolo; un lato fuori dallo schermo non c'è. Un rettangolo di 1 o 2 px è tutto bordo. {@code null} se fuori.
	 */
	public static @Nullable Area rectArea(double k, int ax, int az, int bx, int bz, Camera cam, int w, int h) {
		long[] xs = rawSpan(cam.chunkToScreenX((double) Math.min(ax, bx) * k),
				cam.chunkToScreenX((Math.max(ax, bx) + 1.0) * k));
		long[] zs = rawSpan(cam.chunkToScreenZ((double) Math.min(az, bz) * k),
				cam.chunkToScreenZ((Math.max(az, bz) + 1.0) * k));
		int[] cx = clip(xs, w);
		int[] cz = clip(zs, h);
		if (cx == null || cz == null) {
			return null;
		}
		List<int[]> border = new ArrayList<>(4);
		rowBorder(border, xs[0], xs[1], zs[0], zs[1], null, null, w, h);
		return new Area(List.of(new int[] {cx[0], cz[0], cx[1], cz[1]}), border);
	}

	/**
	 * Il cerchio a schermo con il suo bordo (WP-97). Riempimento: le strisce di {@link #circleStrips}. Bordo, per ogni
	 * striscia (riga di celle o, da lontano, riga di pixel): il primo e l'ultimo pixel, in cima le parti che la striscia
	 * di sopra non copre e in fondo quelle che non copre la striscia di sotto (anche se quella è fuori dallo schermo);
	 * cioè i pixel della forma con un vicino (sopra, sotto, a destra o a sinistra) fuori dalla forma.
	 */
	public static Area circleArea(double k, int ax, int az, int bx, int bz, Camera cam, int w, int h) {
		Area area = new Area(new ArrayList<>(), new ArrayList<>());
		long r2 = radiusSquared(ax, az, bx, bz);
		long r = isqrt(r2);
		double sx0 = cam.chunkToScreenX((ax - r) * k);
		double sx1 = cam.chunkToScreenX((ax + r + 1) * k);
		double sy0 = cam.chunkToScreenZ((az - r) * k);
		double sy1 = cam.chunkToScreenZ((az + r + 1) * k);
		if (sx1 < -1 || sx0 > w + 1 || sy1 < -1 || sy0 > h + 1) {
			return area;
		}
		if (sx1 - sx0 < 1 || sy1 - sy0 < 1) {
			long[] xs = rawSpan(sx0, sx1);
			long[] zs = rawSpan(sy0, sy1);
			if (clip(xs, w) != null && clip(zs, h) != null) {
				addRow(area, xs, zs[0], zs[1], null, null, w, h);
			}
			return area;
		}
		double rowPx = cam.pixelsPerChunk() * k;
		if (rowPx >= 1) {
			long first = Math.max(az - r, (long) Math.floor(cam.screenToChunkZ(-1) / k));
			long last = Math.min(az + r, (long) Math.floor(cam.screenToChunkZ(h + 1) / k));
			if (first > last) {
				return area;
			}
			long[] above = first - 1 >= az - r ? rowSpan(k, ax, az, r2, first - 1, cam) : null;
			long[] row = rowSpan(k, ax, az, r2, first, cam);
			for (long j = first; j <= last; j++) {
				long[] below = j + 1 <= az + r ? rowSpan(k, ax, az, r2, j + 1, cam) : null;
				long[] zs = rawSpan(cam.chunkToScreenZ(j * k), cam.chunkToScreenZ((j + 1) * k));
				addRow(area, row, zs[0], zs[1], above, below, w, h);
				above = row;
				row = below;
			}
		} else {
			int first = (int) Math.max(0, Math.floor(sy0));
			int last = (int) Math.min(h - 1, Math.ceil(sy1) - 1);
			long[] above = pixelRow(k, ax, az, r, r2, first - 1, cam);
			long[] row = pixelRow(k, ax, az, r, r2, first, cam);
			for (int py = first; py <= last; py++) {
				long[] below = pixelRow(k, ax, az, r, r2, py + 1, cam);
				if (row != null) {
					addRow(area, row, py, py + 1, above, below, w, h);
				}
				above = row;
				row = below;
			}
		}
		return area;
	}

	/** I bordi a schermo, senza ritaglio, delle celle della riga {@code j} dentro il cerchio. */
	private static long[] rowSpan(double k, int ax, int az, long r2, long j, Camera cam) {
		long dj = j - az;
		long half = isqrt(r2 - dj * dj);
		return rawSpan(cam.chunkToScreenX((ax - half) * k), cam.chunkToScreenX((ax + half + 1) * k));
	}

	/**
	 * Come {@link #rowSpan} per la riga di celle al centro della riga di pixel {@code py}; {@code null} se quella riga
	 * di celle non è nel cerchio.
	 */
	private static long @Nullable [] pixelRow(double k, int ax, int az, long r, long r2, int py, Camera cam) {
		long j = (long) Math.floor(cam.screenToChunkZ(py + 0.5) / k);
		return j < az - r || j > az + r ? null : rowSpan(k, ax, az, r2, j, cam);
	}

	/**
	 * Una striscia dell'area, {@code [xs[0], xs[1]) × [y0, y1)} senza ritaglio: il riempimento ritagliato e il bordo
	 * ({@link #rowBorder}) con le strisce di sopra e di sotto.
	 */
	private static void addRow(Area area, long[] xs, long y0, long y1, long @Nullable [] above,
			long @Nullable [] below, int w, int h) {
		int[] cx = clip(xs, w);
		int[] cz = clip(new long[] {y0, y1}, h);
		if (cx != null && cz != null) {
			area.fill().add(new int[] {cx[0], cz[0], cx[1], cz[1]});
		}
		rowBorder(area.border(), xs[0], xs[1], y0, y1, above, below, w, h);
	}

	/** Un intervallo che copre tutto: nessuna parte della riga è scoperta. */
	private static final long[] COVERED = {Long.MIN_VALUE, Long.MAX_VALUE};

	/**
	 * Il bordo di 1 px della striscia {@code [a, b) × [y0, y1)} (senza ritaglio), dentro la striscia: la colonna
	 * {@code a}, la colonna {@code b - 1}, in cima le parti di {@code [a, b)} fuori da {@code above} (la striscia di
	 * sopra; {@code null} se non c'è: tutta la riga) e in fondo quelle fuori da {@code below}. Con una striscia alta 1 px
	 * cima e fondo sono la stessa riga, unita in un solo passaggio. Ogni pixel una volta sola, ritagliato allo schermo.
	 */
	static void rowBorder(List<int[]> out, long a, long b, long y0, long y1, long @Nullable [] above,
			long @Nullable [] below, int w, int h) {
		if (y1 - y0 == 1) {
			edge(out, a, b, y0, above, below, w, h);
			return;
		}
		edge(out, a, b, y0, above, COVERED, w, h);
		edge(out, a, b, y1 - 1, below, COVERED, w, h);
		if (y1 - y0 > 2) {
			add(out, a, y0 + 1, a + 1, y1 - 1, w, h);
			if (b - 1 > a) {
				add(out, b - 1, y0 + 1, b, y1 - 1, w, h);
			}
		}
	}

	/**
	 * La riga {@code y} del bordo della striscia {@code [a, b)}: il primo e l'ultimo pixel più le parti fuori da
	 * {@code c1} e da {@code c2} ({@code null} = niente: tutto scoperto), unite in intervalli separati.
	 */
	private static void edge(List<int[]> out, long a, long b, long y, long @Nullable [] c1, long @Nullable [] c2,
			int w, int h) {
		if (y < 0 || y >= h || b <= 0 || a >= w) {
			return;
		}
		List<long[]> parts = new ArrayList<>(6);
		parts.add(new long[] {a, a + 1});
		parts.add(new long[] {b - 1, b});
		uncovered(parts, a, b, c1);
		uncovered(parts, a, b, c2);
		parts.sort((p, q) -> Long.compare(p[0], q[0]));
		long from = parts.getFirst()[0];
		long to = parts.getFirst()[1];
		for (int i = 1; i < parts.size(); i++) {
			long[] p = parts.get(i);
			if (p[0] > to) {
				add(out, from, y, to, y + 1, w, h);
				from = p[0];
			}
			to = Math.max(to, p[1]);
		}
		add(out, from, y, to, y + 1, w, h);
	}

	/** Le parti di {@code [a, b)} fuori da {@code c} (tutto se {@code c} è {@code null}), aggiunte a {@code parts}. */
	private static void uncovered(List<long[]> parts, long a, long b, long @Nullable [] c) {
		if (c == null) {
			parts.add(new long[] {a, b});
			return;
		}
		if (Math.min(b, c[0]) > a) {
			parts.add(new long[] {a, Math.min(b, c[0])});
		}
		if (b > Math.max(a, c[1])) {
			parts.add(new long[] {Math.max(a, c[1]), b});
		}
	}

	/** Il rettangolo {@code [x0, x1) × [y0, y1)} ritagliato allo schermo {@code [0, w) × [0, h)}, se non è vuoto. */
	private static void add(List<int[]> out, long x0, long y0, long x1, long y1, int w, int h) {
		long a = Math.max(x0, 0);
		long b = Math.min(x1, w);
		long c = Math.max(y0, 0);
		long d = Math.min(y1, h);
		if (a < b && c < d) {
			out.add(new int[] {(int) a, (int) c, (int) b, (int) d});
		}
	}

	/**
	 * Il contorno d'accento di un segmento o di una retta (WP-97: la forma sotto il cursore in modalità disegno), come
	 * linee di 1 px da passare a {@code MapTheme.line}: i due lati lunghi a {@code width / 2 + 0,5} px dalla linea (il
	 * pixel subito fuori dallo spessore: il bordo esterno a {@code width / 2 + 1}) e, solo per il segmento, i due
	 * estremi 0,5 px oltre i centri di A e B, lunghi quanto lo spessore più 2 px (chiudono gli angoli). Ritagliate come
	 * la linea: un estremo fuori dallo schermo non c'è. Vuoto con A = B.
	 */
	public static List<Line> outline(DrawingKind kind, double k, int ax, int az, int bx, int bz, int width, Camera cam,
			int w, int h) {
		List<Line> out = new ArrayList<>(4);
		Line l = unclipped(kind, k, ax, az, bx, bz, cam, w, h);
		if (l == null) {
			return out;
		}
		double dx = l.x1() - l.x0();
		double dy = l.y1() - l.y0();
		double len = Math.hypot(dx, dy);
		if (len == 0) {
			return out;
		}
		double ux = dx / len;
		double uy = dy / len;
		double side = width / 2.0 + 0.5;
		for (int s = 1; s >= -1; s -= 2) {
			double ox = -uy * side * s;
			double oy = ux * side * s;
			addClipped(out, l.x0() + ox, l.y0() + oy, l.x1() + ox, l.y1() + oy, w, h);
		}
		if (kind == DrawingKind.SEGMENT) {
			double end = width / 2.0 + 1;
			double ex = -uy * end;
			double ey = ux * end;
			double cx = l.x0() - ux * 0.5;
			double cy = l.y0() - uy * 0.5;
			addClipped(out, cx + ex, cy + ey, cx - ex, cy - ey, w, h);
			cx = l.x1() + ux * 0.5;
			cy = l.y1() + uy * 0.5;
			addClipped(out, cx + ex, cy + ey, cx - ex, cy - ey, w, h);
		}
		return out;
	}

	/** Una linea di 1 px ritagliata allo schermo più il margine, se ci passa. */
	private static void addClipped(List<Line> out, double x0, double y0, double x1, double y1, int w, int h) {
		double m = CLIP_MARGIN + 1;
		double[] c = NavLayer.clip(x0, y0, x1, y1, -m, -m, w + m, h + m);
		if (c != null) {
			out.add(new Line(c[0], c[1], c[2], c[3]));
		}
	}

	/**
	 * {@code true} se il punto {@code (mx, my)} colpisce la forma: segmento e retta entro metà dello spessore più
	 * {@value #LINE_HIT_PX} px dalla linea; rettangolo e cerchio col punto sulla forma, più {@value #SMALL_MARGIN_PX} px
	 * intorno se la forma ha un lato sotto {@value #SMALL_PX} px.
	 */
	public static boolean hits(Drawing d, double k, Camera cam, int w, int h, double mx, double my) {
		if (k <= 0) {
			return false;
		}
		switch (d.kind()) {
			case SEGMENT, LINE -> {
				Line l = unclipped(d.kind(), k, d.x1(), d.z1(), d.x2(), d.z2(), cam, w, h);
				return l != null && distance(l, d.kind() == DrawingKind.SEGMENT, mx, my) <= d.width() / 2.0 + LINE_HIT_PX;
			}
			case RECT -> {
				int[] r = rect(k, d.x1(), d.z1(), d.x2(), d.z2(), cam, w, h);
				return r != null && inside(r, mx, my);
			}
			case CIRCLE -> {
				long r = isqrt(radiusSquared(d.x1(), d.z1(), d.x2(), d.z2()));
				int[] xs = span(cam.chunkToScreenX((d.x1() - r) * k), cam.chunkToScreenX((d.x1() + r + 1) * k), w);
				int[] zs = span(cam.chunkToScreenZ((d.z1() - r) * k), cam.chunkToScreenZ((d.z1() + r + 1) * k), h);
				if (xs == null || zs == null) {
					return false;
				}
				int[] box = {xs[0], zs[0], xs[1], zs[1]};
				if (box[2] - box[0] < SMALL_PX || box[3] - box[1] < SMALL_PX) {
					return inside(box, mx, my);
				}
				long i = (long) Math.floor(cam.screenToChunkX(mx) / k);
				long j = (long) Math.floor(cam.screenToChunkZ(my) / k);
				return inCircle(i, j, d.x1(), d.z1(), d.x2(), d.z2());
			}
		}
		return false;
	}

	/** Il punto sul rettangolo {@code {x0, y0, x1, y1}}, con il margine delle forme piccole. */
	private static boolean inside(int[] r, double mx, double my) {
		int m = r[2] - r[0] < SMALL_PX || r[3] - r[1] < SMALL_PX ? SMALL_MARGIN_PX : 0;
		return mx >= r[0] - m && mx < r[2] + m && my >= r[1] - m && my < r[3] + m;
	}

	/** La distanza del punto dal segmento ({@code segment}) o dalla retta per i due estremi di {@code l}. */
	static double distance(Line l, boolean segment, double px, double py) {
		double dx = l.x1() - l.x0();
		double dy = l.y1() - l.y0();
		double len2 = dx * dx + dy * dy;
		if (len2 == 0) {
			return Math.hypot(px - l.x0(), py - l.y0());
		}
		double t = ((px - l.x0()) * dx + (py - l.y0()) * dy) / len2;
		if (segment) {
			t = Math.clamp(t, 0, 1);
		}
		return Math.hypot(px - (l.x0() + t * dx), py - (l.y0() + t * dy));
	}

	/**
	 * La forma colpita dal punto {@code (mx, my)} tra quelle di {@code drawings} che la vista mostra: vince la più
	 * recente (l'ultima della lista, disegnata sopra); {@code null} se nessuna.
	 */
	public static @Nullable Drawing hitTest(List<Drawing> drawings, MapView view, Camera cam, int w, int h, double mx,
			double my) {
		for (int i = drawings.size() - 1; i >= 0; i--) {
			Drawing d = drawings.get(i);
			if (hits(d, scale(d, view), cam, w, h, mx, my)) {
				return d;
			}
		}
		return null;
	}
}
