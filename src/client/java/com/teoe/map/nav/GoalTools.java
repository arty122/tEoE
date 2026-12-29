package com.teoe.map.nav;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.AreaContext;
import com.teoe.map.action.MapActions;
import com.teoe.map.action.MapMessages;
import com.teoe.map.action.PointContext;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.NavActions.AreaScanAction;
import com.teoe.map.nav.NavActions.Destination;
import com.teoe.map.nav.NavActions.FinishAction;
import com.teoe.map.nav.NavActions.FollowAction;
import com.teoe.map.nav.NavActions.GotoAction;
import com.teoe.map.nav.NavActions.Queued;
import com.teoe.map.nav.NavActions.SpiralAction;
import com.teoe.map.nav.NavActions.TrailScanAction;
import com.teoe.map.render.MapLayer;
import com.teoe.map.session.MapSession;
import com.teoe.map.view.Camera;
import com.teoe.map.view.GoalMode;
import com.teoe.map.view.GoalMode.Tool;
import com.teoe.map.view.MapController;
import com.teoe.map.view.MapInputController;
import com.teoe.map.view.MapPopup;
import com.teoe.map.view.MapView;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Il Goal Manager della mappa (WP-144) dal lato della navigazione: ogni strumento ({@link Tool}) esegue l'azione che c'è
 * già nel menu ({@link NavActions}: stessa coda, stesse conversioni, stessi messaggi), nel punto d'inserimento
 * dell'elenco ({@link GoalListPanel}); in più la cancellazione dei goal di un'area. Tiene l'elenco e l'ologramma
 * ({@link GoalHologram}) e dice a {@link NavLayer} quali goal evidenziare.
 * <p>
 * Le parti statiche sono Java puro e ricevono code, vista e dimensioni come parametri; quelle dell'istanza prendono lo
 * stato da {@link Navigation} e {@link MapController}. Solo render thread (= main thread).
 */
public final class GoalTools implements MapInputController.GoalHandler {
	static final String NO_SESSION = "teoe_map.goals.unavailable.session";
	static final String LOADING = "teoe_map.goals.unavailable.loading";
	static final String WRONG_VIEW = "teoe_map.goals.unavailable.view";
	static final String OVERLAY_ONLY = "teoe_map.goals.unavailable.overlay_only";

	private static final GoalTools INSTANCE = new GoalTools();

	private final GoalListPanel panel = new GoalListPanel(new GoalListPanel.Actions() {
		@Override
		public void cancel(NavQueue queue, NavTask task) {
			NavGoalActions.cancel(queue, task);
		}

		@Override
		public void show(NavTask task) {
			center(task);
		}
	}, System::nanoTime);
	private final GoalHologram hologram = new GoalHologram();
	/** L'azione del goal sotto il cursore sulla mappa in questo frame. */
	private @Nullable UUID mapTask;

	private GoalTools() {
	}

	public static GoalTools get() {
		return INSTANCE;
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@code MapController.init()}. */
	public static void init() {
		MapController.get().input().setGoalHandler(INSTANCE);
	}

	// ------------------------------------------------------------------ strumenti (Java puro)

	/** Le code mostrate da {@code view}, nell'ordine di {@link NavQueues#DIMS}: quelle del suo {@link NavLayer}. */
	static List<DimKey> dimsOf(MapView view) {
		for (MapLayer l : view.layers()) {
			if (l instanceof NavLayer nav) {
				return NavQueues.DIMS.stream().filter(nav.dims()::contains).toList();
			}
		}
		return List.of();
	}

	/**
	 * La chiave del motivo per cui {@code tool} non si può usare in {@code view}; {@code null} se si può. La regola è
	 * l'{@code isAvailable} dell'azione del menu; la cancellazione vuole una vista con almeno una coda.
	 *
	 * @param loaded le code sono caricate
	 */
	static @Nullable String unavailableKey(Tool tool, WorldId world, MapView view, boolean loaded) {
		if (!loaded) {
			return LOADING;
		}
		boolean ok;
		if (tool.isArea()) {
			AreaContext area = new AreaContext(world, view, new ChunkRect(0, 0, 0, 0));
			ok = switch (tool) {
				case SCAN_AREA -> AreaScanAction.isAvailable(area, true);
				case SCAN_TRAILS -> TrailScanAction.isAvailable(area, true);
				default -> !dimsOf(view).isEmpty();
			};
		} else {
			PointContext point = MapActions.pointContext(world, view, 0, 0);
			ok = switch (tool) {
				case FINISH -> FinishAction.isAvailable(point, true);
				case SPIRAL -> SpiralAction.isAvailable(point, true);
				case FOLLOW -> FollowAction.isAvailable(point, true);
				default -> GotoAction.isAvailable(point, true);
			};
		}
		return ok ? null : tool == Tool.SCAN_TRAILS ? OVERLAY_ONLY : WRONG_VIEW;
	}

	/**
	 * Un click con uno strumento a punto che accoda sulle code date (<i>Segui la trail</i> passa da
	 * {@link Navigation#startFollow}).
	 *
	 * @param at     il punto d'inserimento di ogni coda
	 * @param queued riceve l'azione messa in coda
	 * @return la destinazione, con l'eventuale rifiuto (allora non si accoda nulla)
	 */
	static Destination place(Tool tool, PointContext ctx, NavQueues queues, @Nullable DimKey playerDim,
			Function<DimKey, InsertPoint> at, int turns, int gapChunks, Consumer<Queued> queued) {
		return switch (tool) {
			case GOTO -> GotoAction.run(ctx, queues, playerDim, at, queued);
			case FINISH -> FinishAction.run(ctx, queues, playerDim, at, queued);
			case SPIRAL -> {
				Destination d = NavActions.destination(ctx, playerDim);
				if (d.ok()) {
					DimKey dim = Objects.requireNonNull(d.dim());
					queued.accept(SpiralAction.enqueue(queues, dim, SpiralAction.center(ctx, dim), turns, gapChunks,
							at.apply(dim)));
				}
				yield d;
			}
			default -> throw new IllegalArgumentException(tool.name());
		};
	}

	/**
	 * {@code true} se il goal {@code goal} (blocchi di {@code dim}) è dentro {@code shape} (chunk dello spazio di
	 * {@code view}): il chunk della vista su cui è disegnato, quindi nell'overlay i goal del Nether contano ×8.
	 */
	static boolean inside(MapView view, DimKey dim, BlockXZ goal, ChunkShape shape) {
		double[] v = NavLayer.viewPos(view, dim, goal);
		return v != null && shape.contains((int) Math.floor(v[0]), (int) Math.floor(v[1]));
	}

	/**
	 * Toglie dalle code mostrate da {@code view} i goal non ancora raggiunti dentro {@code shape}: una modifica per coda.
	 */
	static NavQueue.Removed delete(NavQueues queues, MapView view, ChunkShape shape) {
		NavQueue.Removed out = NavQueue.Removed.NONE;
		for (DimKey dim : dimsOf(view)) {
			out = out.plus(queues.get(dim).removeGoals(goal -> inside(view, dim, goal, shape)));
		}
		return out;
	}

	/**
	 * L'area della cancellazione che si sta selezionando: il rettangolo, o il poligono con i vertici messi e l'angolo
	 * sotto il cursore; {@code null} se non ce n'è ancora una.
	 */
	static @Nullable ChunkShape draftShape(@Nullable ChunkRect rect, MapInputController.@Nullable PolygonDraft draft) {
		if (rect != null) {
			return ChunkShape.rect(rect);
		}
		if (draft == null) {
			return null;
		}
		int n = draft.xs().length;
		int size = draft.closable() || n == ChunkShape.MAX_VERTICES ? n : n + 1;
		int[] xs = Arrays.copyOf(draft.xs(), size);
		int[] zs = Arrays.copyOf(draft.zs(), size);
		if (size > n) {
			xs[n] = draft.cursorX();
			zs[n] = draft.cursorZ();
		}
		try {
			return ChunkShape.polygon(xs, zs);
		} catch (IllegalArgumentException e) {
			return null; // meno di tre vertici, o tutti in fila
		}
	}

	// ------------------------------------------------------------------ input

	@Override
	public int spiralTurns() {
		return TeoeMapConfig.get().navSpiralTurns;
	}

	@Override
	public @Nullable String unavailableKey(Tool tool) {
		MapView view = MapController.get().currentView();
		MapSession session = MapSession.current().orElse(null);
		NavQueueStore store = Navigation.current();
		if (view == null || session == null || store == null) {
			return NO_SESSION;
		}
		return unavailableKey(tool, session.worldId(), view, store.isLoaded());
	}

	@Override
	public void onPoint(Tool tool, double chunkX, double chunkZ, int turns) {
		MapView view = MapController.get().currentView();
		MapSession session = MapSession.current().orElse(null);
		NavQueues queues = Navigation.queues();
		String unavailable = unavailableKey(tool);
		if (unavailable != null || view == null || session == null || queues == null) {
			reject(unavailable);
			return;
		}
		guarded(tool, () -> {
			PointContext ctx = MapActions.pointContext(session.worldId(), view, chunkX, chunkZ);
			if (tool == Tool.FOLLOW) {
				Navigation.startFollow(ctx);
				return;
			}
			DimKey playerDim = NavActions.playerDim();
			Destination d = place(tool, ctx, queues, playerDim, panel::point, turns, TeoeMapConfig.get().navSpiralGap,
					q -> queued(q, panel.point(q.queue().dim())));
			if (!d.ok()) {
				NavActions.reject(d, playerDim);
			}
		});
	}

	@Override
	public void onArea(Tool tool, ChunkShape shape) {
		MapView view = MapController.get().currentView();
		MapSession session = MapSession.current().orElse(null);
		NavQueues queues = Navigation.queues();
		String unavailable = unavailableKey(tool);
		if (unavailable != null || view == null || session == null || queues == null) {
			reject(unavailable);
			return;
		}
		guarded(tool, () -> {
			AreaContext ctx = new AreaContext(session.worldId(), view, shape);
			switch (tool) {
				case SCAN_AREA -> {
					DimKey dim = Objects.requireNonNull(AreaScanAction.queueDim(view));
					InsertPoint at = panel.point(dim);
					queued(AreaScanAction.run(ctx, queues, dim, at), at);
				}
				case SCAN_TRAILS -> {
					InsertPoint at = panel.point(DimKey.OVERWORLD); // letto adesso, usato quando il percorso è pronto
					TrailScanAction.run(ctx, at, q -> queued(q, at));
				}
				default -> {
					NavQueue.Removed r = delete(queues, view, shape);
					MapMessages.info(r.goals() == 0 ? Component.translatable("teoe_map.goals.deleted.none")
							: Component.translatable("teoe_map.goals.deleted", r.goals(), r.tasks()));
				}
			}
		});
	}

	/** Un'azione messa in coda in {@code at}: la conferma di sempre, e il punto d'inserimento avanza. */
	private void queued(Queued q, InsertPoint at) {
		NavActions.confirm(q);
		panel.inserted(q.queue().dim(), at, q.task());
	}

	private static void reject(@Nullable String key) {
		MapMessages.error(Component.translatable(key == null ? NO_SESSION : key));
	}

	private static void guarded(Tool tool, Runnable action) {
		try {
			action.run();
		} catch (RuntimeException | LinkageError e) { // come MapActions.execute: niente crash
			TeoeMapClient.LOGGER.error("Errore nello strumento {} del Goal Manager", tool, e);
			MapMessages.error(MapMessages.withDetail(Component.translatable("teoe_map.action.error"),
					Component.translatable(tool.translationKey())));
		}
	}

	/** La camera sul goal corrente dell'azione (doppio click nell'elenco). */
	private static void center(NavTask task) {
		MapController c = MapController.get();
		MapView view = c.currentView();
		BlockXZ goal = task.currentGoal();
		double[] v = view == null || goal == null ? null : NavLayer.viewPos(view, task.dim(), goal);
		if (v != null) {
			c.centerOn(v[0], v[1]);
		}
	}

	@Override
	public void onExit() {
		panel.clear();
		mapTask = null;
	}

	@Override
	public boolean listContains(double x, double y) {
		return panel.contains(x, y);
	}

	@Override
	public void listPress(double x, double y) {
		panel.press(x, y);
	}

	@Override
	public void listRelease(double x, double y) {
		panel.release(x, y);
	}

	@Override
	public boolean cancelListDrag() {
		return panel.cancelDrag();
	}

	@Override
	public void listScroll(double amount) {
		panel.scroll(amount);
	}

	@Override
	public boolean listDelete(double x, double y) {
		return panel.delete(x, y);
	}

	// ------------------------------------------------------------------ frame

	private static MapInputController input() {
		return MapController.get().input();
	}

	/** A ogni frame con la modalità accesa, prima dei layer: prepara l'elenco per la vista {@code view}. */
	public void update(MapView view, int w, int h, int bottomReserved, double mx, double my) {
		mapTask = null;
		NavQueueStore store = Navigation.current();
		panel.update(store == null || !store.isLoaded() ? null : store.queues(), dimsOf(view),
				TeoeMapConfig.get().minimapPosition.right(), w, h, bottomReserved, mx, my);
	}

	/** Da {@link NavLayer}: l'azione del goal sotto il cursore in questo frame. */
	void hoverGoal(NavTask task) {
		mapTask = task.id();
	}

	/**
	 * I goal da evidenziare sulla mappa in questo frame: quelli dell'azione della riga sotto il cursore o trascinata, o
	 * quelli che l'area in corso toglierebbe; {@code null} se nessuno. Si chiama solo sui goal disegnati.
	 */
	@Nullable Predicate<NavLayer.Marker> highlight(MapView view) {
		GoalMode mode = input().goalMode();
		if (!mode.active()) {
			return null;
		}
		if (mode.tool() == Tool.DELETE) {
			ChunkShape shape = draftShape(input().selectionChunkRect(), input().polygonDraft());
			if (shape != null) {
				return m -> inside(view, m.queue(), m.ref().pos(), shape);
			}
		}
		UUID task = panel.activeTask(input().mouseX(), input().mouseY());
		return task == null ? null : m -> m.ref().task().id().equals(task);
	}

	private @Nullable GoalHologram.Preview preview(MapView view) {
		double[] p = input().goalPoint();
		Tool tool = input().goalMode().tool();
		MapSession session = MapSession.current().orElse(null);
		NavQueues queues = Navigation.queues();
		MapPopup popup = MapController.get().popup();
		if (p == null || tool == null || session == null || queues == null || popup != null && popup.isOpen()
				|| unavailableKey(tool) != null) {
			return null;
		}
		return hologram.compute(tool, MapActions.pointContext(session.worldId(), view, p[0], p[1]), queues,
				NavActions.playerDim(), panel::point, Navigation.followLogLoaded());
	}

	/** L'ologramma sotto il cursore, sopra i layer. */
	public void renderHologram(GuiCanvas g, MapView view, Camera cam) {
		GoalHologram.Preview p = preview(view);
		if (p == null) {
			return;
		}
		double[] player = null;
		BlockXZ pos = NavActions.playerPos();
		if (p.before() == null && pos != null && p.dim().equals(NavActions.playerDim())) {
			double[] v = NavLayer.viewPos(view, p.dim(), pos);
			player = v == null ? null : new double[] {cam.chunkToScreenX(v[0]), cam.chunkToScreenZ(v[1])};
		}
		hologram.render(g, p, view, cam, player, input().goalMode().turns(), TeoeMapConfig.get().navSpiralGap);
	}

	/**
	 * L'elenco e, con lo strumento spirale, giri e goal vicino al cursore, sopra le barre.
	 *
	 * @param tooltips {@code false} con un popup aperto o una selezione in corso
	 */
	public void renderPanels(GuiCanvas g, Font font, MapView view, boolean tooltips, double mx, double my, int w,
			int h) {
		String reason = unavailableKey(Tool.GOTO);
		if (NO_SESSION.equals(reason) || LOADING.equals(reason)) {
			GoalListPanel.renderReason(g, font, Component.translatable(reason).getString(),
					TeoeMapConfig.get().minimapPosition.right(), w);
			return;
		}
		if (tooltips && input().goalMode().tool() == Tool.SPIRAL && preview(view) != null) {
			GoalHologram.renderLabel(g, font, input().goalMode().turns(), mx, my, w, h);
		}
		panel.render(g, font, NavActions.playerDim(), mapTask, tooltips, MapMessages.coordsHidden(), mx, my, w, h);
	}
}
