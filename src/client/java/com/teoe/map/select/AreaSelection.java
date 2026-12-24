package com.teoe.map.select;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapInputController;
import com.teoe.map.view.MapView;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3x2fStack;

/**
 * La selezione di un'area sulla mappa (SPEC §7.4): {@code Shift} + trascinamento sinistro. Il trascinamento lo segue
 * {@code MapInputController}; qui c'è la selezione <b>tenuta</b> dopo il rilascio e il disegno del rettangolo
 * (riempimento leggero, bordo, dimensioni in chunk e in blocchi), allineato ai chunk.
 * <p>
 * Dopo il rilascio la selezione resta visibile finché è aperto il menu dell'area: si nasconde quando il menu si chiude
 * (scelta di una voce, click fuori, {@code ESC}, rotellina, chiusura della mappa o cambio vista) e quando si apre il
 * menu di un punto. Solo render thread.
 * <p>
 * WP-70: riempimento e bordo del colore d'accento del tema ({@link MapTheme}), quadratini agli angoli, etichetta su un
 * pannello del tema.
 * <p>
 * WP-78: la selezione può essere più grande dello schermo. Il rettangolo si ritaglia al viewport (i lati e gli angoli
 * fuori dallo schermo non si vedono), l'etichetta resta dentro lo schermo ({@link #labelY}) e un rettangolo tutto fuori
 * (la selezione tenuta mentre la camera segue il giocatore) non si disegna.
 * <p>
 * WP-84, <b>poligono</b> ({@code Ctrl} + click): in costruzione ({@link #renderDraft}) i lati con linee d'accento di
 * 1 px, i vertici come quadratini di 3 px (il primo di 5 px quando un click col cursore sopra lo chiuderebbe) e il lato
 * provvisorio dall'ultimo vertice all'angolo sotto il cursore; chiuso e tenuto col menu dell'area ({@link #render}) un
 * riempimento d'accento leggero dei chunk dentro (righe di {@link ChunkShape#spans} alla scala dello schermo, ritagliate
 * al viewport: al più un rettangolo per intervallo per riga di schermo, {@link #fillRows}), i lati, i vertici e
 * l'etichetta con i chunk dentro ({@link #countLabel}).
 */
public final class AreaSelection {
	private static final int FILL = MapTheme.alpha(MapTheme.ACCENT, 0x28);
	private static final int BORDER = MapTheme.alpha(MapTheme.ACCENT, 0xE0);
	private static final int CORNER = MapTheme.ACCENT;
	private static final int LABEL_TEXT = MapTheme.TEXT;

	private static @Nullable ChunkShape held;
	private static @Nullable String heldViewId;

	private AreaSelection() {
	}

	/** Tiene visibile {@code shape} della vista {@code view} mentre si apre il menu dell'area. */
	public static void hold(MapView view, ChunkShape shape) {
		held = shape;
		heldViewId = view.id();
	}

	/** Nasconde la selezione tenuta. */
	public static void clear() {
		held = null;
		heldViewId = null;
	}

	/**
	 * La selezione tenuta da disegnare nella vista {@code view}: c'è solo se il menu dell'area è ancora aperto; quando
	 * non lo è più la selezione si scarta.
	 */
	public static @Nullable ChunkShape visible(MapView view, boolean menuOpen) {
		if (held == null) {
			return null;
		}
		if (!menuOpen || !view.id().equals(heldViewId)) {
			clear();
			return null;
		}
		return held;
	}

	/** Disegna la forma {@code shape}: il rettangolo con le sue dimensioni o il poligono chiuso coi chunk dentro. */
	public static void render(GuiCanvas g, Font font, Camera cam, ChunkShape shape, int w, int h) {
		if (shape instanceof ChunkShape.Polygon p) {
			renderPolygon(g, font, cam, p, w, h);
		} else {
			render(g, font, cam, shape.bounds(), w, h);
		}
	}

	/** Disegna il rettangolo di chunk {@code rect} con le sue dimensioni, in uno schermo di {@code w × h} pixel della GUI. */
	public static void render(GuiCanvas g, Font font, Camera cam, ChunkRect rect, int w, int h) {
		int[] b = renderRect(g, cam, rect, w, h, FILL, BORDER, CORNER);
		if (b != null) {
			label(g, font, sizeLabel(rect), b[0], b[1], b[2], b[3], w, h);
		}
	}

	/**
	 * Disegna una forma senza etichetta, coi colori dati (WP-126: le aree mappate); {@code fill} 0 = solo il bordo.
	 */
	public static void renderShape(GuiCanvas g, Camera cam, ChunkShape shape, int w, int h, int fill, int border,
			int corner) {
		if (shape instanceof ChunkShape.Polygon p) {
			renderPolygon(g, cam, p, w, h, fill, border, corner);
		} else {
			renderRect(g, cam, shape.bounds(), w, h, fill, border, corner);
		}
	}

	/** Il rettangolo {@code {x0, y0, x1, y1}} disegnato a schermo; {@code null} se è tutto fuori. */
	private static int @Nullable [] renderRect(GuiCanvas g, Camera cam, ChunkRect rect, int w, int h, int fill,
			int border, int corner) {
		int x0 = clamp(Math.floor(cam.chunkToScreenX(rect.minX())), w);
		int y0 = clamp(Math.floor(cam.chunkToScreenZ(rect.minZ())), h);
		int x1 = clamp(Math.ceil(cam.chunkToScreenX(rect.maxX() + 1.0)), w);
		int y1 = clamp(Math.ceil(cam.chunkToScreenZ(rect.maxZ() + 1.0)), h);
		if (x1 <= 0 || y1 <= 0 || x0 >= w || y0 >= h) {
			return null; // tutta fuori dallo schermo: niente rettangolo né etichetta
		}
		x1 = Math.max(x1, x0 + 1);
		y1 = Math.max(y1, y0 + 1);
		if (fill != 0) {
			g.fill(x0, y0, x1, y1, fill);
		}
		g.renderOutline(x0, y0, x1 - x0, y1 - y0, border);
		corner(g, x0, y0, corner);
		corner(g, x1 - 1, y0, corner);
		corner(g, x0, y1 - 1, corner);
		corner(g, x1 - 1, y1 - 1, corner);
		return new int[] {x0, y0, x1, y1};
	}

	/** Il poligono chiuso (WP-84): riempimento dei chunk dentro, lati, vertici ed etichetta col conteggio. */
	private static void renderPolygon(GuiCanvas g, Font font, Camera cam, ChunkShape.Polygon p, int w, int h) {
		int[] b = renderPolygon(g, cam, p, w, h, FILL, BORDER, CORNER);
		if (b != null) {
			label(g, font, countLabel(p), b[0], b[1], b[2], b[3], w, h);
		}
	}

	/** Come {@link #renderRect}, per il poligono. */
	private static int @Nullable [] renderPolygon(GuiCanvas g, Camera cam, ChunkShape.Polygon p, int w, int h, int fill,
			int border, int corner) {
		ChunkRect b = p.bounds();
		int x0 = clamp(Math.floor(cam.chunkToScreenX(b.minX())), w);
		int y0 = clamp(Math.floor(cam.chunkToScreenZ(b.minZ())), h);
		int x1 = clamp(Math.ceil(cam.chunkToScreenX(b.maxX() + 1.0)), w);
		int y1 = clamp(Math.ceil(cam.chunkToScreenZ(b.maxZ() + 1.0)), h);
		if (x1 <= 0 || y1 <= 0 || x0 >= w || y0 >= h) {
			return null; // tutto fuori dallo schermo
		}
		if (fill != 0) {
			fillRows(cam, p, w, h, (fx0, fy0, fx1, fy1) -> g.fill(fx0, fy0, fx1, fy1, fill));
		}
		int n = p.size();
		for (int i = 0; i < n; i++) {
			int j = (i + 1) % n;
			line(g, cam.chunkToScreenX(p.x(i)), cam.chunkToScreenZ(p.z(i)), cam.chunkToScreenX(p.x(j)),
					cam.chunkToScreenZ(p.z(j)), w, h, border);
		}
		for (int i = 0; i < n; i++) {
			vertex(g, cam.chunkToScreenX(p.x(i)), cam.chunkToScreenZ(p.z(i)), 1, w, h, corner);
		}
		return new int[] {x0, y0, Math.max(x1, x0 + 1), Math.max(y1, y0 + 1)};
	}

	/**
	 * Il poligono in costruzione (WP-84): lati, lato provvisorio dall'ultimo vertice all'angolo sotto il cursore e
	 * vertici (il primo più grande se un click lo chiuderebbe).
	 */
	public static void renderDraft(GuiCanvas g, Camera cam, MapInputController.PolygonDraft d, int w, int h) {
		renderDraft(g, cam, d, w, h, BORDER, CORNER);
	}

	/** Come l'altro {@code renderDraft}, coi colori dati (WP-126). */
	public static void renderDraft(GuiCanvas g, Camera cam, MapInputController.PolygonDraft d, int w, int h, int border,
			int corner) {
		int[] xs = d.xs();
		int[] zs = d.zs();
		int n = xs.length;
		for (int i = 0; i + 1 < n; i++) {
			line(g, cam.chunkToScreenX(xs[i]), cam.chunkToScreenZ(zs[i]), cam.chunkToScreenX(xs[i + 1]),
					cam.chunkToScreenZ(zs[i + 1]), w, h, border);
		}
		line(g, cam.chunkToScreenX(xs[n - 1]), cam.chunkToScreenZ(zs[n - 1]), cam.chunkToScreenX(d.cursorX()),
				cam.chunkToScreenZ(d.cursorZ()), w, h, border);
		for (int i = n - 1; i >= 0; i--) {
			vertex(g, cam.chunkToScreenX(xs[i]), cam.chunkToScreenZ(zs[i]), i == 0 && d.closable() ? 2 : 1, w, h, corner);
		}
	}

	/** Un rettangolo pieno del riempimento, in pixel della GUI (estremi {@code x1}, {@code y1} esclusi). */
	@FunctionalInterface
	interface FillSink {
		void fill(int x0, int y0, int x1, int y1);
	}

	/**
	 * Le righe del riempimento del poligono {@code p} nello schermo {@code w × h} (WP-84), ritagliate al viewport e senza
	 * sovrapposizioni. Da vicino (almeno 1 px per chunk) una riga per riga di chunk visibile, con gli intervalli di
	 * {@link ChunkShape#spans} (i chunk dentro, esatti); da lontano una riga per riga di schermo, con gli intervalli della
	 * retta al centro del pixel ({@link ChunkShape.Polygon#crossings}). In entrambi i casi al più un rettangolo per
	 * intervallo per riga di schermo.
	 */
	static void fillRows(Camera cam, ChunkShape.Polygon p, int w, int h, FillSink sink) {
		ChunkRect b = p.bounds();
		if (cam.pixelsPerChunk() >= 1) {
			int czFrom = (int) Math.max(b.minZ(), Math.floor(cam.screenToChunkZ(0)));
			int czTo = (int) Math.min(b.maxZ(), Math.floor(cam.screenToChunkZ(h)));
			for (int cz = czFrom; cz <= czTo; cz++) {
				int y0 = clampTo(Math.round(cam.chunkToScreenZ(cz)), h);
				int y1 = clampTo(Math.round(cam.chunkToScreenZ(cz + 1.0)), h);
				if (y1 <= y0) {
					continue;
				}
				int[] s = p.spans(cz);
				for (int i = 0; i < s.length; i += 2) {
					int x0 = clampTo(Math.round(cam.chunkToScreenX(s[i])), w);
					int x1 = clampTo(Math.round(cam.chunkToScreenX(s[i + 1] + 1.0)), w);
					if (x1 > x0) {
						sink.fill(x0, y0, x1, y1);
					}
				}
			}
			return;
		}
		int yFrom = clampTo(Math.round(cam.chunkToScreenZ(b.minZ())), h);
		int yTo = clampTo(Math.round(cam.chunkToScreenZ(b.maxZ() + 1.0)), h);
		for (int y = yFrom; y < yTo; y++) {
			double[] c = p.crossings(cam.screenToChunkZ(y + 0.5));
			for (int i = 0; i + 1 < c.length; i += 2) {
				int x0 = clampTo(Math.round(cam.chunkToScreenX(c[i])), w);
				int x1 = clampTo(Math.round(cam.chunkToScreenX(c[i + 1])), w);
				if (x1 > x0) {
					sink.fill(x0, y, x1, y + 1);
				}
			}
		}
	}

	/** L'etichetta {@code text} centrata sopra (o sotto, o dentro) il rettangolo a schermo {@code x0..x1 × y0..y1}. */
	private static void label(GuiCanvas g, Font font, Component text, int x0, int y0, int x1, int y1, int w, int h) {
		int tw = font.width(text);
		int lx = Math.clamp((x0 + x1) / 2 - tw / 2, 2, Math.max(2, w - tw - 2));
		int ly = labelY(y0, y1, font.lineHeight, h);
		MapTheme.panel(g, lx - 3, ly - 3, lx + tw + 2, ly + font.lineHeight + 1);
		g.drawString(font, text, lx, ly, LABEL_TEXT, false);
	}

	/**
	 * La riga dell'etichetta delle dimensioni per un rettangolo da {@code y0} a {@code y1} (già limitati a poco fuori
	 * dallo schermo) in uno schermo alto {@code h}: sopra il rettangolo se c'è spazio, altrimenti sotto, altrimenti
	 * (rettangolo alto quanto lo schermo, WP-78) dentro, in alto. Sempre dentro lo schermo.
	 */
	static int labelY(int y0, int y1, int lineHeight, int h) {
		int above = y0 - lineHeight - 3;
		if (above >= 2) {
			return above;
		}
		int below = y1 + 3;
		if (below + lineHeight + 2 <= h) {
			return below;
		}
		return Math.clamp(Math.max(y0, 0) + 4L, 2, Math.max(2, h - lineHeight - 2));
	}

	/** Un quadratino di 3 × 3 px centrato sul pixel d'angolo {@code (x, y)} del bordo. */
	private static void corner(GuiCanvas g, int x, int y, int argb) {
		g.fill(x - 1, y - 1, x + 2, y + 2, argb);
	}

	/** Un vertice del poligono in {@code (sx, sy)}: quadratino di lato {@code 2r + 1}, se è sullo schermo. */
	private static void vertex(GuiCanvas g, double sx, double sy, int r, int w, int h, int argb) {
		if (sx < -r || sy < -r || sx > w + r || sy > h + r) {
			return;
		}
		int x = (int) Math.floor(sx);
		int y = (int) Math.floor(sy);
		g.fill(x - r, y - r, x + r + 1, y + r + 1, argb);
	}

	/**
	 * Una linea di 1 px (un quad ruotato, come quelle dei goal di navigazione) da {@code (x0, y0)} a {@code (x1, y1)},
	 * ritagliata a poco fuori dallo schermo {@code w × h} (i lati lunghissimi non devono traboccare).
	 */
	private static void line(GuiCanvas g, double x0, double y0, double x1, double y1, int w, int h, int argb) {
		double[] c = clip(x0, y0, x1, y1, -2, -2, w + 2.0, h + 2.0);
		if (c == null) {
			return;
		}
		double dx = c[2] - c[0];
		double dy = c[3] - c[1];
		double len = Math.sqrt(dx * dx + dy * dy);
		if (len < 0.01) {
			return;
		}
		Matrix3x2fStack pose = g.pose();
		pose.pushMatrix();
		pose.translate((float) c[0], (float) c[1]);
		pose.rotate((float) Math.atan2(dy, dx));
		pose.scale((float) len, 1f);
		pose.translate(0f, -0.5f);
		g.fill(0, 0, 1, 1, argb);
		pose.popMatrix();
	}

	/**
	 * Il segmento {@code (x0, y0) → (x1, y1)} ritagliato al rettangolo {@code [minX, maxX] × [minY, maxY]}
	 * (Liang–Barsky): {@code {x0, y0, x1, y1}}, {@code null} se è tutto fuori.
	 */
	static double @Nullable [] clip(double x0, double y0, double x1, double y1, double minX, double minY,
			double maxX, double maxY) {
		double dx = x1 - x0;
		double dy = y1 - y0;
		double t0 = 0;
		double t1 = 1;
		double[] p = {-dx, dx, -dy, dy};
		double[] q = {x0 - minX, maxX - x0, y0 - minY, maxY - y0};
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

	/** "W × H chunk (W·16 × H·16 blocchi)". */
	public static Component sizeLabel(ChunkRect rect) {
		return Component.translatable("teoe_map.select.size", rect.width(), rect.height(), rect.width() * 16L,
				rect.height() * 16L);
	}

	/** "1234 chunk": i chunk dentro la forma (WP-84, etichetta del poligono e intestazione del suo menu). */
	public static Component countLabel(ChunkShape shape) {
		return Component.translatable("teoe_map.select.polygon.size", shape.chunkCount());
	}

	/** Coordinate dello schermo limitate a poco fuori dai bordi (i rettangoli enormi non devono traboccare negli int). */
	private static int clamp(double v, int size) {
		return (int) Math.max(-2, Math.min(size + 2, v));
	}

	/** Una coordinata dello schermo limitata a {@code 0..size}. */
	private static int clampTo(long v, int size) {
		return (int) Math.max(0, Math.min(size, v));
	}
}
