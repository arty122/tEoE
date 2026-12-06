package com.teoe.map.highway;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavLayer;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Le highway sulla mappa (WP-94): linee di 1 px dalle spezzate di {@link Highways#current()}, sopra i chunk e sotto
 * pin, checkpoint e goal; anche nella minimappa (stessa istanza, nessuno stato legato allo schermo). Ogni highway si
 * disegna una volta sola, nella prima dimensione della vista a cui si applica: lo spazio della vista, poi le altre
 * dimensioni dei suoi chunk (nell'overlay una highway di tutte le dimensioni è quella dell'Overworld, una solo del
 * Nether va ×8). Un vertice sta al centro del suo blocco, come i pin. Colore della highway o, se non ce l'ha, della
 * config ({@code highwayColor}). Spento con {@code showHighways}.
 */
public final class HighwayLayer implements MapLayer {
	public static final String ID = "teoe_map:highways";
	/** Margine del ritaglio fuori dallo schermo, in pixel della GUI. */
	private static final double CLIP_MARGIN = 2;

	@Override
	public String id() {
		return ID;
	}

	/** Si accende e si spegne dalla config ({@code showHighways}). */
	@Override
	public boolean isEnabled() {
		return TeoeMapConfig.get().showHighways;
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		int argb = TeoeMapConfig.get().highwayArgb();
		for (Segment s : segments(Highways.current(), ctx.view(), ctx.camera(), ctx.width(), ctx.height(), argb)) {
			MapTheme.line(g, s.x0(), s.y0(), s.x1(), s.y1(), s.argb());
		}
	}

	/** Un tratto a schermo, già ritagliato, in pixel della GUI. */
	record Segment(double x0, double y0, double x1, double y1, int argb) {
	}

	/**
	 * I tratti delle highway visibili nella vista, ritagliati allo schermo {@code w × h} (più {@link #CLIP_MARGIN}):
	 * il ritaglio avviene in {@code double}, prima che le coordinate (fino a ~10^8 px) diventino {@code float}. Le
	 * highway senza colore prendono {@code defaultArgb}.
	 */
	static List<Segment> segments(List<Highway> highways, MapView view, Camera cam, int w, int h, int defaultArgb) {
		List<Segment> out = new ArrayList<>();
		for (Highway hw : highways) {
			DimKey dim = dimFor(hw, view);
			if (dim == null) {
				continue;
			}
			int argb = hw.color() != null ? hw.color() : defaultArgb;
			double[] prev = null;
			for (BlockXZ p : hw.points()) {
				double[] v = view.toViewSpace(dim, (p.x() + 0.5) / 16, (p.z() + 0.5) / 16);
				double[] cur = {cam.chunkToScreenX(v[0]), cam.chunkToScreenZ(v[1])};
				double[] c = prev == null ? null : NavLayer.clip(prev[0], prev[1], cur[0], cur[1], -CLIP_MARGIN,
						-CLIP_MARGIN, w + CLIP_MARGIN, h + CLIP_MARGIN);
				if (c != null) {
					out.add(new Segment(c[0], c[1], c[2], c[3], argb));
				}
				prev = cur;
			}
		}
		return out;
	}

	/** La dimensione in cui disegnare {@code hw} nella vista: lo spazio della vista, poi le altre; altrimenti {@code null}. */
	static @Nullable DimKey dimFor(Highway hw, MapView view) {
		if (hw.appliesTo(view.spaceDim())) {
			return view.spaceDim();
		}
		for (DimKey d : view.dataDims()) {
			if (!d.equals(view.spaceDim()) && hw.appliesTo(d) && view.toViewSpace(d, 0, 0) != null) {
				return d;
			}
		}
		return null;
	}
}
