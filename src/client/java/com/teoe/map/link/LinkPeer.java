package com.teoe.map.link;

import com.teoe.map.core.DimKey;
import com.teoe.map.link.LinkProtocol.LinkException;
import com.teoe.map.link.LinkProtocol.Message;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Un peer della condivisione (WP-115, guida §7.1): si collega all'hub indicato da {@link HubLocator}, entra nella
 * stanza del mondo corrente, manda le celle classificate da questa istanza ({@link #offerCell}) e applica allo
 * {@link LinkStore} quelle degli altri; all'ingresso in una stanza si riallinea col partner confrontando i digest.
 * <ul>
 *   <li><b>Niente eco:</b> si mandano solo le celle offerte da chi usa il peer (le classificazioni locali); quelle
 *   ricevute vanno allo store e basta.</li>
 *   <li><b>Uscita a blocchi:</b> le celle si raccolgono in un buffer limitato e partono ogni
 *   {@link Options#flushMillis()} in messaggi {@code CELLS}. Da scollegato non si raccolgono (le recupera la
 *   sincronizzazione al rientro).</li>
 *   <li><b>Sincronizzazione:</b> simmetrica tra nuovo e partner: ognuno manda i suoi digest per ogni dimensione e
 *   chiede all'altro i tile che lui ha diversi o che a sé mancano, al più {@link Options#tilesInFlight()} alla volta.</li>
 *   <li><b>Riconnessione:</b> attesa crescente da {@link Options#reconnectMinMillis()} a
 *   {@link Options#reconnectMaxMillis()}; al rientro si rientra nella stanza e si risincronizza.</li>
 *   <li><b>Dimensioni sconosciute</b> (WP-136): celle, digest e tile di una dimensione che lo store non ammette
 *   ({@link LinkStore#accepts}) si scartano con un warning per stanza; la connessione resta aperta.</li>
 *   <li><b>Coordinate oltre il bordo del mondo</b> (WP-140, {@link RemoteMerge#tileInWorld}): stessa cosa per la singola
 *   cella e il singolo tile, con un warning suo.</li>
 * </ul>
 * <b>Thread:</b> {@code teoe-map-net} fa la logica e le scritture, {@code teoe-map-net-read} legge i frame; i metodi
 * pubblici si chiamano da qualunque thread e non bloccano. Le callback di {@link LinkListener} arrivano su
 * {@code teoe-map-net}.
 */
public final class LinkPeer implements AutoCloseable {
	private static final Logger LOG = LoggerFactory.getLogger("teoe_map/link");
	/** Messaggi ricevuti al massimo in attesa del thread di rete: oltre la lettura aspetta (contropressione TCP). */
	private static final int MAX_PENDING_FRAMES = 256;
	/** Messaggi diretti al massimo in attesa di partire (WP-139). */
	static final int MAX_PENDING_DIRECT = 16;
	/** Caratteri al massimo dell'id di una dimensione non ammessa nel log. */
	private static final int MAX_LOGGED_ID = 64;

	/**
	 * Tempi e limiti del peer.
	 *
	 * @param pingMillis          dopo quanto silenzio in uscita si manda un {@code PING}
	 * @param deadMillis          dopo quanto silenzio in entrata la connessione è morta (anche timeout dell'handshake)
	 * @param flushMillis         ogni quanto partono le celle raccolte
	 * @param reconnectMinMillis  prima attesa tra due tentativi di connessione
	 * @param reconnectMaxMillis  attesa massima (raddoppia a ogni tentativo fallito)
	 * @param connectTimeoutMillis tempo massimo della connessione TCP
	 * @param tilesInFlight       tile chiesti e non ancora arrivati al massimo in una sincronizzazione
	 * @param maxPendingCells     celle al massimo in attesa di partire (oltre si scartano)
	 */
	public record Options(long pingMillis, long deadMillis, long flushMillis, long reconnectMinMillis,
			long reconnectMaxMillis, int connectTimeoutMillis, int tilesInFlight, int maxPendingCells) {
		public static final Options DEFAULTS = new Options(5_000, 15_000, 100, 1_000, 30_000, 5_000, 8, 131_072);
	}

	/** La stanza in cui il peer vuole stare. Un oggetto nuovo a ogni {@link #join}. */
	private record Room(String worldId, String playerName, LinkStore store, int joinToken) {
	}

	private final String token;
	private final long instanceId;
	private final HubLocator locator;
	private final LinkListener listener;
	private final Options options;
	private final CountDownLatch closeLatch = new CountDownLatch(1);
	private volatile boolean closed;
	private volatile boolean connected;
	/** Versione del protocollo annunciata: diversa solo nei test. */
	int protocolVersion = LinkProtocol.VERSION;

	// Protetti da "lock": chiamati da qualunque thread.
	private final Object lock = new Object();
	private @Nullable Room room;
	private int joinCounter;
	private @Nullable Connection active;
	private final Map<DimKey, CellBuffer> pendingCells = new LinkedHashMap<>();
	private int pendingCellCount;
	private boolean droppedCells;
	private byte @Nullable [] pendingPosition;
	private final List<LinkProtocol.Direct> pendingDirect = new ArrayList<>();
	/** Al più un completo, poi un avanzamento per dimensione ({@link #sendQueues}). */
	private final List<QueueShare> pendingQueues = new ArrayList<>();

	/** Solo thread di rete: {@code joinToken} della stanza che ha già il warning della dimensione non ammessa (WP-136). */
	private int warnedJoin;
	/** Come {@link #warnedJoin}, per le coordinate oltre il bordo del mondo (WP-140). */
	private int warnedCoordsJoin;

	public LinkPeer(String token, long instanceId, HubLocator locator, LinkListener listener, Options options) {
		if (token == null || token.isEmpty()) {
			throw new IllegalArgumentException("token vuoto: condivisione spenta");
		}
		this.token = token;
		this.instanceId = instanceId;
		this.locator = locator;
		this.listener = listener;
		this.options = options;
	}

	/** Avvia il thread di rete. */
	public void start() {
		Thread t = new Thread(this::run, "teoe-map-net");
		t.setDaemon(true);
		t.start();
	}

	public long instanceId() {
		return instanceId;
	}

	/** {@code true} dopo l'handshake e fino alla chiusura della connessione. */
	public boolean isConnected() {
		return connected;
	}

	/**
	 * Entra nella stanza {@code worldId} (esce da quella di prima): le celle ricevute vanno in {@code store}. Le celle
	 * offerte prima e non ancora partite si scartano (erano dell'altro mondo).
	 */
	public void join(String worldId, String playerName, LinkStore store) {
		synchronized (lock) {
			room = new Room(worldId, playerName, store, ++joinCounter);
			clearPendingLocked();
			wakeLocked();
		}
	}

	/** Esce dalla stanza (disconnect dal server di Minecraft). */
	public void leave() {
		synchronized (lock) {
			room = null;
			clearPendingLocked();
			wakeLocked();
		}
	}

	/**
	 * Offre una cella classificata da questa istanza ({@code state} = {@code CellState.id}). Parte con il prossimo
	 * blocco se il peer è collegato e in una stanza; altrimenti si scarta. Non blocca.
	 */
	public void offerCell(DimKey dim, int cx, int cz, int state) {
		synchronized (lock) {
			if (active == null || room == null) {
				return;
			}
			if (pendingCellCount >= options.maxPendingCells()) {
				if (!droppedCells) {
					droppedCells = true;
					LOG.warn("Condivisione: troppe celle in attesa di partire, le nuove si scartano");
				}
				return;
			}
			pendingCells.computeIfAbsent(dim, d -> new CellBuffer()).add(CellBatch.pack(cx, cz), (byte) state);
			pendingCellCount++;
		}
	}

	/** Manda una posizione (WP-118) alla stanza; se la precedente non è ancora partita la sostituisce. */
	public void sendPosition(byte[] payload) {
		synchronized (lock) {
			if (active == null || room == null) {
				return;
			}
			pendingPosition = payload.clone();
			wakeLocked();
		}
	}

	/**
	 * Manda le code di navigazione (WP-145) alla stanza; codifica e compressione sul thread di rete. Un completo
	 * sostituisce tutto quello che non è ancora partito, un avanzamento solo quello della stessa dimensione. Senza
	 * connessione o senza stanza non parte, e quello che aspetta si perde se la connessione cade o cambia la stanza.
	 */
	public void sendQueues(QueueShare share) {
		synchronized (lock) {
			if (active == null || room == null) {
				return;
			}
			pendingQueues.removeIf(p -> share instanceof QueueShare.Full
					|| share instanceof QueueShare.Advance n && p instanceof QueueShare.Advance o && o.dim().equals(n.dim()));
			pendingQueues.add(share);
			wakeLocked();
		}
	}

	/**
	 * Manda un messaggio a un solo membro della stanza (WP-139). Senza connessione, senza stanza o con già
	 * {@value #MAX_PENDING_DIRECT} in attesa non parte; quelli in attesa si perdono se la connessione cade o cambia la
	 * stanza, e nessuno li rimanda: un comando non deve arrivare minuti dopo.
	 *
	 * @return {@code false} se non partirà
	 */
	public boolean sendDirect(long to, byte[] payload) {
		synchronized (lock) {
			if (active == null || room == null || pendingDirect.size() >= MAX_PENDING_DIRECT) {
				return false;
			}
			pendingDirect.add(new LinkProtocol.Direct(to, payload.clone()));
			wakeLocked();
			return true;
		}
	}

	@Override
	public void close() {
		Connection c;
		synchronized (lock) {
			if (closed) {
				return;
			}
			closed = true;
			c = active;
		}
		closeLatch.countDown();
		if (c != null) {
			c.channel.close();
			c.post(() -> {
			});
		}
	}

	private void clearPendingLocked() {
		pendingCells.clear();
		pendingCellCount = 0;
		pendingPosition = null;
		pendingDirect.clear();
		pendingQueues.clear();
	}

	private void wakeLocked() {
		if (active != null) {
			Connection c = active;
			c.post(c::flushOutgoing);
		}
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Ciclo di connessione (thread teoe-map-net)

	private void run() {
		long backoff = options.reconnectMinMillis();
		while (!closed) {
			InetSocketAddress hub = locator.currentHub();
			if (hub == null) {
				pause(options.reconnectMinMillis());
				continue;
			}
			LinkListener.Reason reason;
			String detail;
			boolean established = false;
			Socket socket = new Socket();
			try {
				socket.connect(hub, options.connectTimeoutMillis());
				FrameChannel ch = FrameChannel.connect(socket, token, instanceId, protocolVersion,
						(int) options.deadMillis());
				established = true;
				backoff = options.reconnectMinMillis();
				socket.setSoTimeout((int) options.deadMillis());
				Connection c = new Connection(ch);
				c.run();
				reason = c.reason;
				detail = c.detail;
			} catch (LinkException e) {
				reason = e.reason();
				detail = e.getMessage();
			} catch (SocketTimeoutException e) {
				reason = LinkListener.Reason.TIMEOUT;
				detail = e.toString();
			} catch (IOException e) {
				reason = LinkListener.Reason.IO;
				detail = e.toString();
			} finally {
				try {
					socket.close();
				} catch (IOException ignored) {
					// chiusura
				}
			}
			if (closed) {
				if (established) {
					safely(() -> listener.disconnected(LinkListener.Reason.CLOSED, "chiuso"));
				}
				break;
			}
			if (established || reason == LinkListener.Reason.TOKEN || reason == LinkListener.Reason.VERSION) {
				LOG.warn("Condivisione: connessione con l'hub {} chiusa: {} ({})", hub, detail, reason);
			} else {
				LOG.debug("Condivisione: hub {} non raggiungibile: {}", hub, detail);
			}
			LinkListener.Reason r = reason;
			String d = detail;
			safely(() -> listener.disconnected(r, d));
			if (reason == LinkListener.Reason.IO || reason == LinkListener.Reason.TIMEOUT) {
				locator.hubLost(hub);
			} else if (!established && (reason == LinkListener.Reason.TOKEN || reason == LinkListener.Reason.VERSION
					|| reason == LinkListener.Reason.PROTOCOL)) {
				locator.hubRejected(hub);
			}
			if (reason == LinkListener.Reason.REKEY) {
				continue;
			}
			pause(backoff);
			backoff = Math.min(backoff * 2, options.reconnectMaxMillis());
		}
	}

	/** Una callback che lancia non deve far cadere la connessione: si scrive nel log e si va avanti. */
	private static void safely(Runnable callback) {
		try {
			callback.run();
		} catch (RuntimeException e) {
			LOG.warn("Condivisione: errore in una callback", e);
		}
	}

	private void pause(long millis) {
		try {
			closeLatch.await(millis, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			close();
		}
	}

	/**
	 * Thread di rete: {@code true} se lo store della stanza ammette {@code dim} (WP-136); altrimenti il messaggio non va
	 * applicato e, la prima volta nella stanza, si scrive un warning.
	 */
	private boolean accepts(Room r, DimKey dim) {
		if (r.store().accepts(dim)) {
			return true;
		}
		if (warnedJoin != r.joinToken()) {
			warnedJoin = r.joinToken();
			LOG.warn("Condivisione: dati scartati di una dimensione che non esiste su questo server: {} (i prossimi si "
					+ "scartano senza avviso)", printable(dim.id()));
		}
		return false;
	}

	/** Thread di rete: {@code true} se il tile L0 sta nel mondo (WP-140), altrimenti come {@link #accepts}. */
	private boolean tileInWorld(Room r, DimKey dim, int tileX, int tileZ) {
		if (RemoteMerge.tileInWorld(tileX, tileZ)) {
			return true;
		}
		warnCoords(r, dim, "tile", tileX, tileZ);
		return false;
	}

	/** Thread di rete: {@code cells} senza le celle oltre il bordo del mondo (WP-140); lo stesso oggetto se non ce ne sono. */
	private CellBatch cellsInWorld(Room r, DimKey dim, CellBatch cells) {
		long[] pos = cells.positions();
		int kept = 0;
		for (long p : pos) {
			int cx = CellBatch.unpackX(p);
			int cz = CellBatch.unpackZ(p);
			if (RemoteMerge.cellInWorld(cx, cz)) {
				kept++;
			} else {
				warnCoords(r, dim, "chunk", cx, cz);
			}
		}
		if (kept == pos.length) {
			return cells;
		}
		long[] keptPos = new long[kept];
		byte[] keptStates = new byte[kept];
		int n = 0;
		for (int i = 0; i < pos.length; i++) {
			if (RemoteMerge.cellInWorld(CellBatch.unpackX(pos[i]), CellBatch.unpackZ(pos[i]))) {
				keptPos[n] = pos[i];
				keptStates[n++] = cells.states()[i];
			}
		}
		return new CellBatch(keptPos, keptStates);
	}

	private void warnCoords(Room r, DimKey dim, String what, int x, int z) {
		if (warnedCoordsJoin != r.joinToken()) {
			warnedCoordsJoin = r.joinToken();
			LOG.warn("Condivisione: dati scartati oltre il bordo del mondo in {}: {} {}, {} (i prossimi si scartano senza "
					+ "avviso)", printable(dim.id()), what, x, z);
		}
	}

	/** Testo di un'altra istanza per il log: accorciato, con i soli caratteri ASCII stampabili. */
	static String printable(String s) {
		String cut = s.length() > MAX_LOGGED_ID ? s.substring(0, MAX_LOGGED_ID) + "..." : s;
		return cut.replaceAll("[^ -~]", "?");
	}

	/** Lavoro da fare sul thread di rete. */
	@FunctionalInterface
	private interface Event {
		void run() throws IOException;
	}

	/** Una connessione stabilita: vive solo dentro {@link #run()} sul thread di rete. */
	private final class Connection {
		final FrameChannel channel;
		final LinkedBlockingQueue<Event> events = new LinkedBlockingQueue<>();
		final Semaphore incoming = new Semaphore(MAX_PENDING_FRAMES);
		volatile boolean ended;
		LinkListener.Reason reason = LinkListener.Reason.IO;
		String detail = "";
		long lastSent;
		// Solo thread di rete.
		@Nullable Room sentRoom;
		@Nullable Room acceptedRoom;
		final Map<Long, SyncSession> syncs = new HashMap<>();

		Connection(FrameChannel channel) {
			this.channel = channel;
		}

		void post(Event e) {
			events.add(e);
		}

		void run() {
			synchronized (lock) {
				if (closed) {
					return;
				}
				active = this;
				droppedCells = false;
			}
			connected = true;
			Thread reader = new Thread(this::readLoop, "teoe-map-net-read");
			reader.setDaemon(true);
			reader.start();
			LOG.info("Condivisione: collegato all'hub {}", channel.socket().getRemoteSocketAddress());
			long flushNanos = TimeUnit.MILLISECONDS.toNanos(options.flushMillis());
			long pingNanos = TimeUnit.MILLISECONDS.toNanos(options.pingMillis());
			lastSent = System.nanoTime();
			long nextFlush = lastSent;
			try {
				while (!closed && !ended) {
					long now = System.nanoTime();
					long wait = Math.min(nextFlush, lastSent + pingNanos) - now;
					Event e = wait > 0 ? events.poll(wait, TimeUnit.NANOSECONDS) : events.poll();
					if (e != null) {
						e.run();
					}
					now = System.nanoTime();
					if (now - nextFlush >= 0) {
						flushOutgoing();
						nextFlush = now + flushNanos;
					}
					if (now - lastSent >= pingNanos) {
						send(new LinkProtocol.Ping());
					}
				}
			} catch (LinkException e) {
				fail(e.reason(), e.getMessage());
			} catch (LinkCrypto.CounterExhaustedException e) {
				fail(LinkListener.Reason.REKEY, e.getMessage());
			} catch (LinkCrypto.BadFrameException e) {
				fail(LinkListener.Reason.PROTOCOL, e.getMessage());
			} catch (SocketTimeoutException e) {
				fail(LinkListener.Reason.TIMEOUT, "nessun messaggio dall'hub da " + options.deadMillis() + " ms");
			} catch (IOException e) {
				fail(LinkListener.Reason.IO, e.toString());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				fail(LinkListener.Reason.CLOSED, "interrotto");
			} catch (RuntimeException e) {
				LOG.warn("Condivisione: errore sul thread di rete", e);
				fail(LinkListener.Reason.PROTOCOL, e.toString());
			} finally {
				ended = true;
				connected = false;
				channel.close();
				synchronized (lock) {
					if (active == this) {
						active = null;
					}
					clearPendingLocked();
				}
			}
		}

		private void fail(LinkListener.Reason r, String d) {
			if (!ended) {
				ended = true;
				reason = r;
				detail = d;
			}
		}

		private void readLoop() {
			try {
				while (!ended) {
					byte[] m = channel.receive();
					while (!incoming.tryAcquire(100, TimeUnit.MILLISECONDS)) {
						if (ended) {
							return;
						}
					}
					post(() -> {
						incoming.release();
						handle(m);
					});
				}
			} catch (IOException e) {
				post(() -> {
					throw e;
				});
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}

		private void send(Message m) throws IOException {
			channel.send(LinkProtocol.encode(m));
			lastSent = System.nanoTime();
		}

		// -----------------------------------------------------------------------------------------------------------
		// Uscita

		void flushOutgoing() throws IOException {
			Room r;
			Map<DimKey, CellBuffer> cells;
			byte[] position;
			List<LinkProtocol.Direct> direct;
			List<QueueShare> queues;
			synchronized (lock) {
				r = room;
				if (pendingCells.isEmpty()) {
					cells = Map.of();
				} else {
					cells = new LinkedHashMap<>(pendingCells);
					pendingCells.clear();
					pendingCellCount = 0;
				}
				position = pendingPosition;
				pendingPosition = null;
				direct = List.copyOf(pendingDirect);
				pendingDirect.clear();
				queues = List.copyOf(pendingQueues);
				pendingQueues.clear();
			}
			if (r != sentRoom) {
				changeRoom(r);
			}
			if (r == null) {
				return;
			}
			for (Map.Entry<DimKey, CellBuffer> e : cells.entrySet()) {
				CellBuffer b = e.getValue();
				for (int from = 0; from < b.size; from += LinkProtocol.MAX_CELLS_PER_MESSAGE) {
					int to = Math.min(b.size, from + LinkProtocol.MAX_CELLS_PER_MESSAGE);
					long[] pos = new long[to - from];
					byte[] st = new byte[to - from];
					System.arraycopy(b.positions, from, pos, 0, pos.length);
					System.arraycopy(b.states, from, st, 0, st.length);
					send(new LinkProtocol.Cells(e.getKey(), new CellBatch(pos, st)));
				}
			}
			if (position != null) {
				send(new LinkProtocol.Position(0, position));
			}
			for (LinkProtocol.Direct d : direct) {
				send(d);
			}
			for (QueueShare q : queues) {
				byte[] payload = q.encode();
				if (payload.length <= LinkProtocol.MAX_QUEUES) {
					send(new LinkProtocol.Queues(0, payload));
				} else {
					LOG.warn("Condivisione: code di navigazione troppo grandi, non mandate ({} byte)", payload.length);
				}
			}
		}

		private void changeRoom(@Nullable Room r) throws IOException {
			if (r == null) {
				send(new LinkProtocol.Leave());
			} else {
				send(new LinkProtocol.Join(r.worldId(), r.playerName(), r.joinToken()));
			}
			sentRoom = r;
			acceptedRoom = null;
			syncs.clear();
		}

		// -----------------------------------------------------------------------------------------------------------
		// Entrata

		private void handle(byte[] bytes) throws IOException {
			Message m = LinkProtocol.decode(bytes);
			switch (m) {
				case LinkProtocol.Ping p -> send(new LinkProtocol.Pong());
				case LinkProtocol.Pong p -> {
				}
				case LinkProtocol.HubInfo h -> safely(() -> listener.connected(h));
				case LinkProtocol.Members ms -> {
					Room r = sentRoom;
					if (r != null && ms.joinToken() == r.joinToken() && ms.worldId().equals(r.worldId())) {
						acceptedRoom = r;
						safely(() -> listener.members(ms.worldId(), ms.members()));
					}
				}
				default -> {
					Room r = acceptedRoom;
					if (r == null || r != sentRoom) {
						// Messaggio della stanza di prima ancora in viaggio, o stanza non ancora confermata.
						return;
					}
					handleRoom(r, m);
				}
			}
		}

		private void handleRoom(Room r, Message m) throws IOException {
			switch (m) {
				case LinkProtocol.Cells c -> {
					if (accepts(r, c.dim())) {
						CellBatch cells = cellsInWorld(r, c.dim(), c.cells());
						if (cells.size() > 0) {
							r.store().applyCells(c.dim(), cells);
						}
					}
				}
				case LinkProtocol.Position p -> safely(() -> listener.position(p.senderId(), p.payload()));
				case LinkProtocol.Queues q -> safely(() -> listener.queues(q.senderId(), q.payload()));
				case LinkProtocol.Direct d -> safely(() -> listener.direct(r.worldId(), d.otherId(), d.payload()));
				case LinkProtocol.SyncStart s -> startSync(r, s);
				case LinkProtocol.Digests d -> {
					SyncSession s = syncs.get(d.syncId());
					// Una dimensione non ammessa si salta qui (WP-136): con i digest vuoti dello store si chiederebbero
					// tutti i suoi tile per poi scartarli.
					if (s != null && accepts(r, d.dim())) {
						s.pendingCompares++;
						TileDigests theirs = d.digests();
						s.mine(d.dim()).whenComplete((mine, err) -> post(() -> compare(r, s, d.dim(), theirs, mine, err)));
					}
				}
				case LinkProtocol.DigestsEnd d -> {
					SyncSession s = syncs.get(d.syncId());
					if (s != null) {
						s.otherEnded = true;
						checkDone(s);
					}
				}
				case LinkProtocol.TileRequest t -> {
					// Non ammessa (WP-136): solo il warning. Lo store dà null e si risponde col tile vuoto, così chi ha
					// chiesto finisce la sua sincronizzazione. Lo stesso, senza leggere lo store, per un tile oltre il bordo
					// del mondo (WP-140).
					boolean known = accepts(r, t.dim());
					for (int i = 0; i < t.tileX().length; i++) {
						int x = t.tileX()[i];
						int z = t.tileZ()[i];
						if (known && !tileInWorld(r, t.dim(), x, z)) {
							sendTile(r, t.syncId(), t.dim(), x, z, null, null);
							continue;
						}
						r.store().tileCells(t.dim(), x, z)
								.whenComplete((cells, err) -> post(() -> sendTile(r, t.syncId(), t.dim(), x, z, cells, err)));
					}
				}
				case LinkProtocol.TileData t -> receiveTile(r, t);
				case LinkProtocol.SyncStop s -> syncs.remove(s.syncId());
				default -> {
					// Tipi sconosciuti o non per un peer: si ignorano.
				}
			}
		}

		// -----------------------------------------------------------------------------------------------------------
		// Sincronizzazione

		private void startSync(Room r, LinkProtocol.SyncStart start) throws IOException {
			if (start.asNew()) {
				// Un nuovo partner (il precedente è uscito): si ricomincia da capo.
				syncs.values().removeIf(s -> s.asNew);
			}
			SyncSession s = new SyncSession(start.syncId(), start.otherId(), start.asNew(), r.store());
			syncs.put(s.id, s);
			Set<DimKey> dims = r.store().dimensions();
			s.pendingOwnDigests = dims.size();
			if (dims.isEmpty()) {
				send(new LinkProtocol.DigestsEnd(s.id));
				s.ownEnded = true;
				return;
			}
			for (DimKey dim : dims) {
				s.mine(dim).whenComplete((mine, err) -> post(() -> sendDigests(s, dim, mine, err)));
			}
		}

		private void sendDigests(SyncSession s, DimKey dim, @Nullable TileDigests mine, @Nullable Throwable err)
				throws IOException {
			if (syncs.get(s.id) != s) {
				return;
			}
			if (err != null) {
				LOG.warn("Condivisione: digest di {} non letti", dim.id(), err);
			} else if (mine != null) {
				int n = mine.size();
				for (int from = 0; from < n; from += LinkProtocol.MAX_DIGESTS_PER_MESSAGE) {
					int to = Math.min(n, from + LinkProtocol.MAX_DIGESTS_PER_MESSAGE);
					int[] tx = new int[to - from];
					int[] tz = new int[to - from];
					long[] dg = new long[to - from];
					System.arraycopy(mine.tileX(), from, tx, 0, tx.length);
					System.arraycopy(mine.tileZ(), from, tz, 0, tz.length);
					System.arraycopy(mine.digest(), from, dg, 0, dg.length);
					send(new LinkProtocol.Digests(s.id, dim, new TileDigests(tx, tz, dg)));
				}
			}
			if (--s.pendingOwnDigests == 0) {
				send(new LinkProtocol.DigestsEnd(s.id));
				s.ownEnded = true;
				checkDone(s);
			}
		}

		private void compare(Room r, SyncSession s, DimKey dim, TileDigests theirs, @Nullable TileDigests mine,
				@Nullable Throwable err) throws IOException {
			if (syncs.get(s.id) != s) {
				return;
			}
			if (err != null) {
				LOG.warn("Condivisione: digest di {} non letti", dim.id(), err);
			}
			Map<Long, Long> index = s.index(dim, mine);
			for (int i = 0; i < theirs.size(); i++) {
				if (!tileInWorld(r, dim, theirs.tileX()[i], theirs.tileZ()[i])) {
					continue; // WP-140: non si chiede mai
				}
				long key = CellBatch.pack(theirs.tileX()[i], theirs.tileZ()[i]);
				Long d = index.get(key);
				if (d == null || d != theirs.digest()[i]) {
					s.wanted.add(new Want(dim, theirs.tileX()[i], theirs.tileZ()[i]));
				}
			}
			s.pendingCompares--;
			pump(s);
			checkDone(s);
		}

		private void pump(SyncSession s) throws IOException {
			while (s.inFlight < options.tilesInFlight() && !s.wanted.isEmpty()) {
				DimKey dim = s.wanted.peek().dim();
				int free = options.tilesInFlight() - s.inFlight;
				List<Want> batch = new ArrayList<>(free);
				Iterator<Want> it = s.wanted.iterator();
				while (it.hasNext() && batch.size() < free) {
					Want w = it.next();
					if (w.dim().equals(dim)) {
						batch.add(w);
						it.remove();
					}
				}
				int[] tx = new int[batch.size()];
				int[] tz = new int[batch.size()];
				for (int i = 0; i < batch.size(); i++) {
					tx[i] = batch.get(i).tileX();
					tz[i] = batch.get(i).tileZ();
				}
				s.inFlight += batch.size();
				send(new LinkProtocol.TileRequest(s.id, dim, tx, tz));
			}
		}

		private void sendTile(Room r, long syncId, DimKey dim, int x, int z, byte @Nullable [] cells,
				@Nullable Throwable err) throws IOException {
			if (r != sentRoom) {
				return;
			}
			if (err != null) {
				LOG.warn("Condivisione: tile {} {},{} non letto", dim.id(), x, z, err);
			}
			byte[] data = cells == null || err != null ? new byte[0] : LinkProtocol.compressTile(cells);
			send(new LinkProtocol.TileData(syncId, dim, x, z, data));
			SyncSession s = syncs.get(syncId);
			if (s != null) {
				s.sent++;
			}
		}

		private void receiveTile(Room r, LinkProtocol.TileData t) throws IOException {
			boolean hasData = t.compressed().length > 0 && accepts(r, t.dim())
					&& tileInWorld(r, t.dim(), t.tileX(), t.tileZ());
			if (hasData) {
				try {
					r.store().applyTile(t.dim(), t.tileX(), t.tileZ(), LinkProtocol.decompressTile(t.compressed()));
				} catch (LinkException e) {
					LOG.warn("Condivisione: tile {} {},{} scartato: {}", t.dim().id(), t.tileX(), t.tileZ(), e.getMessage());
				}
			}
			if (t.syncId() == 0) {
				return;
			}
			SyncSession s = syncs.get(t.syncId());
			if (s != null && s.inFlight > 0) {
				s.inFlight--;
				if (hasData) {
					s.received++;
				}
				pump(s);
				checkDone(s);
			}
		}

		private void checkDone(SyncSession s) throws IOException {
			if (s.ownEnded && s.otherEnded && s.pendingCompares == 0 && s.wanted.isEmpty() && s.inFlight == 0
					&& syncs.get(s.id) == s) {
				syncs.remove(s.id);
				send(new LinkProtocol.SyncDone(s.id));
				safely(() -> listener.syncFinished(s.otherId, s.asNew, s.received, s.sent));
			}
		}
	}

	private record Want(DimKey dim, int tileX, int tileZ) {
	}

	/** Stato di una sincronizzazione dalla parte di questo peer (solo thread di rete). */
	private static final class SyncSession {
		final long id;
		final long otherId;
		final boolean asNew;
		final LinkStore store;
		final Map<DimKey, CompletableFuture<TileDigests>> mine = new HashMap<>();
		final Map<DimKey, Map<Long, Long>> index = new HashMap<>();
		final ArrayDeque<Want> wanted = new ArrayDeque<>();
		int pendingOwnDigests;
		int pendingCompares;
		int inFlight;
		int received;
		int sent;
		boolean ownEnded;
		boolean otherEnded;

		SyncSession(long id, long otherId, boolean asNew, LinkStore store) {
			this.id = id;
			this.otherId = otherId;
			this.asNew = asNew;
			this.store = store;
		}

		/** I digest di questa istanza per {@code dim}, chiesti allo store una volta per sincronizzazione. */
		CompletableFuture<TileDigests> mine(DimKey dim) {
			return mine.computeIfAbsent(dim, store::digests);
		}

		Map<Long, Long> index(DimKey dim, @Nullable TileDigests digests) {
			return index.computeIfAbsent(dim, d -> {
				Map<Long, Long> m = new HashMap<>();
				if (digests != null) {
					for (int i = 0; i < digests.size(); i++) {
						m.put(CellBatch.pack(digests.tileX()[i], digests.tileZ()[i]), digests.digest()[i]);
					}
				}
				return m;
			});
		}
	}

	/** Celle in attesa di partire per una dimensione (array che crescono). */
	private static final class CellBuffer {
		long[] positions = new long[64];
		byte[] states = new byte[64];
		int size;

		void add(long pos, byte state) {
			if (size == positions.length) {
				positions = java.util.Arrays.copyOf(positions, size * 2);
				states = java.util.Arrays.copyOf(states, size * 2);
			}
			positions[size] = pos;
			states[size] = state;
			size++;
		}
	}
}
