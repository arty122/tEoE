package com.teoe.map.pin;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapMessages;
import com.teoe.map.action.MarkerHitTester;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.DimKey;
import com.teoe.map.hide.HiddenAreas;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapController;
import com.teoe.map.view.MapPopup;
import com.teoe.map.view.MapView;
import com.teoe.map.view.ViewManager;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * I pin sulla mappa (WP-79): una bandierina in pixel art ({@link #FLAG}, 16 × 16) disegnata fino a
 * {@value PinDrawPlan#ICON_SIZE} × {@value PinDrawPlan#ICON_SIZE} px della GUI (un pin con una grandezza nel mondo,
 * {@link Pin#worldSize()}, a zoom lontano rimpicciolisce con la mappa e sotto mezzo pixel sparisce:
 * {@link PinDrawPlan#iconSize}, WP-85 e WP-86) con la punta dell'asta sul blocco
 * segnato e un'ombra di 1 px ({@link MapTheme#SHADOW}). Nell'overlay i pin del Nether (×8) hanno un puntino viola alla
 * base, come il bordo viola dei checkpoint. Sta sopra chunk e celle presunte delle trail e sotto checkpoint e goal
 * ({@code ViewManager}).
 * <p>
 * I pin delle mod (WP-80) hanno l'icona della mod ({@link PinIcons}: texture del suo jar, bandierina come ripiego),
 * disegnata alla stessa grandezza ma centrata sul blocco ({@link PinDrawPlan#iconLeft}), e nel tooltip la riga
 * "Pin di {@code nome}".
 * <p>
 * Diradamento, pin sullo schermo e hit-test in {@link PinDrawPlan} (Java puro), dall'indice immutabile dello store
 * ({@link PinStore#index()}). Il pin sotto il cursore mostra un tooltip ({@link #tooltipLines}), non mentre è aperto
 * il menu e non se sopra c'è un checkpoint o un goal (vince il layer più in alto, come nel menu).
 * <p>
 * Con {@code showPins} spento ({@link #isEnabled()}) il layer non si disegna né si colpisce, né nella mappa né nella
 * minimappa. Non implementa {@link MarkerHitTester} (che restituisce un checkpoint): il menu e la rotellina lo
 * interrogano con {@link #hitTest} ({@code MapActions.pointContextAt}).
 * <p>
 * <b>Aree nascoste</b> (WP-108): i pin col blocco in un chunk nascosto (anche quelli delle mod) non si disegnano e non
 * rispondono al cursore ({@link PinDrawPlan} li salta già nel diradamento); finché le aree non sono caricate nessun pin.
 */
public final class PinLayer implements MapLayer {
	public static final String ID = TeoeMapClient.MOD_ID + ":pins";
	/** La bandierina di default. */
	public static final Identifier FLAG = Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "textures/pin/flag.png");
	static final int TEXTURE_SIZE = 16;
	private static final int OTHER_DIM = 0xFFB040FF;
	private static final int DOT_BORDER = 0xFF000000;

	private final PinDrawPlan plan;

	/** @param dims le dimensioni dei pin da mostrare (overlay: Overworld e Nether) */
	public PinLayer(Set<DimKey> dims) {
		this.plan = new PinDrawPlan(dims);
	}

	@Override
	public String id() {
		return ID;
	}

	/** Le dimensioni dei pin mostrati. */
	public Set<DimKey> dims() {
		return plan.dims();
	}

	/** Spento con {@code showPins}: niente disegno né hit-test. */
	@Override
	public boolean isEnabled() {
		return TeoeMapConfig.get().showPins;
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		PinIndex index = indexOrEmpty();
		if (index.size() == 0) {
			return;
		}
		drawMarkers(g, plan.visible(index, HiddenAreas.mask(), ctx.view(), ctx.camera()));
		MapController controller = MapController.get();
		MapPopup popup = controller.popup();
		if (popup != null && popup.isOpen()) {
			return;
		}
		double mx = controller.input().mouseX();
		double my = controller.input().mouseY();
		Pin hovered = plan.hitTest(index, HiddenAreas.mask(), ctx.view(), ctx.camera(), mx, my);
		if (hovered != null && !markerAbove(ctx.view(), ctx.camera(), mx, my)) {
			drawTooltip(g, Minecraft.getInstance().font, tooltipLines(hovered, MapMessages.coordsHidden(),
					PinLayer::modName), mx, my, ctx.width(), ctx.height());
		}
	}

	/** Solo le bandierine, senza tooltip: per la minimappa, dove il mouse non c'entra. */
	public void renderMarkers(GuiCanvas g, LayerRenderContext ctx) {
		PinIndex index = indexOrEmpty();
		if (index.size() > 0) {
			drawMarkers(g, plan.visible(index, HiddenAreas.mask(), ctx.view(), ctx.camera()));
		}
	}

	/**
	 * Il pin sotto il cursore (render thread), tra quelli disegnati allo zoom della camera; {@code null} se non c'è, senza
	 * sessione o con {@code showPins} spento.
	 */
	public @Nullable Pin hitTest(MapView view, Camera camera, double guiX, double guiY) {
		if (!isEnabled()) {
			return null;
		}
		PinIndex index = indexOrEmpty();
		return index.size() == 0 ? null : plan.hitTest(index, HiddenAreas.mask(), view, camera, guiX, guiY);
	}

	/**
	 * Il tooltip di un pin (WP-79), Java puro: 1) "Pin", o la {@code label} se c'è (WP-80); 2) le coordinate nella
	 * dimensione del pin ({@code Nether: X 1200  Z -340}), con {@code hidden} (<i>Nascondi coordinate</i>, WP-50)
	 * {@code X ???  Z ???}; 3) solo per i pin di una mod (WP-80), "Pin di" e il nome della mod
	 * ({@code teoe_map.pin.by_mod}).
	 *
	 * @param modName il nome di una mod dal suo mod id (in gioco {@link #modName})
	 */
	static List<String> tooltipLines(Pin pin, boolean hidden, UnaryOperator<String> modName) {
		String title = pin.label() != null ? pin.label() : Component.translatable("teoe_map.pin.title").getString();
		List<String> lines = new ArrayList<>(3);
		lines.add(title);
		lines.add(ViewManager.dimName(pin.dim()).getString() + ": X " + CoordText.of(pin.blockX(), hidden) + "  Z "
				+ CoordText.of(pin.blockZ(), hidden));
		if (pin.source() != null) {
			lines.add(Component.translatable("teoe_map.pin.by_mod", modName.apply(pin.source())).getString());
		}
		return List.copyOf(lines);
	}

	/** Il nome della mod {@code modId} da Fabric Loader; il mod id se la mod non è caricata. */
	static String modName(String modId) {
		try {
			return FabricLoader.getInstance().getModContainer(modId).map(c -> c.getMetadata().getName())
					.orElse(modId);
		} catch (RuntimeException e) {
			return modId;
		}
	}

	// ------------------------------------------------------------------ interno

	/** L'indice dello store; vuoto senza sessione o finché le aree nascoste non sono caricate (WP-108). */
	private static PinIndex indexOrEmpty() {
		PinStore store = Pins.current();
		return store == null || !HiddenAreas.ready() ? PinIndex.EMPTY : store.index();
	}

	private static void drawMarkers(GuiCanvas g, List<PinDrawPlan.Placed> placed) {
		for (PinDrawPlan.Placed p : placed) {
			int size = p.size();
			int sx = (int) Math.round(p.x());
			int x0 = PinDrawPlan.iconLeft(p.pin(), p.x(), size);
			int y0 = PinDrawPlan.iconTop(p.pin(), p.y(), size);
			PinIcons.Icon icon = PinIcons.of(p.pin());
			int tex = icon.size();
			g.blit(RenderPipelines.GUI_TEXTURED, icon.texture(), x0 + 1, y0 + 1, 0, 0, size, size, tex, tex, tex, tex,
					MapTheme.SHADOW);
			g.blit(RenderPipelines.GUI_TEXTURED, icon.texture(), x0, y0, 0, 0, size, size, tex, tex, tex, tex,
					0xFFFFFFFF);
			if (p.otherDim()) {
				// puntino viola alla base (sotto l'icona): il pin è dell'altra dimensione dell'overlay (Nether ×8)
				int by = y0 + size;
				g.fill(sx - 1, by - 1, sx + 3, by + 3, DOT_BORDER);
				g.fill(sx, by, sx + 2, by + 2, OTHER_DIM);
			}
		}
	}

	/** {@code true} se un layer sopra questo (checkpoint, goal) ha un marker sotto il cursore. */
	private boolean markerAbove(MapView view, Camera camera, double x, double y) {
		List<MapLayer> layers = view.layers();
		boolean above = false;
		for (MapLayer l : layers) {
			if (l == this) {
				above = true;
			} else if (above && l instanceof MarkerHitTester t && l.isEnabled()) {
				try {
					if (t.hitTest(view, camera, x, y) != null) {
						return true;
					}
				} catch (RuntimeException e) {
					return false; // lo logga già MapActions quando serve
				}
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
