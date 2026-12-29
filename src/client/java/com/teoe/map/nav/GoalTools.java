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
import com.teoe.map.core.DimTransform;
import com.teoe.map.core.WorldId;
import com.teoe.map.link.GoalMessage;
import com.teoe.map.link.LinkClient;
import com.teoe.map.link.LinkProtocol;
import com.teoe.map.link.OtherPlayers;
import com.teoe.map.link.QueueShare;
import com.teoe.map.nav.NavActions.AreaScanAction;
import com.teoe.map.nav.NavActions.Destination;
import com.teoe.map.nav.NavActions.FinishAction;
import com.teoe.map.nav.NavActions.FollowAction;
import com.teoe.map.nav.NavActions.GotoAction;
import com.teoe.map.nav.NavActions.Queued;
import com.teoe.map.nav.NavActions.SpiralAction;
import com.teoe.map.nav.NavActions.TrailScanAction;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.session.LinkBinding;
import com.teoe.map.session.MapSession;
import com.teoe.map.view.Camera;
import com.teoe.map.view.GoalMode;
import com.teoe.map.view.GoalMode.Tool;
import com.teoe.map.view.MapController;
import com.teoe.map.view.MapInputController;
import com.teoe.map.view.MapPopup;
import com.teoe.map.view.MapView;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Il Goal Manager della mappa (WP-144) dal lato della navigazione: ogni strumento ({@link Tool}) esegue l'azione che c'è
 * già nel menu ({@link NavActions}: stessa coda, stesse conversioni, stessi messaggi), nel punto d'inserimento
 * dell'elenco ({@link GoalListPanel}); in più la cancellazione dei goal di un'area. Tiene l'elenco e l'ologramma
 * ({@link GoalHologram}) e dice a {@link NavLayer} quali goal evidenziare.
 * <p>
 * <b>Un altro giocatore scelto</b> ({@link GoalPlayers}, WP-146): si vedono le sue code, e ogni gesto gli manda un comando
 * invece di toccare le proprie. Su quali code si agisce lo dice solo {@link #target()} (WP-147), anche per il menu e la
 * rotellina.
 * <p>
 * Le parti statiche sono Java puro e ricevono code, vista e dimensioni come parametri; quelle dell'istanza prendono lo
 * stato da {@link Navigation} e {@link MapController}. Solo render thread (= main thread).
 */
public final class GoalTools implements MapInputController.GoalHandler {
	static final String NO_SESSION = "teoe_map.goals.unavailable.session";
	static final String LOADING = "teoe_map.goals.unavailable.loading";
	static final String WRONG_VIEW = "teoe_map.goals.unavailable.view";
	static final String OVERLAY_ONLY = "teoe_map.goals.unavailable.overlay_only";
	static final String OTHER_QUEUES = "teoe_map.goals.unavailable.other_queues";

	/** Il gioco intorno a un comando per un altro giocatore (WP-146): nei test è finto. */
	interface Game {
		@Nullable MapView view();

		@Nullable WorldId world();

		@Nullable NavQueueStore store();

		TeoeMapConfig config();

		/** {@link MapController#showPoint}: la camera su {@code p}; {@code false} se nessuna vista lo mostra (WP-148). */
		boolean show(GoalPlayers.Position p);

		/** {@link MapMessages#info}. */
		void info(Component text);

		/** {@link LinkBinding#sendCommand}. */
		void send(long player, GoalMessage.Order order, Consumer<LinkClient.Answer> outcome);
	}

	private static final GoalTools INSTANCE = new GoalTools(new Game() {
		@Override
		public @Nullable MapView view() {
			return MapController.get().currentView();
		}

		@Override
		public @Nullable WorldId world() {
			return MapSession.current().map(MapSession::worldId).orElse(null);
		}

		@Override
		public @Nullable NavQueueStore store() {
			return Navigation.current();
		}

		@Override
		public TeoeMapConfig config() {
			return TeoeMapConfig.get();
		}

		@Override
		public boolean show(GoalPlayers.Position p) {
			return MapController.get().showPoint(p.dim(), p.x(), p.z());
		}

		@Override
		public void info(Component text) {
			MapMessages.info(text);
		}

		@Override
		public void send(long player, GoalMessage.Order order, Consumer<LinkClient.Answer> outcome) {
			LinkBinding.sendCommand(player, order, outcome);
		}
	});

	private final Game game;

	final GoalListPanel panel = new GoalListPanel(this::target, GoalTools::center, System::nanoTime);
	final GoalPlayers players = new GoalPlayers();
	final GoalPlayersPanel playersPanel = new GoalPlayersPanel(players, this::choose);
	final GoalPauseButton pauseButton = new GoalPauseButton(this::target);
	private final GoalTarget own;
	/** L'altro giocatore scelto; {@code null} finché {@link #target()} non serve. */
	private GoalTarget.@Nullable Other otherTarget;
	private final NavActivity ownActivity = new NavActivity();
	/** La y dell'elenco delle azioni in questo frame. */
	private int listTop;
	private final GoalHologram hologram = new GoalHologram();
	/** L'azione del goal sotto il cursore sulla mappa in questo frame. */
	private @Nullable UUID mapTask;

	GoalTools(Game game) {
		this.game = game;
		this.own = new GoalTarget.Own(() -> {
			NavQueueStore store = game.store(); // anche prima del caricamento: quello che si accoda si unisce al file
			return store == null ? null : store.queues();
		}, NavActions::playerDim, Navigation::togglePause, new GoalTarget.Feedback() {
			/** La conferma di sempre, e il punto d'inserimento avanza. */
			@Override
			public void queued(Queued q, InsertPoint at) {
				NavActions.confirm(q);
				panel.inserted(q.queue().dim(), at, q.task());
			}

			@Override
			public void rejected(Destination d, @Nullable DimKey playerDim) {
				NavActions.reject(d, playerDim);
			}

			@Override
			public void noNavigation() {
				reject(null);
			}

			@Override
			public void done(Component text) {
				MapMessages.info(text);
			}
		});
	}

	/** Le code su cui agisce un gesto fatto adesso, sulla mappa, nel menu o nel Goal Manager (WP-147). */
	GoalTarget target() {
		GoalPlayers.Other o = players.chosen();
		if (o == null) {
			otherTarget = null;
			return own;
		}
		if (otherTarget == null || otherTarget.id() != o.id()) {
			otherTarget = new GoalTarget.Other(o, game::send, (to, dim, at, task) -> {
				if (to == otherTarget) { // è ancora lui quello scelto
					panel.commanded(dim, at, task);
				}
			}, () -> game.config().navRowGap, System::nanoTime);
		}
		otherTarget.update(o);
		return otherTarget;
	}

	/** In cima al menu contestuale, il nome dell'altro giocatore scelto (WP-147): le voci di navigazione sono per lui. */
	private Component menuHeader(Component header) {
		GoalPlayers.Other o = players.chosen();
		return o == null ? header : Component.translatable("teoe_map.goals.other.status",
				Component.literal(o.name()).withStyle(s -> s.withColor(MapTheme.OTHER_PLAYER & 0xFFFFFF)), header);
	}

	public static GoalTools get() {
		return INSTANCE;
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@code MapController.init()}. */
	public static void init() {
		MapController.get().input().setGoalHandler(INSTANCE);
		MapActions.setHeaderDecorator(INSTANCE::menuHeader);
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
	 * Come l'altro {@code unavailableKey}, per il giocatore {@code other} (WP-146): senza le sue code non si sa dove
	 * finirebbe l'azione.
	 */
	static @Nullable String unavailableKey(Tool tool, WorldId world, MapView view, GoalPlayers.Other other) {
		return other.queues() == null ? OTHER_QUEUES : unavailableKey(tool, world, view, true);
	}

	/** La vista {@code view} per un comando; {@code null} per una custom, dove nessuno strumento è disponibile. */
	static GoalMessage.@Nullable Space spaceOf(MapView view) {
		return view.isOverlay() ? GoalMessage.Space.OVERLAY : GoalMessage.Space.of(view.spaceDim());
	}

	/** Il comando di uno strumento a punto (WP-146), con le coordinate della vista. */
	static GoalMessage.Action pointAction(Tool tool, PointContext ctx, int turns, int gapChunks) {
		int x = ctx.blockX();
		int z = ctx.blockZ();
		return switch (tool) {
			case GOTO -> new GoalMessage.GoTo(x, z);
			case FINISH -> new GoalMessage.Finish(x, z);
			case SPIRAL -> new GoalMessage.Spiral(x, z, turns, gapChunks);
			case FOLLOW -> new GoalMessage.Follow(x, z);
			default -> throw new IllegalArgumentException(tool.name());
		};
	}

	static GoalMessage.Place placeOf(InsertPoint at) {
		return switch (at.kind()) {
			case START -> GoalMessage.Place.START;
			case END -> GoalMessage.Place.END;
			case AFTER -> GoalMessage.Place.after(at.after());
		};
	}

	/** Il messaggio per l'esito {@code o} di un comando a {@code name} (WP-146). */
	static Component outcomeText(String name, GoalMessage.Outcome o) {
		if (o.result() != GoalMessage.Result.ADDED) {
			return Component.translatable("teoe_map.goals.remote." + o.result().name().toLowerCase(Locale.ROOT), name);
		}
		Component when = Component.translatable(switch (o.when()) {
			case NOW -> "teoe_map.nav.queued.now";
			case ON_ENTER -> "teoe_map.goals.remote.on_enter";
			case PAUSED -> "teoe_map.goals.remote.paused";
			case null -> "teoe_map.goals.players.unknown";
		});
		Component text = Component.translatable("teoe_map.goals.remote.added", name,
				o.queue() == null ? "?" : Navigation.queueName(o.queue()), o.position(), when);
		return o.followerStopped() ? Component.translatable("teoe_map.goals.remote.follower", text) : text;
	}

	/** La conferma di una modifica alle code di {@code name} (WP-147): {@code text}, col nome. */
	static Component doneText(String name, Component text, GoalMessage.Outcome o) {
		Component out = Component.translatable("teoe_map.goals.other.status", name, text);
		return o.followerStopped() ? Component.translatable("teoe_map.goals.remote.follower", out) : out;
	}

	/** {@code true} se l'esito di un'azione da accodare va in chat in rosso, {@code false} nell'action bar. */
	static boolean isRefusal(GoalMessage.Result r) {
		return r != GoalMessage.Result.ADDED && r != GoalMessage.Result.PLANNING;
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
		GoalMessage.Space space = spaceOf(view);
		return space != null && dimsOf(space).contains(dim) && inside(space, dim, goal, shape);
	}

	/** Lo stesso senza la vista (WP-147): chi esegue il comando di un'altra istanza sa solo quale era. */
	private static boolean inside(GoalMessage.Space view, DimKey dim, BlockXZ goal, ChunkShape shape) {
		int scale = view == GoalMessage.Space.OVERLAY && dim.isNether() ? DimTransform.SCALE : 1;
		return shape.contains((int) Math.floorDiv((long) goal.x() * scale, 16L),
				(int) Math.floorDiv((long) goal.z() * scale, 16L));
	}

	private static List<DimKey> dimsOf(GoalMessage.Space view) {
		return view == GoalMessage.Space.OVERLAY ? List.of(DimKey.OVERWORLD, DimKey.NETHER) : List.of(view.dim());
	}

	/**
	 * Toglie dalle code mostrate da {@code view} i goal non ancora raggiunti dentro {@code shape}: una modifica per coda.
	 */
	static NavQueue.Removed delete(NavQueues queues, MapView view, ChunkShape shape) {
		GoalMessage.Space space = spaceOf(view);
		return space == null ? NavQueue.Removed.NONE : delete(queues, space, shape);
	}

	/** Lo stesso dalla vista di un'altra istanza (WP-147). */
	static NavQueue.Removed delete(NavQueues queues, GoalMessage.Space view, ChunkShape shape) {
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
		MapView view = game.view();
		WorldId world = game.world();
		NavQueueStore store = game.store();
		if (view == null || world == null || store == null) {
			return NO_SESSION;
		}
		GoalPlayers.Other other = players.chosen();
		if (other != null) {
			return unavailableKey(tool, world, view, other);
		}
		return unavailableKey(tool, world, view, store.isLoaded());
	}

	@Override
	public void onPoint(Tool tool, double chunkX, double chunkZ, int turns) {
		with(tool, (view, world) -> target().point(tool, MapActions.pointContext(world, view, chunkX, chunkZ), turns,
				game.config().navSpiralGap, panel::commandPoint));
	}

	@Override
	public void onArea(Tool tool, ChunkShape shape) {
		with(tool, (view, world) -> target().area(tool, new AreaContext(world, view, shape), panel::commandPoint));
	}

	/** Esegue lo strumento se è disponibile, altrimenti il motivo in chat. */
	private void with(Tool tool, BiConsumer<MapView, WorldId> action) {
		MapView view = game.view();
		WorldId world = game.world();
		String unavailable = unavailableKey(tool);
		if (unavailable != null || view == null || world == null) {
			reject(unavailable);
		} else {
			guarded(tool, () -> action.accept(view, world));
		}
	}

	/** Il giocatore scelto al posto di <i>Tu</i> (WP-146); {@code null} con la modalità spenta. */
	GoalPlayers.@Nullable Other other() {
		return players.chosen();
	}

	/**
	 * Un click su una riga della lista dei giocatori: lo sceglie, se non lo è già, e porta la camera su di lui (WP-148).
	 * Senza la sua posizione, o in una dimensione che la mappa non mostra, la camera resta ferma.
	 */
	private void choose(GoalPlayers.Row row) {
		if (players.choose(row)) {
			targetChanged(false);
		}
		GoalPlayers.Position p = players.position(row);
		if (p == null) {
			game.info(Component.translatable("teoe_map.goals.players.no_position", row.name()));
		} else if (!game.show(p)) {
			game.info(Component.translatable("teoe_map.goals.players.not_shown", row.name()));
		}
	}

	/** Subito, senza aspettare il frame: nessun gesto cominciato su una coda deve finire su un'altra. */
	private void targetChanged(boolean clearTool) {
		otherTarget = null;
		panel.clear();
		mapTask = null;
		input().goalTargetChanged(clearTool);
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
		players.clear();
		playersPanel.clear();
		pauseButton.clear();
		panel.clear();
		mapTask = null;
	}

	@Override
	public boolean listContains(double x, double y) {
		return playersPanel.contains(x, y) || pauseButton.contains(x, y) || panel.contains(x, y);
	}

	@Override
	public void listPress(double x, double y) {
		if (playersPanel.contains(x, y)) {
			playersPanel.press(x, y);
		} else if (pauseButton.contains(x, y)) {
			pauseButton.press();
		} else {
			panel.press(x, y);
		}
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
		if (playersPanel.contains(input().mouseX(), input().mouseY())) {
			playersPanel.scroll(amount);
		} else {
			panel.scroll(amount);
		}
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
		NavQueues own = store == null || !store.isLoaded() ? null : store.queues();
		updatePlayers(you(own), LinkBinding.otherMembers(), LinkBinding.otherPlayers(), LinkBinding.otherQueues());
		boolean onLeft = TeoeMapConfig.get().minimapPosition.right();
		GoalPlayers.Other other = players.chosen();
		NavQueues queues = other == null ? own : other.queues();
		listTop = pauseButton.update(queues, onLeft, w, playersPanel.update(onLeft, w, h, bottomReserved));
		panel.update(queues, other == null ? 0 : other.omitted(), dimsOf(view), onLeft, w, h,
				listTop, bottomReserved, mx, my);
	}

	/** La lista dei giocatori; se quello scelto è uscito tornano le proprie code, e la camera resta dov'è (WP-148). */
	void updatePlayers(GoalPlayers.Row you, List<LinkProtocol.Member> members, List<OtherPlayers.Player> positions,
			Map<Long, QueueShare.Queues> queues) {
		String left = players.update(you, members, positions, queues);
		if (left != null) {
			targetChanged(true);
			game.info(Component.translatable("teoe_map.goals.other.left", left));
		}
	}

	/** La riga <i>Tu</i> della lista dei giocatori. */
	private GoalPlayers.Row you(@Nullable NavQueues own) {
		DimKey dim = NavActions.playerDim();
		LocalPlayer player = Minecraft.getInstance().player;
		boolean known = dim != null && player != null;
		return GoalPlayers.Row.of(null, Component.translatable("teoe_map.goals.players.you").getString(),
				known && own != null ? ownActivity.of(own, dim, player.getX(), player.getZ(), Double.NaN) : null,
				known ? new GoalPlayers.Position(dim, player.getX(), player.getZ()) : null);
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
		GoalPlayers.Other other = players.chosen();
		NavQueues queues = other == null ? Navigation.queues() : other.queues();
		MapPopup popup = MapController.get().popup();
		if (p == null || tool == null || session == null || queues == null || popup != null && popup.isOpen()
				|| unavailableKey(tool) != null) {
			return null;
		}
		return hologram.compute(tool, MapActions.pointContext(session.worldId(), view, p[0], p[1]), queues,
				other == null ? NavActions.playerDim() : other.dim(), panel::point,
				other != null || Navigation.followLogLoaded());
	}

	/** L'ologramma sotto il cursore, sopra i layer. */
	public void renderHologram(GuiCanvas g, MapView view, Camera cam) {
		GoalHologram.Preview p = preview(view);
		if (p == null) {
			return;
		}
		double[] player = null;
		GoalPlayers.Other other = players.chosen();
		GoalPlayers.Position pos = other == null ? you(null).position() : other.position();
		if (p.before() == null && pos != null && p.dim().equals(pos.dim())) {
			double[] v = view.toViewSpace(pos.dim(), Math.floor(pos.x()) / 16, Math.floor(pos.z()) / 16);
			player = v == null ? null : new double[] {cam.chunkToScreenX(v[0]), cam.chunkToScreenZ(v[1])};
		}
		hologram.render(g, p, view, cam, player, input().goalMode().turns(), TeoeMapConfig.get().navSpiralGap);
	}

	/**
	 * I giocatori, l'elenco e, vicino al cursore, a chi va l'azione e con lo strumento spirale giri e goal, sopra le barre.
	 *
	 * @param tooltips {@code false} con un popup aperto o una selezione in corso
	 */
	public void renderPanels(GuiCanvas g, Font font, MapView view, boolean tooltips, double mx, double my, int w,
			int h) {
		boolean onLeft = TeoeMapConfig.get().minimapPosition.right();
		GoalPlayers.Other other = players.chosen();
		Tool tool = input().goalMode().tool();
		if (tooltips && tool != null && !input().onGoalPanels(mx, my)) {
			GoalHologram.renderLabel(g, font, other == null ? null : other.name(),
					tool == Tool.SPIRAL && preview(view) != null ? input().goalMode().turns() : 0, mx, my, w, h);
		}
		String reason = unavailableKey(Tool.GOTO);
		if (OTHER_QUEUES.equals(reason)) {
			reason = "teoe_map.goals.other.missing";
		} else if (!NO_SESSION.equals(reason) && !LOADING.equals(reason)) {
			reason = null;
		}
		if (reason != null) {
			GoalListPanel.renderReason(g, font, Component.translatable(reason).getString(), onLeft, w, listTop);
		} else {
			panel.render(g, font, other == null ? NavActions.playerDim() : other.dim(), mapTask, tooltips,
					MapMessages.coordsHidden(), mx, my, w, h);
		}
		pauseButton.render(g, font, reason, tooltips, mx, my, w, h);
		playersPanel.render(g, font, tooltips, mx, my, w, h); // dopo: il suo tooltip può coprire l'elenco
	}
}
