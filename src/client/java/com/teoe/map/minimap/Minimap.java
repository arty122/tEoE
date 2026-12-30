package com.teoe.map.minimap;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.checkpoint.CheckpointLayer;
import com.teoe.map.compat.Client;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.compat.Hud;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavLayer;
import com.teoe.map.nav.TrailFillLayer;
import com.teoe.map.pin.PinLayer;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.render.OtherPlayersLayer;
import com.teoe.map.render.TileTextureCache;
import com.teoe.map.session.MapSession;
import com.teoe.map.style.MapBackdrop;
import com.teoe.map.style.MapStyles;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapController;
import com.teoe.map.view.MapView;
import com.teoe.map.view.ViewManager;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3x2fStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * La minimappa (WP-14, SPEC §7.5): un elemento dell'HUD di Fabric, quadrato, centrato sul giocatore a ogni frame e con
 * il nord in alto. Singleton, {@link #init()}; si usa solo dal main/render thread.
 * <p>
 * <b>Vista:</b> quella selezionata per ultima nella mappa grande ({@link MapController#currentView()}, anche
 * l'overlay) se mostra la dimensione del giocatore, altrimenti {@link ViewManager#defaultFor} della sua dimensione
 * ({@link #viewFor}). <b>Zoom:</b> quello della mappa grande nello spazio della stessa vista,
 * alla stessa scala del mondo (WP-112: ×8 nel Nether; {@link MapController#pixelsPerChunkFor}), letto a ogni frame:
 * la minimappa ha una sua {@link Camera}, che non modifica quella della mappa.
 * <p>
 * <b>Layer:</b> quelli della vista con gli stessi stili; i {@link ChunkLayer} sono istanze proprie (lo stato del
 * fallback durante lo zoom resta separato da quello della mappa grande), i checkpoint e i goal della navigazione
 * e i pin senza tooltip ({@link CheckpointLayer#renderMarkers}, {@link NavLayer#renderMarkers}, WP-16,
 * {@link PinLayer#renderMarkers}, WP-79), gli altri sono gli
 * stessi oggetti. Stessa cache dei tile e stesso budget
 * della mappa ({@link MapController#cache()}). Il disegno è ritagliato al quadrato interno con lo scissor.
 * <p>
 * <b>Visibilità:</b> {@code minimapEnabled} (config, dalla schermata delle opzioni, WP-76); nascosta con la mappa
 * grande aperta, con la GUI nascosta (F1) e con la schermata di debug (F3).
 * <p>
 * <b>Cornice (WP-70):</b> bordo di 1 px del tema ({@link MapTheme}) con gli angoli smussati, compreso nel lato come il
 * bordo nero di prima.
 * <p>
 * Opzione JVM di debug {@code -Dteoe_map.bench=true} (la stessa del benchmark delle viste): ogni
 * {@value #BENCH_PERIOD_NANOS} ns logga il tempo CPU medio e massimo della minimappa per frame (tutto il disegno,
 * compresi gli upload delle texture, che si riportano anche a parte).
 */
public final class Minimap {
	private static final Minimap INSTANCE = new Minimap();
	private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "minimap");
	private static final int BORDER = 0xFF0B0E13;
	/** Larghezza delle targhette dei punti cardinali (WP-153), alte un pixel in più. */
	private static final int CARDINAL_SIZE = 9;
	/** Di quanto le targhette escono dal quadrato: con l'ombra stanno giuste nel margine. */
	private static final int CARDINAL_OUT = 3;
	/** Lato delle icone degli effetti di stato vanilla ({@code Gui.renderEffects}). */
	private static final int EFFECT_ICON_SIZE = 24;
	/** Distanza tra la riga degli effetti positivi e quella dei negativi. */
	private static final int EFFECT_ROW_STEP = 26;
	private static final boolean BENCH = Boolean.getBoolean("teoe_map.bench");
	private static final long BENCH_PERIOD_NANOS = 5_000_000_000L;

	private final Camera camera = new Camera();
	private final MapBackdrop backdrop = new MapBackdrop(false);
	/** I layer della minimappa per ogni istanza di vista (l'overlay si ricrea quando cambia la config). */
	private final Map<MapView, List<MapLayer>> layers = new WeakHashMap<>();
	private final Set<String> failedLayers = new HashSet<>();
	private long benchStartedAt;
	private int benchFrames;
	private long benchSum;
	private long benchMax;
	private long benchUploadSum;

	private Minimap() {
	}

	public static Minimap get() {
		return INSTANCE;
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@link MapController#init()}. */
	public static void init() {
		Hud.attachElementAfter(Hud.STATUS_EFFECTS, HUD_ID, INSTANCE::render);
	}

	/**
	 * La vista della minimappa: {@code selected} (l'ultima scelta nella mappa grande) se mostra i chunk di
	 * {@code playerDim}, altrimenti la vista di default di {@code playerDim}.
	 */
	public static MapView viewFor(@Nullable MapView selected, DimKey playerDim, ViewManager views) {
		return selected != null && selected.shows(playerDim) ? selected : views.defaultFor(playerDim);
	}

	private void render(GuiCanvas g, DeltaTracker delta) {
		Minecraft mc = Minecraft.getInstance();
		TeoeMapConfig config = TeoeMapConfig.get();
		MapController controller = MapController.get();
		if (!config.minimapEnabled || Client.hideGui() || mc.getDebugOverlay().showDebugScreen()
				|| controller.isOpen()) {
			return;
		}
		LocalPlayer player = mc.player;
		MapSession session = MapSession.current().orElse(null);
		DimKey dim = session == null ? null : session.activeDim();
		if (player == null || dim == null) {
			return;
		}
		long started = System.nanoTime();
		MapView view = viewFor(controller.currentView(), dim, controller.views());
		// Stessa posizione interpolata della freccia del giocatore (PlayerLayer): la freccia resta al centro.
		Vec3 p = player.getPosition(mc.getDeltaTracker().getGameTimeDeltaPartialTick(true));
		double[] pos = view.toViewSpace(dim, p.x / 16.0, p.z / 16.0);
		if (pos == null) {
			return; // non succede: la vista mostra sempre la dimensione del giocatore
		}

		int reserved = config.minimapPosition == MinimapPosition.TOP_RIGHT ? effectIconsHeight(mc, player) : 0;
		MinimapLayout.Rect r = MinimapLayout.rect(config.minimapPosition, config.minimapSize, g.guiWidth(),
				g.guiHeight(), reserved);
		int inner = r.size() - 2;
		MapStyles.beginFrame(view); // WP-153
		// bordo senza i pixel d'angolo, come i pannelli del tema
		g.fill(r.x() + 1, r.y(), r.right() - 1, r.y() + 1, BORDER);
		g.fill(r.x() + 1, r.bottom() - 1, r.right() - 1, r.bottom(), BORDER);
		g.fill(r.x(), r.y() + 1, r.x() + 1, r.bottom() - 1, BORDER);
		g.fill(r.right() - 1, r.y() + 1, r.right(), r.bottom() - 1, BORDER);
		if (inner <= 0) {
			return;
		}
		int x0 = r.x() + 1;
		int y0 = r.y() + 1;

		camera.setViewport(inner, inner, mc.getWindow().getGuiScale());
		camera.setPixelsPerChunk(controller.pixelsPerChunkFor(view));
		camera.centerOn(pos[0], pos[1]);
		TileTextureCache cache = controller.cache();
		long uploadStarted = System.nanoTime();
		cache.tickUploads();
		long uploadNanos = System.nanoTime() - uploadStarted;
		int level = camera.levelWithin(cache.stats().textureBudget() * 3 / 4);
		LayerRenderContext ctx = new LayerRenderContext(camera, inner, inner, level, view, session, cache);

		g.enableScissor(x0, y0, x0 + inner, y0 + inner);
		Matrix3x2fStack pose = g.pose();
		pose.pushMatrix();
		pose.translate(x0, y0);
		try {
			backdrop.render(g, camera, inner, inner);
			for (MapLayer layer : layers.computeIfAbsent(view, Minimap::mirror)) {
				if (!layer.isEnabled()) {
					continue;
				}
				try {
					layer.render(g, ctx);
				} catch (RuntimeException e) {
					if (failedLayers.add(layer.id())) {
						TeoeMapClient.LOGGER.error("Errore nel layer {} della minimappa (i successivi non vengono"
								+ " loggati)", layer.id(), e);
					}
				}
			}
		} finally {
			pose.popMatrix();
			g.disableScissor();
		}
		if (!MapTheme.palette().plain()) {
			frame(g, mc.font, r);
		}
		if (BENCH) {
			bench(System.nanoTime() - started, uploadNanos, view, level);
		}
	}

	/**
	 * La cornice degli stili nuovi (WP-153), nel margine attorno al quadrato: ombra, bordo del tema con gli angoli
	 * d'accento e i punti cardinali a metà dei lati, il nord nel colore d'accento.
	 */
	private static void frame(GuiCanvas g, Font font, MinimapLayout.Rect r) {
		int x0 = r.x() - 1;
		int y0 = r.y() - 1;
		int x1 = r.right() + 1;
		int y1 = r.bottom() + 1;
		g.renderOutline(x0 - 1, y0 - 1, x1 - x0 + 2, y1 - y0 + 2, 0x50000000);
		g.renderOutline(x0, y0, x1 - x0, y1 - y0, MapTheme.border());
		MapTheme.brackets(g, x0, y0, x1, y1, r.size() / 9, MapTheme.palette().ornament());
		int midX = r.x() + (r.size() - CARDINAL_SIZE) / 2;
		int midY = r.y() + (r.size() - CARDINAL_SIZE - 1) / 2;
		cardinal(g, font, "south", midX, r.bottom() + CARDINAL_OUT - CARDINAL_SIZE - 1, MapTheme.TEXT);
		cardinal(g, font, "west", r.x() - CARDINAL_OUT, midY, MapTheme.TEXT);
		cardinal(g, font, "east", r.right() + CARDINAL_OUT - CARDINAL_SIZE, midY, MapTheme.TEXT);
		cardinal(g, font, "north", midX, r.y() - CARDINAL_OUT, MapTheme.accent());
	}

	/** La targhetta con la lettera (tradotta) di un punto cardinale. */
	private static void cardinal(GuiCanvas g, Font font, String name, int x, int y, int argb) {
		MapTheme.panel(g, x, y, x + CARDINAL_SIZE, y + CARDINAL_SIZE + 1, MapTheme.tooltipColor(), MapTheme.border());
		g.drawString(font, Component.translatable("teoe_map.cardinal." + name), x + 2, y + 1, argb, false);
	}

	/**
	 * I layer della minimappa per {@code view}: gli stessi stili, ma {@link ChunkLayer} propri e checkpoint, pin, goal
	 * della navigazione e altri giocatori (WP-118) senza tooltip.
	 */
	private static List<MapLayer> mirror(MapView view) {
		List<MapLayer> out = new ArrayList<>(view.layers().size());
		for (MapLayer l : view.layers()) {
			if (l instanceof ChunkLayer c) {
				out.add(new ChunkLayer(c.dataDim(), c.style()));
			} else if (l instanceof CheckpointLayer c) {
				out.add(new MarkersOnly(c));
			} else if (l instanceof NavLayer n) {
				out.add(new NavMarkersOnly(n));
			} else if (l instanceof PinLayer p) {
				out.add(new PinMarkersOnly(p));
			} else if (l instanceof OtherPlayersLayer o) {
				out.add(new OtherPlayersOnly(o));
			} else if (l instanceof TrailFillLayer) {
				continue; // le celle presunte delle trail (WP-27) solo sulla mappa grande
			} else {
				out.add(l);
			}
		}
		return List.copyOf(out);
	}

	/** I checkpoint senza tooltip né hit-test. */
	private record MarkersOnly(CheckpointLayer layer) implements MapLayer {
		@Override
		public String id() {
			return layer.id();
		}

		@Override
		public void render(GuiCanvas g, LayerRenderContext ctx) {
			layer.renderMarkers(g, ctx);
		}

		@Override
		public boolean isEnabled() {
			return layer.isEnabled();
		}
	}

	/** I pin senza tooltip (WP-79). */
	private record PinMarkersOnly(PinLayer layer) implements MapLayer {
		@Override
		public String id() {
			return layer.id();
		}

		@Override
		public void render(GuiCanvas g, LayerRenderContext ctx) {
			layer.renderMarkers(g, ctx);
		}

		@Override
		public boolean isEnabled() {
			return layer.isEnabled();
		}
	}

	/** Gli altri giocatori della condivisione senza tooltip (WP-118). */
	private record OtherPlayersOnly(OtherPlayersLayer layer) implements MapLayer {
		@Override
		public String id() {
			return layer.id();
		}

		@Override
		public void render(GuiCanvas g, LayerRenderContext ctx) {
			layer.renderMarkers(g, ctx);
		}

		@Override
		public boolean isEnabled() {
			return layer.isEnabled();
		}
	}

	/** I goal della navigazione senza tooltip né hit-test (WP-16). */
	private record NavMarkersOnly(NavLayer layer) implements MapLayer {
		@Override
		public String id() {
			return layer.id();
		}

		@Override
		public void render(GuiCanvas g, LayerRenderContext ctx) {
			layer.renderMarkers(g, ctx);
		}

		@Override
		public boolean isEnabled() {
			return layer.isEnabled();
		}
	}

	/**
	 * Altezza occupata in alto a destra dalle icone degli effetti di stato, come le dispone {@code Gui.renderEffects}:
	 * riga degli effetti positivi a y = 1 (+15 in demo), quella dei negativi 26 px più in basso, icone di 24 px. 0 se
	 * non ci sono icone o se le mostra la {@code Screen} aperta (inventario).
	 */
	private static int effectIconsHeight(Minecraft mc, LocalPlayer player) {
		Collection<MobEffectInstance> effects = player.getActiveEffects();
		Screen screen = Client.screen();
		if (effects.isEmpty() || (screen != null && screen.showsActiveEffects())) {
			return 0;
		}
		boolean any = false;
		boolean harmful = false;
		for (MobEffectInstance e : effects) {
			if (e.showIcon()) {
				any = true;
				harmful |= !e.getEffect().value().isBeneficial();
			}
		}
		if (!any) {
			return 0;
		}
		return 1 + (mc.isDemo() ? 15 : 0) + (harmful ? EFFECT_ROW_STEP : 0) + EFFECT_ICON_SIZE;
	}

	private void bench(long nanos, long uploadNanos, MapView view, int level) {
		long now = System.nanoTime();
		if (benchStartedAt == 0) {
			benchStartedAt = now;
		}
		benchFrames++;
		benchSum += nanos;
		benchMax = Math.max(benchMax, nanos);
		benchUploadSum += uploadNanos;
		if (now - benchStartedAt >= BENCH_PERIOD_NANOS) {
			TeoeMapClient.LOGGER.info(String.format(Locale.ROOT,
					"Bench minimappa %s: %d frame, CPU media %.3f ms (max %.3f; di cui upload delle texture %.3f ms),"
							+ " L%d, %.5f px/chunk, lato %d px",
					view.id(), benchFrames, benchSum / 1e6 / benchFrames, benchMax / 1e6,
					benchUploadSum / 1e6 / benchFrames, level,
					camera.pixelsPerChunk(), camera.width()));
			benchStartedAt = now;
			benchFrames = 0;
			benchSum = 0;
			benchMax = 0;
			benchUploadSum = 0;
		}
	}
}
