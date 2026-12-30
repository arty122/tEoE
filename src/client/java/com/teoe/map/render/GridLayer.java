package com.teoe.map.render;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.Lod;
import com.teoe.map.view.Camera;

/**
 * Griglia (SPEC §7.3): linee ai bordi delle regioni L0 (256 chunk) e, a zoom alto, dei chunk. Quando le regioni sono
 * troppo fitte si disegna una linea ogni 2, 4, 8… regioni, così le linee restano al massimo qualche centinaio. I colori
 * sono quelli dello stile (WP-153).
 */
public final class GridLayer implements MapLayer {
	public static final String ID = "teoe_map:grid";
	/** Distanza minima tra due linee delle regioni, in pixel della GUI. */
	private static final double MIN_REGION_SPACING = 24;
	/** Pixel per chunk da cui si disegnano anche i bordi dei chunk. */
	private static final double CHUNK_LINES_FROM = 8;

	@Override
	public String id() {
		return ID;
	}

	/** Si accende e si spegne dalla config ({@code showGrid}). */
	@Override
	public boolean isEnabled() {
		return TeoeMapConfig.get().showGrid;
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		Camera cam = ctx.camera();
		ChunkRect r = cam.visibleRect(ctx.width(), ctx.height());
		double ppc = cam.pixelsPerChunk();
		if (ppc >= CHUNK_LINES_FROM) {
			lines(g, cam, r, 1, MapTheme.palette().gridChunk(), ctx.width(), ctx.height());
		}
		long step = Lod.TILE_SIZE;
		while (step * ppc < MIN_REGION_SPACING && step < (1L << 24)) {
			step <<= 1;
		}
		lines(g, cam, r, (int) step, MapTheme.palette().gridRegion(), ctx.width(), ctx.height());
	}

	private static void lines(GuiCanvas g, Camera cam, ChunkRect r, int step, int color, int w, int h) {
		for (long x = Math.floorDiv(r.minX(), step) * (long) step; x <= r.maxX() + 1L; x += step) {
			int sx = (int) Math.round(cam.chunkToScreenX(x));
			if (sx >= 0 && sx < w) {
				g.fill(sx, 0, sx + 1, h, color);
			}
		}
		for (long z = Math.floorDiv(r.minZ(), step) * (long) step; z <= r.maxZ() + 1L; z += step) {
			int sy = (int) Math.round(cam.chunkToScreenZ(z));
			if (sy >= 0 && sy < h) {
				g.fill(0, sy, w, sy + 1, color);
			}
		}
	}
}
