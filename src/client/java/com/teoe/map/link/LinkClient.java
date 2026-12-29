package com.teoe.map.link;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.link.LinkProtocol.HubInfo;
import com.teoe.map.link.LinkProtocol.Member;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/**
 * La condivisione tra istanze come la usa il gioco (WP-117, guida §7.1): un'elezione ({@link HubElection}, WP-116),
 * l'hub quando tocca a questa istanza ({@link LinkHub}, WP-115) e il peer ({@link LinkPeer}), con le stanze, l'uscita
 * delle classificazioni locali, i messaggi per la chat e lo stato per la riga della config. Java puro: il collante
 * con Minecraft ({@code session.LinkBinding}) gli passa un {@link Host} (main thread e chat).
 * <ul>
 *   <li><b>Avvio</b> ({@link #start()}): id dell'istanza casuale a ogni avvio, elezione e peer subito (anche nel menu
 *   principale, così l'hub esiste già); l'hub parte dentro {@link HubElection.HubStarter} dal {@code ServerSocket} già
 *   aperto dall'elezione. Una nuova config si applica chiudendo questo oggetto e creandone un altro.</li>
 *   <li><b>Stanze:</b> {@link #enterRoom} al JOIN di un server (mai in singleplayer: {@link #roomFor}),
 *   {@link #leaveRoom} al DISCONNECT, prima della chiusura dello storage; {@link #resync} rientra nella stanza e rifà
 *   la sincronizzazione (dopo un import da XaeroPlus).</li>
 *   <li><b>Uscita:</b> {@link #offerCell} solo con le classificazioni locali (dal sink della sessione); la coda
 *   limitata è quella del peer ({@link LinkPeer.Options#maxPendingCells()}), senza allocazioni per cella.</li>
 *   <li><b>Posizioni</b> (WP-118): {@link #tickPosition} a ogni tick manda la posizione del giocatore quando serve
 *   ({@link PositionSender}); quelle degli altri membri vanno, dal thread di rete, in {@link OtherPlayers}
 *   ({@link #otherPlayers()}).</li>
 *   <li><b>Code di navigazione</b> (WP-145): {@link #queuesChanged} segna una modifica e {@link #tickQueues} manda
 *   quello che serve ({@link QueueSender}); quelle degli altri membri vanno, dal thread di rete, in {@link OtherQueues}
 *   ({@link #otherQueues()}).</li>
 *   <li><b>Goal dalla console</b> (WP-139): {@link #sendGoal} chiede a un'altra istanza di accodarne uno e dà l'esito; le
 *   richieste delle altre passano da {@link GoalLimit} sul thread di rete e poi da {@link Host#goal}.</li>
 *   <li><b>Comandi del Goal Manager</b> (WP-146): lo stesso con {@link #sendCommand} e {@link Host#command}; un comando
 *   che richiede un calcolo ha due esiti, {@code PLANNING} e poi quello definitivo.</li>
 *   <li><b>Messaggi</b> ({@link Notice}): solo ai cambi di stato e solo dentro un server (fuori finiscono nel log);
 *   all'ingresso in un server un problema in corso (token, versione, rete) si ripete una volta. Le entrate e le uscite
 *   dalla stanza si annunciano quando i membri restano fermi per {@value #MEMBERS_SETTLE_MILLIS} ms: un'istanza che
 *   rientra (riconnessione, sincronizzazione dopo un import) non fa comparire "uscito" ed "entrato".</li>
 * </ul>
 * <b>Thread:</b> i metodi pubblici e lo stato si usano solo dal main thread; le callback del peer (thread di rete) e
 * dell'elezione (thread dell'elezione) passano al main thread con {@link Host#execute}. Dopo {@link #close()} gli
 * eventi in arrivo si ignorano.
 */
public final class LinkClient implements AutoCloseable {
	private static final Logger LOG = LoggerFactory.getLogger("teoe_map/link");

	/** Caratteri minimi del token: più corto (o vuoto) la condivisione resta ferma. */
	public static final int MIN_TOKEN_LENGTH = 16;
	/** Caratteri del token generato dal bottone della config. */
	public static final int TOKEN_LENGTH = 32;
	/** Caratteri massimi del token (campo della config). */
	public static final int MAX_TOKEN_LENGTH = 128;
	public static final int DEFAULT_PORT = 47321;
	/** Porte sotto 1024 riservate al sistema. */
	public static final int MIN_PORT = 1024;
	/** In LAN serve anche la UDP {@code porta + 1}. */
	public static final int MAX_PORT = 65534;
	/** Quanto devono restare fermi i membri della stanza prima di annunciare entrate e uscite. */
	static final long MEMBERS_SETTLE_MILLIS = 1_500;
	/** Al più un messaggio in questo tempo sugli hub trovati in LAN e non raggiungibili (WP-141). */
	static final long UNREACHABLE_NOTICE_MILLIS = 60_000;
	/**
	 * Oltre questo tempo dall'ultima verifica fallita il problema non è più in corso: un hub che si annuncia ancora si
	 * riprova ogni {@link HubElection#IGNORE_NEXT_MILLIS}, più l'attesa di un annuncio e la durata della verifica.
	 */
	static final long UNREACHABLE_ONGOING_MILLIS = HubElection.IGNORE_NEXT_MILLIS + 15_000;
	/** Quanto si aspetta l'esito di un goal mandato a un'altra istanza (WP-139). */
	public static final long GOAL_TIMEOUT_MILLIS = 5_000;
	/** Quanto si aspetta il secondo esito di un comando dopo {@code PLANNING} (WP-146). */
	public static final long PLANNING_TIMEOUT_MILLIS = 120_000;
	/** Prefisso delle chiavi dei messaggi in chat. */
	static final String CHAT = "teoe_map.link.chat.";
	/** Alfabeto del token generato: lettere e cifre senza quelle che si confondono (0/O, 1/l/I). */
	private static final String TOKEN_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

	/** Le opzioni della scheda <i>Condivisione</i> salvate. */
	public record Settings(boolean enabled, String token, boolean lan, int port) {
		public Settings {
			token = normalizeToken(token);
		}

		/** Accesa e con un token valido: la condivisione gira. */
		public boolean active() {
			return enabled && validToken(token) && port >= MIN_PORT && port <= MAX_PORT;
		}

		/** Mai il token nel log. */
		@Override
		public String toString() {
			return "Settings[enabled=" + enabled + ", token=" + token.length() + " caratteri, lan=" + lan + ", port="
					+ port + "]";
		}
	}

	/** Quello che serve dal gioco. */
	public interface Host {
		/** Esegue {@code task} sul main thread (in gioco {@code Minecraft.execute}). */
		void execute(Runnable task);

		/** Un messaggio per la chat; chiamato sul main thread. */
		void notice(Notice notice);

		/**
		 * Un goal mandato dalla console di un'altra istanza della stanza (WP-139); chiamato sul main thread.
		 *
		 * @param from il nome del suo giocatore nella stanza
		 */
		GoalMessage.Outcome goal(String from, GoalMessage.Goal goal);

		/**
		 * Un comando del Goal Manager di un'altra istanza della stanza (WP-146); chiamato sul main thread.
		 *
		 * @param reply riceve l'esito, sul main thread: uno, oppure {@code PLANNING} e più tardi quello definitivo
		 */
		void command(String from, GoalMessage.Order order, Consumer<Answer> reply);
	}

	/**
	 * L'esito di un comando (WP-146).
	 *
	 * @param task l'azione messa in coda, {@code null} se non lo è
	 */
	public record Answer(GoalMessage.Outcome outcome, @Nullable UUID task) {
		public static Answer of(GoalMessage.Result result) {
			return new Answer(GoalMessage.Outcome.of(result), null);
		}
	}

	/**
	 * Un goal o un comando mandato all'istanza {@code target}, in attesa dell'esito.
	 *
	 * @param command è un comando: può avere due esiti
	 * @param planning è già arrivato {@code PLANNING}
	 */
	private record Pending(long target, long deadline, boolean command, boolean planning, Consumer<Answer> outcome) {
	}

	/** Il tono di un messaggio in chat: {@code ERROR} va anche nel log. */
	public enum Tone {
		INFO,
		WARN,
		ERROR
	}

	/** Un messaggio per la chat: chiave di traduzione, tono e argomenti (testi e numeri). */
	public record Notice(String key, Tone tone, List<Object> args) {
		public Notice {
			Objects.requireNonNull(key, "key");
			Objects.requireNonNull(tone, "tone");
			args = List.copyOf(args);
		}

		Notice(String key, Tone tone, Object... args) {
			this(key, tone, List.of(args));
		}
	}

	/** Tempi e limiti di peer, hub ed elezione: {@link #DEFAULTS} in gioco, più brevi nei test. */
	public record Options(LinkPeer.Options peer, LinkHub.Options hub, HubElection.Timing election) {
		public static final Options DEFAULTS = new Options(LinkPeer.Options.DEFAULTS, LinkHub.Options.DEFAULTS,
				HubElection.Timing.DEFAULT);
	}

	private static volatile @Nullable String machineName;

	private final Settings settings;
	private final String playerName;
	private final Host host;
	private final LongSupplier clock;
	private final long instanceId;
	private final HubElection election;
	private final LinkPeer peer;
	/** Le posizioni degli altri membri (WP-118): scritte dal thread di rete e dal main thread, lette dal render thread. */
	private final OtherPlayers others = new OtherPlayers();
	/** Le code degli altri membri (WP-145), stesse regole di thread. */
	private final OtherQueues otherQueues = new OtherQueues();
	/**
	 * La stanza per il thread di rete (copia di {@link #room}): i {@code MEMBERS} di un'altra stanza ancora in viaggio
	 * non toccano {@link #others} e {@link #otherQueues}.
	 */
	private volatile @Nullable String netRoom;
	private final GoalLimit goalLimit = new GoalLimit(GoalLimit.MAX_ADDED);
	private final GoalLimit editLimit = new GoalLimit(GoalLimit.MAX_EDITS);

	// Solo main thread.
	private final PositionSender positionSender = new PositionSender();
	private final QueueSender queueSender = new QueueSender();
	private final Map<Long, Pending> pendingGoals = new HashMap<>();
	private HubElection.Status electionStatus = new HubElection.Status(HubElection.State.SEARCHING, null, null, null);
	private boolean started;
	private boolean closed;
	private boolean connected;
	private @Nullable HubInfo hub;
	private LinkListener.@Nullable Reason rejected;
	private @Nullable String room;
	private @Nullable LinkStore roomStore;
	/** Gli ultimi membri della stanza ricevuti; {@code null} prima della risposta dell'hub. */
	private @Nullable List<Member> members;
	/** I membri già annunciati in chat; {@code null} finché non si è annunciato l'ingresso nella stanza. */
	private @Nullable List<Member> reported;
	private long membersChangedAt;
	private boolean lostAnnounced;
	private HubElection.@Nullable Problem announcedProblem;
	private LinkListener.@Nullable Reason announcedReject;
	/** L'ultimo hub trovato in LAN che non supera la verifica (WP-141), e quando. */
	private @Nullable InetSocketAddress unreachable;
	private long unreachableAt;
	/** Gli hub già annunciati in chat come non raggiungibili. */
	private final Set<InetSocketAddress> unreachableAnnounced = new HashSet<>();
	private @Nullable Long unreachableNoticeAt;

	/**
	 * @param settings   opzioni salvate, {@link Settings#active()}
	 * @param playerName nome del giocatore di questa istanza (nel {@code JOIN} e nell'{@code HUB_INFO})
	 * @param clock      millisecondi monotoni (in gioco {@code System.nanoTime() / 1e6})
	 */
	public LinkClient(Settings settings, String playerName, Host host, Options options, LongSupplier clock) {
		if (!settings.active()) {
			throw new IllegalArgumentException("condivisione non attiva: " + settings);
		}
		this.settings = settings;
		this.playerName = Objects.requireNonNull(playerName, "playerName");
		this.host = Objects.requireNonNull(host, "host");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.instanceId = LinkCrypto.randomLong();
		String token = settings.token();
		HubElection.HubStarter starter = bound -> LinkHub.start(bound, token,
				new HubInfo(instanceId, playerName, machineName()), options.hub());
		this.election = new HubElection(settings.lan() ? HubElection.Mode.LAN : HubElection.Mode.LOCAL,
				settings.port(), instanceId, starter, HubElection.systemNetwork(token), HubElection.Clock.SYSTEM,
				new SplittableRandom(), options.election());
		this.peer = new LinkPeer(token, instanceId, election, new Listener(), options.peer());
	}

	// ------------------------------------------------------------------ parti pure

	/** Il token è abbastanza lungo per la condivisione. */
	public static boolean validToken(@Nullable String token) {
		return token != null && token.length() >= MIN_TOKEN_LENGTH;
	}

	/** Il token come si salva: senza spazi all'inizio e alla fine, al più {@value #MAX_TOKEN_LENGTH} caratteri. */
	public static String normalizeToken(@Nullable String token) {
		if (token == null) {
			return "";
		}
		String t = token.strip();
		return t.length() > MAX_TOKEN_LENGTH ? t.substring(0, MAX_TOKEN_LENGTH) : t;
	}

	/** Un carattere ammesso nel campo del token: ASCII stampabile senza spazio. */
	public static boolean tokenChar(int ch) {
		return ch > ' ' && ch < 0x7F;
	}

	/** Un token nuovo di {@value #TOKEN_LENGTH} caratteri (in gioco con {@code SecureRandom}). */
	public static String newToken(RandomGenerator random) {
		StringBuilder b = new StringBuilder(TOKEN_LENGTH);
		for (int i = 0; i < TOKEN_LENGTH; i++) {
			b.append(TOKEN_ALPHABET.charAt(random.nextInt(TOKEN_ALPHABET.length())));
		}
		return b.toString();
	}

	/**
	 * La stanza di una sessione: l'id del mondo in multiplayer, {@code null} in singleplayer (due mondi con lo stesso
	 * nome di cartella non sono lo stesso mondo).
	 */
	public static @Nullable String roomFor(String worldId, boolean singleplayer) {
		return singleplayer ? null : Objects.requireNonNull(worldId, "worldId");
	}

	/**
	 * Il nome di questo PC per l'{@code HUB_INFO}: può chiedere al DNS, quindi si chiama dal thread dell'elezione (mai
	 * dal main thread); il risultato resta in memoria.
	 */
	static String machineName() {
		String name = machineName;
		if (name != null) {
			return name;
		}
		try {
			name = InetAddress.getLocalHost().getHostName();
		} catch (Exception e) {
			name = null;
		}
		if (name == null || name.isBlank()) {
			name = System.getenv("COMPUTERNAME");
		}
		if (name == null || name.isBlank()) {
			name = System.getenv("HOSTNAME");
		}
		if (name == null || name.isBlank()) {
			name = "?";
		}
		machineName = name;
		return name;
	}

	// ------------------------------------------------------------------ ciclo di vita (main thread)

	public long instanceId() {
		return instanceId;
	}

	public Settings settings() {
		return settings;
	}

	/** Avvia elezione e peer (una volta sola). */
	public void start() {
		if (started || closed) {
			return;
		}
		started = true;
		election.setStatusListener(s -> host.execute(() -> onElection(s)));
		election.setUnreachableListener(a -> host.execute(() -> onHubUnreachable(a)));
		election.start();
		peer.start();
		LOG.info("Condivisione avviata: {} sulla porta {}, istanza {}", settings.lan() ? "LAN" : "solo questo PC",
				settings.port(), Long.toHexString(instanceId));
	}

	/** Chiude peer, hub ed elezione senza bloccare (l'hub lo chiude il thread dell'elezione). */
	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		netRoom = null;
		others.clear();
		otherQueues.clear();
		dropGoals();
		peer.close();
		election.close();
		LOG.info("Condivisione fermata");
	}

	/**
	 * Aspetta al più {@code millis} che l'elezione abbia chiuso hub e socket (alla chiusura del client: le altre
	 * istanze vedono subito la connessione chiusa). Dopo {@link #close()}.
	 *
	 * @return {@code true} se si è chiusa in tempo
	 */
	public boolean awaitClosed(long millis) {
		long deadline = System.nanoTime() + millis * 1_000_000L;
		while (election.status().state() != HubElection.State.CLOSED) {
			if (System.nanoTime() - deadline > 0) {
				return false;
			}
			try {
				Thread.sleep(5);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
		return true;
	}

	/**
	 * Entra nella stanza {@code worldId} (JOIN di un server): le celle e i tile ricevuti vanno in {@code store}. Un
	 * problema in corso (rete, token, versione) si ripete in chat una volta.
	 */
	public void enterRoom(String worldId, LinkStore store) {
		room = Objects.requireNonNull(worldId, "worldId");
		roomStore = Objects.requireNonNull(store, "store");
		members = null;
		reported = null;
		enterNetRoom(worldId);
		peer.join(worldId, playerName, store);
		if (electionStatus.state() == HubElection.State.UNAVAILABLE) {
			emit(unavailableNotice(electionStatus.problem()));
		} else if (rejected != null && !connected) {
			emit(rejectNotice(rejected));
		} else if (unreachable != null && clock.getAsLong() - unreachableAt < UNREACHABLE_ONGOING_MILLIS) {
			announceUnreachable(unreachable);
		}
	}

	/** Esce dalla stanza (DISCONNECT): si chiama prima di chiudere lo storage del mondo. */
	public void leaveRoom() {
		room = null;
		roomStore = null;
		members = null;
		reported = null;
		enterNetRoom(null);
		peer.leave();
	}

	/** La stanza per il thread di rete; le posizioni e le code della stanza di prima spariscono. */
	private void enterNetRoom(@Nullable String worldId) {
		netRoom = worldId;
		others.clear();
		otherQueues.clear();
		positionSender.reset();
		dropGoals();
	}

	/**
	 * Rientra nella stanza attuale e rifà la sincronizzazione (le celle importate da XaeroPlus non passano dal sink).
	 * Nessun effetto fuori da una stanza.
	 */
	public void resync() {
		String r = room;
		LinkStore store = roomStore;
		if (r != null && store != null) {
			peer.join(r, playerName, store);
			LOG.info("Condivisione: nuova sincronizzazione della stanza {}", r);
		}
	}

	/** La stanza attuale, {@code null} fuori da un server. */
	public @Nullable String room() {
		return room;
	}

	/** Una classificazione locale scritta nello store: va alle altre istanze della stanza (non blocca). */
	public void offerCell(DimKey dim, int cx, int cz, CellState state) {
		if (room != null && !closed) {
			peer.offerCell(dim, cx, cz, state.id());
		}
	}

	/**
	 * Ogni tick, con la posizione del giocatore (blocchi, yaw in gradi) e la sua attività (WP-135): la manda alla stanza quando serve
	 * ({@link PositionSender}); fuori da una stanza o da scollegati nulla.
	 */
	public void tickPosition(DimKey dim, double x, double z, float yaw, @Nullable PlayerActivity activity) {
		if (closed || room == null || !connected) {
			positionSender.reset();
			return;
		}
		PlayerPosition p = positionSender.next(new PlayerPosition(playerName, dim, x, z, yaw, activity),
				clock.getAsLong());
		if (p != null) {
			peer.sendPosition(p.encode());
		}
	}

	/**
	 * Gli altri giocatori della stanza da mostrare adesso (WP-118), già nella loro scivolata; vuota fuori da una stanza.
	 * Da qualunque thread (il render thread la legge a ogni frame).
	 */
	public List<OtherPlayers.Player> otherPlayers() {
		return others.players(clock.getAsLong());
	}

	/** Le code di navigazione di questa istanza sono cambiate (WP-145): il prossimo {@link #tickQueues} decide che cosa mandare. */
	public void queuesChanged() {
		queueSender.changed();
	}

	/**
	 * Ogni tick con le code caricate (WP-145): le manda alla stanza quando serve ({@link QueueSender}). Da soli nella
	 * stanza nulla: all'ingresso di un'altra istanza parte un completo.
	 *
	 * @param queues le code di adesso; si chiama solo se c'è qualcosa da mandare
	 */
	public void tickQueues(Supplier<QueueShare.Queues> queues) {
		List<Member> list = members;
		if (closed || room == null || !connected || list == null || list.size() < 2) {
			return;
		}
		QueueShare s = queueSender.next(queues, clock.getAsLong());
		if (s != null) {
			peer.sendQueues(s);
		}
	}

	/**
	 * Le code delle altre istanze della stanza (WP-145), id dell'istanza → code; manca chi non le ha ancora mandate (o ha
	 * una versione precedente). Mappa e contenuto sono immutabili. Da qualunque thread, senza lock.
	 */
	public Map<Long, QueueShare.Queues> otherQueues() {
		return otherQueues.all();
	}

	/**
	 * Chiede all'istanza {@code target} della stanza di accodare {@code goal} (WP-139). {@code outcome} si completa sul main
	 * thread, al più dopo {@value #GOAL_TIMEOUT_MILLIS} ms: {@code TIMEOUT} se non arriva risposta, se si esce dalla stanza
	 * o se cade la connessione. Nessun nuovo tentativo.
	 */
	public void sendGoal(long target, GoalMessage.Goal goal, CompletableFuture<GoalMessage.Outcome> outcome) {
		send(target, id -> new GoalMessage.Request(id, goal), false, a -> outcome.complete(a.outcome()));
	}

	/**
	 * Chiede all'istanza {@code target} della stanza di eseguire {@code order} (WP-146). {@code outcome} riceve
	 * l'esito sul main thread, come in {@link #sendGoal}; se è {@code PLANNING} ne riceve poi un altro, al più dopo
	 * {@value #PLANNING_TIMEOUT_MILLIS} ms.
	 */
	public void sendCommand(long target, GoalMessage.Order order, Consumer<Answer> outcome) {
		send(target, id -> new GoalMessage.Command(id, order), true, outcome);
	}

	private void send(long target, LongFunction<GoalMessage> message, boolean command, Consumer<Answer> outcome) {
		if (otherMembers().stream().noneMatch(m -> m.id() == target)) {
			outcome.accept(Answer.of(GoalMessage.Result.GONE));
			return;
		}
		long id = LinkCrypto.randomLong();
		if (!peer.sendDirect(target, GoalMessage.encode(message.apply(id)))) {
			outcome.accept(Answer.of(peer.isConnected() ? GoalMessage.Result.TOO_MANY : GoalMessage.Result.GONE));
			return;
		}
		pendingGoals.put(id, new Pending(target, clock.getAsLong() + GOAL_TIMEOUT_MILLIS, command, false, outcome));
	}

	/** Le altre istanze della stanza (WP-146), anche senza posizione né code; vuota se non si è collegati. Main thread. */
	public List<Member> otherMembers() {
		List<Member> list = members;
		return closed || !connected || list == null ? List.of()
				: list.stream().filter(m -> m.id() != instanceId).toList();
	}

	/** Gli esiti che non si possono più ricevere. */
	private void dropGoals() {
		List<Pending> all = List.copyOf(pendingGoals.values());
		pendingGoals.clear();
		all.forEach(LinkClient::expire);
	}

	private static void expire(Pending p) {
		p.outcome().accept(Answer.of(GoalMessage.Result.TIMEOUT));
	}

	/** Ogni tick: annuncia entrate e uscite dalla stanza quando i membri restano fermi e fa scadere i goal senza esito. */
	public void tick() {
		if (!pendingGoals.isEmpty()) {
			long time = clock.getAsLong();
			List<Pending> late = pendingGoals.values().stream().filter(p -> time - p.deadline() >= 0).toList();
			pendingGoals.values().removeAll(late);
			late.forEach(LinkClient::expire);
		}
		List<Member> now = members;
		List<Member> before = reported;
		if (closed || now == null || before == null || now == before
				|| clock.getAsLong() - membersChangedAt < MEMBERS_SETTLE_MILLIS) {
			return;
		}
		Set<Long> beforeIds = ids(before);
		Set<Long> nowIds = ids(now);
		for (Member m : now) {
			if (m.id() != instanceId && !beforeIds.contains(m.id())) {
				emit(new Notice(CHAT + "joined", Tone.INFO, m.playerName()));
			}
		}
		for (Member m : before) {
			if (m.id() != instanceId && !nowIds.contains(m.id())) {
				emit(new Notice(CHAT + "left", Tone.INFO, m.playerName()));
			}
		}
		reported = now;
	}

	/** Lo stato per la riga della config. */
	public LinkStatus.Snapshot status() {
		LinkStatus.Phase phase;
		if (electionStatus.state() == HubElection.State.UNAVAILABLE) {
			phase = LinkStatus.Phase.UNAVAILABLE;
		} else if (!connected && rejected == LinkListener.Reason.TOKEN) {
			phase = LinkStatus.Phase.REJECTED_TOKEN;
		} else if (!connected && rejected == LinkListener.Reason.VERSION) {
			phase = LinkStatus.Phase.REJECTED_VERSION;
		} else if (connected && hub != null) {
			phase = LinkStatus.Phase.CONNECTED;
		} else {
			phase = LinkStatus.Phase.SEARCHING;
		}
		HubInfo h = connected ? hub : null;
		List<String> names = null;
		if (room != null && members != null) {
			names = members.stream().map(Member::playerName).toList();
		}
		return new LinkStatus.Snapshot(phase, settings.lan(), settings.port(), electionStatus.problem(),
				h == null ? null : h.playerName(), h == null ? null : h.machineName(),
				h != null && h.hubId() == instanceId, names);
	}

	// ------------------------------------------------------------------ eventi (main thread)

	void onElection(HubElection.Status s) {
		if (closed) {
			return;
		}
		electionStatus = s;
		if (s.state() == HubElection.State.UNAVAILABLE) {
			if (s.problem() != announcedProblem) {
				announcedProblem = s.problem();
				LOG.warn("Condivisione non disponibile ({}): {}", s.problem(), s.detail());
				emit(unavailableNotice(s.problem()));
			}
		} else {
			announcedProblem = null;
		}
		if (s.state() == HubElection.State.PEER) {
			unreachable = null; // si segue un hub: quello di prima non conta più
		}
	}

	/** Un hub annunciato in LAN non supera la verifica dalla seconda volta di fila (WP-141): un messaggio per indirizzo. */
	void onHubUnreachable(InetSocketAddress hub) {
		if (closed) {
			return;
		}
		unreachable = hub;
		unreachableAt = clock.getAsLong();
		if (!unreachableAnnounced.contains(hub)) {
			announceUnreachable(hub);
		}
	}

	/** Fuori da un server niente: il motivo è già nel log dell'elezione, e all'ingresso si ripete se è ancora in corso. */
	private void announceUnreachable(InetSocketAddress hub) {
		long now = clock.getAsLong();
		if (room == null || unreachableNoticeAt != null && now - unreachableNoticeAt < UNREACHABLE_NOTICE_MILLIS) {
			return;
		}
		unreachableNoticeAt = now;
		unreachableAnnounced.add(hub);
		emit(new Notice(CHAT + "hub_unreachable", Tone.WARN, hub.getAddress().getHostAddress(), hub.getPort()));
	}

	void onConnected(HubInfo h) {
		if (closed) {
			return;
		}
		connected = true;
		hub = h;
		rejected = null;
		announcedReject = null;
		lostAnnounced = false;
		members = null;
		reported = null;
		LOG.info("Condivisione: collegato all'hub di {} su {}{}", h.playerName(), h.machineName(),
				h.hubId() == instanceId ? " (questa istanza)" : "");
	}

	void onDisconnected(LinkListener.Reason reason, String detail) {
		if (closed) {
			return;
		}
		boolean was = connected;
		connected = false;
		positionSender.reset();
		hub = null;
		members = null;
		reported = null;
		dropGoals();
		if ((reason == LinkListener.Reason.TOKEN || reason == LinkListener.Reason.VERSION) && electionStatus.announced()) {
			// Un hub trovato in LAN (WP-141): il rifiuto non è autenticato e l'elezione rifà la ricerca.
			reason = LinkListener.Reason.PROTOCOL;
		}
		switch (reason) {
			case TOKEN, VERSION -> {
				rejected = reason;
				if (announcedReject != reason) {
					announcedReject = reason;
					emit(rejectNotice(reason));
				}
			}
			case CLOSED, REKEY -> {
				// chiusura nostra o chiavi nuove (ricollegamento immediato): niente da dire
			}
			default -> {
				rejected = null;
				announcedReject = null;
				if (was && !lostAnnounced) {
					lostAnnounced = true;
					emit(new Notice(CHAT + "lost", Tone.WARN));
				}
			}
		}
	}

	void onMembers(String worldId, List<Member> list) {
		if (closed || room == null || !room.equals(worldId)) {
			return;
		}
		members = list;
		positionSender.reset(); // chi è appena entrato vede subito anche chi sta fermo
		queueSender.reset(); // e riceve le code intere (WP-145)
		if (reported == null) {
			reported = list;
			emit(roomNotice(list.size()));
		} else {
			membersChangedAt = clock.getAsLong();
		}
	}

	void onGoalRequest(String worldId, long sender, GoalMessage.Request r) {
		List<Member> list = members;
		if (closed || !worldId.equals(room) || list == null) {
			return; // usciti dalla stanza: la risposta non arriverebbe
		}
		list.stream().filter(m -> m.id() == sender).findFirst().ifPresent(from ->
				reply(sender, r.id(), new Answer(host.goal(LinkPeer.printable(from.playerName()), r.goal()), null)));
	}

	void onCommand(String worldId, long sender, GoalMessage.Command c) {
		if (!worldId.equals(room)) {
			return;
		}
		otherMembers().stream().filter(m -> m.id() == sender).findFirst().ifPresent(from ->
				host.command(LinkPeer.printable(from.playerName()), c.order(), a -> {
					// il secondo esito può arrivare minuti dopo: chi ha chiesto può essere uscito, o noi in un'altra stanza
					if (worldId.equals(room) && otherMembers().stream().anyMatch(m -> m.id() == sender)) {
						reply(sender, c.id(), a);
					}
				}));
	}

	/** Vale solo la risposta dell'istanza a cui si è chiesto. */
	void onGoalReply(long sender, GoalMessage.Reply r) {
		Pending p = pendingGoals.get(r.id());
		if (p == null || p.target() != sender) {
			LOG.debug("Condivisione: esito di un goal non atteso da {}", Long.toHexString(sender));
			return;
		}
		boolean planning = r.outcome().result() == GoalMessage.Result.PLANNING;
		if (planning && p.planning()) {
			return; // l'attesa non si allunga
		}
		if (planning && p.command()) {
			pendingGoals.put(r.id(), new Pending(p.target(), clock.getAsLong() + PLANNING_TIMEOUT_MILLIS, true, true,
					p.outcome()));
		} else {
			pendingGoals.remove(r.id());
		}
		p.outcome().accept(new Answer(r.outcome(), r.task()));
	}

	/** Da qualunque thread. */
	private void reply(long to, long id, Answer a) {
		peer.sendDirect(to, GoalMessage.encode(new GoalMessage.Reply(id, a.outcome(), a.task())));
	}

	void onSyncFinished(long otherId, boolean asNew, int received, int sent) {
		if (!closed) {
			LOG.info("Condivisione: sincronizzazione con {} finita ({}): {} tile ricevuti, {} mandati",
					Long.toHexString(otherId), asNew ? "nuovo arrivato" : "partner", received, sent);
		}
	}

	// ------------------------------------------------------------------ messaggi

	private Notice roomNotice(int n) {
		HubInfo h = hub;
		if (h != null && h.hubId() == instanceId) {
			return new Notice(CHAT + "connected_hub", Tone.INFO, n);
		}
		return new Notice(CHAT + "connected_peer", Tone.INFO, h == null ? "?" : h.playerName(),
				h == null ? "?" : h.machineName(), n);
	}

	private Notice unavailableNotice(HubElection.@Nullable Problem problem) {
		if (problem == HubElection.Problem.PORT_BUSY) {
			return new Notice(CHAT + "port_busy", Tone.ERROR, settings.port());
		}
		if (problem == HubElection.Problem.MULTICAST) {
			return new Notice(CHAT + "multicast", Tone.ERROR);
		}
		return new Notice(CHAT + "network", Tone.ERROR);
	}

	private static Notice rejectNotice(LinkListener.Reason reason) {
		return new Notice(CHAT + (reason == LinkListener.Reason.VERSION ? "version" : "token"), Tone.ERROR);
	}

	/** In chat solo dentro un server; fuori (menu, singleplayer) nel log. */
	private void emit(Notice n) {
		if (room != null) {
			host.notice(n);
		} else {
			LOG.info("Condivisione (fuori da un server): {} {}", n.key(), n.args());
		}
	}

	private static Set<Long> ids(List<Member> list) {
		Set<Long> out = new HashSet<>();
		for (Member m : list) {
			out.add(m.id());
		}
		return out;
	}

	/** Le callback del peer, dal thread di rete al main thread. */
	private final class Listener implements LinkListener {
		@Override
		public void connected(HubInfo h) {
			host.execute(() -> onConnected(h));
		}

		@Override
		public void disconnected(Reason reason, String detail) {
			others.clear(); // fuori dalla stanza finché non si rientra
			otherQueues.clear();
			host.execute(() -> onDisconnected(reason, detail));
		}

		@Override
		public void members(String worldId, List<Member> list) {
			if (worldId.equals(netRoom)) {
				Set<Long> ids = ids(list);
				others.members(ids);
				otherQueues.members(ids);
			}
			host.execute(() -> onMembers(worldId, list));
		}

		/** Direttamente dal thread di rete, senza passare dal main thread (guida §7.1). */
		@Override
		public void position(long senderId, byte[] payload) {
			PlayerPosition p = PlayerPosition.decode(payload);
			if (p == null) {
				LOG.debug("Condivisione: posizione illeggibile da {}", Long.toHexString(senderId));
			} else if (netRoom != null) {
				others.update(senderId, p, clock.getAsLong());
			}
		}

		/** Come {@link #position}. */
		@Override
		public void queues(long senderId, byte[] payload) {
			QueueShare s = QueueShare.decode(payload);
			if (s == null) {
				LOG.debug("Condivisione: code di navigazione illeggibili da {}", Long.toHexString(senderId));
			} else if (netRoom != null) {
				otherQueues.update(senderId, s);
			}
		}

		@Override
		public void direct(String worldId, long senderId, byte[] payload) {
			switch (GoalMessage.decode(payload)) {
				case null -> LOG.debug("Condivisione: messaggio diretto illeggibile da {}", Long.toHexString(senderId));
				case GoalMessage.Request r -> {
					if (admit(goalLimit, senderId, r)) {
						host.execute(() -> onGoalRequest(worldId, senderId, r));
					}
				}
				case GoalMessage.Command c -> {
					if (admit(c.order() instanceof GoalMessage.Edit ? editLimit : goalLimit, senderId, c)) {
						host.execute(() -> onCommand(worldId, senderId, c));
					}
				}
				case GoalMessage.Reply r -> host.execute(() -> onGoalReply(senderId, r));
			}
		}

		private boolean admit(GoalLimit limit, long senderId, GoalMessage m) {
			boolean ok = limit.admit(senderId, clock.getAsLong());
			if (!ok) {
				reply(senderId, m.id(), Answer.of(GoalMessage.Result.TOO_MANY));
			}
			return ok;
		}

		@Override
		public void syncFinished(long otherId, boolean asNew, int tilesReceived, int tilesSent) {
			host.execute(() -> onSyncFinished(otherId, asNew, tilesReceived, tilesSent));
		}
	}
}
