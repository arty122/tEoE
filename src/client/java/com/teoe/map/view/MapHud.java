package com.teoe.map.view;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapMessages;
import com.teoe.map.blocks.MappedArea;
import com.teoe.map.blocks.MappedAreaLayer;
import com.teoe.map.blocks.MappedAreas;
import com.teoe.map.blocks.MappedBlocksLayer;
import com.teoe.map.compat.Client;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.draw.Drawing;
import com.teoe.map.draw.DrawingLayer;
import com.teoe.map.draw.Drawings;
import com.teoe.map.nav.GoalTools;
import com.teoe.map.nav.NavLayer;
import com.teoe.map.nav.NavQueues;
import com.teoe.map.nav.Navigation;
import com.teoe.map.nav.TrailFillLayer;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.GridLayer;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.render.TileTextureCache;
import com.teoe.map.select.AreaSelection;
import com.teoe.map.session.MapSession;
import com.teoe.map.style.MapBackdrop;
import com.teoe.map.style.MapStyles;
import com.teoe.map.style.ScaleBar;
import com.teoe.map.style.ViewTitle;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Disegno della mappa aperta (SPEC §7.4), come elemento dell'HUD di Fabric sotto action bar, titoli e chat (WP-50:
 * prima era subito sotto la chat; così le conferme dell'action bar si vedono anche a mappa aperta): sfondo
 * semitrasparente (opacità dalla config), layer della vista (sopra i chunk la cella sotto il cursore, WP-24:
 * {@link HoverHighlight}), rettangolo della selezione (in corso, o tenuta mentre il menu dell'area è aperto; WP-84:
 * anche il poligono, in costruzione con il suo aiuto vicino al cursore, o chiuso e tenuto col menu), barra
 * informativa in basso (WP-69: solo il blocco sotto il cursore, col nome della dimensione, e il livello LOD,
 * {@code Nether: 1.234, -567   L1}, WP-121: punto delle migliaia; nell'overlay anche il blocco Nether,
 * {@code Overworld: x, z   Nether: x/8, z/8   L1}; con <i>Nascondi coordinate</i> {@code ???} al posto delle
 * coordinate, WP-50, e niente livello né scala, WP-155; a destra il nome della vista; niente
 * chunk né stato della cella, quindi la barra non legge mai lo storage), sopra la barra lo stato delle code di
 * navigazione della vista (WP-20), il blocco dei controlli e, sopra tutto, il {@link MapPopup} se è aperto. Colori e
 * pannelli dal tema ({@link MapTheme}, WP-70).
 * <p>
 * <b>Blocco dei controlli (WP-68):</b> il lucchetto della camera (WP-62, {@link MapCameraLock}) con a destra il
 * bottone delle viste ({@link MapViewButton}), a destra di questo quello di pausa e ripresa della navigazione
 * ({@link MapNavButton}, WP-72, stato da {@code NavQueues.isRunning}), in fondo quello delle opzioni
 * ({@link MapConfigButton}, WP-76), poi <i>Modalità mappa</i> (WP-95), tutti in un riquadro del tema (WP-96), e sotto la
 * legenda ({@link MapLegend}), nella posizione della minimappa
 * ({@code minimapPosition}, letta a ogni frame: un cambio vale subito). Il layout ({@link MapControlsLayout}) si calcola
 * a ogni frame, dopo la misura della legenda, e resta in {@link #controls()} per i click del frame dopo; senza mappa
 * disegnata (chiusa, senza sessione) non c'è. Le posizioni in basso stanno sopra la barra e la riga di stato delle code,
 * riservata anche se vuota. I tooltip dei bottoni si disegnano dopo tutti i bottoni. I bottoni vanno a capo entro la
 * larghezza della legenda più stretta delle viste del ciclo ({@link MapLegend.NarrowestWidth}, WP-125).
 * <p>
 * <b>Modalità mappa (WP-95):</b> legenda e bottoni lasciano il posto alla colonna degli strumenti
 * ({@link MapDrawToolbar}, dal WP-96 nella posizione della minimappa, nel suo riquadro); sopra i layer l'anteprima
 * della forma in costruzione ({@link DrawingLayer#renderPreview}) e, con uno strumento scelto, l'aiuto vicino al
 * cursore. Senza forma in costruzione la forma che il tasto destro aprirebbe ha il bordo d'accento (WP-97,
 * {@link #highlightsDrawing}, {@link DrawingLayer#renderHighlight}); se non c'è una forma, lo stesso per l'area mappata
 * (WP-126). Anche l'area mappata in costruzione ha la sua anteprima, e i suoi chunk nell'aiuto ({@link #areaHelpKey}).
 * <p>
 * A ogni frame: viewport della camera, spostamento animato verso il giocatore (WP-70) o centro sul giocatore col blocco
 * (WP-62), pan del trascinamento o scivolata (WP-70),
 * {@link TileTextureCache#tickUploads()} prima di
 * disegnare, scelta del livello. Il livello è quello di SPEC §7.1, alzato se i tile visibili supererebbero i 3/4 del
 * budget delle texture (schermi molto grandi): così la cache non espelle tile ancora visibili.
 */
final class MapHud {
	private static final int TEXT = MapTheme.TEXT;
	private static final int BAR_HEIGHT = 12;
	/** Lunghezza massima della scala nella barra (WP-153). */
	private static final int SCALE_MAX_WIDTH = 80;
	private static final int NAV_STATUS_TEXT = 0xFFCDD5E0;
	/** L'aiuto della costruzione del poligono (WP-84). */
	static final String POLYGON_HELP = "teoe_map.select.polygon.help";
	/** L'aiuto della modalità mappa prima del primo punto (WP-95). */
	static final String DRAW_HELP_FIRST = "teoe_map.draw.help.first";
	/** L'aiuto della modalità mappa tra il primo e il secondo punto (WP-95). */
	static final String DRAW_HELP_SECOND = "teoe_map.draw.help.second";
	/** L'aiuto delle aree mappate durante la costruzione (WP-126), col numero dei chunk. */
	static final String AREA_HELP_RECT = "teoe_map.blocks.help.rect";

	private final MapController controller;
	private final MapPerfLog perf = new MapPerfLog();
	private final Set<String> failedLayers = new HashSet<>();
	/** La larghezza disponibile per il riquadro dei bottoni (WP-125). */
	private final MapLegend.NarrowestWidth buttonsWidth = new MapLegend.NarrowestWidth();
	private final MapBackdrop backdrop = new MapBackdrop(true);
	private final ViewTitle title = new ViewTitle();
	private @Nullable MapControlsLayout controls;
	/** Il blocco dei controlli del frame prima (WP-97: la colonna degli strumenti per l'evidenziazione delle forme). */
	private @Nullable MapControlsLayout previousControls;

	MapHud(MapController controller) {
		this.controller = controller;
	}

	/** Tempi dell'ultimo frame con la mappa aperta, per l'overlay di debug del WP12 (solo render thread). */
	long lastFrameNanos;
	long lastLayersNanos;
	int lastLevel = -1;

	MapPerfLog perf() {
		return perf;
	}

	/**
	 * Il blocco dei controlli dell'ultimo frame disegnato con la mappa aperta (WP-68), per i click; {@code null} prima
	 * del primo frame e con la mappa chiusa.
	 */
	@Nullable MapControlsLayout controls() {
		return controls;
	}

	/** La mappa si apre: srotolamento e nome della vista (WP-153). */
	void onOpened() {
		title.opened();
	}

	void render(GuiCanvas g, DeltaTracker delta) {
		previousControls = controls; // durante il frame controls resta quello di prima: lo legge l'input (WP-144)
		if (!controller.isOpen()) {
			controls = null;
			return;
		}
		long t0 = System.nanoTime();
		int w = g.guiWidth();
		int h = g.guiHeight();
		int unrolled = title.unrolled(w); // WP-153: la mappa si apre dal centro
		if (unrolled < w) {
			int x0 = (w - unrolled) / 2;
			g.enableScissor(x0, 0, x0 + unrolled, h);
			try {
				renderOpen(g);
			} finally {
				g.disableScissor();
			}
			if (controls != null) {
				ViewTitle.unrollEdges(g, unrolled, w, h);
			}
		} else {
			renderOpen(g);
		}
		lastFrameNanos = System.nanoTime() - t0;
	}

	private void renderOpen(GuiCanvas g) {
		Minecraft mc = Minecraft.getInstance();
		if (Client.screen() != null) {
			controls = null;
			controller.close(false);
			return;
		}
		int w = g.guiWidth();
		int h = g.guiHeight();
		MapSession session = MapSession.current().orElse(null);
		MapView view = controller.currentView();
		if (session == null || view == null) {
			controls = null;
			g.fill(0, 0, w, h, TeoeMapConfig.get().backgroundArgb());
			g.drawCenteredString(mc.font, "tEoE Map: nessuna sessione", w / 2, h / 2, TEXT);
			return;
		}

		Camera cam = controller.camera();
		cam.setViewport(w, h, mc.getWindow().getGuiScale());
		MapInputController input = controller.input();
		double mx = MapInputHooks.guiX(mc);
		double my = MapInputHooks.guiY(mc);
		controller.updateCamera(cam, view); // spostamento animato (WP-70) o blocco sul giocatore (WP-62)
		input.onFrame(mx, my);
		MapStyles.beginFrame(view); // WP-153: prima di ogni disegno
		backdrop.render(g, cam, w, h);
		boolean goals = input.goalMode().active(); // WP-144
		if (goals) {
			GoalTools.get().update(view, w, h, 2 * BAR_HEIGHT, mx, my);
		}

		TileTextureCache cache = controller.cache();
		cache.tickUploads();
		int level = cam.levelWithin(cache.stats().textureBudget() * 3 / 4);

		MapPopup popup = controller.popup();
		boolean popupOpen = popup != null && popup.isOpen();
		// Cella sotto il cursore (WP-24): sopra l'ultimo layer dei chunk, sotto marker, giocatore, selezione e HUD.
		HoverHighlight.Cell hover = HoverHighlight.compute(input.isSelecting() || input.onGoalPanels(mx, my), popupOpen,
				input.isDrawMode(), cam, view, session.activeDim(), mx, my);
		int hoverAfter = hover == null ? -2 : lastChunkLayerIndex(view);
		if (hoverAfter == -1) {
			HoverHighlight.render(g, hover);
		}

		long started = System.nanoTime();
		LayerRenderContext ctx = new LayerRenderContext(cam, w, h, level, view, session, cache);
		List<MapLayer> layers = view.layers();
		for (int i = 0; i < layers.size(); i++) {
			MapLayer layer = layers.get(i);
			if (layer.isEnabled()) {
				try {
					layer.render(g, ctx);
				} catch (RuntimeException e) {
					if (failedLayers.add(layer.id())) {
						TeoeMapClient.LOGGER.error("Errore nel layer {} (i successivi non vengono loggati)", layer.id(), e);
					}
				}
			}
			if (i == hoverAfter) {
				HoverHighlight.render(g, hover);
			}
		}

		lastLayersNanos = System.nanoTime() - started;
		lastLevel = level;
		perf.frame(lastLayersNanos, level);

		// Selezione: quella in corso oppure quella tenuta mentre il menu dell'area è aperto (WP10); il poligono in
		// costruzione (WP-84).
		ChunkRect sel = input.selectionChunkRect();
		ChunkShape held = sel == null ? AreaSelection.visible(view, popupOpen) : null;
		if (sel != null) {
			AreaSelection.render(g, mc.font, cam, sel, w, h);
		} else if (held != null) {
			AreaSelection.render(g, mc.font, cam, held, w, h);
		}
		MapInputController.PolygonDraft draft = input.polygonDraft();
		if (draft != null) {
			AreaSelection.renderDraft(g, cam, draft, w, h);
		}
		DrawMode.Shape preview = input.drawPreview();
		if (preview != null) {
			DrawingLayer.renderPreview(g, preview.kind(), preview.dim(), preview.overlay(), preview.x1(), preview.z1(),
					preview.x2(), preview.z2(), view, cam, w, h); // WP-95
		}
		// WP-126: l'area mappata in costruzione, coi suoi chunk per l'aiuto vicino al cursore
		ChunkRect areaRect = input.areaRectPreview();
		long areaChunks = 0;
		if (areaRect != null) {
			ChunkShape shape = ChunkShape.rect(areaRect);
			areaChunks = shape.chunkCount();
			MappedAreaLayer.renderPreview(g, shape, cam, w, h);
		}
		// WP-97: la forma che il tasto destro aprirebbe, col bordo d'accento; il riquadro della colonna (WP-96) è
		// quello dell'ultimo frame (questo frame lo calcola dopo, sopra i layer), come per i click
		if (highlightsDrawing(input.isDrawMode(), input.isBuildingDrawing(), popupOpen,
				previousControls == null ? null : previousControls.toolbar().panel(), mx, my)) {
			Drawing hovered = Drawings.at(view, cam, mx, my);
			if (hovered != null) {
				DrawingLayer.renderHighlight(g, hovered, view, cam, w, h);
			} else {
				MappedArea area = MappedAreas.get().at(view, cam, mx, my); // WP-126
				if (area != null) {
					MappedAreaLayer.renderHighlight(g, area, cam, w, h);
				}
			}
		}

		if (goals) {
			GoalTools.get().renderHologram(g, view, cam);
		}

		title.render(g, mc.font, view, w, h); // WP-153
		drawInfoBar(g, mc.font, cam, view, level, mx, my, w, h);
		drawNavStatus(g, mc.font, view, h);
		drawControls(g, mc.font, view, session.activeDim(), cache, !popupOpen && !input.isSelecting() && draft == null,
				mx, my, w, h);
		if (draft != null && !popupOpen) {
			// WP-84: l'aiuto della costruzione del poligono al posto dei tooltip dei bottoni
			MapCameraLock.drawTooltip(g, mc.font, Component.translatable(POLYGON_HELP).getString(), mx, my, w, h);
		}
		DrawMode.AreaTool areaTool = input.areaTool();
		String drawHelp = drawHelpKey(input.isDrawMode(), input.drawTool() != null || areaTool != null,
				input.isBuildingDrawing(), popupOpen, controls != null && controls.toolbar().contains(mx, my));
		if (drawHelp != null) {
			Component text = areaTool == null ? Component.translatable(drawHelp)
					: Component.translatable(areaHelpKey(areaTool, input.isBuildingDrawing()), areaChunks);
			MapCameraLock.drawTooltip(g, mc.font, text.getString(), mx, my, w, h);
		}

		if (popupOpen) {
			popup.render(g, mc.font, w, h, mx, my);
		}
	}

	/**
	 * Il blocco dei controlli (WP-68): legenda, lucchetto, bottone delle viste, bottone della navigazione (WP-72),
	 * bottone delle opzioni (WP-76) e, con il cursore sopra un bottone (e
	 * {@code tooltips}: niente popup né selezione), il suo tooltip. Tiene il layout per i click.
	 */
	private void drawControls(GuiCanvas g, Font font, MapView view, DimKey playerDim, TileTextureCache cache,
			boolean tooltips, double mx, double my, int w, int h) {
		MapLegend.Measure legend = MapLegend.measure(font, view);
		int availableW = buttonsWidth.get(font, controller.views().cycle(playerDim), legend); // WP-125
		MapControlsLayout layout = MapControlsLayout.compute(TeoeMapConfig.get().minimapPosition, availableW,
				legend.width(), legend.height(), w, h, 2 * BAR_HEIGHT);
		controls = layout;
		MapInputController input = controller.input();
		if (input.isDrawMode()) {
			// WP-95: la colonna degli strumenti al posto di legenda e bottoni
			boolean areas = input.areaToolsAvailable(); // WP-126
			layout.toolbar().render(g, input.drawTool(), input.areaTool(), areas, mx, my);
			if (tooltips) {
				layout.toolbar().renderTooltip(g, font, areas, mx, my, w, h);
			}
			return;
		}
		if (input.goalMode().active()) {
			// WP-144: la colonna del Goal Manager al posto di legenda e bottoni, e l'elenco sull'altro lato
			layout.goalToolbar().render(g, input.goalMode().tool(), input::goalUnavailableKey, mx, my);
			GoalTools.get().renderPanels(g, font, view, tooltips, mx, my, w, h);
			if (tooltips) {
				layout.goalToolbar().renderTooltip(g, font, input::goalUnavailableKey, mx, my, w, h);
			}
			return;
		}
		MapLegend.render(g, font, legend, cache.palette(), layout.legend().x(), layout.legend().y());
		MapControlsLayout.Rect panel = layout.buttonsPanel(); // WP-96: il riquadro sotto i bottoni
		MapTheme.panel(g, panel.x(), panel.y(), panel.right(), panel.bottom());
		boolean locked = controller.isCameraLocked();
		boolean onLock = tooltips && layout.lock().contains(mx, my);
		boolean onView = tooltips && layout.viewBtn().contains(mx, my);
		NavQueues queues = Navigation.queues();
		boolean running = queues != null && queues.isRunning();
		boolean onNav = tooltips && layout.navBtn().contains(mx, my);
		boolean onConfig = tooltips && layout.configBtn().contains(mx, my);
		boolean onDraw = tooltips && layout.drawBtn().contains(mx, my);
		boolean onGoals = tooltips && layout.goalsBtn().contains(mx, my);
		boolean onStats = tooltips && layout.statsBtn().contains(mx, my);
		MapCameraLock.render(g, layout.lock(), locked, onLock);
		MapViewButton.render(g, font, layout.viewBtn(), view, onView);
		MapNavButton.render(g, layout.navBtn(), running, onNav);
		MapConfigButton.render(g, layout.configBtn(), onConfig);
		MapDrawToolbar.renderEnterButton(g, layout.drawBtn(), onDraw);
		GoalToolbar.renderEnterButton(g, layout.goalsBtn(), onGoals);
		MapStatsButton.render(g, layout.statsBtn(), onStats);
		if (onLock) {
			MapCameraLock.renderTooltip(g, font, locked, mx, my, w, h);
		} else if (onView) {
			MapViewButton.renderTooltip(g, font, controller.views().next(view, playerDim), mx, my, w, h);
		} else if (onNav) {
			MapNavButton.renderTooltip(g, font, running, mx, my, w, h);
		} else if (onConfig) {
			MapConfigButton.renderTooltip(g, font, mx, my, w, h);
		} else if (onDraw) {
			MapDrawToolbar.renderEnterTooltip(g, font, mx, my, w, h);
		} else if (onGoals) {
			GoalToolbar.renderEnterTooltip(g, font, mx, my, w, h);
		} else if (onStats) {
			MapStatsButton.renderTooltip(g, font, mx, my, w, h);
		}
	}

	/**
	 * La chiave dell'aiuto della modalità mappa vicino al cursore (WP-95): con uno strumento scelto
	 * {@value #DRAW_HELP_FIRST} prima del primo punto e {@value #DRAW_HELP_SECOND} dopo; niente con la modalità spenta,
	 * senza strumento, col popup aperto o col cursore sulla colonna (lì il tooltip del bottone; WP-96: su tutto il
	 * riquadro della colonna, non solo sui bottoni).
	 */
	static @Nullable String drawHelpKey(boolean drawMode, boolean tool, boolean building, boolean popupOpen,
			boolean onToolbar) {
		if (!drawMode || !tool || popupOpen || onToolbar) {
			return null;
		}
		return building ? DRAW_HELP_SECOND : DRAW_HELP_FIRST;
	}

	/**
	 * La chiave dell'aiuto con uno strumento delle aree mappate (WP-126), quando {@link #drawHelpKey} ne vuole uno: con
	 * {@code building} il testo ha come argomento il numero dei chunk.
	 */
	static String areaHelpKey(DrawMode.AreaTool tool, boolean building) {
		return switch (tool) {
			case RECT -> building ? AREA_HELP_RECT : DRAW_HELP_FIRST;
		};
	}

	/**
	 * {@code true} se la forma sotto il cursore va evidenziata (WP-97): modalità mappa accesa, nessuna forma in
	 * costruzione, nessun popup aperto e il cursore fuori da {@code excluded} (il riquadro della colonna degli strumenti,
	 * WP-96; {@code null}
	 * = nessuna zona esclusa). Vale anche con uno strumento scelto. Solo mappa aperta: la minimappa non la chiama.
	 */
	static boolean highlightsDrawing(boolean drawMode, boolean building, boolean popupOpen,
			MapControlsLayout.@Nullable Rect excluded, double mx, double my) {
		return drawMode && !building && !popupOpen && (excluded == null || !excluded.contains(mx, my));
	}


	/**
	 * L'indice dell'ultimo {@link ChunkLayer} (o {@link TrailFillLayer}, WP-27, o {@link MappedBlocksLayer}, WP-128) della vista, o della griglia se non ce
	 * ne sono; -1 se nessuno dei due.
	 */
	private static int lastChunkLayerIndex(MapView view) {
		List<MapLayer> layers = view.layers();
		int grid = -1;
		for (int i = layers.size() - 1; i >= 0; i--) {
			if (layers.get(i) instanceof ChunkLayer || layers.get(i) instanceof TrailFillLayer
					|| layers.get(i) instanceof MappedBlocksLayer) {
				return i;
			}
			if (grid < 0 && layers.get(i) instanceof GridLayer) {
				grid = i;
			}
		}
		return grid;
	}

	private static void drawInfoBar(GuiCanvas g, Font font, Camera cam, MapView view, int level, double mx, double my,
			int w, int h) {
		int bx = (int) Math.floor(cam.screenToChunkX(mx) * 16);
		int bz = (int) Math.floor(cam.screenToChunkZ(my) * 16);
		boolean hidden = MapMessages.coordsHidden();
		String left;
		if (view.spaceDim().equals(DimKey.OVERWORLD) && view.shows(DimKey.NETHER)) {
			left = overlayInfoText(ViewManager.dimName(DimKey.OVERWORLD).getString(),
					ViewManager.dimName(DimKey.NETHER).getString(), bx, bz, level, hidden);
		} else {
			left = infoText(view.name().getString(), bx, bz, level, hidden);
		}
		String right = view.name().getString();
		int y = h - BAR_HEIGHT;
		// WP-70: fondo del tema con la linea del bordo in alto, nome della vista d'accento
		g.fill(0, y + 1, w, h, MapTheme.panelColor());
		g.fill(0, y, w, y + 1, MapTheme.border());
		g.drawString(font, left, 4, y + 2, TEXT, false);
		int rightX = w - font.width(right) - 4;
		if (rightX > 4 + font.width(left) + 8) { // il nome della vista c'è anche nella legenda
			g.drawString(font, right, rightX, y + 2, MapTheme.accent(), false);
		}
		if (!hidden && !MapTheme.palette().plain()) { // WP-155: anche lo zoom è un indizio
			drawScale(g, font, cam, 4 + font.width(left) + 12, rightX - 12, y);
		}
	}

	/**
	 * La scala nella barra (WP-153): un segmento graduato e la sua lunghezza in blocchi della vista, allineati a destra in
	 * {@code [from, to)}; niente se non ci stanno.
	 */
	private static void drawScale(GuiCanvas g, Font font, Camera cam, int from, int to, int y) {
		double pxPerBlock = cam.pixelsPerChunk() / 16;
		int blocks = ScaleBar.blocks(pxPerBlock, SCALE_MAX_WIDTH);
		int len = Math.max(2, (int) Math.round(blocks * pxPerBlock));
		String label = Component.translatable("teoe_map.map.scale", CoordText.group(blocks)).getString();
		int x1 = to;
		int x0 = x1 - len;
		int textX = x0 - 4 - font.width(label);
		if (textX < from) {
			return;
		}
		g.drawString(font, label, textX, y + 2, MapTheme.TEXT_DIM, false);
		g.fill(x0, y + 7, x1, y + 8, MapTheme.accent());
		g.fill(x0, y + 4, x0 + 1, y + 7, MapTheme.accent());
		g.fill(x1 - 1, y + 4, x1, y + 7, MapTheme.accent());
		g.fill((x0 + x1) / 2, y + 5, (x0 + x1) / 2 + 1, y + 7, MapTheme.accent());
	}

	/**
	 * Un gruppo di coordinate della barra informativa (WP-69): {@code name} e il blocco con il punto delle migliaia,
	 * "Nether: 1.234, -567" (WP-121: virgola e spazio, perché il punto separa già le migliaia); con {@code hidden}
	 * (<i>Nascondi coordinate</i>, WP-50) "Nether: ???, ???".
	 */
	static String coordsText(String name, int x, int z, boolean hidden) {
		return name + ": " + CoordText.of(x, hidden) + ", " + CoordText.of(z, hidden);
	}

	/**
	 * Il testo a sinistra della barra in una vista singola (WP-69): il blocco {@code (x, z)} sotto il cursore e il
	 * livello, "Nether: 1.234, -567   L1".
	 *
	 * @param name il nome della vista, già tradotto ({@code Overworld}, {@code Nether}, {@code End}, l'id di una
	 *             dimensione custom)
	 */
	static String infoText(String name, int x, int z, int level, boolean hidden) {
		return coordsText(name, x, z, hidden) + levelText(level, hidden);
	}

	/**
	 * Il testo a sinistra della barra nell'overlay (WP-69): il blocco Overworld {@code (x, z)} sotto il cursore, il blocco
	 * Nether corrispondente ({@code floorDiv(x, 8)}, {@code floorDiv(z, 8)}, {@link DimTransform}) e il livello,
	 * "Overworld: 1.234, -567   Nether: 154, -71   L1".
	 *
	 * @param owName     il nome dell'Overworld, già tradotto
	 * @param netherName il nome del Nether, già tradotto
	 */
	static String overlayInfoText(String owName, String netherName, int x, int z, int level, boolean hidden) {
		return coordsText(owName, x, z, hidden) + "   "
				+ coordsText(netherName, DimTransform.overworldToNether(x), DimTransform.overworldToNether(z), hidden)
				+ levelText(level, hidden);
	}

	/** Il livello in fondo al testo della barra, "   L1"; vuoto con <i>Nascondi coordinate</i> (WP-155). */
	private static String levelText(int level, boolean hidden) {
		return hidden ? "" : "   L" + level;
	}

	/**
	 * La riga di stato delle code di navigazione della vista (WP-20, {@link NavLayer#statusLine()}), piccola, sopra la
	 * barra informativa a sinistra; niente se le code della vista sono vuote.
	 */
	private static void drawNavStatus(GuiCanvas g, Font font, MapView view, int h) {
		for (MapLayer l : view.layers()) {
			if (l instanceof NavLayer nav && nav.isEnabled()) {
				String text = nav.statusLine();
				if (text != null) {
					int y = h - 2 * BAR_HEIGHT;
					int x1 = font.width(text) + 8;
					// WP-70: linguetta appoggiata alla barra, bordo a destra e in alto con l'angolo smussato
					g.fill(0, y + 1, x1 - 1, y + BAR_HEIGHT, MapTheme.panelColor());
					g.fill(0, y, x1 - 1, y + 1, MapTheme.border());
					g.fill(x1 - 1, y + 1, x1, y + BAR_HEIGHT, MapTheme.border());
					g.drawString(font, text, 4, y + 2, NAV_STATUS_TEXT, false);
				}
				return;
			}
		}
	}
}
