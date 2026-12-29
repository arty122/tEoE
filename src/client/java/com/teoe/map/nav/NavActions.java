package com.teoe.map.nav;

import com.teoe.map.action.ActionRegistry;
import com.teoe.map.action.AreaContext;
import com.teoe.map.action.MapAction;
import com.teoe.map.action.MapMessages;
import com.teoe.map.action.PointContext;
import com.teoe.map.compat.Client;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.plan.RowSweepPlanner;
import com.teoe.map.nav.plan.SpiralPlanner;
import com.teoe.map.nav.plan.TrailGapFiller;
import com.teoe.map.nav.plan.TrailLinePlanner;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.view.MapView;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Le azioni di navigazione (SPEC §15.4), registrate da {@code TeoeMapClient} con {@link #register} subito dopo
 * {@code MapActions.init} (fino al WP-48 erano un plugin dell'API pubblica): <i>Vai qui</i> ({@value #GOTO_ID}),
 * dal WP-16 le azioni sui goal della coda ({@link NavGoalActions}), dal WP-17 <i>Spirale da qui</i>
 * ({@value #SPIRAL_ID}), dal WP-18 l'azione d'area <i>Carica l'area</i> ({@value #SCAN_AREA_ID}), dal WP-19
 * l'azione d'area <i>Carica in OW le trail del Nether</i> ({@value #SCAN_NETHER_TRAILS_ID}), dal WP-22 <i>Finisci
 * qui</i> ({@value #FINISH_ID}), dal WP-47 <i>Segui la trail</i> ({@value #FOLLOW_ID}).
 * <p>
 * <b>Dove finisce un goal</b> (WP-20, {@link #destination}): nella coda della dimensione della vista, indipendente da
 * quella del giocatore; nell'overlay nella coda della dimensione del giocatore (Overworld o Nether, altrimenti errore).
 */
public final class NavActions {
	public static final String GOTO_ID = "teoe_map:nav_goto";
	public static final String FINISH_ID = "teoe_map:nav_finish";
	public static final String SPIRAL_ID = "teoe_map:nav_spiral";
	public static final String SCAN_AREA_ID = "teoe_map:nav_scan_area";
	public static final String SCAN_NETHER_TRAILS_ID = "teoe_map:nav_scan_nether_trails";
	public static final String FOLLOW_ID = "teoe_map:nav_follow";

	private NavActions() {
	}

	/** Registra le azioni di navigazione nel registro del menu. */
	public static void register(ActionRegistry registry) {
		registry.registerPoint(new GotoAction());
		registry.registerPoint(new FinishAction());
		for (MapAction<PointContext> a : NavGoalActions.all()) {
			registry.registerPoint(a);
		}
		registry.registerPoint(new SpiralAction());
		registry.registerPoint(new FollowAction());
		registry.registerArea(new AreaScanAction());
		registry.registerArea(new TrailScanAction());
	}

	/** La dimensione del giocatore; {@code null} senza sessione o prima del primo level. */
	static @Nullable DimKey playerDim() {
		return MapSession.current().map(MapSession::activeDim).orElse(null);
	}

	/** La posizione del giocatore (blocco); {@code null} senza giocatore. Main thread. */
	static @Nullable BlockXZ playerPos() {
		LocalPlayer player = Minecraft.getInstance().player;
		return player == null ? null : new BlockXZ(player.getBlockX(), player.getBlockZ());
	}

	/** La modalità della coda di {@code dim}: Nether → elytra (pilota della mod), altrimenti yaw bloccato. */
	public static NavTask.Mode modeFor(DimKey dim) {
		return dim.isNether() ? NavTask.Mode.ELYTRA : NavTask.Mode.LOOK;
	}

	/** {@code true} se la vista del punto è l'overlay (mostra i chunk di più dimensioni). */
	public static boolean isOverlay(PointContext ctx) {
		return ctx.dataDims().size() > 1;
	}

	/**
	 * La coda in cui finisce un'azione accodata dal punto {@code ctx}, oppure il motivo per cui non si può.
	 *
	 * @param dim   la dimensione della coda; {@code null} se c'è un errore
	 * @param error la chiave di traduzione dell'errore; {@code null} se si può accodare
	 */
	public record Destination(@Nullable DimKey dim, @Nullable String error) {
		/** Overlay con il giocatore fuori da Overworld e Nether (End, dimensione custom o nessun level). */
		public static final String OVERLAY_WRONG_DIM = "teoe_map.nav.overlay_wrong_dim";
		/** Vista di una dimensione senza coda (custom). */
		public static final String NO_QUEUE = "teoe_map.nav.view_no_queue";

		public Destination {
			if ((dim == null) == (error == null)) {
				throw new IllegalArgumentException("serve una dimensione oppure un errore");
			}
		}

		public boolean ok() {
			return dim != null;
		}
	}

	/**
	 * Dove finisce un goal accodato dal punto {@code ctx} (WP-20): vista Overworld, Nether o End → la coda di quella
	 * dimensione, qualunque sia quella del giocatore; overlay → la coda della dimensione del giocatore se è Overworld o
	 * Nether, altrimenti {@link Destination#OVERLAY_WRONG_DIM}; vista di una dimensione custom →
	 * {@link Destination#NO_QUEUE}. Java puro.
	 */
	public static Destination destination(PointContext ctx, @Nullable DimKey playerDim) {
		DimKey dim;
		if (isOverlay(ctx)) {
			if (playerDim == null || !ctx.shows(playerDim) || !NavQueues.hasQueue(playerDim)) {
				return new Destination(null, Destination.OVERLAY_WRONG_DIM);
			}
			dim = playerDim;
		} else {
			dim = ctx.viewDim();
			if (!NavQueues.hasQueue(dim)) {
				return new Destination(null, Destination.NO_QUEUE);
			}
		}
		return new Destination(dim, null);
	}

	/**
	 * Il punto cliccato per <i>Segui la trail</i> nella dimensione del giocatore (WP-92), o {@code null} se la vista non è
	 * quella della dimensione del giocatore. Dalla vista End il punto vale solo con il giocatore nell'End (coordinate
	 * dell'End); dalle viste Overworld e Nether e dall'overlay solo con il giocatore in Overworld o nel Nether (convertito
	 * con {@link PointContext#in}: ÷8 o ×8). Vista End con il giocatore in Overworld o nel Nether, viste Overworld, Nether e
	 * overlay con il giocatore nell'End, viste custom e giocatore in una dimensione custom → {@code null}: tra l'End e le
	 * altre dimensioni non c'è una conversione. Java puro.
	 */
	public static @Nullable BlockXZ followPoint(PointContext ctx, DimKey playerDim) {
		boolean endView = !isOverlay(ctx) && DimKey.END.equals(ctx.viewDim());
		if (DimKey.END.equals(playerDim)) {
			return endView ? ctx.in(DimKey.END) : null;
		}
		boolean owOrNetherView = isOverlay(ctx) || DimKey.OVERWORLD.equals(ctx.viewDim())
				|| DimKey.NETHER.equals(ctx.viewDim());
		boolean owOrNetherPlayer = DimKey.OVERWORLD.equals(playerDim) || DimKey.NETHER.equals(playerDim);
		return owOrNetherView && owOrNetherPlayer ? ctx.in(playerDim) : null;
	}

	/**
	 * Un'azione accodata, per la conferma.
	 *
	 * @param queue    la coda
	 * @param task     l'azione
	 * @param position la sua posizione nella coda, da 1
	 */
	record Queued(NavQueue queue, NavTask task, int position) {
	}

	/** Quando parte un'azione appena accodata (WP-28), per la conferma. */
	enum Start {
		/** Navigazione attiva e coda della dimensione del giocatore: parte subito. */
		NOW,
		/** Navigazione attiva, coda di un'altra dimensione: parte quando il giocatore ci entra. */
		ON_ENTER,
		/** Navigazione in pausa: parte con il tasto <i>pausa/riprendi</i>. */
		ON_KEY
	}

	/** Quando parte un'azione accodata nella coda di {@code queueDim}. Java puro. */
	static Start startOf(boolean running, DimKey queueDim, @Nullable DimKey playerDim) {
		if (!running) {
			return Start.ON_KEY;
		}
		return queueDim.equals(playerDim) ? Start.NOW : Start.ON_ENTER;
	}

	/**
	 * La conferma nell'action bar (WP-20, WP-28; WP-50 al posto del toast), in una riga: "Accodato nella coda
	 * Nether (n° 2) · etichetta dell'azione · quando parte" ({@link #startOf}: subito, quando entri nella dimensione
	 * della coda o con il tasto). L'etichetta con <i>Nascondi coordinate</i> è mascherata
	 * ({@link Navigation#shownLabel}).
	 */
	static void confirm(Queued q) {
		DimKey dim = q.queue().dim();
		Component title = Component.translatable("teoe_map.nav.queued", Navigation.queueName(dim), q.position());
		NavQueues queues = Navigation.queues();
		Component when = switch (startOf(queues != null && queues.isRunning(), dim, playerDim())) {
			case NOW -> Component.translatable("teoe_map.nav.queued.now");
			case ON_ENTER -> Component.translatable("teoe_map.nav.queued.on_enter", Navigation.queueName(dim));
			case ON_KEY -> Navigation.startHint("teoe_map.nav.queued.key", "teoe_map.nav.queued.unbound");
		};
		MapMessages.info(MapMessages.withDetail(title, Component.translatable("teoe_map.nav.queued.paused",
				Navigation.shownLabel(q.task()), when)));
	}

	/** Un errore di {@link #destination} in chat (e nel log). */
	static void reject(Destination d, @Nullable DimKey playerDim) {
		MapMessages.error(Component.translatable(Objects.requireNonNull(d.error()),
				playerDim == null ? "?" : Navigation.queueName(playerDim)));
	}

	// ------------------------------------------------------------------ azioni da accodare (anche per l'API, WP-49)

	/**
	 * Un goal ({@link NavTask.Kind#GOTO}) in {@code goal} (blocchi di {@code dim}), nella modalità della coda.
	 *
	 * @param label l'etichetta; {@code null} = quella di <i>Vai qui</i> ("Vai a X Z")
	 */
	public static NavTask gotoTask(DimKey dim, BlockXZ goal, @Nullable String label) {
		String l = label != null ? label
				: Component.translatable("teoe_map.nav.goto.label", goal.x(), goal.z()).getString();
		return NavTask.create(NavTask.Kind.GOTO, dim, modeFor(dim), l, List.of(goal));
	}

	/** Un <i>Finisci qui</i> ({@link NavTask.Kind#FINISH}) in {@code goal}, con l'etichetta "Finisci qui X Z". */
	public static NavTask finishTask(DimKey dim, BlockXZ goal) {
		String label = Component.translatable("teoe_map.nav.finish.label", goal.x(), goal.z()).getString();
		return NavTask.create(NavTask.Kind.FINISH, dim, modeFor(dim), label, List.of(goal));
	}

	/**
	 * Una spirale ({@link NavTask.Kind#SPIRAL}) di {@code turns} giri distanti {@code gapChunks} chunk di {@code dim},
	 * centrata in {@code center} (blocchi di {@code dim}), nella modalità della coda.
	 */
	public static NavTask spiralTask(DimKey dim, BlockXZ center, int turns, int gapChunks) {
		String label = Component.translatable("teoe_map.nav.spiral.label", center.x(), center.z(), turns).getString();
		return NavTask.create(NavTask.Kind.SPIRAL, dim, modeFor(dim), label,
				SpiralPlanner.plan(center, turns, gapChunks));
	}

	/**
	 * La scansione a righe ({@link NavTask.Kind#AREA_SCAN}) di {@code rect} (chunk di {@code dim}) con righe distanti
	 * {@code gapChunks}, dall'angolo più vicino a {@code start}; etichetta "Area 120×80 chunk (5 righe, ~9.6 km)".
	 */
	public static NavTask areaScanTask(DimKey dim, ChunkRect rect, int gapChunks, BlockXZ start) {
		return areaScanTask(dim, ChunkShape.rect(rect), gapChunks, start);
	}

	/**
	 * Come {@link #areaScanTask(DimKey, ChunkRect, int, BlockXZ)} per una forma (WP-84): le righe tagliate sui chunk
	 * dentro ({@link RowSweepPlanner#plan(ChunkShape, int, BlockXZ)}); nell'etichetta le dimensioni del rettangolo che la
	 * contiene e le righe con chunk dentro.
	 */
	public static NavTask areaScanTask(DimKey dim, ChunkShape shape, int gapChunks, BlockXZ start) {
		List<BlockXZ> waypoints = RowSweepPlanner.plan(shape, gapChunks, start);
		String km = String.format(Locale.ROOT, "%.1f", RowSweepPlanner.length(waypoints) / 1000.0);
		ChunkRect rect = shape.bounds();
		String label = Component.translatable("teoe_map.nav.area.label", rect.width(), rect.height(),
				RowSweepPlanner.rowCount(shape, gapChunks), km).getString();
		return NavTask.create(NavTask.Kind.AREA_SCAN, dim, modeFor(dim), label, waypoints);
	}

	/**
	 * La partenza di un piano d'area (WP-91): dove sarà il giocatore quando l'azione nuova, accodata in fondo a
	 * {@code queue}, arriverà in testa. Si percorrono le azioni della coda dalla fine saltando i {@code TRAIL_FOLLOW}
	 * (l'azione nuova li toglie, GUIDE §16.7, <i>sempre l'ultima</i>); la prima rimasta dà il suo <b>ultimo
	 * waypoint</b>, che è anche il suo ultimo goal rimasto qualunque sia l'{@code index} (un <i>Finisci qui</i> conta
	 * come le altre: dopo il rientro si riparte da lì). Coda {@code null}, vuota o con solo un follower →
	 * {@code fallback}, la regola di prima ({@link AreaScanAction#start}). Le coordinate sono quelle della coda, come
	 * {@code fallback}: nessuna conversione. Java puro; la lista immutabile della coda si legge una volta.
	 */
	public static BlockXZ planStart(@Nullable NavQueue queue, BlockXZ fallback) {
		return planStart(queue, InsertPoint.END, fallback);
	}

	/** Come l'altro {@code planStart} per un'azione inserita in {@code at} (WP-144): conta l'azione che la precede. */
	public static BlockXZ planStart(@Nullable NavQueue queue, InsertPoint at, BlockXZ fallback) {
		Objects.requireNonNull(fallback, "fallback");
		BlockXZ goal = queue == null ? null : goalBefore(queue.tasks(), at);
		return goal == null ? fallback : goal;
	}

	/**
	 * L'ultimo goal dell'azione che precede il punto {@code at} di {@code tasks} (WP-144), saltando i
	 * {@code TRAIL_FOLLOW}, che un'azione messa dopo di loro toglie; {@code null} se non ce n'è nessuna. Un {@code at} la
	 * cui azione non c'è più vale <i>in fondo</i>, come in {@link NavQueue#insert}. Java puro.
	 */
	static @Nullable BlockXZ goalBefore(List<NavTask> tasks, InsertPoint at) {
		int end = at.kind() == InsertPoint.Kind.START ? 0 : tasks.size();
		if (at.kind() == InsertPoint.Kind.AFTER) {
			for (int i = 0; i < tasks.size(); i++) {
				if (at.isAfter(tasks.get(i).id())) {
					end = i + 1;
					break;
				}
			}
		}
		for (int i = end - 1; i >= 0; i--) {
			NavTask task = tasks.get(i);
			if (task.kind() != NavTask.Kind.TRAIL_FOLLOW) {
				return task.waypoints().getLast();
			}
		}
		return null;
	}

	/**
	 * La partenza della scansione di un'area in blocchi di {@code dim}: l'ultimo goal di {@code queue}
	 * ({@link #planStart}, WP-91) o, con la coda {@code null}, vuota o con solo un follower,
	 * {@link AreaScanAction#start}. L'API pubblica ({@code NavigationApi.scanArea}) passa {@code null} e tiene la
	 * regola di prima (decisione dell'operatore, WP-91). Main thread: la coda si legge al click.
	 */
	public static BlockXZ areaScanStart(ChunkRect rect, DimKey dim, @Nullable NavQueue queue,
			@Nullable DimKey playerDim, @Nullable BlockXZ playerPos) {
		return areaScanStart(rect, dim, queue, InsertPoint.END, playerDim, playerPos);
	}

	/** Come l'altro {@code areaScanStart} per una scansione inserita in {@code at} (WP-144). */
	static BlockXZ areaScanStart(ChunkRect rect, DimKey dim, @Nullable NavQueue queue, InsertPoint at,
			@Nullable DimKey playerDim, @Nullable BlockXZ playerPos) {
		return planStart(queue, at, AreaScanAction.start(rect, dim, playerDim, playerPos));
	}

	/**
	 * La partenza del planner delle trail di {@code netherRect} in blocchi dell'Overworld: l'ultimo goal di
	 * {@code overworldQueue} ({@link #planStart}, WP-91) o, con la coda {@code null}, vuota o con solo un follower,
	 * {@link TrailScanAction#start}. L'API pubblica ({@code NavigationApi.scanNetherTrails}) passa {@code null} e tiene
	 * la regola di prima (decisione dell'operatore, WP-91). Main thread: la coda si legge al click; se cambia mentre il
	 * piano si calcola ({@link TrailScanJob}, asincrono), la partenza resta quella letta (limite accettato).
	 */
	public static BlockXZ trailScanStart(ChunkRect netherRect, @Nullable NavQueue overworldQueue,
			@Nullable DimKey playerDim, @Nullable BlockXZ playerPos) {
		return trailScanStart(netherRect, overworldQueue, InsertPoint.END, playerDim, playerPos);
	}

	/** Come l'altro {@code trailScanStart} per un percorso che si inserirà in {@code at} (WP-144). */
	static BlockXZ trailScanStart(ChunkRect netherRect, @Nullable NavQueue overworldQueue, InsertPoint at,
			@Nullable DimKey playerDim, @Nullable BlockXZ playerPos) {
		return planStart(overworldQueue, at, TrailScanAction.start(netherRect, playerDim, playerPos));
	}

	/**
	 * Avvia la scansione delle trail del Nether di {@code netherRect} (chunk del Nether) con le opzioni della config
	 * ({@link TrailScanJob}), con il planner che parte da {@code start} in blocchi dell'Overworld
	 * ({@link #trailScanStart}, letta al click: dal menu l'ultimo goal della coda Overworld, WP-91; dall'API la regola
	 * di prima). Main thread.
	 *
	 * @param result l'esito, senza messaggi
	 * @return {@code false} senza sessione (non parte nulla)
	 */
	public static boolean scanNetherTrails(ChunkRect netherRect, BlockXZ start, CompletableFuture<UUID> result) {
		return scanNetherTrails(netherRect, null, TeoeMapConfig.get().navRowGap, start, InsertPoint.END,
				new TrailScanJob.Api(result));
	}

	/**
	 * Come {@link #scanNetherTrails(ChunkRect, BlockXZ, CompletableFuture)}, con le celle fuori da {@code mask} (WP-84,
	 * il poligono della selezione) vuote; {@code null} = tutto {@code netherRect}.
	 *
	 * @param gapChunks la distanza tra le righe in chunk dell'Overworld
	 * @param at        dove entra il percorso nella coda Overworld quando è pronto (WP-144)
	 * @param listener  riceve avanzamento ed esito
	 */
	static boolean scanNetherTrails(ChunkRect netherRect, TrailGridReader.@Nullable Mask mask, int gapChunks,
			BlockXZ start, InsertPoint at, TrailScanJob.Listener listener) {
		MapSession session = MapSession.current().orElse(null);
		IoExecutor io = SessionManager.io();
		if (session == null || io == null || Navigation.queues() == null) {
			return false;
		}
		TeoeMapConfig config = TeoeMapConfig.get();
		DimensionStore overworld = config.navTrailSkipLoaded ? session.storage().dimension(DimKey.OVERWORLD) : null;
		WorldId world = session.worldId();
		// WP-103: riempimento sempre per buco; GLOBAL resta solo nel codice (test e confronti), senza voce nella config
		TrailScanJob.start(session.storage().dimension(DimKey.NETHER), io, netherRect, mask, gapChunks,
				List.copyOf(config.navTrailStates), config.navTrailEdgeExclusion, start, config.navTrailFill,
				config.navTrailFillRadius, TrailGapFiller.Mode.PER_HOLE, overworld, at,
				() -> queuesOf(world, MapSession.current().map(MapSession::worldId).orElse(null), Navigation.queues()),
				listener);
		return true;
	}

	/**
	 * Le code in cui mettere un percorso calcolato per {@code world}: quelle di adesso, {@code null} se intanto si è
	 * usciti o si è in un altro mondo (WP-146), dove il percorso non vale. Rientrati nello stesso mondo vale ancora.
	 */
	static @Nullable NavQueues queuesOf(WorldId world, @Nullable WorldId now, @Nullable NavQueues queues) {
		return world.equals(now) ? queues : null;
	}

	/**
	 * <i>Vai qui</i> (SPEC §15.4): accoda un goal nella coda di {@link #destination}, nella modalità della coda.
	 * Disponibile con una sessione nelle viste di Overworld, Nether ed End e sempre nell'overlay (dove un giocatore
	 * fuori da Overworld e Nether riceve un errore).
	 */
	static final class GotoAction implements MapAction<PointContext> {
		@Override
		public String id() {
			return GOTO_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.nav_goto");
		}

		@Override
		public boolean isAvailable(PointContext ctx) {
			return isAvailable(ctx, Navigation.current() != null);
		}

		@Override
		public int order() {
			return 20;
		}

		@Override
		public void execute(PointContext ctx) {
			DimKey playerDim = playerDim();
			NavQueues queues = Navigation.queues();
			if (queues == null) {
				MapMessages.error(Component.translatable("teoe_map.nav.no_session"));
				return;
			}
			Destination d = run(ctx, queues, playerDim, NavActions::confirm);
			if (!d.ok()) {
				reject(d, playerDim);
			}
		}

		/** La regola di {@link #isAvailable(PointContext)}, senza Minecraft (per i test). */
		static boolean isAvailable(PointContext ctx, boolean session) {
			return session && (isOverlay(ctx) || destination(ctx, null).ok());
		}

		/**
		 * {@link #execute} senza Minecraft (per i test): accoda il goal nella coda di {@link #destination} e lo passa a
		 * {@code queued}; con un errore non accoda nulla.
		 *
		 * @return la destinazione, con l'eventuale errore
		 */
		static Destination run(PointContext ctx, NavQueues queues, @Nullable DimKey playerDim, Consumer<Queued> queued) {
			return run(ctx, queues, playerDim, dim -> InsertPoint.END, queued);
		}

		/** Come l'altro {@code run}, nel punto d'inserimento {@code at} della coda (WP-144). */
		static Destination run(PointContext ctx, NavQueues queues, @Nullable DimKey playerDim,
				Function<DimKey, InsertPoint> at, Consumer<Queued> queued) {
			Destination d = destination(ctx, playerDim);
			if (d.ok()) {
				queued.accept(enqueue(ctx, queues, d.dim(), at.apply(d.dim())));
			}
			return d;
		}

		/** Come l'altro {@code enqueue}, in fondo alla coda. */
		static Queued enqueue(PointContext ctx, NavQueues queues, DimKey dim) {
			return enqueue(ctx, queues, dim, InsertPoint.END);
		}

		/** Mette il goal del punto {@code ctx} nella coda di {@code dim} (già decisa da {@link #destination}), in {@code at}. */
		static Queued enqueue(PointContext ctx, NavQueues queues, DimKey dim, InsertPoint at) {
			NavTask task = gotoTask(dim, ctx.in(dim), null);
			NavQueue queue = Objects.requireNonNull(queues.get(dim), "nessuna coda");
			return new Queued(queue, task, at.add(queue, task));
		}

	}

	/**
	 * <i>Finisci qui</i> (SPEC §15.4, WP-22): accoda un goal {@link NavTask.Kind#FINISH} che, raggiunto, mette in pausa
	 * la navigazione e disconnette dal mondo verso la lista dei server ({@link NavRunner}, {@link Navigation}).
	 * Disponibilità, coda ({@link #destination}), modalità e conferma come <i>Vai qui</i>.
	 */
	static final class FinishAction implements MapAction<PointContext> {
		@Override
		public String id() {
			return FINISH_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.nav_finish");
		}

		@Override
		public boolean isAvailable(PointContext ctx) {
			return isAvailable(ctx, Navigation.current() != null);
		}

		/** Lo stesso {@code order} di <i>Vai qui</i>: nel menu sta subito prima (a pari {@code order} vale l'id). */
		@Override
		public int order() {
			return 20;
		}

		@Override
		public void execute(PointContext ctx) {
			DimKey playerDim = playerDim();
			NavQueues queues = Navigation.queues();
			if (queues == null) {
				MapMessages.error(Component.translatable("teoe_map.nav.no_session"));
				return;
			}
			Destination d = run(ctx, queues, playerDim, NavActions::confirm);
			if (!d.ok()) {
				reject(d, playerDim);
			}
		}

		/** La regola di {@link #isAvailable(PointContext)}, senza Minecraft (per i test): quella di <i>Vai qui</i>. */
		static boolean isAvailable(PointContext ctx, boolean session) {
			return GotoAction.isAvailable(ctx, session);
		}

		/** La coda di <i>Finisci qui</i>: quella di <i>Vai qui</i> ({@link NavActions#destination}). Java puro. */
		static Destination destination(PointContext ctx, @Nullable DimKey playerDim) {
			return NavActions.destination(ctx, playerDim);
		}

		/**
		 * {@link #execute} senza Minecraft (per i test): accoda il goal nella coda di {@link #destination} e lo passa a
		 * {@code queued}; con un errore non accoda nulla.
		 */
		static Destination run(PointContext ctx, NavQueues queues, @Nullable DimKey playerDim, Consumer<Queued> queued) {
			return run(ctx, queues, playerDim, dim -> InsertPoint.END, queued);
		}

		/** Come l'altro {@code run}, nel punto d'inserimento {@code at} della coda (WP-144). */
		static Destination run(PointContext ctx, NavQueues queues, @Nullable DimKey playerDim,
				Function<DimKey, InsertPoint> at, Consumer<Queued> queued) {
			Destination d = destination(ctx, playerDim);
			if (d.ok()) {
				queued.accept(enqueue(ctx, queues, d.dim(), at.apply(d.dim())));
			}
			return d;
		}

		/** Mette il <i>Finisci qui</i> del punto {@code ctx} nella coda di {@code dim} ("Finisci qui X Z"), in {@code at}. */
		static Queued enqueue(PointContext ctx, NavQueues queues, DimKey dim, InsertPoint at) {
			NavTask task = finishTask(dim, ctx.in(dim));
			NavQueue queue = Objects.requireNonNull(queues.get(dim), "nessuna coda");
			return new Queued(queue, task, at.add(queue, task));
		}
	}

	/**
	 * <i>Spirale da qui</i> (SPEC §15.4, WP-17): apre {@link SpiralScreen} per scegliere giri e gap; <i>Avvia</i> accoda
	 * una spirale centrata nel punto, che non fa partire la coda. Dalla modifica dell'operatore del 2026-10-11 la coda è
	 * quella di <i>Vai qui</i> ({@link #destination(PointContext, DimKey)}): vista Overworld → coda Overworld
	 * ("guarda lì"), vista Nether → coda del Nether (elytra), vista End → coda dell'End ("guarda lì", WP-73), overlay →
	 * coda della dimensione del giocatore (Overworld o Nether, altrimenti errore).
	 */
	static final class SpiralAction implements MapAction<PointContext> {
		@Override
		public String id() {
			return SPIRAL_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.nav_spiral");
		}

		@Override
		public boolean isAvailable(PointContext ctx) {
			return isAvailable(ctx, Navigation.current() != null);
		}

		@Override
		public int order() {
			return 24;
		}

		@Override
		public void execute(PointContext ctx) {
			if (Navigation.queues() == null) {
				MapMessages.error(Component.translatable("teoe_map.nav.no_session"));
				return;
			}
			DimKey playerDim = playerDim();
			Destination d = destination(ctx, playerDim);
			if (!d.ok()) {
				reject(d, playerDim);
				return;
			}
			DimKey dim = Objects.requireNonNull(d.dim());
			Client.setScreen(SpiralScreen.create(dim, center(ctx, dim)));
		}

		/**
		 * La regola di {@link #isAvailable(PointContext)}, senza Minecraft (per i test): come <i>Vai qui</i> (viste di
		 * Overworld, Nether ed End; sempre nell'overlay, dove gli errori arrivano all'esecuzione).
		 */
		static boolean isAvailable(PointContext ctx, boolean session) {
			return session && (isOverlay(ctx) || destination(ctx, null).ok());
		}

		/** Il centro della spirale: il punto in coordinate della coda {@code dim} (dall'overlay nel Nether ÷8). */
		static BlockXZ center(PointContext ctx, DimKey dim) {
			return ctx.in(dim);
		}

		/**
		 * Accoda nella coda di {@code dim} di {@code queues} una spirale di {@code turns} giri distanti {@code gapChunks}
		 * chunk di {@code dim}, centrata in {@code center} (blocchi di {@code dim}), nella modalità della coda
		 * ({@link NavActions#modeFor}: Nether → elytra, Overworld ed End → "guarda lì"). La coda non cambia
		 * stato.
		 */
		static Queued enqueue(NavQueues queues, DimKey dim, BlockXZ center, int turns, int gapChunks) {
			return enqueue(queues, dim, center, turns, gapChunks, InsertPoint.END);
		}

		/** Come l'altro {@code enqueue}, nel punto d'inserimento {@code at} (WP-144). */
		static Queued enqueue(NavQueues queues, DimKey dim, BlockXZ center, int turns, int gapChunks,
				InsertPoint at) {
			NavTask task = spiralTask(dim, center, turns, gapChunks);
			NavQueue queue = Objects.requireNonNull(queues.get(dim), "nessuna coda");
			return new Queued(queue, task, at.add(queue, task));
		}
	}

	/**
	 * <i>Segui la trail</i> (WP-47): accoda il trail follower in fondo alla coda della dimensione del giocatore (WP-58:
	 * anche non vuota; parte quando arriva in testa) con il primo goal nel punto cliccato, convertito nella dimensione
	 * del giocatore ({@link Navigation#startFollow(PointContext)}); il goal successivo lo calcola il navigatore
	 * all'arrivo. È l'unico modo per il giocatore (il tasto è tolto nel WP-58). Disponibile con una sessione nelle viste
	 * di Overworld, Nether ed End (WP-92) e nell'overlay; non nelle viste custom. I rifiuti (vista di un'altra dimensione,
	 * {@link #followPoint}; giocatore in una dimensione custom) arrivano all'esecuzione.
	 */
	static final class FollowAction implements MapAction<PointContext> {
		@Override
		public String id() {
			return FOLLOW_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.nav_follow");
		}

		@Override
		public boolean isAvailable(PointContext ctx) {
			return isAvailable(ctx, Navigation.current() != null);
		}

		@Override
		public int order() {
			return 25;
		}

		@Override
		public void execute(PointContext ctx) {
			Navigation.startFollow(ctx);
		}

		/** La regola di {@link #isAvailable(PointContext)}, senza Minecraft (per i test). */
		static boolean isAvailable(PointContext ctx, boolean session) {
			return session && (isOverlay(ctx) || DimKey.OVERWORLD.equals(ctx.viewDim())
					|| DimKey.NETHER.equals(ctx.viewDim()) || DimKey.END.equals(ctx.viewDim()));
		}
	}

	/**
	 * <i>Carica l'area</i> (SPEC §15.4, WP-18), azione d'area: percorre a righe l'area selezionata
	 * ({@link RowSweepPlanner}, righe distanti {@code navRowGap} chunk) con "guarda lì", e dal WP-93 nella vista Nether
	 * con l'elytra, con lo stesso piano (niente correzioni per il raggio d'arrivo grande del Nether: decisione
	 * dell'operatore). Disponibile con una sessione se lo spazio della vista è l'Overworld (vista Overworld o overlay), il
	 * Nether o l'End, qualunque sia la dimensione del giocatore; il task {@code AREA_SCAN} va nella coda di quella dimensione e non la fa partire. La serpentina parte
	 * dall'angolo più vicino all'ultimo goal della coda (WP-91, {@link NavActions#areaScanStart}, letto al click: lì
	 * sarà il giocatore quando la scansione arriva in testa) o, con la coda vuota, al giocatore, con la posizione
	 * convertita nella dimensione della coda ({@link #start}).
	 */
	static final class AreaScanAction implements MapAction<AreaContext> {
		@Override
		public String id() {
			return SCAN_AREA_ID;
		}

		@Override
		public Component label(AreaContext ctx) {
			return Component.translatable("teoe_map.action.nav_scan_area");
		}

		@Override
		public boolean isAvailable(AreaContext ctx) {
			return isAvailable(ctx, Navigation.current() != null);
		}

		@Override
		public int order() {
			return 20;
		}

		/** WP-84: con un poligono le righe si tagliano sui chunk dentro. */
		@Override
		public boolean supportsShape() {
			return true;
		}

		@Override
		public void execute(AreaContext ctx) {
			NavQueues queues = Navigation.queues();
			DimKey dim = queueDim(ctx.view());
			if (queues == null || dim == null) {
				MapMessages.error(Component.translatable("teoe_map.nav.no_session"));
				return;
			}
			confirm(run(ctx, queues, dim, InsertPoint.END));
		}

		/** Mette la scansione di {@code ctx} nella coda di {@code dim} in {@code at} (WP-144), con le opzioni della config. */
		static Queued run(AreaContext ctx, NavQueues queues, DimKey dim, InsertPoint at) {
			BlockXZ start = areaScanStart(ctx.rectInViewSpace(), dim, queues.get(dim), at, playerDim(), playerPos());
			return enqueue(queues, dim, ctx.shape(), TeoeMapConfig.get().navRowGap, start, at);
		}

		/** La regola di {@link #isAvailable(AreaContext)}, senza Minecraft (per i test). */
		static boolean isAvailable(AreaContext ctx, boolean session) {
			return session && queueDim(ctx.view()) != null;
		}

		/**
		 * La coda della scansione: quella dello spazio della vista se è l'Overworld (vista Overworld o overlay), il
		 * Nether (WP-93: vista Nether, con l'elytra) o l'End, altrimenti {@code null} (vista di una dimensione custom: la
		 * voce non compare). Java puro.
		 */
		static @Nullable DimKey queueDim(MapView view) {
			DimKey dim = view.spaceDim();
			return dim.equals(DimKey.OVERWORLD) || dim.equals(DimKey.NETHER) || dim.equals(DimKey.END) ? dim : null;
		}

		/**
		 * Da dove parte la serpentina con la coda vuota (la regola di prima del WP-91, ripiego di
		 * {@link NavActions#planStart}), in blocchi di {@code dim}: la posizione del giocatore se è nella stessa
		 * dimensione; dal Nether verso l'Overworld la posizione ×8, dall'Overworld verso il Nether ÷8 (WP-93); in ogni
		 * altro caso (giocatore nell'End per una coda Overworld o Nether, fuori dall'End per la coda dell'End, dimensione
		 * custom, nessun giocatore) il centro dell'area. Java puro.
		 */
		static BlockXZ start(ChunkRect rect, DimKey dim, @Nullable DimKey playerDim, @Nullable BlockXZ playerPos) {
			if (playerPos != null && dim.equals(playerDim)) {
				return playerPos;
			}
			if (playerPos != null && DimKey.NETHER.equals(playerDim) && dim.equals(DimKey.OVERWORLD)) {
				return DimTransform.netherToOverworldBlock(playerPos.x(), playerPos.z());
			}
			if (playerPos != null && DimKey.OVERWORLD.equals(playerDim) && dim.equals(DimKey.NETHER)) {
				return DimTransform.overworldToNetherBlock(playerPos.x(), playerPos.z());
			}
			return new BlockXZ(RowSweepPlanner.center((int) (((long) rect.minX() + rect.maxX()) >> 1)),
					RowSweepPlanner.center((int) (((long) rect.minZ() + rect.maxZ()) >> 1)));
		}

		/**
		 * Accoda nella coda di {@code dim} di {@code queues} la scansione a righe di {@code rect} (chunk di {@code dim})
		 * con righe distanti {@code gapChunks}, partendo dall'angolo più vicino a {@code start}, in modalità
		 * {@link NavActions#modeFor} ("guarda lì"; nel Nether l'elytra, WP-93, con lo stesso piano). Etichetta "Area 120×80 chunk (5 righe, ~9.6 km)". La coda non
		 * cambia stato.
		 */
		static Queued enqueue(NavQueues queues, DimKey dim, ChunkRect rect, int gapChunks, BlockXZ start) {
			return enqueue(queues, dim, ChunkShape.rect(rect), gapChunks, start);
		}

		/** Come {@link #enqueue(NavQueues, DimKey, ChunkRect, int, BlockXZ)} per una forma (WP-84). */
		static Queued enqueue(NavQueues queues, DimKey dim, ChunkShape shape, int gapChunks, BlockXZ start) {
			return enqueue(queues, dim, shape, gapChunks, start, InsertPoint.END);
		}

		/** Come l'altro {@code enqueue}, nel punto d'inserimento {@code at} (WP-144). */
		static Queued enqueue(NavQueues queues, DimKey dim, ChunkShape shape, int gapChunks, BlockXZ start,
				InsertPoint at) {
			NavTask task = areaScanTask(dim, shape, gapChunks, start);
			NavQueue queue = Objects.requireNonNull(queues.get(dim), "nessuna coda");
			return new Queued(queue, task, at.add(queue, task));
		}
	}

	/**
	 * <i>Carica in OW le trail del Nether</i> (SPEC §15.4, WP-19), azione d'area: legge le trail di old chunk del Nether
	 * dell'area ({@link TrailGridReader}, stati {@code navTrailStates}) e accoda nella <b>coda Overworld</b> un task
	 * {@code TRAIL_SCAN} con "guarda lì" che le percorre ×8 ({@link TrailLinePlanner}, linee perpendicolari alla
	 * trail ogni {@code navRowGap} chunk, WP-23, WP-65), senza farla partire. Prima del planner si escludono i chunk delle trail entro
	 * {@code navTrailEdgeExclusion} passi (4 vicini) da un chunk NEW ({@link
	 * com.teoe.map.nav.plan.TrailGrid#excludeNearNew}). Disponibile con una sessione solo nell'overlay (dal WP-123 non
	 * più nella vista Nether; nella vista Overworld pura le trail del Nether non si vedono), qualunque sia la dimensione
	 * del giocatore; la partenza del planner è l'ultimo goal della coda Overworld (WP-91,
	 * {@link NavActions#trailScanStart}, letto al click) o, con la coda vuota, la posizione del giocatore in coordinate
	 * Overworld (dal Nether ×8, dall'End il centro dell'area: {@link #start}). Lettura e planner in {@link TrailScanJob};
	 * con {@code navTrailSkipLoaded} (WP-66) il percorso salta le zone già caricate in Overworld.
	 */
	static final class TrailScanAction implements MapAction<AreaContext> {
		@Override
		public String id() {
			return SCAN_NETHER_TRAILS_ID;
		}

		@Override
		public Component label(AreaContext ctx) {
			return Component.translatable("teoe_map.action.nav_scan_nether_trails");
		}

		@Override
		public boolean isAvailable(AreaContext ctx) {
			return isAvailable(ctx, Navigation.current() != null);
		}

		@Override
		public int order() {
			return 21;
		}

		/** WP-84: con un poligono le celle fuori contano vuote. */
		@Override
		public boolean supportsShape() {
			return true;
		}

		@Override
		public void execute(AreaContext ctx) {
			run(ctx, InsertPoint.END, NavActions::confirm);
		}

		/**
		 * Avvia la scansione di {@code ctx} (WP-144): il percorso, calcolato in modo asincrono, entra nella coda Overworld
		 * nel punto {@code at}, letto adesso, e si passa a {@code queued} sul main thread. Se intanto l'azione di
		 * {@code at} è uscita dalla coda, il percorso va in fondo.
		 */
		static void run(AreaContext ctx, InsertPoint at, Consumer<Queued> queued) {
			NavQueues queues = Navigation.queues();
			ChunkRect netherRect = TrailGridReader.netherRect(ctx.view(), ctx.rectInViewSpace());
			BlockXZ start = trailScanStart(netherRect, queues == null ? null : queues.get(DimKey.OVERWORLD), at,
					playerDim(), playerPos());
			if (!scanNetherTrails(netherRect, TrailGridReader.Mask.of(ctx.view(), ctx.shape()),
					TeoeMapConfig.get().navRowGap, start, at, new TrailScanJob.Menu(queued))) {
				MapMessages.error(Component.translatable("teoe_map.nav.no_session"));
			}
		}

		/** La regola di {@link #isAvailable(AreaContext)}, senza Minecraft (per i test): solo l'overlay (WP-123). */
		static boolean isAvailable(AreaContext ctx, boolean session) {
			return session && ctx.view().isOverlay();
		}

		/**
		 * La partenza del planner con la coda Overworld vuota (la regola di prima del WP-91, ripiego di
		 * {@link NavActions#planStart}) in blocchi dell'Overworld: come {@link AreaScanAction#start} per la coda
		 * Overworld sull'area ×8 (giocatore in Overworld: la sua posizione; nel Nether: ×8; altrimenti il centro
		 * dell'area).
		 */
		static BlockXZ start(ChunkRect netherRect, @Nullable DimKey playerDim, @Nullable BlockXZ playerPos) {
			return AreaScanAction.start(TrailGridReader.overworldRect(netherRect), DimKey.OVERWORLD, playerDim,
					playerPos);
		}

		/**
		 * Accoda nella coda Overworld di {@code queues} il percorso {@code plan} delle trail di {@code netherRect} (chunk
		 * del Nether), in modalità {@link NavActions#modeFor} ("guarda lì"), con l'etichetta di {@link #label}. La coda
		 * non cambia stato.
		 */
		static Queued enqueue(NavQueues queues, ChunkRect netherRect, TrailLinePlanner.Plan plan) {
			return enqueue(queues, netherRect, plan, InsertPoint.END);
		}

		/** Come l'altro {@code enqueue}, nel punto d'inserimento {@code at} (WP-144). */
		static Queued enqueue(NavQueues queues, ChunkRect netherRect, TrailLinePlanner.Plan plan, InsertPoint at) {
			DimKey dim = DimKey.OVERWORLD;
			String label = label(netherRect, plan).getString();
			NavTask task = NavTask.create(NavTask.Kind.TRAIL_SCAN, dim, modeFor(dim), label, plan.waypoints());
			NavQueue queue = Objects.requireNonNull(queues.get(dim), "nessuna coda");
			return new Queued(queue, task, at.add(queue, task));
		}

		/** L'etichetta del task: "Trail del Nether 300×200 chunk (linee, 42 tratti, ~45.2 km)" (WP-23). */
		static Component label(ChunkRect netherRect, TrailLinePlanner.Plan plan) {
			String km = String.format(Locale.ROOT, "%.1f", RowSweepPlanner.length(plan.waypoints()) / 1000.0);
			return Component.translatable("teoe_map.nav.trails.label.lines", netherRect.width(), netherRect.height(),
					plan.segments(), km);
		}
	}
}
