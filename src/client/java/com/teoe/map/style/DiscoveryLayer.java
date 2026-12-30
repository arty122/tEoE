package com.teoe.map.style;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.hide.HiddenAreas;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.Camera;

/**
 * I chunk appena comparsi sulla mappa ({@link DiscoveryLog}, WP-153): un lampo bianco che sfuma nel colore dello stato e
 * si spegne. Sopra le celle, sotto highway e marker; anche nella minimappa. Un chunk in un'area nascosta non brilla.
 */
public final class DiscoveryLayer implements MapLayer {
	public static final String ID = "teoe_map:discovery";
	/** Sotto questo lato a schermo (pixel della GUI) i lampi sarebbero solo una macchia sul giocatore. */
	private static final double MIN_CELL_PX = 0.2;

	@Override
	public String id() {
		return ID;
	}

	@Override
	public boolean isEnabled() {
		return MapStyles.animated();
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		if (!HiddenAreas.ready()) {
			return;
		}
		HiddenMask hidden = HiddenAreas.mask();
		Camera cam = ctx.camera();
		DiscoveryLog.get().forEach(System.nanoTime(), (dim, cx, cz, state, age) -> {
			if (ctx.view().shows(dim) && !hidden.hidesCell(dim, 0, cx, cz)) {
				glow(g, ctx, cam, dim, cx, cz, state, age);
			}
		});
	}

	private static void glow(GuiCanvas g, LayerRenderContext ctx, Camera cam, DimKey dim, int cx, int cz,
			CellState state, float age) {
		double[] a = ctx.view().toViewSpace(dim, cx, cz);
		double[] b = ctx.view().toViewSpace(dim, cx + 1, cz + 1);
		if (a == null || b == null) {
			return;
		}
		double side = (b[0] - a[0]) * cam.pixelsPerChunk();
		int x0 = (int) Math.round(cam.chunkToScreenX(a[0]));
		int y0 = (int) Math.round(cam.chunkToScreenZ(a[1]));
		int x1 = Math.max(x0 + 1, (int) Math.round(cam.chunkToScreenX(b[0])));
		int y1 = Math.max(y0 + 1, (int) Math.round(cam.chunkToScreenZ(b[1])));
		if (side < MIN_CELL_PX || x1 <= 0 || y1 <= 0 || x0 >= ctx.width() || y0 >= ctx.height()) {
			return;
		}
		float left = 1 - age;
		int color = MapTheme.mix(0xFFFFFFFF, ctx.cache().palette().colorOf(dim, state), Math.min(1, age * 1.6f));
		g.fill(x0, y0, x1, y1, MapTheme.alpha(color, Math.round(215 * left * left)));
	}
}
