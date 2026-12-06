package com.teoe.map.draw;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.DimKey;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import java.util.List;

/**
 * Le forme disegnate sulla mappa (WP-95), dallo store del mondo ({@link Drawings#current()}): sopra le highway, sotto
 * pin, checkpoint, goal e giocatore; in tutte le viste e nella minimappa (stessa istanza, nessuno stato legato a
 * schermo o mouse, come l'{@code HighwayLayer}). Ogni forma si disegna nelle viste che mostrano la sua dimensione
 * (nell'overlay quelle dell'Overworld e quelle del Nether ×8), in ordine di inserimento: la più recente sopra.
 * Segmento e retta: linea dello spessore della forma in pixel della GUI ({@link MapTheme#line(GuiCanvas, double,
 * double, double, double, double, int)}); rettangolo: un riempimento; cerchio: strisce per riga. La geometria è in
 * {@link DrawingGeometry}. Spento con {@code showDrawings}.
 */
public final class DrawingLayer implements MapLayer {
	public static final String ID = "teoe_map:drawings";

	@Override
	public String id() {
		return ID;
	}

	/** Si accende e si spegne dalla config ({@code showDrawings}). */
	@Override
	public boolean isEnabled() {
		return TeoeMapConfig.get().showDrawings;
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		DrawingStore store = Drawings.current();
		if (store == null) {
			return;
		}
		List<Drawing> drawings = store.all();
		for (Drawing d : drawings) {
			draw(g, d.kind(), d.dim(), d.cell(), d.x1(), d.z1(), d.x2(), d.z2(), d.argb(), d.width(), ctx.view(),
					ctx.camera(), ctx.width(), ctx.height());
		}
	}

	/**
	 * L'anteprima della forma in costruzione (disegnata da {@code MapHud} sopra i layer), con lo stile delle forme
	 * nuove dalla config.
	 */
	public static void renderPreview(GuiCanvas g, DrawingKind kind, DimKey dim, int cell, int x1, int z1, int x2,
			int z2, MapView view, Camera cam, int w, int h) {
		TeoeMapConfig c = TeoeMapConfig.get();
		int argb = kind.isLine() ? c.drawingLineArgb() : c.drawingFillArgb();
		draw(g, kind, dim, cell, x1, z1, x2, z2, argb, c.drawingLineWidth, view, cam, w, h);
	}

	/** Disegna una forma nella vista, se la vista mostra la sua dimensione. */
	static void draw(GuiCanvas g, DrawingKind kind, DimKey dim, int cell, int x1, int z1, int x2, int z2, int argb,
			int width, MapView view, Camera cam, int w, int h) {
		double k = DrawingGeometry.scale(dim, cell, view);
		if (k <= 0) {
			return;
		}
		switch (kind) {
			case SEGMENT, LINE -> {
				DrawingGeometry.Line l = DrawingGeometry.line(kind, k, x1, z1, x2, z2, width, cam, w, h);
				if (l != null) {
					MapTheme.line(g, l.x0(), l.y0(), l.x1(), l.y1(), width, argb);
				}
			}
			case RECT -> {
				int[] r = DrawingGeometry.rect(k, x1, z1, x2, z2, cam, w, h);
				if (r != null) {
					g.fill(r[0], r[1], r[2], r[3], argb);
				}
			}
			case CIRCLE -> {
				for (int[] r : DrawingGeometry.circleStrips(k, x1, z1, x2, z2, cam, w, h)) {
					g.fill(r[0], r[1], r[2], r[3], argb);
				}
			}
		}
	}
}
