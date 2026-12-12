package com.teoe.map.checkpoint;

import com.teoe.map.action.MapMessages;
import com.teoe.map.action.MarkerHitTester;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.hide.HiddenAreas;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapController;
import com.teoe.map.view.MapPopup;
import com.teoe.map.view.MapView;
import com.teoe.map.view.ViewManager;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * I checkpoint sulla mappa (SPEC §9): un rombo colorato di 7 px con il bordo scuro e il nome sopra. I checkpoint di
 * un'altra dimensione (nell'overlay quelli del Nether, convertiti ×8 in coordinate Overworld) hanno il bordo viola.
 * WP-70: ombra di 1 px e un riflesso sul rombo, nome su un fondo scuro, tooltip del tema ({@link MapTheme}).
 * <p>
 * <b>Etichette:</b> nascoste sotto {@link #LABEL_MIN_PIXELS_PER_CHUNK}; se due etichette si sovrappongono resta quella
 * del checkpoint disegnato più in alto (il più recente). Il checkpoint sotto il cursore mostra un tooltip con nome e
 * coordinate (non mentre è aperto il menu).
 * <p>
 * <b>Hit-test</b> ({@link MarkerHitTester}): il marker più vicino al cursore entro {@link #HIT_RADIUS} px; a pari
 * distanza quello disegnato più in alto.
 * <p>
 * <b>Aree nascoste</b> (WP-108): un checkpoint col blocco in un chunk nascosto ({@link HiddenMask#hidesBlock} della sua
 * dimensione) non si disegna e non risponde al cursore; finché le aree non sono caricate non se ne disegna nessuno.
 */
public final class CheckpointLayer implements MapLayer, MarkerHitTester {
	public static final String ID = "teoe_map:checkpoints";
	/** Raggio dell'hit-test e del tooltip, in pixel della GUI. */
	public static final double HIT_RADIUS = 6;
	/** Sotto questo zoom (pixel della GUI per chunk) le etichette si nascondono. */
	public static final double LABEL_MIN_PIXELS_PER_CHUNK = 1.0 / 16;
	/** Mezza diagonale del rombo colorato: 7 px di lato. */
	private static final int RADIUS = 3;
	private static final int BORDER = 0xFF000000;
	private static final int BORDER_OTHER_DIM = 0xFFB040FF;
	private static final int TEXT = MapTheme.TEXT;
	private static final int TEXT_SECONDARY = MapTheme.TEXT_DIM;
	private static final int MARGIN = 16;

	private final Set<DimKey> dims;

	/** @param dims le dimensioni dei checkpoint da mostrare (overlay: Overworld e Nether) */
	public CheckpointLayer(Set<DimKey> dims) {
		this.dims = Set.copyOf(dims);
	}

	@Override
	public String id() {
		return ID;
	}

	/** Le dimensioni dei checkpoint mostrati. */
	public Set<DimKey> dims() {
		return dims;
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		List<Placed> placed = drawMarkers(g, ctx);
		if (placed.isEmpty()) {
			return;
		}
		MapController controller = MapController.get();
		MapPopup popup = controller.popup();
		if (popup == null || !popup.isOpen()) {
			Placed hovered = nearest(placed, controller.input().mouseX(), controller.input().mouseY());
			if (hovered != null) {
				drawTooltip(g, Minecraft.getInstance().font, hovered.checkpoint, ctx.view(), controller.input().mouseX(),
						controller.input().mouseY(), ctx.width(), ctx.height());
			}
		}
	}

	/**
	 * Solo marker ed etichette, senza il tooltip del checkpoint sotto il cursore: per chi disegna la vista fuori dalla
	 * mappa grande (WP-14: la minimappa, dove il mouse non c'entra).
	 */
	public void renderMarkers(GuiCanvas g, LayerRenderContext ctx) {
		drawMarkers(g, ctx);
	}

	/** Disegna marker ed etichette; restituisce tutti i checkpoint piazzati (anche fuori schermo) per il tooltip. */
	private List<Placed> drawMarkers(GuiCanvas g, LayerRenderContext ctx) {
		CheckpointStore store = Checkpoints.current();
		if (store == null || !HiddenAreas.ready()) {
			return List.of();
		}
		List<Placed> placed = place(visible(store.all()), ctx.view(), ctx.camera());
		if (placed.isEmpty()) {
			return placed;
		}
		int w = ctx.width();
		int h = ctx.height();
		List<Placed> onScreen = new ArrayList<>(placed.size());
		for (Placed p : placed) {
			if (p.x >= -MARGIN && p.y >= -MARGIN && p.x <= w + MARGIN && p.y <= h + MARGIN) {
				onScreen.add(p);
			}
		}
		for (Placed p : onScreen) {
			int sx = (int) Math.round(p.x);
			int sy = (int) Math.round(p.y);
			boolean otherDim = !p.checkpoint.dim().equals(ctx.view().spaceDim());
			int color = p.checkpoint.argb() | 0xFF000000;
			diamond(g, sx + 1, sy + 1, RADIUS + 1, MapTheme.SHADOW);
			diamond(g, sx, sy, RADIUS + 1, otherDim ? BORDER_OTHER_DIM : BORDER);
			diamond(g, sx, sy, RADIUS, color);
			// riflesso in alto a sinistra
			int shine = MapTheme.mix(color, 0xFFFFFFFF, 0.55f);
			g.fill(sx - 1, sy - 1, sx, sy, shine);
			g.fill(sx, sy - 2, sx + 1, sy - 1, shine);
		}

		if (ctx.camera().pixelsPerChunk() >= LABEL_MIN_PIXELS_PER_CHUNK) {
			drawLabels(g, Minecraft.getInstance().font, onScreen);
		}
		return placed;
	}

	@Override
	public @Nullable Checkpoint hitTest(MapView view, Camera camera, double guiX, double guiY) {
		CheckpointStore store = Checkpoints.current();
		if (store == null || !HiddenAreas.ready()) {
			return null;
		}
		return hitTest(visible(store.all()), view, camera, guiX, guiY);
	}

	/**
	 * Hit-test su una lista di checkpoint (Java puro, per i test): il più vicino a {@code (guiX, guiY)} entro
	 * {@link #HIT_RADIUS}; a pari distanza l'ultimo della lista (disegnato più in alto).
	 */
	static @Nullable Checkpoint hitTest(List<Checkpoint> checkpoints, MapView view, Camera camera, double guiX,
			double guiY) {
		Placed p = nearest(place(checkpoints, view, camera), guiX, guiY);
		return p == null ? null : p.checkpoint;
	}

	/**
	 * La posizione del checkpoint nello spazio della vista, in chunk (il blocco {@code b} sta in {@code b / 16}: il
	 * blocco al centro del chunk {@code c}, {@code 16c + 8}, sta al centro della cella). Nel Nether visto
	 * dall'Overworld ×8, come in {@link MapView#toViewSpace}.
	 *
	 * @return {@code {x, z}}, o {@code null} se la dimensione del checkpoint non si mostra nella vista
	 */
	static double @Nullable [] viewPos(MapView view, Checkpoint c) {
		return view.toViewSpace(c.dim(), c.blockX() / 16.0, c.blockZ() / 16.0);
	}

	private List<Checkpoint> visible(List<Checkpoint> all) {
		return visible(all, dims, HiddenAreas.mask());
	}

	/** I checkpoint delle dimensioni {@code dims} fuori dalle aree nascoste {@code hidden} (WP-108). Java puro. */
	static List<Checkpoint> visible(List<Checkpoint> all, Set<DimKey> dims, HiddenMask hidden) {
		List<Checkpoint> out = new ArrayList<>(all.size());
		for (Checkpoint c : all) {
			if (dims.contains(c.dim()) && !hidden.hidesBlock(c.dim(), c.blockX(), c.blockZ())) {
				out.add(c);
			}
		}
		return out;
	}

	private record Placed(Checkpoint checkpoint, double x, double y) {
	}

	private static List<Placed> place(List<Checkpoint> checkpoints, MapView view, Camera cam) {
		List<Placed> out = new ArrayList<>(checkpoints.size());
		for (Checkpoint c : checkpoints) {
			double[] pos = viewPos(view, c);
			if (pos != null) {
				out.add(new Placed(c, cam.chunkToScreenX(pos[0]), cam.chunkToScreenZ(pos[1])));
			}
		}
		return out;
	}

	private static @Nullable Placed nearest(List<Placed> placed, double x, double y) {
		Placed best = null;
		double bestD2 = HIT_RADIUS * HIT_RADIUS;
		for (Placed p : placed) {
			double dx = p.x - x;
			double dy = p.y - y;
			double d2 = dx * dx + dy * dy;
			if (d2 <= bestD2) { // <=: a pari distanza vince il successivo, disegnato sopra
				best = p;
				bestD2 = d2;
			}
		}
		return best;
	}

	/** Un rombo pieno con centro {@code (cx, cy)} e mezza diagonale {@code r}: lato {@code 2r + 1} px. */
	private static void diamond(GuiCanvas g, int cx, int cy, int r, int argb) {
		for (int dy = -r; dy <= r; dy++) {
			int hw = r - Math.abs(dy);
			g.fill(cx - hw, cy + dy, cx + hw + 1, cy + dy + 1, argb);
		}
	}

	/** Etichette dall'alto verso il basso (l'ultimo checkpoint per primo); una che si sovrappone a una già messa salta. */
	private static void drawLabels(GuiCanvas g, Font font, List<Placed> onScreen) {
		List<int[]> taken = new ArrayList<>();
		for (int i = onScreen.size() - 1; i >= 0; i--) {
			Placed p = onScreen.get(i);
			String name = p.checkpoint.name();
			if (name.isEmpty()) {
				continue;
			}
			int tw = font.width(name);
			int x = (int) Math.round(p.x) - tw / 2;
			int y = (int) Math.round(p.y) - RADIUS - 2 - font.lineHeight;
			int[] rect = {x - 1, y - 1, x + tw + 1, y + font.lineHeight};
			if (overlapsAny(rect, taken)) {
				continue;
			}
			taken.add(rect);
			g.fill(x - 2, y - 1, x + tw + 1, y + font.lineHeight, MapTheme.LABEL); // WP-70
			g.drawString(font, name, x, y, TEXT, true);
		}
	}

	static boolean overlapsAny(int[] r, List<int[]> others) {
		for (int[] o : others) {
			if (r[0] < o[2] && o[0] < r[2] && r[1] < o[3] && o[1] < r[3]) {
				return true;
			}
		}
		return false;
	}

	private static void drawTooltip(GuiCanvas g, Font font, Checkpoint c, MapView view, double mx, double my,
			int screenW, int screenH) {
		List<String> lines = tooltipLines(c, view);
		int tw = 0;
		for (String l : lines) {
			tw = Math.max(tw, font.width(l));
		}
		int bw = tw + 8;
		int bh = lines.size() * (font.lineHeight + 1) + 6;
		int x = (int) mx + 10;
		int y = (int) my + 10;
		if (x + bw > screenW) {
			x = Math.max(0, (int) mx - 10 - bw);
		}
		if (y + bh > screenH) {
			y = Math.max(0, (int) my - 10 - bh);
		}
		MapTheme.tooltip(g, x, y, bw, bh);
		for (int i = 0; i < lines.size(); i++) {
			g.drawString(font, lines.get(i), x + 4, y + 4 + i * (font.lineHeight + 1), i == 0 ? TEXT : TEXT_SECONDARY,
					false);
		}
	}

	/** Nome, coordinate nella sua dimensione e, se è di un'altra dimensione, nello spazio della vista. */
	static List<String> tooltipLines(Checkpoint c, MapView view) {
		return tooltipLines(c, view, MapMessages.coordsHidden());
	}

	/**
	 * Come {@link #tooltipLines(Checkpoint, MapView)}; con {@code hidden} (<i>Nascondi coordinate</i>, WP-50) entrambe
	 * le righe delle coordinate mostrano {@code ???}.
	 */
	static List<String> tooltipLines(Checkpoint c, MapView view, boolean hidden) {
		List<String> lines = new ArrayList<>(3);
		lines.add(c.name().isEmpty() ? "—" : c.name());
		lines.add(ViewManager.dimName(c.dim()).getString() + ": X " + CoordText.of(c.blockX(), hidden) + "  Z "
				+ CoordText.of(c.blockZ(), hidden));
		if (!c.dim().equals(view.spaceDim())) {
			int x;
			int z;
			if (c.dim().isNether()) {
				x = DimTransform.netherToOverworld(c.blockX());
				z = DimTransform.netherToOverworld(c.blockZ());
			} else {
				x = DimTransform.overworldToNether(c.blockX());
				z = DimTransform.overworldToNether(c.blockZ());
			}
			lines.add(ViewManager.dimName(view.spaceDim()).getString() + ": X " + CoordText.of(x, hidden) + "  Z "
					+ CoordText.of(z, hidden));
		}
		return lines;
	}
}
