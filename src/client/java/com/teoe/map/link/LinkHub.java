package com.teoe.map.link;

import com.teoe.map.core.LanAddresses;
import com.teoe.map.link.LinkProtocol.HubInfo;
import com.teoe.map.link.LinkProtocol.LinkException;
import com.teoe.map.link.LinkProtocol.Member;
import com.teoe.map.link.LinkProtocol.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * L'hub (WP-115, guida §7.1): accetta i peer autenticati, li divide in stanze (una per {@code WorldId}) e ripete i
 * messaggi. È solo un ripetitore: non legge né scrive dati della mappa; anche l'istanza che lo ospita gli si collega
 * come un peer qualunque (WP-117).
 * <ul>
 *   <li>{@code CELLS}, {@code POSITION} e {@code QUEUES} (WP-145) vanno a tutti i membri della stanza tranne il mittente (niente eco);</li>
 *   <li>{@code DIRECT} (WP-139) va a un solo membro della stessa stanza, con l'id vero del mittente;</li>
 *   <li>all'ingresso in una stanza non vuota il nuovo si sincronizza con il <b>partner</b>, il membro entrato da più
 *   tempo: l'hub manda {@code SYNC_START} a tutti e due e instrada per id i messaggi della sincronizzazione; i
 *   {@code TILE_DATA} del nuovo vanno anche al resto della stanza (con id 0). Se il partner esce prima che la
 *   sincronizzazione finisca (i due {@code SYNC_DONE}) se ne sceglie un altro e si ricomincia;</li>
 *   <li>ogni peer ha una coda di uscita limitata in byte: se si riempie (peer lento) l'hub lo disconnette;</li>
 *   <li>una connessione che non viene dalla rete locale ({@link LanAddresses#isLocalOrShared}, WP-142) si chiude
 *   subito.</li>
 * </ul>
 * <b>Thread:</b> uno per l'accettazione ({@code teoe-map-hub-accept}) e due per connessione
 * ({@code teoe-map-hub-<n>} legge, {@code teoe-map-hub-<n>-w} scrive), tutti daemon; lo stato delle stanze è
 * protetto dal monitor dell'hub.
 */
public final class LinkHub implements AutoCloseable {
	private static final Logger LOG = LoggerFactory.getLogger("teoe_map/link");
	private static final byte[] PING = LinkProtocol.encode(new LinkProtocol.Ping());
	private static final byte[] PONG = LinkProtocol.encode(new LinkProtocol.Pong());
	/** Segnale per il thread di scrittura: connessione chiusa. */
	private static final byte[] STOP = new byte[0];

	/**
	 * Tempi e limiti dell'hub.
	 *
	 * @param pingMillis  dopo quanto silenzio in uscita si manda un {@code PING}
	 * @param deadMillis  dopo quanto silenzio in entrata la connessione è morta (anche timeout dell'handshake)
	 * @param queueBytes  byte al massimo nella coda di uscita di un peer, oltre il peer si disconnette
	 */
	public record Options(long pingMillis, long deadMillis, long queueBytes) {
		public static final Options DEFAULTS = new Options(5_000, 15_000, 16L << 20);
	}

	private final ServerSocket server;
	private final String token;
	private final HubInfo info;
	private final Options options;
	private final AtomicInteger connCounter = new AtomicInteger();
	private volatile boolean closed;
	/** Solo thread di accettazione: già scritto il warning di una connessione da un indirizzo non ammesso (WP-142). */
	private boolean warnedAddress;

	// Stato condiviso, protetto da "this".
	private final Map<Long, Conn> conns = new HashMap<>();
	private final Map<String, Room> rooms = new HashMap<>();
	private final Map<Long, Sync> syncs = new HashMap<>();

	private LinkHub(ServerSocket server, String token, HubInfo info, Options options) {
		this.server = server;
		this.token = token;
		this.info = info;
		this.options = options;
	}

	/**
	 * Avvia un hub su un {@link ServerSocket} già aperto (lo apre l'elezione del WP-116). Chiudere l'hub chiude il
	 * socket e tutti i peer.
	 *
	 * @param token token condiviso; vuoto non è ammesso (condivisione spenta)
	 * @param info  id dell'hub e nomi dell'istanza che lo ospita, mandati a ogni peer in {@code HUB_INFO}
	 */
	public static LinkHub start(ServerSocket bound, String token, HubInfo info, Options options) {
		if (token == null || token.isEmpty()) {
			throw new IllegalArgumentException("token vuoto: condivisione spenta");
		}
		LinkHub hub = new LinkHub(bound, token, info, options);
		Thread t = new Thread(hub::acceptLoop, "teoe-map-hub-accept");
		t.setDaemon(true);
		t.start();
		LOG.info("Hub della condivisione avviato sulla porta {}", bound.getLocalPort());
		return hub;
	}

	/** Porta su cui l'hub accetta. */
	public int port() {
		return server.getLocalPort();
	}

	public HubInfo info() {
		return info;
	}

	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		try {
			server.close();
		} catch (IOException ignored) {
			// chiusura
		}
		List<Conn> all;
		synchronized (this) {
			all = new ArrayList<>(conns.values());
		}
		for (Conn c : all) {
			c.close();
		}
		LOG.info("Hub della condivisione chiuso");
	}

	/** Id dei membri della stanza in ordine d'ingresso (test). */
	synchronized List<Long> members(String worldId) {
		Room room = rooms.get(worldId);
		if (room == null) {
			return List.of();
		}
		List<Long> ids = new ArrayList<>();
		for (Conn c : room.members) {
			ids.add(c.id);
		}
		return ids;
	}

	/** Peer autenticati collegati (test). */
	synchronized int connectionCount() {
		return conns.size();
	}

	private void acceptLoop() {
		while (!closed) {
			Socket s;
			try {
				s = server.accept();
			} catch (IOException e) {
				if (!closed) {
					LOG.warn("Hub: accettazione interrotta ({})", e.toString());
					close();
				}
				return;
			}
			if (!LanAddresses.isLocalOrShared(s.getInetAddress())) {
				refuse(s);
				continue;
			}
			Conn c = new Conn(s, connCounter.incrementAndGet());
			Thread t = new Thread(c::readLoop, "teoe-map-hub-" + c.n);
			t.setDaemon(true);
			t.start();
		}
	}

	/** Da fuori della rete locale (WP-142): si chiude senza leggere né mandare un byte e senza un thread. */
	private void refuse(Socket s) {
		if (warnedAddress) {
			LOG.debug("Hub: rifiutata una connessione da {}", s.getInetAddress());
		} else {
			warnedAddress = true;
			LOG.warn("Hub: rifiutata una connessione da {}: si accettano solo indirizzi della rete locale (le prossime si "
					+ "rifiutano senza avviso)", s.getInetAddress());
		}
		try {
			s.close();
		} catch (IOException ignored) {
			// chiusura
		}
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Stanze e sincronizzazioni (sotto il monitor dell'hub)

	private static final class Room {
		final String worldId;
		/** In ordine d'ingresso: il primo è il partner delle sincronizzazioni. */
		final List<Conn> members = new ArrayList<>();

		Room(String worldId) {
			this.worldId = worldId;
		}
	}

	private static final class Sync {
		final long id;
		final Conn newcomer;
		final Conn partner;
		boolean newDone;
		boolean partnerDone;

		Sync(long id, Conn newcomer, Conn partner) {
			this.id = id;
			this.newcomer = newcomer;
			this.partner = partner;
		}
	}

	private synchronized void register(Conn c) {
		Conn old = conns.put(c.id, c);
		if (old != null) {
			// Stessa istanza che si ricollega prima che la connessione vecchia sia data per morta.
			LOG.info("Hub: {} si ricollega, chiusa la connessione precedente", Long.toHexString(c.id));
			old.close();
		}
	}

	private synchronized void unregister(Conn c) {
		conns.remove(c.id, c);
		leaveRoom(c);
	}

	private synchronized void join(Conn c, LinkProtocol.Join j) {
		leaveRoom(c);
		if (closed || c.closed) {
			return;
		}
		c.playerName = j.playerName();
		c.joinToken = j.joinToken();
		Room room = rooms.computeIfAbsent(j.worldId(), Room::new);
		Conn partner = room.members.isEmpty() ? null : room.members.get(0);
		room.members.add(c);
		c.room = room;
		sendMembers(room);
		if (partner != null) {
			startSync(c, partner);
		}
	}

	private void leaveRoom(Conn c) {
		Room room = c.room;
		if (room == null) {
			return;
		}
		room.members.remove(c);
		c.room = null;
		if (room.members.isEmpty()) {
			rooms.remove(room.worldId);
		} else {
			sendMembers(room);
		}
		// Sincronizzazione in cui c era il nuovo: annullata.
		if (c.sync != null) {
			Sync s = c.sync;
			c.sync = null;
			syncs.remove(s.id);
			s.partner.enqueue(LinkProtocol.encode(new LinkProtocol.SyncStop(s.id)));
		}
		// Sincronizzazioni in cui c era il partner: si ricomincia con un altro, se c'è.
		List<Sync> orphaned = new ArrayList<>();
		for (Sync s : syncs.values()) {
			if (s.partner == c) {
				orphaned.add(s);
			}
		}
		for (Sync s : orphaned) {
			syncs.remove(s.id);
			s.newcomer.sync = null;
			Conn replacement = null;
			for (Conn m : room.members) {
				if (m != s.newcomer) {
					replacement = m;
					break;
				}
			}
			if (replacement != null) {
				startSync(s.newcomer, replacement);
			} else {
				s.newcomer.enqueue(LinkProtocol.encode(new LinkProtocol.SyncStop(s.id)));
			}
		}
	}

	private void startSync(Conn newcomer, Conn partner) {
		long id;
		do {
			id = LinkCrypto.randomLong();
		} while (id == 0 || syncs.containsKey(id));
		Sync s = new Sync(id, newcomer, partner);
		syncs.put(id, s);
		newcomer.sync = s;
		newcomer.enqueue(LinkProtocol.encode(new LinkProtocol.SyncStart(id, partner.id, true)));
		partner.enqueue(LinkProtocol.encode(new LinkProtocol.SyncStart(id, newcomer.id, false)));
	}

	private void sendMembers(Room room) {
		List<Member> list = new ArrayList<>(room.members.size());
		for (Conn m : room.members) {
			list.add(new Member(m.id, m.playerName));
		}
		list = List.copyOf(list);
		for (Conn m : new ArrayList<>(room.members)) {
			m.enqueue(LinkProtocol.encode(new LinkProtocol.Members(room.worldId, m.joinToken, list)));
		}
	}

	/** Ripete {@code message} a tutti i membri della stanza di {@code from} tranne lui. */
	private synchronized void toRoom(Conn from, byte[] message) {
		Room room = from.room;
		if (room == null) {
			return;
		}
		for (Conn m : new ArrayList<>(room.members)) {
			if (m != from) {
				m.enqueue(message);
			}
		}
	}

	/** Consegna {@code d} al suo destinatario, se è nella stanza di {@code from}. */
	private synchronized void toMember(Conn from, LinkProtocol.Direct d) {
		if (from.room == null || d.payload().length > LinkProtocol.MAX_DIRECT) {
			LOG.debug("Hub: scartato un messaggio diretto di {} byte da {}", d.payload().length, Long.toHexString(from.id));
			return;
		}
		for (Conn m : from.room.members) {
			if (m != from && m.id == d.otherId()) {
				m.enqueue(LinkProtocol.encode(new LinkProtocol.Direct(from.id, d.payload())));
				return;
			}
		}
	}

	private synchronized void routeSync(Conn from, int type, byte[] message) {
		Sync s = syncs.get(LinkProtocol.syncIdOf(message));
		if (s == null || (s.newcomer != from && s.partner != from)) {
			return;
		}
		if (type == LinkProtocol.T_SYNC_DONE) {
			if (from == s.newcomer) {
				s.newDone = true;
			} else {
				s.partnerDone = true;
			}
			if (s.newDone && s.partnerDone) {
				syncs.remove(s.id);
				if (s.newcomer.sync == s) {
					s.newcomer.sync = null;
				}
			}
			return;
		}
		Conn to = from == s.newcomer ? s.partner : s.newcomer;
		to.enqueue(message);
		if (type == LinkProtocol.T_TILE_DATA && from == s.newcomer && from.room != null) {
			// I dati del nuovo vanno a tutta la stanza: id 0 = tile da applicare e basta.
			byte[] broadcast = LinkProtocol.withSyncId(message, 0);
			for (Conn m : new ArrayList<>(from.room.members)) {
				if (m != s.newcomer && m != s.partner) {
					m.enqueue(broadcast);
				}
			}
		}
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Connessioni

	private final class Conn {
		final Socket socket;
		final int n;
		final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
		final AtomicLong queuedBytes = new AtomicLong();
		volatile boolean closed;
		volatile FrameChannel channel;
		long id;
		// Sotto il monitor dell'hub.
		String playerName = "";
		int joinToken;
		Room room;
		Sync sync;

		Conn(Socket socket, int n) {
			this.socket = socket;
			this.n = n;
		}

		void readLoop() {
			boolean registered = false;
			try {
				FrameChannel ch = FrameChannel.accept(socket, token, info.hubId(), LinkProtocol.VERSION,
						(int) options.deadMillis());
				channel = ch;
				id = ch.remoteId();
				socket.setSoTimeout((int) options.deadMillis());
				register(this);
				registered = true;
				Thread w = new Thread(this::writeLoop, "teoe-map-hub-" + n + "-w");
				w.setDaemon(true);
				w.start();
				enqueue(LinkProtocol.encode(info));
				LOG.info("Hub: collegato il peer {} ({})", Long.toHexString(id), socket.getRemoteSocketAddress());
				while (!closed) {
					handle(ch.receive());
				}
			} catch (FrameChannel.PeerLeftException e) {
				if (!closed) {
					LOG.info("Hub: connessione {} chiusa: {}", socket.getRemoteSocketAddress(), e.getMessage());
				}
			} catch (LinkException e) {
				if (!closed) {
					LOG.warn("Hub: connessione {} chiusa: {} ({})", socket.getRemoteSocketAddress(), e.getMessage(),
							e.reason());
				}
			} catch (SocketTimeoutException e) {
				if (!closed) {
					LOG.warn("Hub: il peer {} non risponde da {} ms, disconnesso", Long.toHexString(id),
							options.deadMillis());
				}
			} catch (IOException e) {
				if (!closed && !(e instanceof SocketException)) {
					LOG.info("Hub: connessione {} chiusa ({})", socket.getRemoteSocketAddress(), e.toString());
				}
			} catch (RuntimeException e) {
				LOG.warn("Hub: errore sulla connessione {}", socket.getRemoteSocketAddress(), e);
			} finally {
				close();
				if (registered) {
					unregister(this);
					LOG.info("Hub: scollegato il peer {}", Long.toHexString(id));
				}
			}
		}

		private void handle(byte[] message) throws IOException {
			Message m = LinkProtocol.decode(message);
			int type = LinkProtocol.typeOf(message);
			switch (m) {
				case LinkProtocol.Ping p -> enqueue(PONG);
				case LinkProtocol.Join j -> join(this, j);
				case LinkProtocol.Leave l -> {
					synchronized (LinkHub.this) {
						leaveRoom(this);
					}
				}
				case LinkProtocol.Cells c -> toRoom(this, message);
				case LinkProtocol.Position p -> toRoom(this, LinkProtocol.encode(new LinkProtocol.Position(id, p.payload())));
				case LinkProtocol.Queues q -> toRoom(this, LinkProtocol.encode(new LinkProtocol.Queues(id, q.payload())));
				case LinkProtocol.Direct d -> toMember(this, d);
				case LinkProtocol.Digests d -> routeSync(this, type, message);
				case LinkProtocol.DigestsEnd d -> routeSync(this, type, message);
				case LinkProtocol.TileRequest r -> routeSync(this, type, message);
				case LinkProtocol.TileData t -> routeSync(this, type, message);
				case LinkProtocol.SyncDone d -> routeSync(this, type, message);
				default -> {
					// PONG, messaggi dell'hub mandati da un peer, tipi sconosciuti: si ignorano.
				}
			}
		}

		private void writeLoop() {
			try {
				while (!closed) {
					byte[] m = queue.poll(options.pingMillis(), TimeUnit.MILLISECONDS);
					if (m == STOP || closed) {
						return;
					}
					if (m == null) {
						m = PING;
					} else {
						queuedBytes.addAndGet(-m.length);
					}
					channel.send(m);
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (IOException e) {
				// la lettura se ne accorge e fa pulizia
			} finally {
				close();
			}
		}

		/** Accoda un messaggio; se la coda supera il limite il peer è troppo lento e si disconnette. */
		void enqueue(byte[] message) {
			if (closed) {
				return;
			}
			if (queuedBytes.addAndGet(message.length) > options.queueBytes()) {
				LOG.warn("Hub: il peer {} è troppo lento (coda di uscita piena), disconnesso", Long.toHexString(id));
				close();
				return;
			}
			queue.add(message);
		}

		void close() {
			if (closed) {
				return;
			}
			closed = true;
			try {
				socket.close();
			} catch (IOException ignored) {
				// chiusura
			}
			queue.clear();
			queue.add(STOP);
		}
	}

	/** Per {@code LinkHubTest}: il numero di stanze aperte. */
	synchronized int roomCount() {
		return rooms.size();
	}
}
