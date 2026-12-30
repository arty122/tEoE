package com.teoe.map.session;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapMessages;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.link.GoalLimit;
import com.teoe.map.link.GoalMessage;
import com.teoe.map.link.LinkClient;
import com.teoe.map.link.LinkProtocol;
import com.teoe.map.link.LinkStatus;
import com.teoe.map.link.OtherPlayers;
import com.teoe.map.link.PlayerActivity;
import com.teoe.map.link.QueueShare;
import com.teoe.map.nav.NavActivity;
import com.teoe.map.nav.NavQueueStore;
import com.teoe.map.nav.NavTask;
import com.teoe.map.nav.Navigation;
import com.teoe.map.nav.RemoteCommands;
import com.teoe.map.nav.RemoteGoals;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Il collante tra la condivisione tra istanze ({@link LinkClient}, Java puro) e il gioco (WP-117, guida §7 e §7.1):
 * <ul>
 *   <li>avvio a {@code CLIENT_STARTED} (anche nel menu principale) con le opzioni salvate; a ogni salvataggio della
 *   config che cambia una delle quattro voci della scheda <i>Condivisione</i> la condivisione si ferma e riparte;</li>
 *   <li>stanza al JOIN di un server con la {@code WorldLinkStore} della sessione ({@link MapSession#linkStore()}), mai
 *   in singleplayer; uscita al DISCONNECT prima della chiusura dello storage; chiusura a {@code CLIENT_STOPPING}
 *   ({@link SessionManager}) con un'attesa breve;</li>
 *   <li>classificazioni locali dal sink della sessione ({@link #offerCell}), nuova sincronizzazione dopo un import da
 *   XaeroPlus ({@link #resync}), messaggi in chat ({@link MapMessages}) e riga di stato della config
 *   ({@link #statusLine()});</li>
 *   <li>WP-118: posizione del giocatore a ogni tick ({@link LinkClient#tickPosition}) e quelle degli altri membri
 *   per la mappa ({@link #otherPlayers()});</li>
 *   <li>WP-145: le code di navigazione a ogni tick in cui serve ({@link LinkClient#tickQueues}) e quelle delle altre istanze
 *   ({@link #otherQueues()});</li>
 *   <li>WP-139: i goal mandati da una console web, a questa istanza ({@link #addGoal}) o a un'altra
 *   ({@link #sendGoal}).</li>
 * </ul>
 * <b>Thread:</b> solo main thread. Un DISCONNECT dal thread di rete di Minecraft non si riaccoda con
 * {@code Minecraft.execute}: {@code Minecraft.disconnect} chiama {@code dropAllTasks()} e il task andrebbe perso (WP-120).
 * L'uscita dalla stanza la fa il tick dopo, che vede la sessione della stanza chiusa.
 *
 * @see com.teoe.map.link.WorldLinkStore
 */
public final class LinkBinding {
	/** Attesa massima alla chiusura del client per la chiusura di hub e socket. */
	private static final long STOP_WAIT_MILLIS = 500;

	private static final LinkClient.Host HOST = new LinkClient.Host() {
		@Override
		public void execute(Runnable task) {
			Minecraft.getInstance().execute(task);
		}

		@Override
		public void notice(LinkClient.Notice notice) {
			Component msg = Component.translatable(notice.key(), notice.args().toArray());
			switch (notice.tone()) {
				case ERROR -> MapMessages.error(msg); // chat in rosso e log
				case WARN -> MapMessages.chat(msg.copy().withStyle(ChatFormatting.YELLOW));
				case INFO -> MapMessages.chat(msg);
			}
		}

		@Override
		public GoalMessage.Outcome goal(String from, GoalMessage.Goal goal) {
			return addGoal(from, goal);
		}

		@Override
		public void command(String from, GoalMessage.Order order, Consumer<LinkClient.Answer> reply) {
			runCommand(from, order, reply);
		}
	};

	// Solo main thread.
	private static final NavActivity ACTIVITY = new NavActivity();
	private static LinkClient.Settings settings = new LinkClient.Settings(false, "", false, LinkClient.DEFAULT_PORT);
	private static @Nullable LinkClient client;
	/** La sessione con una stanza (multiplayer), {@code null} fuori da un server. */
	private static @Nullable MapSession roomSession;
	/** Le code con il listener che avvisa della loro modifica (WP-145). */
	private static @Nullable NavQueueStore watchedQueues;
	/** Le code di {@link #watchedQueues} come si condividono; {@code null} se sono cambiate. */
	private static QueueShare.@Nullable Queues ownQueues;
	private static boolean started;
	private static boolean startFailed;
	/** Per i goal della console di questa istanza; quelli delle altre li conta {@link LinkClient} sul thread di rete. */
	private static final GoalLimit OWN_GOALS = new GoalLimit(GoalLimit.MAX_ADDED);
	private static final GoalLimit OWN_EDITS = new GoalLimit(GoalLimit.MAX_EDITS);

	private LinkBinding() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@link SessionManager#init()}. */
	public static void init() {
		ClientLifecycleEvents.CLIENT_STARTED.register(c -> {
			started = true;
			settings = settingsOf(TeoeMapConfig.get());
			restart();
		});
		TeoeMapConfig.addListener(LinkBinding::onConfigSaved);
		ClientTickEvents.END_CLIENT_TICK.register(c -> {
			MapSession rs = roomSession;
			if (rs != null && rs.isClosed()) {
				leaveWorld(rs); // WP-120: sessione chiusa da un DISCONNECT fuori dal main thread
			}
			LinkClient lc = client;
			if (lc != null) {
				lc.tick();
				tickPosition(lc, c.player);
				tickQueues(lc);
			}
		});
	}

	private static LinkClient.Settings settingsOf(TeoeMapConfig c) {
		return new LinkClient.Settings(c.linkEnabled, c.linkToken, c.linkLan, c.linkPort);
	}

	/** Dopo ogni salvataggio della config: riparte solo se una voce della condivisione è cambiata. */
	private static void onConfigSaved() {
		LinkClient.Settings s = settingsOf(TeoeMapConfig.get());
		if (!s.equals(settings)) {
			settings = s;
			if (started) {
				restart();
			}
		}
	}

	/** Ferma la condivisione che gira e, se le opzioni salvate la accendono, ne avvia una nuova. */
	private static void restart() {
		LinkClient old = client;
		client = null;
		startFailed = false;
		if (old != null) {
			old.close();
		}
		if (!settings.active()) {
			return;
		}
		try {
			LinkClient c = new LinkClient(settings, Minecraft.getInstance().getUser().getName(), HOST,
					LinkClient.Options.DEFAULTS, () -> System.nanoTime() / 1_000_000L);
			client = c;
			c.start();
			MapSession s = roomSession;
			if (s != null && MapSession.current().orElse(null) == s) {
				c.enterRoom(s.worldId().id(), s.linkStore());
			}
		} catch (RuntimeException e) {
			client = null;
			startFailed = true;
			TeoeMapClient.LOGGER.error("Condivisione tra istanze non avviata", e);
		}
	}

	/** Main thread, al JOIN dopo l'apertura della sessione: stanza del server (in singleplayer nessuna). */
	static void enterWorld(MapSession session, boolean singleplayer) {
		String room = LinkClient.roomFor(session.worldId().id(), singleplayer);
		roomSession = room == null ? null : session;
		LinkClient c = client;
		if (c != null && room != null) {
			c.enterRoom(room, session.linkStore());
		}
	}

	/**
	 * Prima di chiudere {@code closing} (DISCONNECT, cambio di mondo): esce dalla sua stanza. Da un altro thread non fa
	 * nulla: esce il tick dopo, quando vede {@code closing} chiusa (WP-120: un task riaccodato durante
	 * {@code Minecraft.disconnect} si perde con {@code dropAllTasks()}). I merge che arrivano nel frattempo trovano lo
	 * storage chiuso e si scartano.
	 */
	static void leaveWorld(MapSession closing) {
		if (!Minecraft.getInstance().isSameThread()) {
			return;
		}
		if (roomSession != closing) {
			return;
		}
		roomSession = null;
		LinkClient c = client;
		if (c != null) {
			c.leaveRoom();
		}
	}

	/** {@code CLIENT_STOPPING}: chiude peer, hub ed elezione aspettando al più {@value #STOP_WAIT_MILLIS} ms. */
	static void stop() {
		LinkClient c = client;
		client = null;
		started = false;
		if (c != null) {
			c.close();
			c.awaitClosed(STOP_WAIT_MILLIS);
		}
	}

	/** Ogni tick: la posizione del giocatore alla stanza (WP-118); senza stanza o senza giocatore nulla. */
	private static void tickPosition(LinkClient lc, @Nullable LocalPlayer player) {
		MapSession s = roomSession;
		DimKey dim = s == null ? null : s.activeDim();
		if (player == null || dim == null) {
			return;
		}
		lc.tickPosition(dim, player.getX(), player.getZ(), player.getYRot(), activity(dim, player));
	}

	/** Main thread: che cosa sta facendo il giocatore in {@code dim} (WP-135), dalle code del mondo corrente. */
	static PlayerActivity activity(DimKey dim, LocalPlayer player) {
		return ACTIVITY.of(Navigation.queues(), dim, player.getX(), player.getZ(), Navigation.eta().speed());
	}

	/** Ogni tick: le code di navigazione alla stanza (WP-145). */
	private static void tickQueues(LinkClient lc) {
		if (loadedQueues() != null) {
			lc.tickQueues(LinkBinding::ownQueues);
		}
	}

	/**
	 * Le code di questa istanza come le ricevono le altre (WP-145), anche per la console (WP-149): lo stesso oggetto finché
	 * non cambiano. {@code null} se non sono caricate o non sono del mondo della stanza. Main thread.
	 */
	static QueueShare.@Nullable Queues ownQueues() {
		NavQueueStore store = loadedQueues();
		if (store == null) {
			return null;
		}
		QueueShare.Queues q = ownQueues;
		if (q == null) {
			q = SharedQueues.of(store.queues());
			ownQueues = q;
		}
		return q;
	}

	/** Le code caricate del mondo della stanza, col nostro listener. */
	private static @Nullable NavQueueStore loadedQueues() {
		MapSession s = serverSession();
		if (s == null || MapSession.current().orElse(null) != s) {
			return null;
		}
		NavQueueStore store = Navigation.current();
		if (store == null || !store.isLoaded()) {
			return null;
		}
		if (store != watchedQueues) {
			watchedQueues = store;
			store.queues().addListener(LinkBinding::queuesChanged);
			queuesChanged();
		}
		return store;
	}

	private static void queuesChanged() {
		ownQueues = null;
		LinkClient c = client;
		if (c != null) {
			c.queuesChanged();
		}
	}

	/**
	 * Le code di navigazione delle altre istanze della stanza (WP-145): id dell'istanza ({@link OtherPlayers.Player#id()}) →
	 * code, tutto immutabile. Manca chi non le ha ancora mandate o ha una versione precedente; vuota con la condivisione
	 * spenta o fuori da un server. Le code ricevute non entrano mai nelle proprie, su disco o nell'API. Main e render thread.
	 */
	public static Map<Long, QueueShare.Queues> otherQueues() {
		LinkClient c = client;
		return c == null ? Map.of() : c.otherQueues();
	}

	/**
	 * Gli altri giocatori della stanza da disegnare adesso (WP-118, {@code render.OtherPlayersLayer}); vuota con la
	 * condivisione spenta o fuori da un server. Render thread.
	 */
	public static List<OtherPlayers.Player> otherPlayers() {
		LinkClient c = client;
		return c == null ? List.of() : c.otherPlayers();
	}

	/**
	 * Main thread: un goal dalla console di questa istanza (WP-139), per il suo giocatore o per quello di un'altra.
	 *
	 * @param player l'id dell'istanza, {@code null} per questa
	 */
	static void sendGoal(@Nullable Long player, GoalMessage.Goal goal, CompletableFuture<GoalMessage.Outcome> outcome) {
		LinkClient c = client;
		if (player == null) {
			outcome.complete(OWN_GOALS.admit(0, System.nanoTime() / 1_000_000L)
					? addGoal(Minecraft.getInstance().getUser().getName(), goal)
					: GoalMessage.Outcome.of(GoalMessage.Result.TOO_MANY));
		} else if (c == null) {
			outcome.complete(GoalMessage.Outcome.of(GoalMessage.Result.GONE));
		} else {
			c.sendGoal(player, goal, outcome);
		}
	}

	/**
	 * Main thread: manda un'azione del Goal Manager all'istanza {@code player} (WP-146, {@link LinkClient#sendCommand});
	 * {@code outcome} riceve l'esito sul main thread, e se è {@code PLANNING} poi un altro.
	 */
	public static void sendCommand(long player, GoalMessage.Order order, Consumer<LinkClient.Answer> outcome) {
		LinkClient c = client;
		if (c == null) {
			outcome.accept(LinkClient.Answer.of(GoalMessage.Result.GONE));
		} else {
			c.sendCommand(player, order, outcome);
		}
	}

	/**
	 * Main thread: un comando dalla console di questa istanza (WP-150), per il suo giocatore o per quello di un'altra. Sul
	 * proprio passa dalle stesse regole e dagli stessi limiti di chi lo riceve dalla rete.
	 *
	 * @param player l'id dell'istanza, {@code null} per questa
	 * @param reply  come in {@link #sendCommand}
	 */
	static void consoleCommand(@Nullable Long player, GoalMessage.Order order, Consumer<LinkClient.Answer> reply) {
		if (player != null) {
			sendCommand(player, order, reply);
		} else if (!(order instanceof GoalMessage.Edit ? OWN_EDITS : OWN_GOALS).admit(0, System.nanoTime() / 1_000_000L)) {
			reply.accept(LinkClient.Answer.of(GoalMessage.Result.TOO_MANY));
		} else {
			runCommand(Minecraft.getInstance().getUser().getName(), order, reply);
		}
	}

	/** Le altre istanze della stanza (WP-146), anche quelle senza posizione; vuota se non si è collegati. Main thread. */
	public static List<LinkProtocol.Member> otherMembers() {
		LinkClient c = client;
		return c == null ? List.of() : c.otherMembers();
	}

	/** Main thread: accoda un goal arrivato dalla console di {@code from} ({@link RemoteGoals}). */
	private static GoalMessage.Outcome addGoal(String from, GoalMessage.Goal goal) {
		MapSession s = playingSession();
		if (s == null) {
			return GoalMessage.Outcome.of(GoalMessage.Result.NOT_READY);
		}
		NavQueueStore store = Navigation.current();
		RemoteGoals.Added added = RemoteGoals.add(s.worldId(), store != null && store.isLoaded() ? store.queues() : null,
				s.activeDim(), goal);
		NavTask task = added.task();
		if (task != null) {
			TeoeMapClient.LOGGER.info("Goal dalla console di {}: {} ({})", from, task.label(), task.dim().id());
			MapMessages.chat(Component.translatable("teoe_map.nav.remote_goal", from, Navigation.shownLabel(task)));
		}
		return added.outcome();
	}

	/**
	 * Main thread: esegue un comando arrivato dal Goal Manager di {@code from} ({@link RemoteCommands}, WP-146) e dice a
	 * questo giocatore che cosa è cambiato.
	 */
	private static void runCommand(String from, GoalMessage.Order order, Consumer<LinkClient.Answer> reply) {
		MapSession s = playingSession();
		if (s == null) {
			reply.accept(LinkClient.Answer.of(GoalMessage.Result.NOT_READY));
			return;
		}
		RemoteCommands.run(order, s.worldId(), new RemoteCommands.Events() {
			@Override
			public void queued(NavTask task) {
				TeoeMapClient.LOGGER.info("Goal da {}: {} ({})", from, task.label(), task.dim().id());
				MapMessages.chat(Component.translatable("teoe_map.goals.from", from, Navigation.shownLabel(task)));
			}

			@Override
			public void changed(RemoteCommands.Change change) {
				TeoeMapClient.LOGGER.info("Goal Manager: {}", change.text(from, false).getString());
				MapMessages.chat(change.text(from, MapMessages.coordsHidden()));
			}
		}, reply);
	}

	/** La sessione della stanza, se il giocatore ci sta giocando; altrimenti {@code null}. */
	private static @Nullable MapSession playingSession() {
		MapSession s = serverSession();
		return s == null || Minecraft.getInstance().player == null || MapSession.current().orElse(null) != s ? null : s;
	}

	/** Main thread: le opzioni salvate della condivisione, anche se è ferma (WP-134, {@link ConsoleBinding}). */
	static LinkClient.Settings settings() {
		return settings;
	}

	/** Main thread: la sessione su un server ancora aperta, {@code null} altrove (anche in singleplayer). */
	static @Nullable MapSession serverSession() {
		MapSession s = roomSession;
		return s == null || s.isClosed() ? null : s;
	}

	/** Main thread, dal sink della sessione: una classificazione locale scritta nello store. */
	static void offerCell(DimKey dim, int cx, int cz, CellState state) {
		LinkClient c = client;
		if (c != null) {
			c.offerCell(dim, cx, cz, state);
		}
	}

	/**
	 * Main thread: rifà la sincronizzazione della stanza di {@code world} (fine di un import da XaeroPlus con celle
	 * scritte: le celle importate non passano dal sink).
	 */
	public static void resync(WorldId world) {
		LinkClient c = client;
		MapSession s = roomSession;
		if (c != null && s != null && s.worldId().equals(world)) {
			c.resync();
		}
	}

	/** La riga di stato della scheda <i>Condivisione</i> (render thread), dalle opzioni salvate. */
	public static LinkStatus.Line statusLine() {
		LinkClient c = client;
		if (c != null) {
			return LinkStatus.line(c.status());
		}
		if (!settings.enabled()) {
			return LinkStatus.line(LinkStatus.Snapshot.off());
		}
		if (!LinkClient.validToken(settings.token())) {
			return LinkStatus.line(LinkStatus.Snapshot.noToken());
		}
		LinkStatus.Phase phase = startFailed ? LinkStatus.Phase.UNAVAILABLE : LinkStatus.Phase.SEARCHING;
		return LinkStatus.line(new LinkStatus.Snapshot(phase, settings.lan(), settings.port(), null, null, null, false,
				null));
	}
}
