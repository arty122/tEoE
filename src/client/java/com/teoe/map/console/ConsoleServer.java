package com.teoe.map.console;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.link.GoalMessage;
import com.teoe.map.storage.TileSnapshot;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

import javax.net.ssl.SSLContext;

/**
 * Il server HTTPS della console (WP-134, guida §7.2), sul server del JDK ({@code jdk.httpserver}).
 * <p>
 * <b>Percorsi:</b> senza accesso la pagina con i suoi file, {@code /api/strings}, {@code /api/challenge} e
 * {@code POST /api/login}; con una sessione ({@link ConsoleAuth}) {@code /api/state}, {@code /api/queues}, {@code /api/tile/…},
 * {@code POST /api/goal} e {@code POST /api/logout}. Tutto il resto dei dati è 401.
 * <p>
 * <b>Goal</b> (WP-139, {@link #goal}): l'unica richiesta che cambia qualcosa nel gioco. Il cookie {@code SameSite=Strict}
 * non basta: per il browser un altro servizio sullo stesso indirizzo, con un'altra porta, è lo stesso sito; per questo
 * si controlla anche {@code Origin}.
 * <p>
 * <b>Thread:</b> fino a {@value #THREADS} thread daemon {@code teoe-map-console-<n>}; leggono solo le istantanee di
 * {@link ConsoleSource}. Una connessione che non finisce la richiesta (i browser ne aprono in anticipo) tiene un thread
 * finché non scade: per questo sono molti, mentre i tile preparati insieme sono al più {@value #TILES_AT_ONCE}.
 * {@link #start} e {@link #close} bloccano: mai dal main thread.
 * <p>
 * <b>Chi entra</b> (WP-137, {@link ConsoleClients}): solo indirizzi della rete locale, e ognuno al più
 * {@value ConsoleClients#MAX_PER_ADDRESS} thread insieme per le connessioni nuove; le altre si chiudono prima
 * dell'handshake. Chi non ha un accesso riceve una risposta per connessione: tenerla aperta darebbe un thread fuori dal
 * conto.
 * <p>
 * <b>Durata:</b> dopo {@value #REQUEST_MILLIS} ms {@link Deadline} interrompe il thread, e l'interruzione chiude la
 * connessione su cui è fermo. {@code sun.net.httpserver.maxReqTime} non va impostato: il suo timer chiude aspettando chi
 * sta scrivendo, e una sola connessione che manda e non legge fermava tutto il server (WP-137).
 */
public final class ConsoleServer implements AutoCloseable {
	private static final Logger LOG = LoggerFactory.getLogger("teoe_map/console");

	static final int THREADS = 32;
	/** Tile letti e codificati insieme al massimo: il gioco ha bisogno della CPU. */
	private static final int TILES_AT_ONCE = 4;
	/** Code intere preparate insieme al massimo (WP-149): ognuna può essere di circa 1 MB. */
	private static final int QUEUES_AT_ONCE = 2;
	/** Corpo di una richiesta al massimo, in byte. */
	static final int MAX_BODY = 4096;
	/** Durata massima di una richiesta, dall'arrivo dei primi byte alla fine della risposta. */
	static final int REQUEST_MILLIS = 15_000;
	static final long TILE_TIMEOUT_MILLIS = 5_000;
	static final long GOAL_TIMEOUT_MILLIS = 5_000;
	/** Goal in attesa dell'esito al massimo: gli altri thread servono alla mappa. */
	static final int GOALS_AT_ONCE = 4;
	/** Tile cambiati controllati al massimo per richiesta dello stato (gli altri alla prossima). */
	private static final int DRAIN = 256;
	/** Il prefisso {@code __Host-} lega il cookie a questo indirizzo e lo ammette solo su HTTPS. */
	static final String COOKIE = "__Host-teoe_console";
	private static final String NODELAY = "sun.net.httpserver.nodelay";
	private static final String FILES = "/assets/teoe_map/console/";
	private static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' blob:; "
			+ "connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

	static {
		// Il server del JDK la legge una volta sola per JVM, al primo uso. Senza, con Java 21 ogni risposta aspetta
		// circa 40 ms.
		if (System.getProperty(NODELAY) == null) {
			System.setProperty(NODELAY, "true");
		}
	}

	private record StaticFile(String type, byte[] bytes) {
	}

	/** Una risposta d'errore senza corpo. */
	private static final class StatusException extends Exception {
		final int status;

		StatusException(int status) {
			super(null, null, false, false);
			this.status = status;
		}
	}

	/** Chiude la connessione dal configuratore: il server del JDK non ha ancora mandato nulla. */
	private static final class RefusedException extends RuntimeException {
		RefusedException() {
			super(null, null, false, false);
		}
	}

	/**
	 * Decide chi entra: il server del JDK lo chiama sul thread della richiesta, prima dell'handshake di ogni connessione.
	 */
	private static final class Gate extends HttpsConfigurator {
		private final ConsoleClients clients;
		private final AtomicBoolean warned = new AtomicBoolean();

		Gate(SSLContext ssl, ConsoleClients clients) {
			super(ssl);
			this.clients = clients;
		}

		@Override
		public void configure(HttpsParameters params) {
			InetAddress address = params.getClientAddress().getAddress();
			if (!ConsoleClients.allowed(address)) {
				if (warned.compareAndSet(false, true)) {
					LOG.warn("Console: rifiutato {}, che non è questo PC né un indirizzo IPv4 della rete locale (IPv6, VPN o internet). "
							+ "I prossimi rifiuti non si scrivono", address.getHostAddress());
				}
				throw new RefusedException();
			}
			if (!clients.enter(address)) {
				LOG.debug("Console: troppe connessioni insieme da {}", address.getHostAddress());
				throw new RefusedException();
			}
			super.configure(params);
		}
	}

	/**
	 * La scadenza di una richiesta: interrompe il suo thread, così la connessione su cui è fermo si chiude. Dopo
	 * {@link #done} non tocca più il thread, che nel frattempo può servire qualcun altro.
	 */
	private static final class Deadline implements Runnable {
		private @Nullable Thread thread = Thread.currentThread();

		@Override
		public synchronized void run() {
			if (thread != null) {
				thread.interrupt();
			}
		}

		synchronized void done() {
			thread = null;
			Thread.interrupted();
		}
	}

	private final HttpsServer server;
	private final ExecutorService executor;
	private final ScheduledExecutorService deadlines;
	private final ConsoleSource source;
	private final ConsoleAuth auth;
	private final ConsoleClients clients;
	private final Map<String, StaticFile> files;
	private final Semaphore tileSlots = new Semaphore(TILES_AT_ONCE);
	private final Semaphore queueSlots = new Semaphore(QUEUES_AT_ONCE);
	private final Semaphore goalSlots = new Semaphore(GOALS_AT_ONCE);
	/** Gli esiti che arrivano dopo la risposta a {@code /api/command} (WP-151): li porta {@code /api/state}. */
	private final LateOutcomes late;

	private ConsoleServer(HttpsServer server, ExecutorService executor, ScheduledExecutorService deadlines,
			ConsoleSource source, ConsoleAuth auth, ConsoleClients clients, Map<String, StaticFile> files, LateOutcomes late) {
		this.server = server;
		this.executor = executor;
		this.deadlines = deadlines;
		this.source = source;
		this.auth = auth;
		this.clients = clients;
		this.files = files;
		this.late = late;
	}

	/**
	 * Apre la porta e comincia a rispondere.
	 *
	 * @throws java.net.BindException se la porta è occupata
	 * @throws NoClassDefFoundError   se il runtime non ha {@code jdk.httpserver}
	 */
	public static ConsoleServer start(InetAddress bind, int port, SSLContext ssl, String token, ConsoleSource source,
			LongSupplier clock) throws IOException {
		return start(bind, port, ssl, token, source, clock, REQUEST_MILLIS);
	}

	/** Con un'altra durata massima delle richieste (per i test). */
	static ConsoleServer start(InetAddress bind, int port, SSLContext ssl, String token, ConsoleSource source,
			LongSupplier clock, int requestMillis) throws IOException {
		Map<String, StaticFile> files = files();
		ConsoleAuth auth = new ConsoleAuth(token, clock);
		ConsoleClients clients = new ConsoleClients();
		HttpsServer server = HttpsServer.create(new InetSocketAddress(bind, port), 0);
		server.setHttpsConfigurator(new Gate(ssl, clients));
		AtomicInteger n = new AtomicInteger();
		ThreadPoolExecutor executor = new ThreadPoolExecutor(THREADS, THREADS, 30, TimeUnit.SECONDS,
				new LinkedBlockingQueue<>(), r -> daemon(r, "teoe-map-console-" + n.incrementAndGet()));
		executor.allowCoreThreadTimeOut(true);
		ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1,
				r -> daemon(r, "teoe-map-console-timer"));
		deadlines.setRemoveOnCancelPolicy(true);
		server.setExecutor(work -> {
			long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(requestMillis);
			executor.execute(() -> {
				Deadline deadline = new Deadline();
				Future<?> timer = deadlines.schedule(deadline, until - System.nanoTime(), TimeUnit.NANOSECONDS);
				try {
					clients.run(work);
				} finally {
					timer.cancel(false);
					deadline.done();
				}
			});
		});
		ConsoleServer out = new ConsoleServer(server, executor, deadlines, source, auth, clients, files,
				new LateOutcomes(clock));
		server.createContext("/", out::handle);
		server.start();
		return out;
	}

	private static Thread daemon(Runnable r, String name) {
		Thread t = new Thread(r, name);
		t.setDaemon(true);
		return t;
	}

	/** La pagina, dal jar. */
	private static Map<String, StaticFile> files() throws IOException {
		Map<String, StaticFile> out = new LinkedHashMap<>();
		out.put("/", file("index.html", "text/html; charset=utf-8"));
		out.put("/app.js", file("app.js", "text/javascript; charset=utf-8"));
		out.put("/app.css", file("app.css", "text/css; charset=utf-8"));
		return out;
	}

	private static StaticFile file(String name, String type) throws IOException {
		try (InputStream in = ConsoleServer.class.getResourceAsStream(FILES + name)) {
			if (in == null) {
				throw new IOException("file della console mancante nel jar: " + name);
			}
			return new StaticFile(type, in.readAllBytes());
		}
	}

	public int port() {
		return server.getAddress().getPort();
	}

	/** Gli accessi aperti. */
	public int sessions() {
		return auth.sessions();
	}

	/** Le connessioni nuove servite adesso (per i test). */
	int connecting() {
		return clients.active();
	}

	/** Chiude tutti gli accessi: alla prossima richiesta ogni pagina torna al token. */
	public void closeSessions() {
		auth.closeAll();
		late.clear();
	}

	/** Chiude porta, connessioni e accessi. */
	@Override
	public void close() {
		auth.closeAll();
		late.clear();
		executor.shutdownNow(); // prima: libera chi è fermo su una connessione, che stop() altrimenti aspetterebbe
		server.stop(0);
		deadlines.shutdownNow();
	}

	// ------------------------------------------------------------------ richieste

	private void handle(HttpExchange x) {
		try (x) {
			Headers h = x.getResponseHeaders();
			h.set("Cache-Control", "no-store");
			h.set("X-Content-Type-Options", "nosniff");
			h.set("Referrer-Policy", "no-referrer");
			h.set("Content-Security-Policy", CSP);
			if (!auth.valid(session(x))) {
				h.set("Connection", "close");
			}
			try {
				route(x);
			} catch (StatusException e) {
				if (!x.getRequestMethod().equals("GET")) {
					// Il corpo può non essere stato letto: se la richiesta dopo arriva insieme a lui, il server del JDK non
					// si accorge di averla già e non risponde più su quella connessione.
					h.set("Connection", "close");
				}
				x.sendResponseHeaders(e.status, -1);
			}
		} catch (IOException e) {
			LOG.debug("Console: risposta interrotta", e);
		} catch (RuntimeException e) {
			LOG.warn("Console: richiesta fallita", e); // la connessione si chiude
		}
	}

	private void route(HttpExchange x) throws IOException, StatusException {
		String path = x.getRequestURI().getPath();
		if (path == null) {
			throw new StatusException(400);
		}
		switch (path) {
			case "/api/login" -> {
				method(x, "POST");
				login(x);
			}
			case "/api/logout" -> {
				method(x, "POST");
				String session = session(x);
				if (!auth.valid(session)) {
					throw new StatusException(401);
				}
				auth.logout(session);
				late.forget(session);
				x.getResponseHeaders().set("Set-Cookie", cookie("", "; Max-Age=0"));
				x.getResponseHeaders().set("Connection", "close");
				x.sendResponseHeaders(204, -1);
			}
			case "/api/challenge" -> {
				method(x, "GET");
				JsonObject o = new JsonObject();
				o.addProperty("challenge", auth.challenge(address(x)));
				json(x, o.toString());
			}
			case "/api/strings" -> {
				method(x, "GET");
				strings(x);
			}
			case "/api/goal" -> {
				if (!auth.valid(session(x))) {
					throw new StatusException(401);
				}
				method(x, "POST");
				goal(x);
			}
			case "/api/command" -> {
				if (!auth.valid(session(x))) {
					throw new StatusException(401);
				}
				method(x, "POST");
				command(x);
			}
			case "/favicon.ico" -> {
				method(x, "GET");
				x.sendResponseHeaders(204, -1);
			}
			default -> {
				StaticFile f = files.get(path);
				if (f != null) {
					method(x, "GET");
					send(x, f.type(), f.bytes());
					return;
				}
				if (!path.startsWith("/api/")) {
					throw new StatusException(404);
				}
				if (!auth.valid(session(x))) {
					throw new StatusException(401);
				}
				method(x, "GET");
				if (path.equals("/api/state")) {
					state(x);
				} else if (path.equals("/api/queues")) {
					queues(x);
				} else if (path.startsWith("/api/tile/")) {
					tile(x, path.substring("/api/tile/".length()));
				} else {
					throw new StatusException(404);
				}
			}
		}
	}

	private void login(HttpExchange x) throws IOException, StatusException {
		byte[] body = x.getRequestBody().readNBytes(MAX_BODY + 1);
		if (body.length > MAX_BODY) {
			throw new StatusException(413);
		}
		String challenge;
		String nonce;
		String proof;
		try {
			JsonObject o = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
			challenge = o.get("challenge").getAsString();
			nonce = o.get("nonce").getAsString();
			proof = o.get("proof").getAsString();
		} catch (RuntimeException e) {
			throw new StatusException(400);
		}
		ConsoleAuth.Login l = auth.login(address(x), challenge, nonce, proof);
		switch (l.result()) {
			case OK -> {
				x.getResponseHeaders().set("Set-Cookie", cookie(l.session(), ""));
				x.getResponseHeaders().remove("Connection"); // da qui ha un accesso
				x.sendResponseHeaders(204, -1);
			}
			case DENIED -> throw new StatusException(401);
			case BLOCKED -> throw new StatusException(429);
		}
	}

	/** Un goal per un giocatore: aspetta l'esito al più {@value #GOAL_TIMEOUT_MILLIS} ms. */
	private void goal(HttpExchange x) throws IOException, StatusException {
		byte[] body = order(x);
		String player;
		GoalMessage.Goal goal;
		try {
			JsonObject o = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
			player = string(o, "player");
			JsonPrimitive start = o.getAsJsonPrimitive("start");
			if (!start.isBoolean()) {
				throw new IllegalArgumentException("start");
			}
			goal = new GoalMessage.Goal(space(string(o, "space")), integer(o, "x"), integer(o, "z"), start.getAsBoolean());
		} catch (RuntimeException e) {
			throw new StatusException(400);
		}
		ConsoleState before = source.state();
		if (before == null || !before.ready()) {
			throw new StatusException(503);
		}
		if (before.player(player) == null) {
			json(x, ConsoleState.json(GoalMessage.Outcome.of(GoalMessage.Result.GONE), true));
			return;
		}
		if (!goalSlots.tryAcquire()) {
			throw new StatusException(429);
		}
		GoalMessage.Outcome outcome;
		try {
			outcome = outcome(source.goal(player, goal));
		} finally {
			goalSlots.release();
		}
		// Prima e dopo: intanto il giocatore può essere entrato in un'area nascosta, o uscito.
		ConsoleState now = source.state();
		boolean overlay = goal.space() == GoalMessage.Space.OVERLAY;
		json(x, ConsoleState.json(outcome, before.hides(player, overlay, outcome) || now == null
				|| !now.ready() || now.hides(player, overlay, outcome)));
	}

	/**
	 * Un comando per un giocatore (WP-150): come {@link #goal}. Se richiede un calcolo (WP-151) la risposta è subito
	 * {@code planning} con un {@code id}, e l'esito definitivo arriva una volta con {@link #state} alla stessa sessione.
	 */
	private void command(HttpExchange x) throws IOException, StatusException {
		byte[] body = order(x);
		ConsoleCommand c;
		try {
			c = ConsoleCommand.parse(JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject());
		} catch (RuntimeException e) {
			throw new StatusException(400);
		}
		ConsoleState before = source.state();
		if (before == null || !before.ready()) {
			throw new StatusException(503);
		}
		ConsoleState.Player target = before.player(c.player());
		if (target == null) {
			json(x, ConsoleState.json(GoalMessage.Outcome.of(GoalMessage.Result.GONE), true));
			return;
		}
		if (!goalSlots.tryAcquire()) {
			throw new StatusException(429);
		}
		String session = Objects.requireNonNull(session(x)); // già controllata
		long id = late.nextId();
		GoalMessage.Outcome outcome;
		try {
			outcome = outcome(source.command(c.player(), c.order(), o -> late.add(session,
					new LateOutcomes.Late(id, c.player(), target.name(), c.order(), o))));
		} finally {
			goalSlots.release();
		}
		ConsoleState now = source.state();
		JsonObject answer = ConsoleState.answer(outcome, before.hides(c.player(), c.order(), outcome) || now == null
				|| !now.ready() || now.hides(c.player(), c.order(), outcome));
		if (outcome.result() == GoalMessage.Result.PLANNING) {
			answer.addProperty("id", id);
		}
		json(x, answer.toString());
	}

	/** Il corpo di una richiesta che cambia qualcosa nel gioco, dopo i controlli su chi la manda. */
	private static byte[] order(HttpExchange x) throws IOException, StatusException {
		Headers h = x.getRequestHeaders();
		String host = h.getFirst("Host");
		List<String> origin = h.get("Origin");
		if (host == null || origin == null || origin.size() != 1
				|| !origin.getFirst().equalsIgnoreCase("https://" + host)) {
			throw new StatusException(403);
		}
		String type = h.getFirst("Content-Type");
		if (type == null || !type.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
			throw new StatusException(415);
		}
		byte[] body = x.getRequestBody().readNBytes(MAX_BODY + 1);
		if (body.length > MAX_BODY) {
			throw new StatusException(400);
		}
		return body;
	}

	private static GoalMessage.Outcome outcome(CompletableFuture<GoalMessage.Outcome> pending) throws StatusException {
		GoalMessage.Outcome none = GoalMessage.Outcome.of(GoalMessage.Result.TIMEOUT);
		try {
			return pending.get(GOAL_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
		} catch (TimeoutException e) {
			return pending.complete(none) ? none : pending.join(); // arrivato proprio adesso
		} catch (InterruptedException e) {
			pending.complete(none);
			Thread.currentThread().interrupt();
			throw new StatusException(503); // la console si chiude
		} catch (ExecutionException e) {
			LOG.warn("Console: goal non riuscito", e);
			throw new StatusException(500);
		}
	}

	private static String string(JsonObject o, String key) {
		JsonPrimitive p = o.getAsJsonPrimitive(key);
		if (!p.isString()) {
			throw new IllegalArgumentException(key);
		}
		return p.getAsString();
	}

	private static int integer(JsonObject o, String key) {
		JsonPrimitive p = o.getAsJsonPrimitive(key);
		if (!p.isNumber()) {
			throw new IllegalArgumentException(key);
		}
		return p.getAsBigDecimal().intValueExact();
	}

	/** {@code overlay} o l'id di una dimensione mostrata. */
	private static GoalMessage.Space space(String id) {
		GoalMessage.Space s = id.equals("overlay") ? GoalMessage.Space.OVERLAY : GoalMessage.Space.of(new DimKey(id));
		if (s == null) {
			throw new IllegalArgumentException("vista sconosciuta");
		}
		return s;
	}

	/** I testi della pagina; dice anche se chi chiede ha già un accesso, così la pagina non deve provare e fallire. */
	private void strings(HttpExchange x) throws IOException {
		ConsoleSource.Strings s = source.strings();
		JsonObject texts = new JsonObject();
		s.texts().forEach(texts::addProperty);
		JsonObject o = new JsonObject();
		o.addProperty("lang", s.lang());
		o.addProperty("session", auth.valid(session(x)));
		o.add("strings", texts);
		json(x, o.toString());
	}

	private void state(HttpExchange x) throws IOException, StatusException {
		long cursor = cursor(x.getRequestURI().getRawQuery());
		ConsoleState before = source.state();
		if (before == null) {
			throw new StatusException(503);
		}
		TileChanges changes = source.changes();
		if (before.ready()) {
			changes.drain(DRAIN, t -> before.filter().report(t, () -> pixelsOrLater(before, t)));
		}
		TileChanges.Since since = changes.since(cursor);
		ConsoleState now = source.state();
		if (now == null) {
			throw new StatusException(503);
		}
		if (now.filter() != before.filter()) {
			// aree o colori cambiati proprio adesso: i tile controllati col filtro di prima non si elencano
			since = new TileChanges.Since(true, List.of(), since.cursor());
		}
		// Prima di essere pronti non si sa che cosa è nascosto: gli esiti aspettano.
		json(x, now.json(since, now.ready() ? late.take(Objects.requireNonNull(session(x))) : List.of()));
	}

	/** Le code intere del giocatore del parametro {@code player} (WP-149), con il filtro di adesso. */
	private void queues(HttpExchange x) throws IOException, StatusException {
		String query = x.getRequestURI().getQuery();
		if (query == null || !query.startsWith("player=")) {
			throw new StatusException(400);
		}
		try {
			queueSlots.acquire();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new StatusException(503); // la console si chiude
		}
		String body;
		try {
			ConsoleState s = source.state();
			if (s == null || !s.ready()) {
				throw new StatusException(503); // la maschera è ancora vuota: mostrerebbe le aree
			}
			body = s.queuesJson(query.substring("player=".length()));
		} finally {
			queueSlots.release();
		}
		if (body == null) {
			throw new StatusException(404);
		}
		json(x, body);
	}

	/** Il parametro {@code since}; assente vale −1, cioè <i>ricarica tutto</i>. */
	private static long cursor(@Nullable String query) throws StatusException {
		if (query == null) {
			return -1;
		}
		if (!query.startsWith("since=")) {
			throw new StatusException(400);
		}
		try {
			return Long.parseLong(query.substring("since=".length()));
		} catch (NumberFormatException e) {
			throw new StatusException(400);
		}
	}

	/** {@code <dimensione>/<livello>/<x>/<z>}. */
	private void tile(HttpExchange x, String path) throws IOException, StatusException {
		TileRef t = tileRef(path);
		if (t == null) {
			throw new StatusException(400);
		}
		ConsoleState s = source.state();
		if (s == null || !s.ready()) {
			throw new StatusException(503); // la maschera è ancora vuota: mostrerebbe le aree
		}
		long[] bits = s.filter().bits(t);
		if (!s.dims().contains(t.dim()) || HiddenFilter.hidesAll(bits)) {
			x.sendResponseHeaders(204, -1);
			return;
		}
		byte[] png;
		try {
			tileSlots.acquire();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new StatusException(503); // la console si chiude
		}
		try {
			int[] pixels = pixels(s, t, bits);
			if (bits != null) {
				s.filter().sent(t, pixels);
			}
			png = TilePng.isEmpty(pixels) ? null : TilePng.encode(pixels);
		} finally {
			tileSlots.release();
		}
		if (png == null) {
			x.sendResponseHeaders(204, -1);
		} else {
			send(x, "image/png", png);
		}
	}

	static @Nullable TileRef tileRef(String path) {
		String[] p = path.split("/", -1);
		if (p.length != 4) {
			return null;
		}
		DimKey dim = null;
		for (DimKey d : ConsoleState.SHOWN) {
			if (d.id().equals(p[0])) {
				dim = d;
			}
		}
		try {
			int level = Integer.parseInt(p[1]);
			int tx = Integer.parseInt(p[2]);
			int tz = Integer.parseInt(p[3]);
			if (dim == null || level < 0 || level > Lod.MAX_LEVEL) {
				return null;
			}
			int max = 1 << (31 - Lod.TILE_SHIFT - level); // oltre, il chunk non sta in un int
			if (tx < -max || tx >= max || tz < -max || tz >= max) {
				return null;
			}
			return new TileRef(dim, new TileKey(level, tx, tz));
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** I pixel già mascherati di un tile; 503 se il mondo si è chiuso o la lettura non finisce in tempo. */
	private int[] pixels(ConsoleState s, TileRef t, long @Nullable [] bits) throws StatusException {
		try {
			TileSnapshot tile = source.load(t).get(TILE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
			return TilePng.pixels(tile, t.dim(), s.palette(), bits);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new StatusException(503);
		} catch (IllegalStateException | ExecutionException | TimeoutException e) {
			LOG.debug("Console: tile {} non letto", t, e);
			throw new StatusException(503);
		}
	}

	/** Per il controllo dei tile cambiati: uno che adesso non si legge dà {@code null} e si ricontrolla alla prossima. */
	private int @Nullable [] pixelsOrLater(ConsoleState s, TileRef t) {
		try {
			return pixels(s, t, s.filter().bits(t));
		} catch (StatusException e) {
			source.changes().changed(t);
			return null;
		}
	}

	// ------------------------------------------------------------------ HTTP

	private static void method(HttpExchange x, String expected) throws StatusException {
		if (!x.getRequestMethod().equals(expected)) {
			x.getResponseHeaders().set("Allow", expected);
			throw new StatusException(405);
		}
	}

	private static String cookie(String value, String extra) {
		return COOKIE + "=" + value + "; Path=/; Secure; HttpOnly; SameSite=Strict" + extra;
	}

	private static @Nullable String session(HttpExchange x) {
		for (String header : x.getRequestHeaders().getOrDefault("Cookie", List.of())) {
			for (String c : header.split(";")) {
				String t = c.strip();
				if (t.startsWith(COOKIE + "=")) {
					return t.substring(COOKIE.length() + 1);
				}
			}
		}
		return null;
	}

	/** L'indirizzo di chi chiede, come nei limiti di {@link ConsoleClients}. */
	private static String address(HttpExchange x) {
		return ConsoleClients.key(x.getRemoteAddress().getAddress());
	}

	private static void json(HttpExchange x, String body) throws IOException {
		send(x, "application/json; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
	}

	private static void send(HttpExchange x, String type, byte[] body) throws IOException {
		x.getResponseHeaders().set("Content-Type", type);
		x.sendResponseHeaders(200, body.length);
		x.getResponseBody().write(body);
	}
}
