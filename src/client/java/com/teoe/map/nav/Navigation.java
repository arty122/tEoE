package com.teoe.map.nav;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapMessages;
import com.teoe.map.action.PointContext;
import com.teoe.map.compat.Client;
import com.teoe.map.config.Keybinds;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.DimKey;
import com.teoe.map.elytra.ElytraPilot;
import com.teoe.map.elytra.ElytraWorld;
import com.teoe.map.nav.baritone.BaritoneSupport;
import com.teoe.map.nav.follow.GoalSelector;
import com.teoe.map.nav.follow.SkeletonNavigator;
import com.teoe.map.nav.follow.TrailChunkLog;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.nav.follow.TrailLogs;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;
import com.teoe.map.stats.Stats;
import com.teoe.map.view.ViewManager;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * La navigazione della sessione corrente (SPEC §15): la {@link NavQueueStore} del mondo con le code per dimensione
 * (aperta al JOIN come i checkpoint, lasciata al DISCONNECT), il {@link NavRunner} su {@code END_CLIENT_TICK}, i keybind
 * e i messaggi in chat e nell'action bar ({@link MapMessages}: errori in chat in rosso, conferme nell'action bar,
 * pause e ripristino in chat con il loro colore; WP-50). Le etichette delle azioni e le coordinate nei messaggi hanno il
 * punto delle migliaia (WP-121) e rispettano <i>Nascondi coordinate</i> ({@link #shownLabel}, {@link CoordText}); il
 * log ha sempre quelle vere.
 * <p>
 * <b>Navigazione attiva / in pausa</b> (WP-28): uno stato solo per mondo ({@link NavQueues#isRunning()}), che il tasto
 * {@code NAV_PAUSE} accende (solo con la coda della dimensione del giocatore non vuota) e spegne (sempre). Lo stato
 * sopravvive al cambio di dimensione, al respawn, alla disconnessione e al rientro: al JOIN si ripristina dal file e il
 * driver parte dopo l'attesa a mondo pronto del runner ({@link NavReadyGate}, nessuna {@link LevelLoadingScreen}).
 * La disconnessione ({@code DISCONNECT}, chiusura del gioco) ferma solo il driver: lo stato e il file non cambiano.
 * <p>
 * <b>Finisci qui</b> (WP-22): raggiunto il goal il runner ha già fermato il driver e messo in pausa la navigazione; qui,
 * al giro successivo dei task del main thread, si esce dal mondo come il pulsante <i>Disconnect</i> del menu di pausa,
 * senza messaggi a schermo (WP-50: il testo va solo nel log).
 * <p>
 * <b>Fine della coda</b> (WP-124): raggiunto l'ultimo goal con la navigazione attiva da almeno
 * {@code navQueueEndDisconnectMinutes} minuti ({@link RunningTime}, un conteggio per mondo) si esce dal mondo allo stesso
 * modo; sotto la soglia pausa e messaggio.
 * <p>
 * <b>Trail follower</b> (WP-47, {@link TrailFollower}): a ogni tick, <b>prima</b> del runner e con lo stesso cancello a
 * mondo pronto ({@link NavReadyGate#wouldOpen}), sul registro della dimensione del giocatore
 * ({@link MapSession#trailLogs()}); avvio con {@link #startFollow(PointContext)} (solo la voce <i>Segui la trail</i>
 * dal WP-58, in fondo alla coda) o, dall'API, con {@link #tryStartFollow} senza punto. Il runner usa per l'azione del
 * follower il suo raggio ({@link #reachRadius(NavTask)}). Trail finita → disconnessione come <i>Finisci qui</i>, con il
 * testo nel log.
 * <p>
 * Solo main/render thread.
 */
public final class Navigation {
	private static final LookDriver LOOK = new LookDriver();
	private static final NavFeedback FEEDBACK = new ChatFeedback();
	private static final long MILLIS_PER_MINUTE = 60_000;
	/**
	 * Il <i>Finisci qui</i> raggiunto (o la trail finita, WP-47, o la coda finita, WP-124) che aspetta la disconnessione.
	 * Solo main thread.
	 */
	private static @Nullable PendingDisconnect pendingDisconnect;
	/** Il trail follower (WP-47): uno per il client, dimentica l'azione a fine sessione. Solo main thread. */
	private static final TrailFollower FOLLOWER = new TrailFollower(new FollowFeedback(),
			name -> Component.translatable("teoe_map.nav.follow.label", name, trailName(followSettings().trail()))
					.getString());
	/** Il cancello a mondo pronto del {@link #runner}, letto anche dal follower. */
	private static @Nullable NavReadyGate gate;

	private static @Nullable NavQueueStore store;
	private static @Nullable NavRunner runner;
	/** La sessione per cui è stato aperto {@link #store}: una sessione nuova (anche dello stesso mondo) lo riapre. */
	private static @Nullable MapSession storeSession;
	/** Le celle presunte delle scansioni delle trail in coda (WP-27): solo RAM, per sessione. */
	private static final TrailFillOverlays TRAIL_FILLS = new TrailFillOverlays();
	/** Chi vuole sapere quando si apre lo store delle code di una sessione (WP-49: l'API pubblica). */
	private static final List<Consumer<NavQueueStore>> OPEN_LISTENERS = new CopyOnWriteArrayList<>();
	/** Il level dell'ultimo tick del runner, per riconoscere il cambio di level. Solo main thread. */
	private static @Nullable ClientLevel lastLevel;
	/** La velocità verso il goal per il tempo stimato della coda in esecuzione (WP-82). Campioni dal main thread. */
	private static final NavEta ETA = new NavEta();
	/** Il tempo di navigazione attiva per mondo (WP-124): sopravvive alle sessioni, non al gioco. Solo main thread. */
	private static final RunningTime RUNNING_TIME = new RunningTime();
	/** Il driver elytra del motore scelto (WP-83, {@code navElytraEngine}). Solo main thread. */
	private static final ElytraDriverChooser ELYTRA_DRIVERS = new ElytraDriverChooser(
			() -> TeoeMapConfig.get().navElytraEngine,
			new ElytraDriverChooser.Baritone() {
				@Override
				public boolean isAvailable() {
					return BaritoneSupport.isAvailable();
				}

				@Override
				public @Nullable NavDriver createDriver() {
					return BaritoneSupport.createDriver();
				}
			},
			() -> new ElytraDriver(ElytraDriver.Pilot.of(ElytraPilot.get())),
			Navigation::releaseModPilot);

	private Navigation() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@link SessionManager#init()}. */
	public static void init() {
		// Registrato dopo SessionManager: al JOIN la sessione è già aperta.
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(Navigation::current));
		// Il DISCONNECT arriva dal thread di rete e Minecraft può scartare il task accodato mentre chiude il mondo: per
		// questo current() riconosce anche da solo una sessione nuova (stesso WorldId compreso) e riapre lo store.
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(Navigation::closeIfStale));
		ClientTickEvents.END_CLIENT_TICK.register(Navigation::tick);
	}

	/**
	 * Lo store delle code del mondo della sessione corrente, aperto (e caricato in modo asincrono) al primo uso dopo il
	 * JOIN; {@code null} senza sessione.
	 */
	public static @Nullable NavQueueStore current() {
		MapSession session = MapSession.current().orElse(null);
		if (session == null) {
			return null;
		}
		NavQueueStore s = store;
		if (s == null || storeSession != session) {
			close();
			NavQueueStore opened = NavQueueStore.open(session.worldId(), session.storage().root(),
					SessionManager.io(), Minecraft.getInstance());
			opened.loaded().thenRun(() -> onLoaded(opened));
			NavQueues queues = opened.queues();
			queues.addListener(() -> retainTrailFills(TRAIL_FILLS, queues));
			RUNNING_TIME.resetOnPause(opened.worldId(), queues, opened::isLoaded);
			store = opened;
			storeSession = session;
			gate = new NavReadyGate();
			runner = new NavRunner(opened.queues(), Navigation::driverFor, (NavTask t) -> reachRadius(t), FEEDBACK,
					gate, () -> RUNNING_TIME.millis(opened.worldId()),
					() -> TeoeMapConfig.get().navQueueEndDisconnectMinutes * MILLIS_PER_MINUTE);
			s = opened;
			for (Consumer<NavQueueStore> l : OPEN_LISTENERS) {
				try {
					l.accept(opened);
				} catch (RuntimeException e) {
					TeoeMapClient.LOGGER.error("Errore in un listener dell'apertura delle code", e);
				}
			}
		}
		return s;
	}

	/**
	 * {@code listener} si chiama sul main thread ogni volta che si apre lo store delle code di una sessione, prima che
	 * il caricamento finisca (WP-49).
	 */
	public static void addOpenListener(Consumer<NavQueueStore> listener) {
		OPEN_LISTENERS.add(Objects.requireNonNull(listener, "listener"));
	}

	/**
	 * Le celle presunte delle scansioni delle trail nella coda Overworld (WP-27), per {@link TrailFillLayer}: si
	 * svuotano a fine sessione e perdono un esito quando il suo task esce dalla coda.
	 */
	public static TrailFillOverlays trailFills() {
		return TRAIL_FILLS;
	}

	/**
	 * Dal listener delle code (main thread): in {@code fills} tiene solo gli esiti dei task ancora nella coda
	 * Overworld.
	 */
	static void retainTrailFills(TrailFillOverlays fills, NavQueues queues) {
		NavQueue ow = queues.get(DimKey.OVERWORLD);
		fills.retain(ow == null ? List.of() : ow.tasks());
	}

	/** Le code del mondo corrente; {@code null} senza sessione. */
	public static @Nullable NavQueues queues() {
		NavQueueStore s = current();
		return s == null ? null : s.queues();
	}

	/** La coda di {@code dim} nel mondo corrente; {@code null} senza sessione o per una dimensione senza coda. */
	public static @Nullable NavQueue queue(@Nullable DimKey dim) {
		NavQueues q = queues();
		return q == null ? null : q.get(dim);
	}

	/**
	 * La misura della velocità verso il goal corrente (WP-82), per il tempo stimato nella riga di stato
	 * ({@link NavLayer#statusLine()}): {@link NavEta#speed()} si legge da qualsiasi thread.
	 */
	public static NavEta eta() {
		return ETA;
	}

	/** Dal mixin su {@code MouseHandler.turnPlayer} ({@code TAIL}): rimette lo yaw sul goal se il lock è attivo. */
	public static void afterTurnPlayer() {
		if (LOOK.goal() != null) {
			LOOK.apply();
		}
	}

	/** Il raggio di arrivo della modalità, dalla config (letto a ogni tick). */
	static int reachRadius(NavTask.Mode mode) {
		TeoeMapConfig c = TeoeMapConfig.get();
		return mode == NavTask.Mode.ELYTRA ? c.navBaritoneReachRadius : c.navLookReachRadius;
	}

	/**
	 * Il raggio di arrivo del runner per {@code task} (WP-58): per l'azione seguita dal trail follower quello del
	 * follower ({@link TrailFollower#reachRadius}, ridotto dopo una previsione fallita), per le altre quello della
	 * modalità. Così il follower agisce sempre con un raggio non più piccolo di quello del runner.
	 */
	static int reachRadius(NavTask task) {
		return FOLLOWER.reachRadius(task, reachRadius(task.mode()));
	}

	/**
	 * L'etichetta di {@code task} da mostrare: le coordinate di {@code GOTO}, {@code FINISH} e {@code SPIRAL} con il punto
	 * delle migliaia (WP-121) o, con <i>Nascondi coordinate</i>, {@code ???} (WP-50) ({@link CoordText#label}); quella
	 * salvata non cambia.
	 */
	public static String shownLabel(NavTask task) {
		return shownLabel(task, MapMessages.coordsHidden());
	}

	/** {@link #shownLabel(NavTask)} con lo stato dell'opzione dato. Java puro. */
	public static String shownLabel(NavTask task, boolean hidden) {
		return CoordText.label(task.kind(), task.label(), hidden);
	}

	/** Il nome della coda di {@code dim} per i messaggi: "Overworld", "Nether", "End". */
	public static Component queueName(DimKey dim) {
		return ViewManager.dimName(dim);
	}

	/**
	 * L'invito a premere il tasto {@code NAV_PAUSE}, per i messaggi: la traduzione {@code boundKey} con il tasto in
	 * azzurro, oppure, se il tasto non è assegnato, {@code unboundKey} con il nome del keybind da assegnare.
	 */
	static Component startHint(String boundKey, String unboundKey) {
		return startHint(boundKey, unboundKey, new Object[0]);
	}

	/** Come {@link #startHint(String, String)}, con altri argomenti della traduzione dopo il tasto. */
	private static Component startHint(String boundKey, String unboundKey, Object... more) {
		Object[] args = new Object[more.length + 1];
		System.arraycopy(more, 0, args, 1, more.length);
		if (Keybinds.NAV_PAUSE.isUnbound()) {
			args[0] = Component.translatable(Keybinds.NAV_PAUSE.getName());
			return Component.translatable(unboundKey, args);
		}
		args[0] = Keybinds.NAV_PAUSE.getTranslatedKeyMessage().copy().withStyle(ChatFormatting.AQUA);
		return Component.translatable(boundKey, args);
	}

	/**
	 * Il driver di una modalità, chiesto dal runner quando un driver parte: per {@code ELYTRA} quello del motore scelto
	 * in quel momento (WP-83, {@link ElytraDriverChooser}).
	 */
	private static NavDriver driverFor(NavTask.Mode mode) {
		return switch (mode) {
			case LOOK -> LOOK;
			case ELYTRA -> ELYTRA_DRIVERS.create();
		};
	}

	/**
	 * Prima di volare con Baritone (WP-83): il pilota della mod si ferma (se vola ancora, per esempio dopo l'ultimo
	 * goal di una coda) e il contesto del suo pathfinder si chiude, così {@code ElytraWorld} non impacchetta chunk per
	 * niente. Tornando al motore della mod il pilota lo ricrea alla prima partenza ({@code ElytraWorld.acquire()}).
	 */
	private static void releaseModPilot() {
		ElytraPilot pilot = ElytraPilot.get();
		if (pilot.status() != ElytraPilot.Status.IDLE) {
			pilot.stop();
		}
		ElytraWorld.destroy();
	}

	/**
	 * Disconnessione o cambio di mondo: ferma il driver e lascia lo store. La navigazione <b>non</b> va in pausa e il
	 * file non si riscrive (WP-21, WP-28): al rientro lo stato è quello di prima.
	 */
	private static void close() {
		NavRunner r = runner;
		runner = null;
		gate = null;
		store = null;
		storeSession = null;
		lastLevel = null;
		ETA.reset();
		RUNNING_TIME.stop();
		ELYTRA_DRIVERS.resetSession();
		TRAIL_FILLS.clear();
		FOLLOWER.reset();
		if (r != null) {
			r.stop();
		}
	}

	/** Dal DISCONNECT: chiude lo store solo se la sua sessione non è più quella corrente (il task può arrivare tardi). */
	private static void closeIfStale() {
		if (storeSession != null && MapSession.current().orElse(null) != storeSession) {
			close();
		}
	}

	private static void onLoaded(NavQueueStore loaded) {
		NavQueues queues = loaded.queues();
		StringBuilder log = new StringBuilder();
		for (NavQueue q : queues.all()) {
			log.append(' ').append(q.dim().id()).append('=').append(q.tasks().size());
		}
		TeoeMapClient.LOGGER.info("Code di navigazione di {}:{} (navigazione {})", loaded.worldId().id(), log,
				queues.isRunning() ? "attiva" : "in pausa");
		if (loaded != store) {
			return;
		}
		if (queues.isRunning()) {
			Component counts = queues.taskCount() == 0 ? Component.translatable("teoe_map.nav.restored.none")
					: restoredCounts(queues);
			MapMessages.chat(Component.translatable("teoe_map.nav.restored.running", counts,
					startHint("teoe_map.nav.restored.running.key", "teoe_map.nav.restored.running.unbound")).copy()
					.withStyle(ChatFormatting.GREEN));
		} else if (loaded.restoredCount() > 0) {
			MapMessages.chat(Component.translatable("teoe_map.nav.restored", restoredCounts(queues),
					startHint("teoe_map.nav.restored.key", "teoe_map.nav.restored.unbound")).copy()
					.withStyle(ChatFormatting.YELLOW));
		}
	}

	/** "Overworld 1, Nether 2": le azioni delle code non vuote, per i messaggi del ripristino. */
	private static Component restoredCounts(NavQueues queues) {
		MutableComponent counts = Component.empty();
		boolean first = true;
		for (NavQueue q : queues.all()) {
			if (q.isEmpty()) {
				continue;
			}
			if (!first) {
				counts.append(", ");
			}
			first = false;
			counts.append(Component.translatable("teoe_map.nav.restored.entry", queueName(q.dim()), q.tasks().size()));
		}
		return counts;
	}

	private static void tick(Minecraft client) {
		while (Keybinds.NAV_PAUSE.consumeClick()) {
			togglePause();
		}
		ClientLevel level = client.level;
		LocalPlayer player = client.player;
		NavQueueStore s = level == null || player == null ? null : current();
		NavRunner r = runner;
		if (s == null || r == null || !s.isLoaded()) {
			if (r != null) {
				r.worldNotReady(); // l'attesa a mondo pronto ricomincia
			}
			ETA.reset();
			RUNNING_TIME.stop();
			Stats.navigationIdle();
			return;
		}
		RUNNING_TIME.tick(s.worldId(), s.queues().isRunning());
		boolean levelChanged = lastLevel != null && lastLevel != level;
		if (levelChanged) {
			r.levelChanged(); // nuovo ClientLevel: cambio di dimensione o respawn
			ETA.reset(); // WP-82: anche un respawn nella stessa dimensione
		}
		lastLevel = level;
		DimKey dim = dimOf(level);
		boolean worldReady = !(Client.screen() instanceof LevelLoadingScreen);
		NavReadyGate g = gate;
		boolean gateOpen = g != null && g.wouldOpen(worldReady, dim, levelChanged);
		// WP-157: prima di follower e runner, con l'azione che si eseguiva durante lo spostamento.
		Stats.navigationTick(s.queues(), dim, player, levelChanged);
		// WP-47: il follower prima del runner, così il runner vede già il goal nuovo.
		tickFollower(s.queues(), dim, gateOpen, player.getX(), player.getZ());
		r.tick(dim, worldReady, player.getX(), player.getZ());
		// WP-82: dopo il runner, sulla coda com'è dopo il tick (goal avanzato, pausa a coda finita).
		ETA.tick(s.queues(), dim, gateOpen, player.getX(), player.getZ());
	}

	// ------------------------------------------------------------------ trail follower (WP-47)

	/** Le opzioni del follower dalla config (lette a ogni tick). */
	private static TrailFollower.Settings followSettings() {
		TeoeMapConfig c = TeoeMapConfig.get();
		return new TrailFollower.Settings(c.navFollowNavigator, c.navFollowTrail, c.navFollowDirectionWindow,
				// WP-133: solo per Frontier e Predictive, non più nella config
				TeoeMapConfig.DEFAULT_NAV_FOLLOW_PREDICT_DISTANCE, TeoeMapConfig.DEFAULT_NAV_FOLLOW_HOP_WEIGHT,
				TeoeMapConfig.DEFAULT_NAV_FOLLOW_RECENCY_WEIGHT, TeoeMapConfig.DEFAULT_NAV_FOLLOW_DIRECTION_WEIGHT,
				TeoeMapConfig.DEFAULT_NAV_FOLLOW_AVOID_WEIGHT, c.navBaritoneReachRadius, c.navLookReachRadius,
				Client.viewDistanceChunks(),
				c.navFollowSkeletonGoalMargin, SkeletonNavigator.NO_RESTEER); // WP-106: re-steering spento
	}

	/** Il registro caricato della dimensione {@code dim}; {@code null} senza sessione o se non è ancora caricato. */
	private static @Nullable TrailChunkLog loadedLog(@Nullable DimKey dim) {
		TrailLogs logs = MapSession.current().map(MapSession::trailLogs).orElse(null);
		return logs != null && logs.isLoaded(dim) ? logs.log(dim) : null;
	}

	private static void tickFollower(NavQueues queues, DimKey dim, boolean gateOpen, double x, double z) {
		try {
			FOLLOWER.tick(queues, dim, gateOpen, x, z, loadedLog(dim), followSettings());
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Errore del trail follower", e);
		}
	}

	/**
	 * <i>Segui la trail</i> dalla voce del menu, con il punto cliccato: in fondo alla coda della dimensione del
	 * giocatore ({@link #tryStartFollow}, WP-58: anche non vuota). Rifiuti in chat in rosso, conferma come le altre
	 * azioni ({@link NavActions#confirm}, con la posizione in coda) e un messaggio in chat.
	 */
	public static void startFollow(PointContext point) {
		TrailFollower.Start r = tryStartFollow(point);
		if (r == null) {
			MapMessages.error(Component.translatable("teoe_map.nav.no_session"));
			return;
		}
		DimKey dim = playerDim();
		if (r.error() != null) {
			Component msg = switch (r.error()) {
				case WRONG_DIM -> Component.translatable("teoe_map.nav.follow.wrong_dim");
				case WRONG_VIEW -> Component.translatable("teoe_map.nav.follow.wrong_view");
				case QUEUE_NOT_EMPTY -> Component.translatable("teoe_map.nav.follow.queue_not_empty",
						queueName(Objects.requireNonNull(dim)));
				case ALREADY_FOLLOWING -> Component.translatable("teoe_map.nav.follow.already_following",
						queueName(Objects.requireNonNull(dim)));
				case NOT_LOADED -> Component.translatable("teoe_map.nav.follow.not_loaded");
				case WARMUP -> Component.translatable("teoe_map.nav.follow.warmup", r.needed(), r.have());
				case NO_TRAIL -> Component.translatable("teoe_map.nav.follow.no_trail");
			};
			MapMessages.error(msg); // anche nel log
			return;
		}
		NavTask task = Objects.requireNonNull(r.task());
		BlockXZ goal = Objects.requireNonNull(task.currentGoal());
		NavActions.confirm(new NavActions.Queued(Objects.requireNonNull(r.queue()), task, r.position()));
		TeoeMapClient.LOGGER.info("{}", followStarted(goal, false).getString());
		MapMessages.chat(followStarted(goal, MapMessages.coordsHidden()).copy()
				.withStyle(ChatFormatting.GREEN));
	}

	/** "Trail follower avviato (…): primo goal nel punto cliccato X Z"; con {@code hidden} {@code ??? ???} (WP-50). */
	private static Component followStarted(BlockXZ goal, boolean hidden) {
		return Component.translatable("teoe_map.nav.follow.started.point",
				FOLLOWER.status().navigator(), trailName(followSettings().trail()), CoordText.of(goal.x(), hidden),
				CoordText.of(goal.z(), hidden));
	}

	/**
	 * <i>Segui la trail</i> senza messaggi (WP-49: lo usa anche l'API pubblica): nella coda della dimensione del
	 * giocatore ({@link TrailFollower#start}); il punto si converte nella dimensione del giocatore. WP-92: prima della
	 * conversione il controllo della vista ({@link NavActions#followPoint}): vista End solo con il giocatore nell'End,
	 * viste Overworld, Nether e overlay solo con il giocatore in Overworld o nel Nether, altrimenti
	 * {@link TrailFollower.StartError#WRONG_VIEW}. L'End senza punto (API) lo rifiuta {@code NavigationApiImpl}. Main
	 * thread.
	 *
	 * @param point il punto cliccato (voce del menu, in fondo alla coda); {@code null} = il primo goal lo calcola il
	 *              navigatore, solo con la coda vuota (API pubblica)
	 * @return l'esito del follower; {@code null} senza sessione o senza giocatore
	 */
	public static TrailFollower.@Nullable Start tryStartFollow(@Nullable PointContext point) {
		NavQueues queues = queues();
		LocalPlayer player = Minecraft.getInstance().player;
		DimKey dim = playerDim();
		if (queues == null || player == null) {
			return null;
		}
		BlockXZ clicked = null;
		if (point != null && TrailLogs.tracks(dim)) {
			// WP-92: dall'End verso Overworld e Nether (e viceversa) il punto non ha senso: rifiuto prima di convertirlo.
			clicked = NavActions.followPoint(point, Objects.requireNonNull(dim));
			if (clicked == null) {
				return TrailFollower.Start.error(TrailFollower.StartError.WRONG_VIEW);
			}
		}
		return FOLLOWER.start(queues, dim, player.getX(), player.getZ(), loadedLog(dim), followSettings(), clicked);
	}

	/** {@code true} se il registro della trail della dimensione del giocatore è caricato (WP-144, per l'ologramma). */
	static boolean followLogLoaded() {
		return loadedLog(playerDim()) != null;
	}

	/** Il follower, per {@code /teoemap follow status}. */
	public static TrailFollower follower() {
		return FOLLOWER;
	}

	/** Il nome della trail con le parole degli stati: con {@code BOTH} "Vecchi + Vecchi (pre-1.12)" (WP-63). */
	public static Component trailName(GoalSelector.TrailType type) {
		MutableComponent name = Component.empty();
		for (CellState s : type.states()) {
			if (!name.getSiblings().isEmpty()) {
				name.append(" + ");
			}
			name.append(Component.translatable("teoe_map.state." + s.name().toLowerCase(Locale.ROOT)));
		}
		return name;
	}

	/** I messaggi del follower: avvio e arresto in chat, goal nuovi nel log, trail finita → disconnessione. */
	private static final class FollowFeedback implements TrailFollower.Feedback {
		@Override
		public void goalReached(NavTask task) {
			Stats.goalReached(task);
		}

		@Override
		public void newGoal(NavTask task, GoalSelector.Goal goal, String navigatorStatus) {
			BlockXZ b = TrailFollower.goalBlock(goal);
			TeoeMapClient.LOGGER.info("Trail follower: goal {} {} (chunk {}, {}; qualità {}) [{}]", b.x(), b.z(),
					goal.chunkX(), goal.chunkZ(), String.format(Locale.ROOT, "%.2f", goal.quality()),
					navigatorStatus);
		}

		@Override
		public void stopped(TrailFollower.Stop reason) {
			Component msg = Component.translatable(reason == TrailFollower.Stop.OTHER_ACTION
					? "teoe_map.nav.follow.stopped.other_action" : "teoe_map.nav.follow.stopped");
			TeoeMapClient.LOGGER.info("{}", msg.getString());
			MapMessages.chat(msg.copy().withStyle(ChatFormatting.YELLOW));
		}

		@Override
		public void goalAbandoned(GoalSelector.Goal goal, int ticks) {
			TeoeMapClient.LOGGER.warn("Trail follower: goal {} abbandonato dopo {} tick senza avvicinarsi", goal, ticks);
		}

		@Override
		public void trailEnded(NavTask task) {
			BlockXZ goal = Objects.requireNonNull(task.currentGoal());
			Component msg = Component.translatable("teoe_map.nav.follow.ended");
			TeoeMapClient.LOGGER.info("Trail follower: trail finita all'ultimo goal {} {} ({}): navigazione in pausa, "
					+ "disconnessione", goal.x(), goal.z(), task.dim().id());
			MapMessages.chat(msg.copy().withStyle(ChatFormatting.YELLOW));
			scheduleDisconnect(new PendingDisconnect(msg,
					Component.translatable("teoe_map.nav.follow.ended.at", goal.x(), goal.z(), queueName(task.dim())),
					store));
		}

		@Override
		public void warmupLost(NavTask task, int needed, int have) {
			MapMessages.error(Component.translatable("teoe_map.nav.follow.warmup_lost", have, needed));
		}
	}

	private static DimKey dimOf(ClientLevel level) {
		return new DimKey(level.dimension().identifier().toString());
	}

	/** La dimensione del giocatore; {@code null} senza level. Main thread. */
	public static @Nullable DimKey playerDim() {
		ClientLevel level = Minecraft.getInstance().level;
		return level == null ? null : dimOf(level);
	}

	// ------------------------------------------------------------------ keybind

	/**
	 * Il tasto <i>pausa/riprendi</i> sullo stato globale (WP-28; anche il bottone della mappa aperta, WP-72): con la navigazione attiva la spegne sempre; in pausa la
	 * accende solo con la coda della dimensione del giocatore non vuota, altrimenti un messaggio. Senza sessione, senza
	 * giocatore o con le code non ancora caricate non fa nulla. Il rifiuto ferma anche il pilota elytra rimasto attivo
	 * dopo la fine della coda (WP-52: l'atterraggio che non trova un posto lo tiene in aria e il runner non lo segue più).
	 */
	public static void togglePause() {
		NavQueueStore s = current();
		DimKey dim = playerDim();
		if (s == null || !s.isLoaded() || dim == null || Minecraft.getInstance().player == null) {
			return;
		}
		NavQueues queues = s.queues();
		if (queues.pause()) {
			MapMessages.info(Component.translatable("teoe_map.nav.paused"));
			return;
		}
		switch (queues.resume(dim)) {
			case STARTED, ALREADY_RUNNING -> MapMessages.info(Component.translatable("teoe_map.nav.resumed",
					queueName(dim)));
			case EMPTY -> MapMessages.info(Component.translatable(
					stopLeftoverPilot() ? "teoe_map.nav.empty.pilot_stopped" : "teoe_map.nav.empty", queueName(dim)));
			case NO_QUEUE -> {
				stopLeftoverPilot();
				MapMessages.info(Component.translatable("teoe_map.nav.no_queue"));
			}
		}
	}

	/**
	 * Ferma il pilota elytra se sta ancora lavorando (in volo, in atterraggio o in attesa di un percorso) con la
	 * navigazione in pausa: succede dopo l'ultimo goal della coda, quando il driver lo lascia atterrare (WP-52).
	 *
	 * @return {@code true} se il pilota era attivo
	 */
	static boolean stopLeftoverPilot() {
		ElytraPilot pilot = ElytraPilot.get();
		ElytraPilot.Status status = pilot.status();
		if (status != ElytraPilot.Status.WORKING && status != ElytraPilot.Status.PATH_FAILED) {
			return false;
		}
		TeoeMapClient.LOGGER.info("Navigazione in pausa con la coda vuota: pilota elytra fermato ({})", status);
		pilot.stop();
		return true;
	}

	/** "Goal saltato: X Z"; con {@code hidden} "Goal saltato: ??? ???" (WP-50). */
	static Component skipped(BlockXZ goal, boolean hidden) {
		return Component.translatable("teoe_map.nav.skipped", CoordText.of(goal.x(), hidden),
				CoordText.of(goal.z(), hidden));
	}

	// ------------------------------------------------------------------ Finisci qui (WP-22)

	/**
	 * Dal runner, dentro il suo tick: un <i>Finisci qui</i> è raggiunto e la navigazione è già in pausa (il salvataggio
	 * è accodato sul thread di IO). La disconnessione si fa al prossimo giro dei task del main thread, fuori dal runner e
	 * dagli eventi del tick ({@link #disconnectForFinish}), una volta sola.
	 */
	private static void onFinishReached(NavTask task, BlockXZ goal) {
		TeoeMapClient.LOGGER.info("Navigazione: «{}» raggiunto ({} {}, {}): navigazione in pausa, disconnessione",
				task.label(), goal.x(), goal.z(), task.dim().id());
		scheduleDisconnect(new PendingDisconnect(Component.translatable("teoe_map.nav.finish.disconnected"),
				Component.translatable("teoe_map.nav.finish.disconnected.at", goal.x(), goal.z(),
						queueName(task.dim())), store));
	}

	/**
	 * Dal runner, dentro il suo tick: la coda è finita con la navigazione attiva da almeno la soglia (WP-124). Stessa
	 * disconnessione di {@link #onFinishReached}, con il tempo e la soglia nel log.
	 */
	private static void onQueueFinishedDisconnect(NavTask task, BlockXZ goal, long activeMillis, long thresholdMillis) {
		long active = activeMillis / MILLIS_PER_MINUTE;
		long threshold = thresholdMillis / MILLIS_PER_MINUTE;
		TeoeMapClient.LOGGER.info("Navigazione: coda {} finita a «{}» ({} {}) dopo {} min di navigazione attiva (soglia "
				+ "{} min): navigazione in pausa, disconnessione", task.dim().id(), task.label(), goal.x(), goal.z(),
				active, threshold);
		scheduleDisconnect(new PendingDisconnect(Component.translatable("teoe_map.nav.queue_end.disconnected"),
				Component.translatable("teoe_map.nav.queue_end.disconnected.at", goal.x(), goal.z(),
						queueName(task.dim()), active, threshold), store));
	}

	/** Chiede la disconnessione al prossimo giro dei task del main thread, una volta sola ({@link #disconnectForFinish}). */
	private static void scheduleDisconnect(PendingDisconnect d) {
		if (pendingDisconnect == null) {
			pendingDisconnect = d;
			// schedule e non execute: sul main thread execute eseguirebbe subito, dentro END_CLIENT_TICK.
			Minecraft.getInstance().schedule(Navigation::disconnectForFinish);
		}
	}

	/**
	 * Esce dal mondo come il pulsante <i>Disconnect</i> del menu di pausa ({@link Minecraft#disconnectFromWorld} con
	 * {@link ClientLevel#DEFAULT_QUIT_MESSAGE}): server → lista dei server, Realms → schermata dei Realms, mondo locale →
	 * salvataggio e schermata del titolo. Niente {@code DisconnectedScreen} né messaggi a schermo: il testo va nel log
	 * (WP-50, prima era un toast sulla nuova schermata). Le scritture del file delle code sono già sul thread di IO,
	 * che alla chiusura del gioco le completa (come gli altri file, {@code SessionManager}).
	 */
	private static void disconnectForFinish() {
		PendingDisconnect f = pendingDisconnect;
		pendingDisconnect = null;
		Minecraft mc = Minecraft.getInstance();
		if (f == null || mc.level == null) {
			return; // già disconnesso nel frattempo
		}
		NavQueueStore s = f.store();
		if (s != null) {
			s.flush().whenComplete((v, e) -> TeoeMapClient.LOGGER.info("Disconnessione: {} {}", s.file(),
					e == null ? "salvato con la navigazione in pausa" : "non salvato: " + e));
		}
		TeoeMapClient.LOGGER.info("Disconnessione: {} · {}", f.title().getString(), f.message().getString());
		mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
	}

	/**
	 * Un <i>Finisci qui</i> raggiunto (WP-22), una trail finita (WP-47) o una coda finita (WP-124), in attesa
	 * della disconnessione: il testo per il log (titolo e messaggio, con le coordinate vere) e lo store da salvare.
	 */
	private record PendingDisconnect(Component title, Component message, @Nullable NavQueueStore store) {
	}

	// ------------------------------------------------------------------ messaggi

	/**
	 * I messaggi del runner ({@link MapMessages}): errori in rosso in chat, pause in giallo in chat, navigazione ancora
	 * attiva dopo un cambio di dimensione e azione completata nell'action bar. Etichette e coordinate a schermo con
	 * <i>Nascondi coordinate</i> ({@link #shownLabel}); nel log quelle vere.
	 */
	private static final class ChatFeedback implements NavFeedback {
		@Override
		public void goalReached(NavTask task, BlockXZ goal) {
			Stats.goalReached(task);
		}

		@Override
		public void wrongDimension(NavTask head, DimKey playerDim) {
			error(hidden -> Component.translatable("teoe_map.nav.wrong_dim", shownLabel(head, hidden),
					ViewManager.dimName(head.dim()), ViewManager.dimName(playerDim)));
		}

		@Override
		public void driverUnavailable(NavTask head) {
			error(hidden -> Component.translatable("teoe_map.nav.driver_unavailable", shownLabel(head, hidden)));
		}

		@Override
		public void driverFailed(NavTask head, BlockXZ goal) {
			error(hidden -> Component.translatable("teoe_map.nav.driver_failed", CoordText.of(goal.x(), hidden),
					CoordText.of(goal.z(), hidden), shownLabel(head, hidden)));
		}

		@Override
		public void stillRunning(@Nullable NavQueue queue, DimKey playerDim) {
			Component msg;
			if (queue == null) {
				msg = Component.translatable("teoe_map.nav.still_running.no_queue");
			} else if (queue.isEmpty()) {
				msg = Component.translatable("teoe_map.nav.still_running.empty", queueName(playerDim));
			} else {
				msg = Component.translatable("teoe_map.nav.still_running", queueName(playerDim), queue.tasks().size());
			}
			TeoeMapClient.LOGGER.info("Navigazione: {}", msg.getString());
			MapMessages.info(msg);
		}

		@Override
		public void queueFinished(NavQueue queue) {
			paused(Component.translatable("teoe_map.nav.queue_finished", queueName(queue.dim())));
		}

		@Override
		public void queueFinishedDisconnect(NavTask task, BlockXZ goal, long activeMillis, long thresholdMillis) {
			onQueueFinishedDisconnect(task, goal, activeMillis, thresholdMillis);
		}

		@Override
		public void queueEmptied(NavQueue queue) {
			paused(Component.translatable("teoe_map.nav.queue_emptied", queueName(queue.dim())));
		}

		@Override
		public void taskCompleted(NavTask task) {
			MapMessages.info(Component.translatable("teoe_map.nav.completed", shownLabel(task)));
		}

		@Override
		public void finishReached(NavTask task, BlockXZ goal) {
			onFinishReached(task, goal);
		}

		private static void paused(Component msg) {
			TeoeMapClient.LOGGER.info("Navigazione: {}", msg.getString());
			MapMessages.chat(msg.copy().withStyle(ChatFormatting.YELLOW));
		}

		/** Un errore: in chat con etichette e coordinate come si vedono, nel log con quelle vere. */
		private static void error(Function<Boolean, Component> msg) {
			MapMessages.error(msg.apply(MapMessages.coordsHidden()), msg.apply(false));
		}
	}
}
