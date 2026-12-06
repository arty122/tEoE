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
 * tratti, rettangoli e strisce già ritagliati allo schermo, più l'hit-test del tasto destro.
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
		long a = Math.round(s0);
		long b = Math.round(s1);
		if (b - a < 1) {
			a = (long) Math.floor((s0 + s1) / 2);
			b = a + 1;
		}
		a = Math.max(a, -1);
		b = Math.min(b, limit + 1L);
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
	 * un cerchio più piccolo di 1 px è 1 × 1 px.
	 */
	public static List<int[]> circleStrips(double k, int ax, int az, int bx, int bz, Camera cam, int w, int h) {
		List<int[]> out = new ArrayList<>();
		long r2 = radiusSquared(ax, az, bx, bz);
		long r = isqrt(r2);
		double sx0 = cam.chunkToScreenX((ax - r) * k);
		double sx1 = cam.chunkToScreenX((ax + r + 1) * k);
		double sy0 = cam.chunkToScreenZ((az - r) * k);
		double sy1 = cam.chunkToScreenZ((az + r + 1) * k);
		if (sx1 < -1 || sx0 > w + 1 || sy1 < -1 || sy0 > h + 1) {
			return out;
		}
		if (sx1 - sx0 < 1 || sy1 - sy0 < 1) {
			int[] xs = span(sx0, sx1, w);
			int[] zs = span(sy0, sy1, h);
			if (xs != null && zs != null) {
				out.add(new int[] {xs[0], zs[0], xs[1], zs[1]});
			}
			return out;
		}
		double rowPx = cam.pixelsPerChunk() * k;
		if (rowPx >= 1) {
			long first = Math.max(az - r, (long) Math.floor(cam.screenToChunkZ(-1) / k));
			long last = Math.min(az + r, (long) Math.floor(cam.screenToChunkZ(h + 1) / k));
			for (long j = first; j <= last; j++) {
				int[] zs = span(cam.chunkToScreenZ(j * k), cam.chunkToScreenZ((j + 1) * k), h);
				int[] xs = rowSpan(k, ax, az, r2, j, cam, w);
				if (zs != null && xs != null) {
					out.add(new int[] {xs[0], zs[0], xs[1], zs[1]});
				}
			}
		} else {
			int first = (int) Math.max(0, Math.floor(sy0));
			int last = (int) Math.min(h - 1, Math.ceil(sy1) - 1);
			for (int py = first; py <= last; py++) {
				long j = (long) Math.floor(cam.screenToChunkZ(py + 0.5) / k);
				if (j < az - r || j > az + r) {
					continue;
				}
				int[] xs = rowSpan(k, ax, az, r2, j, cam, w);
				if (xs != null) {
					out.add(new int[] {xs[0], py, xs[1], py + 1});
				}
			}
		}
		return out;
	}

	/** I bordi a schermo delle celle della riga {@code j} dentro il cerchio; {@code null} se fuori dallo schermo. */
	private static int @Nullable [] rowSpan(double k, int ax, int az, long r2, long j, Camera cam, int w) {
		long dj = j - az;
		long half = isqrt(r2 - dj * dj);
		return span(cam.chunkToScreenX((ax - half) * k), cam.chunkToScreenX((ax + half + 1) * k), w);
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
