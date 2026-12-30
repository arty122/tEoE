package com.teoe.map.draw;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.DimKey;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Le forme disegnate sulla mappa (WP-95), dallo store del mondo ({@link Drawings#current()}): sopra le highway, sotto
 * pin, checkpoint, goal e giocatore; in tutte le viste e nella minimappa (stessa istanza, nessuno stato legato a
 * schermo o mouse, come l'{@code HighwayLayer}). Ogni forma si disegna solo nella vista in cui è stata disegnata
 * (WP-110: l'overlay o la vista della sua dimensione), in ordine di inserimento: la più recente sopra.
 * Segmento e retta: linea dello spessore della forma in pixel della GUI ({@link MapTheme#line(GuiCanvas, double,
 * double, double, double, double, int)}); rettangolo: un riempimento; cerchio: strisce per riga. Rettangolo e cerchio
 * hanno un bordo di 1 px dentro la forma, del colore della forma reso opaco (WP-97, {@link #borderArgb}: nessun campo
 * nel file). La geometria è in {@link DrawingGeometry}. Sempre acceso (WP-97: l'opzione {@code showDrawings} è tolta).
 * <p>
 * Con la modalità mappa accesa {@code MapHud} disegna sopra i layer l'anteprima della forma in costruzione
 * ({@link #renderPreview}) o l'evidenziazione della forma sotto il cursore ({@link #renderHighlight}, WP-97).
 */
public final class DrawingLayer implements MapLayer {
	public static final String ID = "teoe_map:drawings";

	@Override
	public String id() {
		return ID;
	}

	/** Sempre acceso (WP-97: le forme si vedono sempre). */
	@Override
	public boolean isEnabled() {
		return true;
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		DrawingStore store = Drawings.current();
		if (store == null) {
			return;
		}
		List<Drawing> drawings = store.all();
		for (Drawing d : drawings) {
			draw(g, d.kind(), d.dim(), d.overlay(), d.x1(), d.z1(), d.x2(), d.z2(), d.argb(), d.width(), ctx.view(),
					ctx.camera(), ctx.width(), ctx.height());
		}
	}

	/**
	 * L'anteprima della forma in costruzione (disegnata da {@code MapHud} sopra i layer), con lo stile delle forme
	 * nuove dalla config (WP-97: col bordo opaco, come le forme finite).
	 */
	public static void renderPreview(GuiCanvas g, DrawingKind kind, DimKey dim, boolean overlay, int x1, int z1, int x2,
			int z2, MapView view, Camera cam, int w, int h) {
		TeoeMapConfig c = TeoeMapConfig.get();
		int argb = kind.isLine() ? c.drawingLineArgb() : c.drawingFillArgb();
		draw(g, kind, dim, overlay, x1, z1, x2, z2, argb, c.drawingLineWidth, view, cam, w, h);
	}

	/**
	 * L'evidenziazione della forma sotto il cursore nella modalità mappa (WP-97, disegnata da {@code MapHud} sopra i
	 * layer): il bordo di rettangolo e cerchio nel colore d'accento ({@link MapTheme#accent()}, gli stessi pixel del
	 * bordo); per segmento e retta un contorno d'accento di 1 px attorno alla linea ({@link DrawingGeometry#outline}).
	 */
	public static void renderHighlight(GuiCanvas g, Drawing d, MapView view, Camera cam, int w, int h) {
		double k = DrawingGeometry.scale(d, view);
		if (k <= 0) {
			return;
		}
		if (d.kind().isLine()) {
			for (DrawingGeometry.Line l : DrawingGeometry.outline(d.kind(), k, d.x1(), d.z1(), d.x2(), d.z2(),
					d.width(), cam, w, h)) {
				MapTheme.line(g, l.x0(), l.y0(), l.x1(), l.y1(), MapTheme.accent());
			}
			return;
		}
		DrawingGeometry.Area area = area(d.kind(), k, d.x1(), d.z1(), d.x2(), d.z2(), cam, w, h);
		if (area != null) {
			fill(g, area.border(), MapTheme.accent());
		}
	}

	/** Il colore del bordo di rettangoli e cerchi (WP-97): il colore della forma con alpha {@code 0xFF}. */
	public static int borderArgb(int argb) {
		return argb | 0xFF000000;
	}

	/** Disegna una forma nella vista, se è la sua vista (WP-110). */
	static void draw(GuiCanvas g, DrawingKind kind, DimKey dim, boolean overlay, int x1, int z1, int x2, int z2, int argb,
			int width, MapView view, Camera cam, int w, int h) {
		double k = DrawingGeometry.scale(dim, overlay, view);
		if (k <= 0) {
			return;
		}
		if (kind.isLine()) {
			DrawingGeometry.Line l = DrawingGeometry.line(kind, k, x1, z1, x2, z2, width, cam, w, h);
			if (l != null) {
				MapTheme.line(g, l.x0(), l.y0(), l.x1(), l.y1(), width, argb);
			}
			return;
		}
		DrawingGeometry.Area area = area(kind, k, x1, z1, x2, z2, cam, w, h);
		if (area != null) {
			fill(g, area.fill(), argb); // prima il riempimento, poi il bordo sopra (WP-97)
			fill(g, area.border(), borderArgb(argb));
		}
	}

	/** Riempimento e bordo del rettangolo o del cerchio; {@code null} se il rettangolo è fuori dallo schermo. */
	private static DrawingGeometry.@Nullable Area area(DrawingKind kind, double k, int x1, int z1, int x2, int z2,
			Camera cam, int w, int h) {
		return kind == DrawingKind.RECT ? DrawingGeometry.rectArea(k, x1, z1, x2, z2, cam, w, h)
				: DrawingGeometry.circleArea(k, x1, z1, x2, z2, cam, w, h);
	}

	private static void fill(GuiCanvas g, List<int[]> rects, int argb) {
		for (int[] r : rects) {
			g.fill(r[0], r[1], r[2], r[3], argb);
		}
	}
}
