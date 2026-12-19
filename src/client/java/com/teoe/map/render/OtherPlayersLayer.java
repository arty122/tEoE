package com.teoe.map.render;

import com.teoe.map.action.MapMessages;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.CoordText;
import com.teoe.map.link.OtherPlayers;
import com.teoe.map.session.LinkBinding;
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
import java.util.function.Supplier;

/**
 * Gli altri giocatori della stanza della condivisione tra istanze (WP-118, guida §7.1, §8): la freccia di
 * {@link PlayerLayer} in arancio ({@link MapTheme#OTHER_PLAYER}) con il nome sopra su un'etichetta del tema. Subito
 * sotto {@link PlayerLayer} in tutte le viste; nella minimappa senza tooltip ({@link #renderMarkers}).
 * <p>
 * <b>Dove:</b> solo nelle viste che mostrano i chunk della dimensione del giocatore ({@link MapView#shows}): 1:1 nella
 * vista della sua dimensione, ×8 nell'overlay se è nel Nether; un giocatore nel Nether non compare nella vista
 * dell'Overworld (a differenza della freccia di questo giocatore) né nell'End. Fuori dallo schermo non si disegna.
 * <p>
 * <b>Tooltip</b> ({@link #tooltipLines}): nome e coordinate nella sua dimensione ({@code ???} con <i>Nascondi
 * coordinate</i>), per la freccia più vicina al cursore entro {@link #HIT_RADIUS} px; non con il menu aperto.
 * Come la freccia del giocatore, le aree nascoste non la toccano e negli screenshot non c'è.
 * <p>
 * Spento con {@code showLinkedPlayers}. Le posizioni (già nella loro scivolata) arrivano da
 * {@link LinkBinding#otherPlayers()} a ogni frame.
 */
public final class OtherPlayersLayer implements MapLayer {
	public static final String ID = "teoe_map:other_players";
	/** Raggio dell'hit-test e del tooltip, in pixel della GUI (come i checkpoint). */
	public static final double HIT_RADIUS = 6;
	/** Oltre questo margine dallo schermo la freccia non si disegna (è larga al più ~14 px ruotata). */
	private static final int MARGIN = 16;
	/** Distanza della base dell'etichetta dal perno della freccia. */
	private static final int LABEL_GAP = 9;

	private final Supplier<List<OtherPlayers.Player>> players;

	public OtherPlayersLayer() {
		this(LinkBinding::otherPlayers);
	}

	OtherPlayersLayer(Supplier<List<OtherPlayers.Player>> players) {
		this.players = players;
	}

	@Override
	public String id() {
		return ID;
	}

	@Override
	public boolean isEnabled() {
		return TeoeMapConfig.get().showLinkedPlayers;
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		List<Placed> placed = drawMarkers(g, ctx);
		if (placed.isEmpty()) {
			return;
		}
		MapController controller = MapController.get();
		MapPopup popup = controller.popup();
		if (popup != null && popup.isOpen()) {
			return;
		}
		double mx = controller.input().mouseX();
		double my = controller.input().mouseY();
		Placed hovered = nearest(placed, mx, my);
		if (hovered != null) {
			drawTooltip(g, Minecraft.getInstance().font, tooltipLines(hovered.player, MapMessages.coordsHidden()), mx,
					my, ctx.width(), ctx.height());
		}
	}

	/** Frecce e nomi senza tooltip: per la minimappa, dove il mouse non c'entra. */
	public void renderMarkers(GuiCanvas g, LayerRenderContext ctx) {
		drawMarkers(g, ctx);
	}

	private List<Placed> drawMarkers(GuiCanvas g, LayerRenderContext ctx) {
		List<OtherPlayers.Player> list = players.get();
		if (list.isEmpty()) {
			return List.of();
		}
		List<Placed> placed = place(list, ctx.view(), ctx.camera(), ctx.width(), ctx.height());
		for (Placed p : placed) {
			PlayerLayer.drawArrow(g, (float) p.x, (float) p.y, p.player.yaw(), MapTheme.OTHER_PLAYER,
					MapTheme.OTHER_PLAYER_SHADE);
		}
		drawLabels(g, Minecraft.getInstance().font, placed);
		return placed;
	}

	// ------------------------------------------------------------------ geometria (Java puro)

	/** Un giocatore sullo schermo, in pixel della GUI. */
	record Placed(OtherPlayers.Player player, double x, double y) {
	}

	/**
	 * La posizione del giocatore nello spazio della vista, in chunk; {@code null} se la vista non mostra la sua
	 * dimensione (overlay: Overworld 1:1 e Nether ×8).
	 */
	static double @Nullable [] viewPos(MapView view, OtherPlayers.Player p) {
		if (!view.shows(p.dim())) {
			return null;
		}
		return view.toViewSpace(p.dim(), p.x() / 16.0, p.z() / 16.0);
	}

	/** I giocatori che la vista mostra e che cadono nello schermo (con un margine), in ordine. */
	static List<Placed> place(List<OtherPlayers.Player> players, MapView view, Camera cam, int width, int height) {
		List<Placed> out = new ArrayList<>(players.size());
		for (OtherPlayers.Player p : players) {
			double[] pos = viewPos(view, p);
			if (pos == null) {
				continue;
			}
			double x = cam.chunkToScreenX(pos[0]);
			double y = cam.chunkToScreenZ(pos[1]);
			if (x >= -MARGIN && y >= -MARGIN && x <= width + MARGIN && y <= height + MARGIN) {
				out.add(new Placed(p, x, y));
			}
		}
		return out;
	}

	/** Il giocatore più vicino a {@code (x, y)} entro {@link #HIT_RADIUS}; a pari distanza l'ultimo (disegnato sopra). */
	static @Nullable Placed nearest(List<Placed> placed, double x, double y) {
		Placed best = null;
		double bestD2 = HIT_RADIUS * HIT_RADIUS;
		for (Placed p : placed) {
			double dx = p.x - x;
			double dy = p.y - y;
			double d2 = dx * dx + dy * dy;
			if (d2 <= bestD2) {
				best = p;
				bestD2 = d2;
			}
		}
		return best;
	}

	/**
	 * Il tooltip: 1) il nome; 2) le coordinate del blocco nella sua dimensione ({@code Nether: X 1200  Z -340}), con
	 * {@code hidden} (<i>Nascondi coordinate</i>, WP-50) {@code X ???  Z ???}.
	 */
	static List<String> tooltipLines(OtherPlayers.Player p, boolean hidden) {
		return List.of(p.name(), ViewManager.dimName(p.dim()).getString() + ": X "
				+ CoordText.of((int) Math.floor(p.x()), hidden) + "  Z " + CoordText.of((int) Math.floor(p.z()), hidden));
	}

	// ------------------------------------------------------------------ disegno

	/** I nomi sopra le frecce, dall'ultimo al primo; uno che si sovrapporrebbe a uno già messo salta. */
	private static void drawLabels(GuiCanvas g, Font font, List<Placed> placed) {
		List<int[]> taken = new ArrayList<>(placed.size());
		for (int i = placed.size() - 1; i >= 0; i--) {
			Placed p = placed.get(i);
			String name = p.player.name();
			if (name.isEmpty()) {
				continue;
			}
			int tw = font.width(name);
			int x = (int) Math.round(p.x) - tw / 2;
			int y = (int) Math.round(p.y) - LABEL_GAP - font.lineHeight;
			int[] rect = {x - 2, y - 1, x + tw + 1, y + font.lineHeight};
			if (overlapsAny(rect, taken)) {
				continue;
			}
			taken.add(rect);
			g.fill(rect[0], rect[1], rect[2], rect[3], MapTheme.LABEL);
			g.drawString(font, name, x, y, MapTheme.TEXT, true);
		}
	}

	private static boolean overlapsAny(int[] r, List<int[]> others) {
		for (int[] o : others) {
			if (r[0] < o[2] && o[0] < r[2] && r[1] < o[3] && o[1] < r[3]) {
				return true;
			}
		}
		return false;
	}

	private static void drawTooltip(GuiCanvas g, Font font, List<String> lines, double mx, double my, int screenW,
			int screenH) {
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
			g.drawString(font, lines.get(i), x + 4, y + 4 + i * (font.lineHeight + 1),
					i == 0 ? MapTheme.TEXT : MapTheme.TEXT_DIM, false);
		}
	}
}
