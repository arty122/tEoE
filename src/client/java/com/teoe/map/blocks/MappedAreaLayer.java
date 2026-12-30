package com.teoe.map.blocks;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.select.AreaSelection;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapController;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Le aree mappate sulla mappa (WP-126), subito sotto i disegni: bordo viola con un quadratino su ogni vertice e
 * riempimento leggero. Si vedono <b>solo con la modalità mappa accesa</b> ({@link #isEnabled()}), quindi mai nella
 * minimappa, che a mappa aperta è nascosta. L'overlay ha lo spazio dell'Overworld e ne mostra le aree.
 * <p>
 * {@code MapHud} disegna sopra i layer l'area in costruzione ({@link #renderPreview}) o
 * l'evidenziazione di quella sotto il cursore ({@link #renderHighlight}).
 */
public final class MappedAreaLayer implements MapLayer {
	public static final String ID = TeoeMapClient.MOD_ID + ":mapped_areas";
	private static final int COLOR = 0xFFB98CFF;
	private static final int BORDER = MapTheme.alpha(COLOR, 0xE0);
	private static final int FILL = MapTheme.alpha(COLOR, 0x24);
	/** Sotto questo lato a schermo un'area si prende anche poco fuori, come i disegni piccoli. */
	private static final double SMALL_PX = 6;
	private static final double SMALL_MARGIN_PX = 2;

	@Override
	public String id() {
		return ID;
	}

	@Override
	public boolean isEnabled() {
		MapController c = MapController.get();
		return c.isOpen() && c.input().isDrawMode();
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		MappedAreaStore store = MappedAreas.get().current();
		if (store == null) {
			return;
		}
		for (MappedArea a : store.all()) {
			if (a.dim().equals(ctx.view().spaceDim())) {
				renderPreview(g, a.shape(), ctx.camera(), ctx.width(), ctx.height());
			}
		}
	}

	/** Un'area coi colori del layer: quelle finite e il rettangolo in costruzione. */
	public static void renderPreview(GuiCanvas g, ChunkShape shape, Camera cam, int w, int h) {
		AreaSelection.renderShape(g, cam, shape, w, h, FILL, BORDER, COLOR);
	}

	/** L'evidenziazione dell'area sotto il cursore: il bordo d'accento, come per i disegni. */
	public static void renderHighlight(GuiCanvas g, MappedArea a, Camera cam, int w, int h) {
		AreaSelection.renderShape(g, cam, a.shape(), w, h, 0, MapTheme.accent(), MapTheme.accent());
	}

	/**
	 * L'area più recente di {@code dim} sotto il punto {@code (x, y)} dello schermo: il chunk sotto il punto è nell'area
	 * oppure, per un'area con un lato sotto {@value #SMALL_PX} px, il punto è entro {@value #SMALL_MARGIN_PX} px dal
	 * suo rettangolo.
	 */
	static @Nullable MappedArea hitTest(List<MappedArea> areas, DimKey dim, Camera cam, double x, double y) {
		int cx = (int) Math.floor(cam.screenToChunkX(x));
		int cz = (int) Math.floor(cam.screenToChunkZ(y));
		for (int i = areas.size() - 1; i >= 0; i--) {
			MappedArea a = areas.get(i);
			if (a.dim().equals(dim) && (a.shape().bounds().contains(cx, cz) && a.shape().contains(cx, cz)
					|| nearSmall(a.shape().bounds(), cam, x, y))) {
				return a;
			}
		}
		return null;
	}

	private static boolean nearSmall(ChunkRect b, Camera cam, double x, double y) {
		double x0 = cam.chunkToScreenX(b.minX());
		double y0 = cam.chunkToScreenZ(b.minZ());
		double x1 = cam.chunkToScreenX(b.maxX() + 1.0);
		double y1 = cam.chunkToScreenZ(b.maxZ() + 1.0);
		return Math.min(x1 - x0, y1 - y0) < SMALL_PX && x >= x0 - SMALL_MARGIN_PX && x <= x1 + SMALL_MARGIN_PX
				&& y >= y0 - SMALL_MARGIN_PX && y <= y1 + SMALL_MARGIN_PX;
	}
}
