package com.teoe.map.session;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.console.ConsoleCertificate;
import com.teoe.map.console.ConsoleQueues;
import com.teoe.map.console.ConsoleServer;
import com.teoe.map.console.ConsoleSource;
import com.teoe.map.console.ConsoleState;
import com.teoe.map.console.ConsoleStatus;
import com.teoe.map.console.ConsoleStrings;
import com.teoe.map.console.HiddenFilter;
import com.teoe.map.console.TileChanges;
import com.teoe.map.console.TileRef;
import com.teoe.map.core.DimKey;
import com.teoe.map.hide.HiddenAreas;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.link.GoalMessage;
import com.teoe.map.link.LinkCrypto;
import com.teoe.map.link.LinkStatus;
import com.teoe.map.link.OtherPlayers;
import com.teoe.map.link.QueueShare;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.TileSnapshot;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.locale.Language;
import net.minecraft.util.Mth;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.BindException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Il collante tra la console web ({@link ConsoleServer}, Java puro) e il gioco (WP-134, guida §7.2). A ogni tick
 * confronta che cosa dovrebbe essere aperto con quello che c'è: così copre anche un DISCONNECT dal thread di rete, dove
 * un task riaccodato si perde (WP-120).
 * <p>
 * <b>Aperta</b> solo dentro un server, con la condivisione attiva ({@code LinkClient.Settings.active()}) e
 * {@code consoleEnabled}; non serve essere collegati all'hub. Un cambio di sessione, token, LAN o porta la chiude (con
 * tutti gli accessi) e la riapre. Con la porta occupata riprova ogni {@value #BUSY_RETRY_MILLIS} ms: quando un'altra
 * istanza dello stesso PC esce dal server, questa ne prende il posto.
 * <p>
 * <b>Thread:</b> stato e istantanee solo dal main thread; avvio, certificato e chiusura sul thread daemon
 * {@value #THREAD_NAME} (uno, in ordine: la porta si chiude prima di riaprirla), il file del certificato su
 * {@code teoe-map-io}. I thread del server leggono solo i campi {@code volatile} di {@link Source}; un
 * goal (WP-139) passa al main thread con {@link Source#goal}.
 */
public final class ConsoleBinding {
	static final String THREAD_NAME = "teoe-map-console";
	private static final String CERTIFICATE_FILE = "teoe_map_console.p12";
	private static final long PUBLISH_MILLIS = 250;
	private static final long BUSY_RETRY_MILLIS = 5_000;
	private static final long ERROR_RETRY_MILLIS = 30_000;
	private static final long STOP_WAIT_MILLIS = 500;
	private static final long IO_WAIT_SEC = 30;

	/** Che cosa dovrebbe essere aperto. */
	private record Wanted(MapSession session, String token, boolean lan, int port) {
		@Override
		public String toString() {
			return "porta " + port + (lan ? ", LAN" : ", solo questo PC"); // mai il token
		}
	}

	/** Una console aperta, con quello che serve alla riga di stato. */
	private record Opened(ConsoleServer server, List<String> hosts, String fingerprint) {
	}

	/** Una console voluta: aperta, in avvio o in attesa di riprovare. */
	private static final class Run {
		final Wanted wanted;
		final Source source;
		/** Scritti dal thread della console, letti dal main thread. */
		volatile @Nullable Opened opened;
		volatile ConsoleStatus.Phase phase = ConsoleStatus.Phase.STARTING;
		volatile boolean attempting;
		volatile long failedAt;
		volatile boolean permanent;
		/** Solo thread della console: la chiusura è già passata. */
		boolean closed;

		Run(Wanted wanted) {
			this.wanted = wanted;
			this.source = new Source(wanted.session());
		}
	}

	// Solo main thread.
	private static @Nullable Run run;
	private static @Nullable ExecutorService executor;
	private static boolean stopped;
	/** Gli store col nostro listener, della sessione {@link #listenedSession}. */
	private static final Map<DimKey, DimensionStore> LISTENED = new HashMap<>();
	private static @Nullable MapSession listenedSession;
	/** A chi vanno i tile cambiati: i listener degli store non si tolgono, quindi passano da qui. */
	private static volatile @Nullable TileChanges target;

	private ConsoleBinding() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@link LinkBinding#init()}. */
	public static void init() {
		ClientTickEvents.END_CLIENT_TICK.register(ConsoleBinding::tick);
	}

	// ------------------------------------------------------------------ ciclo di vita (main thread)

	private static void tick(Minecraft client) {
		if (stopped) {
			return;
		}
		Wanted wanted = wanted();
		Run r = run;
		if (r != null && !r.wanted.equals(wanted)) {
			close(r);
			r = null;
		}
		if (r == null && wanted != null) {
			r = new Run(wanted);
			run = r;
			target = r.source.changes;
			attempt(r);
		}
		if (listenedSession != null && listenedSession.isClosed()) {
			listenedSession = null;
			LISTENED.clear(); // i tile in RAM di uno store chiuso non devono restare vivi
		}
		if (r == null) {
			return;
		}
		long now = millis();
		if (r.opened == null && !r.attempting && !r.permanent && now - r.failedAt
				>= (r.phase == ConsoleStatus.Phase.PORT_BUSY ? BUSY_RETRY_MILLIS : ERROR_RETRY_MILLIS)) {
			attempt(r);
		}
		if (r.opened != null) {
			r.source.publish(client, now);
		}
	}

	private static @Nullable Wanted wanted() {
		TeoeMapConfig c = TeoeMapConfig.get();
		MapSession s = LinkBinding.serverSession();
		if (!c.consoleEnabled || s == null || !LinkBinding.settings().active()) {
			return null;
		}
		return new Wanted(s, LinkBinding.settings().token(), c.consoleLan, c.consolePort);
	}

	private static void attempt(Run r) {
		r.attempting = true;
		executor().execute(() -> {
			try {
				if (!r.closed) {
					r.opened = open(r);
					r.phase = ConsoleStatus.Phase.OPEN;
				}
			} catch (BindException e) {
				if (r.phase != ConsoleStatus.Phase.PORT_BUSY) {
					TeoeMapClient.LOGGER.warn("Console web: porta {} occupata, si riprova", r.wanted.port());
				}
				r.phase = ConsoleStatus.Phase.PORT_BUSY;
			} catch (LinkageError e) {
				r.permanent = true;
				r.phase = ConsoleStatus.Phase.UNAVAILABLE;
				TeoeMapClient.LOGGER.warn("Console web non disponibile: questo Java non ha jdk.httpserver", e);
			} catch (Exception e) {
				if (r.phase != ConsoleStatus.Phase.UNAVAILABLE) {
					TeoeMapClient.LOGGER.warn("Console web non disponibile", e);
				}
				r.phase = ConsoleStatus.Phase.UNAVAILABLE;
			} finally {
				r.failedAt = millis();
				r.attempting = false;
			}
		});
	}

	/** Thread della console. */
	private static Opened open(Run r) throws Exception {
		List<String> ips = ConsoleCertificate.localIps();
		ConsoleCertificate cert = certificate(ips);
		boolean lan = r.wanted.lan();
		InetAddress bind = InetAddress.getByName(lan ? "0.0.0.0" : "127.0.0.1");
		ConsoleServer server = ConsoleServer.start(bind, r.wanted.port(), cert.sslContext(), r.wanted.token(), r.source,
				ConsoleBinding::millis);
		List<String> hosts = new ArrayList<>();
		if (lan) {
			String main = mainIp();
			if (main != null && ips.contains(main)) {
				hosts.add(main);
			}
			ips.stream().filter(ip -> !ip.equals(main)).forEach(hosts::add);
		}
		hosts.add("127.0.0.1");
		TeoeMapClient.LOGGER.info("Console web aperta ({}), certificato {}", r.wanted, cert.fingerprint());
		return new Opened(server, hosts, cert.fingerprint());
	}

	/** Il certificato dal file, o uno nuovo se quello non va più bene. Thread della console, file sul thread di IO. */
	private static ConsoleCertificate certificate(List<String> ips) throws Exception {
		Path file = FabricLoader.getInstance().getConfigDir().resolve(CERTIFICATE_FILE);
		byte[] saved = await(SessionManager.io().submit(() -> ConsoleCertificate.read(file)));
		ConsoleCertificate old = null;
		if (saved != null) {
			try {
				old = ConsoleCertificate.decode(saved);
			} catch (Exception e) {
				TeoeMapClient.LOGGER.warn("Certificato della console illeggibile: rinominato in {}.corrupt",
						CERTIFICATE_FILE, e);
				await(SessionManager.io().run(() -> ConsoleCertificate.setAside(file)));
			}
		}
		Instant now = Instant.now();
		if (old != null && old.usable(ips, now)) {
			return old;
		}
		ConsoleCertificate fresh = ConsoleCertificate.create(ips, old == null ? List.of() : old.ips(), now);
		byte[] bytes = fresh.encode();
		await(SessionManager.io().run(() -> ConsoleCertificate.write(file, bytes)));
		return fresh;
	}

	private static <T> T await(CompletableFuture<T> f) throws Exception {
		try {
			return f.get(IO_WAIT_SEC, TimeUnit.SECONDS);
		} catch (ExecutionException e) {
			throw e.getCause() instanceof Exception cause ? cause : e;
		}
	}

	/** L'IPv4 con cui questo PC esce in rete, {@code null} se non c'è: {@code connect} di un UDP non manda nulla. */
	private static @Nullable String mainIp() {
		try (DatagramSocket s = new DatagramSocket()) {
			s.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{(byte) 192, 0, 2, 1}), 9));
			return s.getLocalAddress().getHostAddress();
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/** Chiude {@code r} sul thread della console, dopo un avvio ancora in corso. */
	private static CompletableFuture<Void> close(Run r) {
		if (run == r) {
			run = null;
			target = null;
		}
		return CompletableFuture.runAsync(() -> {
			r.closed = true;
			Opened o = r.opened;
			if (o != null) {
				r.opened = null;
				o.server().close();
				TeoeMapClient.LOGGER.info("Console web chiusa");
			}
		}, executor());
	}

	private static ExecutorService executor() {
		ExecutorService e = executor;
		if (e == null) {
			e = Executors.newSingleThreadExecutor(task -> {
				Thread t = new Thread(task, THREAD_NAME);
				t.setDaemon(true);
				return t;
			});
			executor = e;
		}
		return e;
	}

	/** {@code CLIENT_STOPPING}: chiude la console aspettando al più {@value #STOP_WAIT_MILLIS} ms. */
	static void stop() {
		stopped = true;
		Run r = run;
		if (r == null) {
			return;
		}
		try {
			close(r).get(STOP_WAIT_MILLIS, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (ExecutionException | TimeoutException e) {
			TeoeMapClient.LOGGER.debug("Console web non chiusa in tempo", e);
		}
	}

	private static long millis() {
		return System.nanoTime() / 1_000_000L;
	}

	// ------------------------------------------------------------------ config (render thread)

	/** La riga di stato del gruppo <i>Console web</i>, dalle opzioni salvate. */
	public static LinkStatus.Line statusLine() {
		TeoeMapConfig c = TeoeMapConfig.get();
		int port = c.consolePort;
		Run r = run;
		if (r != null) {
			Opened o = r.opened;
			return ConsoleStatus.line(o == null ? ConsoleStatus.Snapshot.of(r.phase, port)
					: new ConsoleStatus.Snapshot(ConsoleStatus.Phase.OPEN, o.server().port(), o.hosts(), o.fingerprint(),
							o.server().sessions()));
		}
		return ConsoleStatus.line(ConsoleStatus.Snapshot.of(!c.consoleEnabled ? ConsoleStatus.Phase.OFF
				: !LinkBinding.settings().active() ? ConsoleStatus.Phase.NO_SHARING : ConsoleStatus.Phase.WAITING, port));
	}

	/** Gli accessi aperti. */
	public static int sessions() {
		Run r = run;
		Opened o = r == null ? null : r.opened;
		return o == null ? 0 : o.server().sessions();
	}

	/** <i>Chiudi gli accessi</i>: subito, senza riavviare la console. */
	public static void closeSessions() {
		Run r = run;
		Opened o = r == null ? null : r.opened;
		if (o != null) {
			o.server().closeSessions();
		}
	}

	// ------------------------------------------------------------------ dati

	/** I dati di una sessione: il main thread li pubblica, i thread del server li leggono. */
	private static final class Source implements ConsoleSource {
		private static final String SELF = "self";
		private final MapSession session;
		// Numeri da un punto casuale: quelli di un'altra console non valgono mai qui.
		final TileChanges changes = new TileChanges(LinkCrypto.randomLong() >>> 14);
		private volatile @Nullable ConsoleState state;
		private volatile Strings strings = new Strings("en", Map.of());

		// Solo main thread.
		private long publishedAt = Long.MIN_VALUE;
		private @Nullable Language language;
		private @Nullable HiddenMask mask;
		private boolean ready;
		private String paletteSignature = "";
		private ColorPalette palette = ColorPalette.defaults();
		private HiddenFilter filter = new HiddenFilter(HiddenMask.EMPTY);
		private final ConsoleQueues.Versions queues = new ConsoleQueues.Versions(LinkCrypto.randomLong() >>> 14);

		Source(MapSession session) {
			this.session = session;
		}

		@Override
		public @Nullable ConsoleState state() {
			return state;
		}

		@Override
		public CompletableFuture<TileSnapshot> load(TileRef tile) {
			return session.storage().dimension(tile.dim()).loadTile(tile.key());
		}

		@Override
		public TileChanges changes() {
			return changes;
		}

		@Override
		public Strings strings() {
			return strings;
		}

		/** Passa al main thread (WP-139). Se il task si perde o arriva tardi, chi aspetta smette da solo. */
		@Override
		public CompletableFuture<GoalMessage.Outcome> goal(String player, GoalMessage.Goal goal) {
			CompletableFuture<GoalMessage.Outcome> outcome = new CompletableFuture<>();
			Minecraft.getInstance().execute(() -> {
				if (outcome.isDone()) {
					return; // la pagina ha già avuto TIMEOUT: non si accoda in ritardo
				}
				try {
					if (LinkBinding.serverSession() == session) {
						LinkBinding.sendGoal(player.equals(SELF) ? null : Long.parseUnsignedLong(player, 16), goal, outcome);
					} else {
						outcome.complete(GoalMessage.Outcome.of(GoalMessage.Result.NOT_READY));
					}
				} catch (RuntimeException e) {
					outcome.completeExceptionally(e);
				}
			});
			return outcome;
		}

		@Override
		public CompletableFuture<GoalMessage.Outcome> command(String player, GoalMessage.Order order,
				Consumer<GoalMessage.Outcome> later) {
			CompletableFuture<GoalMessage.Outcome> first = new CompletableFuture<>();
			Minecraft.getInstance().execute(() -> {
				if (first.isDone()) {
					return; // la pagina ha già avuto TIMEOUT: non si esegue in ritardo
				}
				try {
					if (LinkBinding.serverSession() == session) {
						boolean[] answered = new boolean[1];
						LinkBinding.consoleCommand(player.equals(SELF) ? null : Long.parseUnsignedLong(player, 16), order, a -> {
							if (answered[0]) {
								later.accept(a.outcome());
							} else {
								answered[0] = true;
								first.complete(a.outcome());
							}
						});
					} else {
						first.complete(GoalMessage.Outcome.of(GoalMessage.Result.NOT_READY));
					}
				} catch (RuntimeException e) {
					first.completeExceptionally(e);
				}
			});
			return first;
		}

		/** Main thread, a ogni tick: una nuova istantanea ogni {@value #PUBLISH_MILLIS} ms. */
		void publish(Minecraft client, long now) {
			if (publishedAt != Long.MIN_VALUE && now - publishedAt < PUBLISH_MILLIS) {
				return;
			}
			publishedAt = now;
			Language lang = Language.getInstance();
			if (lang != language) {
				language = lang;
				strings = new Strings(client.getLanguageManager().getSelected().replaceAll("_.*", ""),
						ConsoleStrings.texts(lang::getOrDefault));
			}
			boolean areasReady = MapSession.current().orElse(null) == session && HiddenAreas.ready();
			HiddenMask m = HiddenAreas.mask();
			String signature = TeoeMapConfig.get().paletteSignature();
			boolean changed = m != mask || areasReady != ready || !signature.equals(paletteSignature);
			if (changed) {
				if (!signature.equals(paletteSignature)) {
					paletteSignature = signature;
					palette = TeoeMapConfig.get().palette();
				}
				mask = m;
				ready = areasReady;
				filter = new HiddenFilter(m);
				queues.reset();
			}
			List<DimKey> dims;
			try {
				dims = listen(session);
			} catch (IllegalStateException e) {
				return; // storage appena chiuso: al prossimo tick la console si chiude
			}
			TeoeMapConfig c = TeoeMapConfig.get();
			state = new ConsoleState(session.worldId().id(), areasReady, filter, palette,
					new ConsoleState.Overlay(c.overlayNetherAlpha, c.overlayInset),
					new ConsoleState.Defaults(c.navSpiralTurns, c.navSpiralGap, c.navRowGap), dims, players(client));
			if (changed) {
				changes.reset(); // dopo la pubblicazione (contratto di ConsoleSource)
			}
		}

		private List<ConsoleState.Player> players(Minecraft client) {
			List<ConsoleState.Player> out = new ArrayList<>();
			LocalPlayer p = client.player;
			DimKey dim = session.activeDim();
			if (p != null && dim != null) {
				out.add(new ConsoleState.Player(SELF, client.getUser().getName(), true, dim, p.getX(), p.getZ(),
						Mth.wrapDegrees(p.getYRot()), LinkBinding.activity(dim, p),
						queues.of(SELF, LinkBinding.ownQueues())));
			}
			Map<Long, QueueShare.Queues> others = LinkBinding.otherQueues();
			for (OtherPlayers.Player o : LinkBinding.otherPlayers()) {
				String id = Long.toHexString(o.id());
				out.add(new ConsoleState.Player(id, o.name(), false, o.dim(), o.x(), o.z(), o.yaw(),
						o.activity(), queues.of(id, others.get(o.id()))));
			}
			queues.retain(out.stream().map(ConsoleState.Player::id).collect(Collectors.toSet()));
			return out;
		}
	}

	/**
	 * Le dimensioni mostrate che hanno dati, ognuna con il listener dei tile cambiati: uno solo per store, anche se la
	 * console si chiude e riapre nella stessa sessione (uno store non ha un modo per toglierlo).
	 */
	private static List<DimKey> listen(MapSession session) {
		if (listenedSession != session) {
			listenedSession = session;
			LISTENED.clear();
		}
		Set<DimKey> withData = session.linkStore().dimensions();
		List<DimKey> out = new ArrayList<>();
		for (DimKey dim : ConsoleState.SHOWN) {
			if (!withData.contains(dim)) {
				continue;
			}
			out.add(dim);
			DimensionStore store = session.storage().dimension(dim);
			DimensionStore before = LISTENED.put(dim, store);
			if (before != store) {
				store.addListener(key -> {
					TileChanges c = target;
					if (c != null) {
						c.changed(new TileRef(dim, key));
					}
				});
				TileChanges c = target;
				if (before != null && c != null) {
					c.reset(); // dimensione svuotata (/teoemap wipe): store nuovo
				}
			}
		}
		return out;
	}
}
