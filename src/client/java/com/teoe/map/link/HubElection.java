package com.teoe.map.link;

import com.teoe.map.core.LanAddresses;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Closeable;
import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.StandardProtocolFamily;
import java.nio.channels.ServerSocketChannel;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.random.RandomGenerator;

/**
 * Ricerca dell'hub ed elezione (WP-116, guida §7.1): ogni istanza con la condivisione accesa trova l'hub o lo diventa,
 * sullo stesso PC ({@link Mode#LOCAL}) o in LAN ({@link Mode#LAN}); è il {@link HubLocator} del peer (WP-115).
 * <p>
 * Macchina a stati <i>cerco → peer / hub → cerco</i>, con <i>non disponibile</i> per gli errori di rete:
 * <ul>
 *   <li><b>Modo locale:</b> l'elezione è il solo tentativo di aprire {@code 127.0.0.1:<porta>}: riuscito → hub,
 *   porta occupata → peer di {@code 127.0.0.1:<porta>}. Subito all'avvio, dopo un ritardo casuale (fino a
 *   {@link Timing#jitterMillis}) dopo la perdita dell'hub. Niente UDP.</li>
 *   <li><b>Modo LAN:</b> ascolto degli annunci ({@link HubAnnouncement}) per {@link Timing#listenMillis} più il
 *   ritardo casuale; il primo annuncio valido e verificato → peer dell'indirizzo da cui arriva; nessuno → si apre
 *   {@code 0.0.0.0:<porta>}, solo IPv4 (riuscito → hub che si annuncia ogni {@link Timing#announceMillis}; occupata → peer di
 *   {@code 127.0.0.1}). Un hub che sente l'annuncio di un hub con la precedenza ({@link HubAnnouncement#outranks})
 *   lo verifica, chiude il proprio e ne diventa peer: i suoi peer perdono la connessione e rifanno la ricerca.</li>
 *   <li><b>Verifica</b> (WP-141, {@link Network#probe}): la firma di un annuncio non dice quando è stato mandato né da
 *   chi, quindi prima di seguirlo si controlla che a quell'indirizzo risponda adesso quell'hub. Una alla volta, al più
 *   {@link Timing#probeMillis}; intanto lo stato non cambia e gli altri annunci si ignorano. Un hub che non la supera, o
 *   che poi rifiuta il peer ({@link #hubRejected}), si ignora per {@value #IGNORE_FIRST_MILLIS} ms la prima volta e per
 *   {@value #IGNORE_NEXT_MILLIS} dalla seconda di fila.</li>
 *   <li><b>Indirizzi</b> (WP-142): un annuncio che non viene dalla rete locale o da {@code 100.64.0.0/10}
 *   ({@link LanAddresses#isLocalOrShared}) si ignora prima della verifica.</li>
 *   <li><b>Hub di questa istanza:</b> si avvia con {@link HubStarter} dal {@link ServerSocket} già aperto e ci si
 *   collega a sé come peer ({@link #currentHub()} = {@code 127.0.0.1:<porta>}).</li>
 *   <li><b>Errori</b> (multicast non disponibile, nessuna interfaccia, errore del socket, hub che non parte, porta
 *   occupata da un altro programma): stato {@link State#UNAVAILABLE} con il motivo, nuovo tentativo dopo
 *   {@link Timing#retryMillis}; mai eccezioni verso chi chiama. La porta occupata da un altro programma si riconosce
 *   così: {@value #MAX_QUICK_LOSSES} perdite di fila dell'hub di {@code 127.0.0.1} entro
 *   {@link Timing#quickLossMillis} dal collegamento, senza riuscire ad aprire la porta in mezzo.</li>
 * </ul>
 * <b>Thread:</b> la macchina a stati gira solo sul thread {@value #THREAD_NAME} ({@link #start()}), che ascolta anche
 * gli annunci; la verifica sta su {@value HubProbe#THREAD_NAME} e accoda l'esito. {@link #currentHub()},
 * {@link #hubLost}, {@link #hubRejected}, {@link #status()} e {@link #close()} si chiamano da qualunque thread e non
 * bloccano: {@code hubLost} e {@code hubRejected} accodano, lo stato pubblicato è un'istantanea {@code volatile}. Il listener
 * dello stato è chiamato sul thread dell'elezione. Nei test la si fa avanzare con {@link #runOnce(int)} e un orologio
 * e una rete finti.
 */
public final class HubElection implements HubLocator, AutoCloseable {
	public static final String THREAD_NAME = "teoe-map-discovery";
	/** Perdite rapide di fila dell'hub di {@code 127.0.0.1} dopo le quali la porta si considera di un altro programma. */
	public static final int MAX_QUICK_LOSSES = 3;
	/** Quanto si ignora un hub annunciato dopo la prima verifica fallita, e dopo le altre di fila (WP-141). */
	static final long IGNORE_FIRST_MILLIS = 5_000;
	static final long IGNORE_NEXT_MILLIS = 60_000;
	/** Hub ignorati ricordati al massimo: oltre si dimentica quello fallito da più tempo. */
	static final int MAX_IGNORED = 32;

	private static final Logger LOG = LoggerFactory.getLogger("teoe_map/link");
	private static final InetAddress LOOPBACK = HubDiscovery.ipv4(127, 0, 0, 1);

	public enum Mode {
		/** Solo questo PC: hub su {@code 127.0.0.1}, niente UDP. */
		LOCAL,
		/** LAN: hub su {@code 0.0.0.0}, annunci multicast. */
		LAN
	}

	public enum State {
		/** Ricerca in corso (ascolto degli annunci o attesa del tentativo sulla porta). */
		SEARCHING,
		/** Collegati (o da collegare) all'hub di un'altra istanza. */
		PEER,
		/** Questa istanza è l'hub. */
		HUB,
		/** Errore di rete: motivo in {@link Status#problem()}, nuovo tentativo più tardi. */
		UNAVAILABLE,
		/** Elezione chiusa. */
		CLOSED
	}

	/** Motivo dello stato {@link State#UNAVAILABLE} (per il messaggio del WP-117). */
	public enum Problem {
		/** Porta TCP occupata da un altro programma (o da un'istanza con un altro token). */
		PORT_BUSY,
		/** Multicast non disponibile o nessuna interfaccia di rete (solo LAN). */
		MULTICAST,
		/** Altro errore di rete (apertura della porta, avvio dell'hub). */
		NETWORK
	}

	/**
	 * Istantanea dello stato: {@code hub} non è {@code null} solo in {@link State#PEER} e {@link State#HUB}.
	 *
	 * @param announced {@code hub} è di un'altra istanza trovata con un annuncio in LAN (WP-141), non il
	 *                  {@code 127.0.0.1} della porta occupata né l'hub di questa istanza
	 */
	public record Status(State state, @Nullable InetSocketAddress hub, @Nullable Problem problem, @Nullable String detail,
			boolean announced) {
		public Status(State state, @Nullable InetSocketAddress hub, @Nullable Problem problem, @Nullable String detail) {
			this(state, hub, problem, detail, false);
		}
	}

	/** Esito della verifica di un hub annunciato (WP-141); {@code failure} {@code null} = è lui. */
	public record ProbeResult(LinkListener.@Nullable Reason failure, String detail) {
		public static final ProbeResult OK = new ProbeResult(null, "");
	}

	/** Una verifica in corso. */
	public interface Probe extends Closeable {
		/** La interrompe senza aspettare; un esito che arriva dopo si scarta. */
		@Override
		void close();
	}

	/** Avvia l'hub (WP-115: {@code LinkHub}) da una porta già aperta; chiudere il risultato chiude porta e peer. */
	@FunctionalInterface
	public interface HubStarter {
		AutoCloseable start(ServerSocket bound) throws IOException;
	}

	/** Orologio: monotono per le attese, di sistema per l'istante di nascita dell'hub (confrontato tra i PC). */
	public interface Clock {
		Clock SYSTEM = new Clock() {
			@Override
			public long monotonicMillis() {
				return System.nanoTime() / 1_000_000L;
			}

			@Override
			public long wallMillis() {
				return System.currentTimeMillis();
			}
		};

		long monotonicMillis();

		long wallMillis();
	}

	/** La rete vista dall'elezione; nei test un falso. */
	public interface Network {
		/** Apre la porta dell'hub ({@code 127.0.0.1} o {@code 0.0.0.0}); {@link BindException} se è occupata. */
		ServerSocket openHubPort(Mode mode, int port) throws IOException;

		/** Apre l'ascolto degli annunci (solo LAN). */
		AnnouncementReceiver openReceiver(int udpPort) throws IOException;

		/** Apre l'invio degli annunci (solo LAN). */
		AnnouncementSender openSender(int udpPort) throws IOException;

		/**
		 * Comincia a verificare che in {@code hub} risponda adesso l'hub {@code hubId} (WP-141) e torna subito.
		 *
		 * @param timeoutMillis tempo massimo di ogni attesa; quello in tutto lo conta l'elezione
		 * @param done          riceve l'esito una volta, da qualunque thread
		 */
		Probe probe(InetSocketAddress hub, long hubId, int timeoutMillis, Consumer<ProbeResult> done);
	}

	/** Annunci in arrivo: in gioco {@link HubDiscovery}. */
	public interface AnnouncementReceiver extends Closeable {
		/** Aspetta al più {@code timeoutMs} un annuncio valido; {@code null} se non ne arriva nessuno. */
		@Nullable Received receive(int timeoutMs) throws IOException;

		@Override
		void close();
	}

	/** Annunci in uscita: in gioco {@link HubAnnouncer}. */
	public interface AnnouncementSender extends Closeable {
		void send(HubAnnouncement announcement) throws IOException;

		@Override
		void close();
	}

	/** Un annuncio valido e l'indirizzo da cui è arrivato. */
	public record Received(HubAnnouncement announcement, InetAddress from) {
	}

	/** I tempi dell'elezione (ms); {@link #DEFAULT} in gioco, più brevi nei test. */
	public record Timing(long listenMillis, long jitterMillis, long announceMillis, long retryMillis,
			long quickLossMillis, int probeMillis, int tickMillis) {
		public static final Timing DEFAULT = new Timing(2_000, 1_000, 1_000, 30_000, 10_000, 2_000, 100);

		public Timing {
			if (listenMillis < 0 || jitterMillis < 0 || announceMillis <= 0 || retryMillis <= 0 || quickLossMillis < 0
					|| probeMillis <= 0 || tickMillis <= 0) {
				throw new IllegalArgumentException("tempi non validi");
			}
		}
	}

	/** Un hub annunciato: indirizzo e id insieme, perché chi ripete un annuncio può fingersi un indirizzo vero. */
	private record Candidate(InetSocketAddress addr, long hubId) {
	}

	/** La verifica in corso. */
	private static final class Probing {
		final Candidate candidate;
		final long deadline;
		@Nullable Probe probe;

		Probing(Candidate candidate, long deadline) {
			this.candidate = candidate;
			this.deadline = deadline;
		}
	}

	/** Verifiche fallite di fila di un {@link Candidate} e fino a quando si ignora. */
	private record Ignored(int failures, long until) {
	}

	private final Mode mode;
	private final int port;
	private final long instanceId;
	private final HubStarter starter;
	private final Network net;
	private final Clock clock;
	private final RandomGenerator random;
	private final Timing timing;
	private final InetSocketAddress localHub;

	/** Quello che arriva dagli altri thread, da elaborare sul thread dell'elezione (riceve l'istante di adesso). */
	private final ConcurrentLinkedQueue<LongConsumer> events = new ConcurrentLinkedQueue<>();
	private final Object lifecycle = new Object();
	private volatile Status status = new Status(State.SEARCHING, null, null, null);
	private volatile Consumer<Status> listener = s -> {
	};
	private volatile Consumer<InetSocketAddress> unreachableListener = a -> {
	};
	private volatile boolean closed;
	private @Nullable Thread thread; // sotto lifecycle
	private boolean cleaned; // sotto lifecycle

	// Solo thread dell'elezione.
	private State state = State.SEARCHING;
	private boolean begun;
	/** Già scritto il warning di un annuncio da un indirizzo non ammesso (WP-142). */
	private boolean warnedAddress;
	private long deadline;
	private @Nullable ServerSocket hubSocket;
	private @Nullable AutoCloseable hub;
	private long birthMillis;
	private long counter;
	private @Nullable AnnouncementReceiver receiver;
	private @Nullable AnnouncementSender sender;
	private @Nullable InetSocketAddress peerHub;
	private long peerSince;
	/** L'hub annunciato di cui si è peer; {@code null} per {@code 127.0.0.1} da porta occupata. */
	private @Nullable Candidate peerCandidate;
	private @Nullable Probing probing;
	/** Dal fallito da più tempo al più recente. */
	private final Map<Candidate, Ignored> ignored = new LinkedHashMap<>();
	private int quickLosses;

	/** Elezione in gioco: rete vera, orologio di sistema, tempi {@link Timing#DEFAULT}. {@code token} non vuoto. */
	public HubElection(Mode mode, int port, long instanceId, String token, HubStarter starter) {
		this(mode, port, instanceId, starter, systemNetwork(requireToken(token)), Clock.SYSTEM, new SplittableRandom(),
				Timing.DEFAULT);
	}

	public HubElection(Mode mode, int port, long instanceId, HubStarter starter, Network net, Clock clock,
			RandomGenerator random, Timing timing) {
		if (port < 1 || port > 0xFFFE) {
			throw new IllegalArgumentException("porta fuori intervallo (la UDP è la successiva): " + port);
		}
		this.mode = Objects.requireNonNull(mode, "mode");
		this.port = port;
		this.instanceId = instanceId;
		this.starter = Objects.requireNonNull(starter, "starter");
		this.net = Objects.requireNonNull(net, "net");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.random = Objects.requireNonNull(random, "random");
		this.timing = Objects.requireNonNull(timing, "timing");
		this.localHub = new InetSocketAddress(LOOPBACK, port);
	}

	/** La rete vera: porta TCP, {@link HubDiscovery} e {@link HubAnnouncer} con il token. */
	public static Network systemNetwork(String token) {
		return new Network() {
			@Override
			public ServerSocket openHubPort(Mode mode, int port) throws IOException {
				// In LAN solo IPv4 (WP-142): un ServerSocket normale accetta anche IPv6, che può essere pubblico.
				ServerSocket s = mode == Mode.LOCAL ? new ServerSocket()
						: ServerSocketChannel.open(StandardProtocolFamily.INET).socket();
				try {
					s.bind(mode == Mode.LOCAL ? new InetSocketAddress(LOOPBACK, port) : new InetSocketAddress(port));
					return s;
				} catch (IOException | RuntimeException e) {
					s.close();
					throw e;
				}
			}

			@Override
			public AnnouncementReceiver openReceiver(int udpPort) throws IOException {
				return new HubDiscovery(udpPort, token);
			}

			@Override
			public AnnouncementSender openSender(int udpPort) throws IOException {
				return new HubAnnouncer(udpPort, token);
			}

			@Override
			public Probe probe(InetSocketAddress hub, long hubId, int timeoutMillis, Consumer<ProbeResult> done) {
				return HubProbe.start(hub, hubId, token, timeoutMillis, done);
			}
		};
	}

	private static String requireToken(String token) {
		if (token == null || token.isEmpty()) {
			throw new IllegalArgumentException("token vuoto: condivisione spenta");
		}
		return token;
	}

	public Mode mode() {
		return mode;
	}

	public int port() {
		return port;
	}

	public long instanceId() {
		return instanceId;
	}

	/** Lo stato attuale (istantanea). */
	public Status status() {
		return status;
	}

	/** Listener dei cambi di stato, chiamato sul thread dell'elezione; veloce e senza attese. */
	public void setStatusListener(Consumer<Status> listener) {
		this.listener = Objects.requireNonNull(listener, "listener");
	}

	/**
	 * Listener degli hub annunciati che non superano la verifica (WP-141), chiamato sul thread dell'elezione dalla
	 * seconda volta di fila: con la prima, un hub chiuso subito dopo il suo ultimo annuncio darebbe un avviso falso.
	 */
	public void setUnreachableListener(Consumer<InetSocketAddress> listener) {
		this.unreachableListener = Objects.requireNonNull(listener, "listener");
	}

	@Override
	public @Nullable InetSocketAddress currentHub() {
		return status.hub();
	}

	@Override
	public void hubLost(InetSocketAddress hub) {
		if (hub != null && !closed) {
			events.add(now -> onLost(hub, now));
		}
	}

	@Override
	public void hubRejected(InetSocketAddress hub) {
		if (hub != null && !closed) {
			events.add(now -> onRejected(hub, now));
		}
	}

	/** Avvia il thread {@value #THREAD_NAME} (una volta sola). */
	public void start() {
		synchronized (lifecycle) {
			if (closed || thread != null) {
				return;
			}
			Thread t = new Thread(this::loop, THREAD_NAME);
			t.setDaemon(true);
			thread = t;
			t.start();
		}
	}

	/**
	 * Chiude l'elezione senza bloccare: con il thread avviato chiude lui hub e socket (entro un
	 * {@link Timing#tickMillis}), altrimenti si chiude qui. Alla fine lo stato è {@link State#CLOSED}.
	 */
	@Override
	public void close() {
		synchronized (lifecycle) {
			closed = true;
			if (thread == null) {
				cleanup();
			} else {
				lifecycle.notifyAll();
			}
		}
	}

	private void loop() {
		try {
			while (!closed) {
				runOnce(timing.tickMillis());
			}
		} finally {
			synchronized (lifecycle) {
				cleanup();
			}
		}
	}

	/**
	 * Un passo della macchina a stati: aspetta al più {@code waitMs} un annuncio (o, senza UDP, aspetta e basta), poi
	 * elabora perdite dell'hub e scadenze. Lo chiama il thread dell'elezione; i test lo chiamano direttamente.
	 */
	void runOnce(int waitMs) {
		if (closed) {
			return;
		}
		try {
			if (!begun) {
				begun = true;
				begin(now(), false);
			}
			AnnouncementReceiver r = receiver;
			if (r != null) {
				Received got = null;
				try {
					got = r.receive(waitMs);
				} catch (IOException e) {
					if (!closed) {
						unavailable(Problem.MULTICAST, e.toString(), now());
					}
				}
				if (got != null && !closed) {
					onAnnouncement(got, now());
				}
			} else if (waitMs > 0) {
				pause(waitMs);
			}
			if (!closed) {
				tick(now());
			}
		} catch (RuntimeException e) {
			LOG.error("Errore inatteso nell'elezione dell'hub", e);
			if (!closed) {
				unavailable(Problem.NETWORK, e.toString(), now());
			}
		}
	}

	private void pause(int waitMs) {
		synchronized (lifecycle) {
			if (closed) {
				return;
			}
			try {
				lifecycle.wait(waitMs);
			} catch (InterruptedException e) {
				closed = true;
				Thread.currentThread().interrupt();
			}
		}
	}

	private long now() {
		return clock.monotonicMillis();
	}

	private void tick(long now) {
		LongConsumer event;
		while ((event = events.poll()) != null) {
			event.accept(now);
		}
		Probing p = probing;
		if (p != null && now >= p.deadline) {
			onProbed(p, new ProbeResult(LinkListener.Reason.TIMEOUT, "nessuna risposta valida in " + timing.probeMillis()
					+ " ms"), now);
		}
		switch (state) {
			case SEARCHING -> {
				// Con una verifica ancora in corso si aspetta quella (WP-141).
				if (now >= deadline && probing == null) {
					tryBecomeHub(now);
				}
			}
			case HUB -> {
				if (mode == Mode.LAN && now >= deadline) {
					announce(now);
				}
			}
			case UNAVAILABLE -> {
				if (now >= deadline) {
					begin(now, false);
				}
			}
			default -> {
			}
		}
	}

	/** Comincia una ricerca: all'avvio, dopo la perdita dell'hub ({@code afterLoss}) o dopo un errore. */
	private void begin(long now, boolean afterLoss) {
		cancelProbe();
		closeHub();
		peerHub = null;
		peerCandidate = null;
		long jitter = timing.jitterMillis() == 0 ? 0 : Math.floorMod(random.nextLong(), timing.jitterMillis() + 1);
		if (mode == Mode.LAN) {
			// Si riaprono a ogni ricerca: così si vedono le interfacce di rete di adesso.
			closeUdp();
			try {
				receiver = net.openReceiver(port + 1);
				sender = net.openSender(port + 1);
			} catch (IOException | RuntimeException e) {
				unavailable(Problem.MULTICAST, e.toString(), now);
				return;
			}
			deadline = now + timing.listenMillis() + jitter;
		} else {
			deadline = now + (afterLoss ? jitter : 0);
		}
		setState(State.SEARCHING, null, null, null);
		if (now >= deadline) {
			tryBecomeHub(now);
		}
	}

	private void tryBecomeHub(long now) {
		ServerSocket s;
		try {
			s = net.openHubPort(mode, port);
		} catch (BindException e) {
			// Porta già aperta: di un'istanza dello stesso PC (o di un altro programma: lo dicono le perdite rapide).
			becomePeer(localHub, null, now);
			return;
		} catch (IOException | RuntimeException e) {
			unavailable(Problem.NETWORK, e.toString(), now);
			return;
		}
		AutoCloseable h;
		try {
			h = starter.start(s);
		} catch (Exception e) {
			closeQuietly(s);
			unavailable(Problem.NETWORK, "avvio dell'hub: " + e, now);
			return;
		}
		hubSocket = s;
		hub = h;
		birthMillis = clock.wallMillis();
		counter = 0;
		quickLosses = 0;
		LOG.info("Condivisione: questa istanza è l'hub (porta {}, {})", port, mode);
		setState(State.HUB, localHub, null, null);
		if (mode == Mode.LAN) {
			announce(now);
		}
	}

	private void announce(long now) {
		deadline = now + timing.announceMillis();
		AnnouncementSender s = sender;
		if (s == null) {
			return;
		}
		try {
			s.send(new HubAnnouncement(instanceId, birthMillis, port, counter++));
		} catch (IOException | RuntimeException e) {
			unavailable(Problem.MULTICAST, e.toString(), now);
		}
	}

	private void onAnnouncement(Received r, long now) {
		HubAnnouncement a = r.announcement();
		if (a.hubId() == instanceId) {
			return; // il proprio annuncio (loopback del multicast)
		}
		if (!LanAddresses.isLocalOrShared(r.from())) {
			if (warnedAddress) {
				LOG.debug("Condivisione: ignorato un annuncio da {}", r.from());
			} else {
				warnedAddress = true;
				LOG.warn("Condivisione: ignorato un annuncio da {}: si seguono solo hub della rete locale (i prossimi si "
						+ "ignorano senza avviso)", r.from());
			}
			return;
		}
		boolean follow = switch (state) {
			// Finito l'ascolto non si comincia un'altra verifica: annunci falsi di continuo terrebbero ferma la ricerca.
			case SEARCHING -> now < deadline;
			case HUB -> a.outranks(new HubAnnouncement(instanceId, birthMillis, port, counter));
			default -> false;
		};
		if (follow && probing == null) {
			verify(new Candidate(new InetSocketAddress(r.from(), a.port()), a.hubId()), now);
		}
	}

	/** Comincia la verifica di {@code c}, se non è tra quelli ignorati (WP-141). */
	private void verify(Candidate c, long now) {
		Ignored i = ignored.get(c);
		if (i != null && now < i.until()) {
			return;
		}
		Probing p = new Probing(c, now + timing.probeMillis());
		probing = p;
		p.probe = net.probe(c.addr(), c.hubId(), timing.probeMillis(), result -> {
			if (!closed) {
				events.add(at -> onProbed(p, result, at));
			}
		});
	}

	private void onProbed(Probing p, ProbeResult result, long now) {
		if (probing != p) {
			return; // esito in ritardo: tempo scaduto o stato già cambiato
		}
		cancelProbe();
		if (result.failure() != null) {
			ignore(p.candidate, result.failure(), result.detail(), now);
			return;
		}
		ignored.remove(p.candidate);
		if (state == State.HUB) {
			LOG.info("Condivisione: c'è un hub con la precedenza ({}): chiudo il mio", p.candidate.addr());
			closeHub();
		}
		becomePeer(p.candidate.addr(), p.candidate, now);
	}

	private void cancelProbe() {
		Probing p = probing;
		probing = null;
		if (p != null && p.probe != null) {
			p.probe.close();
		}
	}

	/** {@code c} non ha superato la verifica, o ha rifiutato il peer: per un po' i suoi annunci si ignorano. */
	private void ignore(Candidate c, LinkListener.Reason reason, String detail, long now) {
		Ignored before = ignored.remove(c); // rimesso in fondo: l'ordine è quello dell'ultimo fallimento
		int failures = before == null ? 1 : before.failures() + 1;
		ignored.put(c, new Ignored(failures, now + (failures == 1 ? IGNORE_FIRST_MILLIS : IGNORE_NEXT_MILLIS)));
		if (ignored.size() > MAX_IGNORED) {
			ignored.remove(ignored.keySet().iterator().next());
		}
		if (failures > 1) {
			LOG.debug("Condivisione: hub annunciato {} ancora non verificato: {} ({})", c.addr(), detail, reason);
			try {
				unreachableListener.accept(c.addr());
			} catch (RuntimeException e) {
				LOG.warn("Listener degli hub non raggiungibili fallito", e);
			}
		} else if (reason == LinkListener.Reason.IO || reason == LinkListener.Reason.TIMEOUT) {
			LOG.warn("Condivisione: hub annunciato in {} ma non raggiungibile: {}. Se quel PC è acceso, il suo firewall deve "
					+ "lasciar passare la porta TCP {}", c.addr(), detail, c.addr().getPort());
		} else {
			LOG.warn("Condivisione: hub annunciato in {} non verificato, si ignora: {} ({})", c.addr(), detail, reason);
		}
	}

	/** @param candidate l'hub annunciato, {@code null} per {@code 127.0.0.1} da porta occupata */
	private void becomePeer(InetSocketAddress addr, @Nullable Candidate candidate, long now) {
		cancelProbe();
		peerHub = addr;
		peerSince = now;
		peerCandidate = candidate;
		if (candidate != null) {
			quickLosses = 0;
		}
		LOG.info("Condivisione: hub in {}", addr);
		setState(new Status(State.PEER, addr, null, null, candidate != null));
	}

	/** Un rifiuto da {@code 127.0.0.1} con la porta occupata non cambia nulla: lo stato dice proprio quello. */
	private void onRejected(InetSocketAddress addr, long now) {
		Candidate c = peerCandidate;
		if (state == State.PEER && c != null && addr.equals(peerHub)) {
			LOG.info("Condivisione: rifiutati dall'hub annunciato {}, nuova ricerca", addr);
			ignore(c, LinkListener.Reason.PROTOCOL, "ha rifiutato la connessione dopo la verifica", now);
			begin(now, true);
		}
	}

	private void onLost(InetSocketAddress addr, long now) {
		if (state == State.PEER && addr.equals(peerHub)) {
			boolean quick = now - peerSince < timing.quickLossMillis();
			quickLosses = peerCandidate == null && quick ? quickLosses + 1 : 0;
			if (quickLosses >= MAX_QUICK_LOSSES) {
				quickLosses = 0;
				unavailable(Problem.PORT_BUSY, "porta " + port + " occupata da un altro programma o da un'istanza con un altro token", now);
				return;
			}
			LOG.info("Condivisione: hub {} perso, nuova ricerca", addr);
			begin(now, true);
		} else if (state == State.HUB && addr.equals(localHub) && hubSocket != null && hubSocket.isClosed()) {
			LOG.warn("Condivisione: l'hub di questa istanza si è chiuso, nuova ricerca");
			begin(now, true);
		}
		// Altrimenti è una perdita vecchia (hub già cambiato): si ignora.
	}

	private void unavailable(Problem problem, String detail, long now) {
		cancelProbe();
		closeHub();
		closeUdp();
		peerHub = null;
		peerCandidate = null;
		deadline = now + timing.retryMillis();
		LOG.warn("Condivisione non disponibile ({}): {}; nuovo tentativo tra {} s", problem, detail,
				timing.retryMillis() / 1000);
		setState(State.UNAVAILABLE, null, problem, detail);
	}

	private void setState(State s, @Nullable InetSocketAddress hubAddr, @Nullable Problem problem, @Nullable String detail) {
		setState(new Status(s, hubAddr, problem, detail));
	}

	private void setState(Status next) {
		state = next.state();
		if (next.equals(status)) {
			return;
		}
		status = next;
		try {
			listener.accept(next);
		} catch (RuntimeException e) {
			LOG.warn("Listener dello stato della condivisione fallito", e);
		}
	}

	private void closeHub() {
		AutoCloseable h = hub;
		hub = null;
		if (h != null) {
			try {
				h.close();
			} catch (Exception e) {
				LOG.warn("Chiusura dell'hub fallita: {}", e.toString());
			}
		}
		ServerSocket s = hubSocket;
		hubSocket = null;
		if (s != null) {
			closeQuietly(s);
		}
	}

	private void closeUdp() {
		AnnouncementReceiver r = receiver;
		receiver = null;
		if (r != null) {
			r.close();
		}
		AnnouncementSender s = sender;
		sender = null;
		if (s != null) {
			s.close();
		}
	}

	/** Sotto lifecycle; una volta sola. */
	private void cleanup() {
		if (cleaned) {
			return;
		}
		cleaned = true;
		try {
			cancelProbe();
			closeHub();
			closeUdp();
		} catch (RuntimeException e) {
			LOG.warn("Chiusura dell'elezione fallita: {}", e.toString());
		}
		events.clear();
		setState(State.CLOSED, null, null, null);
	}

	private static void closeQuietly(ServerSocket s) {
		try {
			s.close();
		} catch (IOException ignored) {
			// niente da fare
		}
	}
}
