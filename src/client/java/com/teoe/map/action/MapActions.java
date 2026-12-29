package com.teoe.map.action;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.WorldId;
import com.teoe.map.pin.Pin;
import com.teoe.map.pin.PinLayer;
import com.teoe.map.render.MapLayer;
import com.teoe.map.select.AreaSelection;
import com.teoe.map.session.MapSession;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapController;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * Il collegamento tra le azioni e la mappa (SPEC §8): il registro globale delle azioni, tutte interne dal WP-49 (le
 * registrano {@link DefaultActions} qui e {@code nav.NavActions} da {@code TeoeMapClient}), il menu contestuale per il
 * click destro e per l'area selezionata e l'esecuzione protetta delle azioni (i messaggi in {@link MapMessages},
 * WP-50).
 * <p>
 * Col Goal Manager acceso i due menu hanno solo le azioni sulle code ({@link MapAction#navigation()}, WP-148).
 * <p>
 * Il {@link PointContext} si costruisce senza IO: chunk sotto il cursore dalla camera, blocco al suo centro, stato dai
 * soli tile dello store in RAM ({@link MapController#cachedStateAt}; dal WP-69 niente più lo snapshot letto dalla barra
 * informativa, quindi {@link com.teoe.map.core.CellState#EMPTY} per un tile solo su disco; nessuna azione della mod
 * legge {@link PointContext#state()}), checkpoint dai layer della vista che implementano {@link MarkerHitTester} e
 * pin dal {@link PinLayer} (WP-79), dall'alto: vince il primo layer che ha qualcosa sotto il cursore.
 */
public final class MapActions {
	private static final ActionRegistry REGISTRY = new ActionRegistry();
	private static final ContextMenu MENU = new ContextMenu();
	private static UnaryOperator<Component> headerDecorator = UnaryOperator.identity();

	private MapActions() {
	}

	/** Il registro delle azioni della mod. */
	public static ActionRegistry registry() {
		return REGISTRY;
	}

	/** Il menu contestuale (per il WP10: la selezione resta visibile finché è aperto). */
	public static ContextMenu menu() {
		return MENU;
	}

	/** Chi completa l'intestazione dei menu (WP-147: il Goal Manager, col nome dell'altro giocatore scelto). */
	public static void setHeaderDecorator(UnaryOperator<Component> decorator) {
		headerDecorator = Objects.requireNonNull(decorator);
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@link MapController#init()}. */
	public static void init() {
		DefaultActions.register(REGISTRY);
		MapController controller = MapController.get();
		controller.setPopup(MENU);
		controller.input().setRightClickHandler(MapActions::onRightClick);
		controller.input().setAreaSelectionHandler(MapActions::onAreaSelected);
	}

	/**
	 * Il {@link PointContext} del punto della mappa aperta sotto il cursore (pixel della GUI), senza IO: lo stesso del
	 * menu contestuale, usato anche dal click della rotellina (WP-31).
	 *
	 * @return {@code null} senza vista o senza sessione
	 */
	public static @Nullable PointContext pointContextAt(double x, double y) {
		MapController controller = MapController.get();
		MapView view = controller.currentView();
		MapSession session = MapSession.current().orElse(null);
		if (view == null || session == null) {
			return null;
		}
		Camera cam = controller.camera();
		double chunkX = cam.screenToChunkX(x);
		double chunkZ = cam.screenToChunkZ(y);
		int cx = (int) Math.floor(chunkX);
		int cz = (int) Math.floor(chunkZ);
		Marker marker = markerAt(view, cam, x, y);
		return new PointContext(session.worldId(), view.spaceDim(), view.dataDims(), chunkCenter(cx), chunkCenter(cz),
				controller.cachedStateAt(view.spaceDim(), cx, cz), marker.checkpoint(), marker.pin(),
				cursorBlock(chunkX), cursorBlock(chunkZ));
	}

	/**
	 * Il {@link PointContext} del punto {@code (chunkX, chunkZ)} dello spazio di {@code view}, con le stesse coordinate di
	 * {@link #pointContextAt} ma senza stato del chunk né marker (WP-144: gli strumenti del Goal Manager). Java puro.
	 */
	public static PointContext pointContext(WorldId world, MapView view, double chunkX, double chunkZ) {
		return new PointContext(world, view.spaceDim(), view.dataDims(), chunkCenter((int) Math.floor(chunkX)),
				chunkCenter((int) Math.floor(chunkZ)), CellState.EMPTY, null, null, cursorBlock(chunkX),
				cursorBlock(chunkZ));
	}

	/** Il blocco sotto il cursore dalla sua posizione in chunk: {@code floor(chunk * 16)}, la formula della barra (WP-69). */
	static int cursorBlock(double chunk) {
		return (int) Math.floor(chunk * 16);
	}

	/** Col Goal Manager acceso i menu hanno solo le azioni sulle code (WP-148). */
	private static boolean navigationOnly() {
		return MapController.get().input().goalMode().active();
	}

	private static void onRightClick(double x, double y) {
		PointContext ctx = pointContextAt(x, y);
		if (ctx == null) {
			return;
		}
		AreaSelection.clear(); // il menu di un punto sostituisce quello dell'area
		Component header = Component.literal(pointHeader(ctx.blockX(), ctx.blockZ(), MapMessages.coordsHidden()));
		MENU.open(headerDecorator.apply(header), entries(REGISTRY.available(ctx, navigationOnly()), ctx), x, y);
	}

	private static void onAreaSelected(ChunkShape shape) {
		MapController controller = MapController.get();
		MapView view = controller.currentView();
		MapSession session = MapSession.current().orElse(null);
		if (view == null || session == null) {
			return;
		}
		AreaContext ctx = new AreaContext(session.worldId(), view, shape);
		AreaSelection.hold(view, shape); // visibile finché il menu è aperto
		MENU.open(headerDecorator.apply(areaHeader(shape)), entries(REGISTRY.available(ctx, navigationOnly()), ctx),
				controller.input().mouseX(), controller.input().mouseY());
	}

	/**
	 * L'intestazione del menu dell'area: "Area 120 × 80 chunk" per il rettangolo, i chunk dentro per il poligono
	 * (WP-84, "1234 chunk").
	 */
	static Component areaHeader(ChunkShape shape) {
		if (!shape.isRect()) {
			return AreaSelection.countLabel(shape);
		}
		return Component.translatable("teoe_map.menu.area", shape.bounds().width(), shape.bounds().height());
	}

	/** L'intestazione del menu del punto, "X 123  Z -456"; con <i>Nascondi coordinate</i> "X ???  Z ???" (WP-50). */
	static String pointHeader(int blockX, int blockZ, boolean hidden) {
		return "X " + CoordText.of(blockX, hidden) + "  Z " + CoordText.of(blockZ, hidden);
	}

	/** X o Z del blocco al centro del chunk {@code c}. */
	static int chunkCenter(int c) {
		return c * 16 + 8;
	}

	/** Le voci del menu per le azioni disponibili; con zero azioni una voce disabilitata "Nessuna azione". */
	static <C extends ActionContext> List<ContextMenu.Entry> entries(List<MapAction<C>> actions, C ctx) {
		List<ContextMenu.Entry> out = new ArrayList<>(actions.size());
		for (MapAction<C> a : actions) {
			Component label;
			try {
				label = a.label(ctx);
			} catch (RuntimeException e) {
				TeoeMapClient.LOGGER.error("label dell'azione {} ha lanciato un'eccezione", a.id(), e);
				continue;
			}
			out.add(new ContextMenu.Entry(label, () -> execute(a, ctx)));
		}
		if (out.isEmpty()) {
			out.add(new ContextMenu.Entry(Component.translatable("teoe_map.menu.no_actions"), null));
		}
		return out;
	}

	/** Esegue l'azione; un'eccezione viene loggata e mostrata in chat, senza crash. */
	static <C extends ActionContext> boolean execute(MapAction<C> action, C ctx) {
		try {
			action.execute(ctx);
			return true;
		} catch (RuntimeException | LinkageError e) {
			TeoeMapClient.LOGGER.error("Errore nell'azione {}", action.id(), e);
			MapMessages.error(MapMessages.withDetail(Component.translatable("teoe_map.action.error"),
					Component.literal(action.id())));
			return false;
		}
	}

	/** Il marker sotto il cursore: un checkpoint (o goal) oppure un pin, al più uno dei due. */
	private record Marker(@Nullable Checkpoint checkpoint, @Nullable Pin pin) {
		static final Marker NONE = new Marker(null, null);
	}

	/** Il primo layer dall'alto che ha un marker sotto il cursore (goal, checkpoint, poi pin: l'ordine delle viste). */
	private static Marker markerAt(MapView view, Camera cam, double x, double y) {
		List<MapLayer> layers = view.layers();
		for (int i = layers.size() - 1; i >= 0; i--) {
			MapLayer layer = layers.get(i);
			try {
				if (layer instanceof MarkerHitTester tester && layer.isEnabled()) {
					Checkpoint hit = tester.hitTest(view, cam, x, y);
					if (hit != null) {
						return new Marker(hit, null);
					}
				} else if (layer instanceof PinLayer pins && layer.isEnabled()) {
					Pin hit = pins.hitTest(view, cam, x, y);
					if (hit != null) {
						return new Marker(null, hit);
					}
				}
			} catch (RuntimeException e) {
				TeoeMapClient.LOGGER.error("Hit-test del layer {} fallito", layer.id(), e);
			}
		}
		return Marker.NONE;
	}
}
