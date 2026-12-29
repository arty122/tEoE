package com.teoe.map.link;

import com.teoe.map.core.DimKey;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Formato del trasporto (WP-115, guida §7.1): frame ({@code u32} di lunghezza + contenuto), messaggi in chiaro
 * dell'handshake e messaggi cifrati dopo l'handshake. Tutto big-endian; le stringhe sono {@code u16} di lunghezza +
 * UTF-8.
 * <p>
 * Un messaggio è un byte di tipo seguito dal corpo. I tipi che l'hub instrada per sincronizzazione
 * ({@code DIGESTS}, {@code DIGESTS_END}, {@code TILE_REQUEST}, {@code TILE_DATA}, {@code SYNC_DONE}) hanno l'id della
 * sincronizzazione subito dopo il tipo ({@link #syncIdOf}). Un tipo sconosciuto (versione minore più nuova) diventa
 * {@link Unknown} e si ignora; {@link #VERSION} cambia solo per cambi incompatibili.
 */
public final class LinkProtocol {
	/** Versione del protocollo: deve essere uguale tra peer e hub. */
	public static final int VERSION = 1;
	/** "TEOL": primi byte del primo frame di un peer, per riconoscere subito chi non parla questo protocollo. */
	public static final int MAGIC = 0x54454F4C;
	/** Contenuto massimo di un frame (1 MiB): oltre la connessione si chiude. */
	public static final int MAX_FRAME = 1 << 20;
	/** Contenuto massimo di un frame dell'handshake (prima dell'autenticazione si accetta poco). */
	public static final int MAX_HANDSHAKE_FRAME = 4096;
	/** Messaggio in chiaro più grande che sta in un frame cifrato. */
	public static final int MAX_MESSAGE = MAX_FRAME - LinkCrypto.TAG_BYTES;
	/** Celle al massimo in un {@code CELLS} (9 byte l'una: ben sotto {@link #MAX_MESSAGE}). */
	public static final int MAX_CELLS_PER_MESSAGE = 32_768;
	/** Digest al massimo in un {@code DIGESTS} (16 byte l'uno). */
	public static final int MAX_DIGESTS_PER_MESSAGE = 16_384;
	/** Contenuto massimo di un {@code DIRECT} (WP-139): l'hub scarta i più grandi. */
	public static final int MAX_DIRECT = 1024;
	/** Contenuto massimo di un {@code QUEUES} (WP-145): quello che resta di un frame. */
	public static final int MAX_QUEUES = MAX_MESSAGE - 13;
	/** Byte al massimo di una stringa. */
	public static final int MAX_STRING = 4096;

	// Tipi dei messaggi cifrati.
	public static final byte T_HUB_INFO = 1;
	public static final byte T_JOIN = 2;
	public static final byte T_LEAVE = 3;
	public static final byte T_MEMBERS = 4;
	public static final byte T_CELLS = 5;
	public static final byte T_SYNC_START = 6;
	public static final byte T_DIGESTS = 7;
	public static final byte T_DIGESTS_END = 8;
	public static final byte T_TILE_REQUEST = 9;
	public static final byte T_TILE_DATA = 10;
	public static final byte T_POSITION = 11;
	public static final byte T_PING = 12;
	public static final byte T_PONG = 13;
	public static final byte T_SYNC_DONE = 14;
	public static final byte T_SYNC_STOP = 15;
	public static final byte T_DIRECT = 16;
	public static final byte T_QUEUES = 17;

	// Tipi dei messaggi in chiaro dell'handshake.
	static final byte H_HELLO = 1;
	static final byte H_CHALLENGE = 2;
	static final byte H_PROOF = 3;
	static final byte H_ACCEPT = 4;
	static final byte H_REJECT = 5;

	private LinkProtocol() {
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Frame

	/** Una connessione chiusa per un motivo preciso (rifiuto dell'handshake, frame non valido, ...). */
	public static class LinkException extends IOException {
		private final LinkListener.Reason reason;

		public LinkException(LinkListener.Reason reason, String message) {
			super(message);
			this.reason = reason;
		}

		public LinkException(LinkListener.Reason reason, String message, Throwable cause) {
			super(message, cause);
			this.reason = reason;
		}

		public LinkListener.Reason reason() {
			return reason;
		}
	}

	/** Scrive un frame: lunghezza {@code u32} e contenuto. Non fa flush. */
	public static void writeFrame(OutputStream out, byte[] content) throws IOException {
		if (content.length > MAX_FRAME) {
			throw new IllegalArgumentException("frame troppo grande: " + content.length);
		}
		int n = content.length;
		out.write(new byte[]{(byte) (n >>> 24), (byte) (n >>> 16), (byte) (n >>> 8), (byte) n});
		out.write(content);
	}

	/**
	 * Legge un frame. {@link EOFException} se la connessione si chiude prima; {@link LinkException} ({@code PROTOCOL})
	 * se il frame supera {@code max} byte: non si legge e la connessione va chiusa.
	 */
	public static byte[] readFrame(DataInputStream in, int max) throws IOException {
		long n = in.readInt() & 0xFFFF_FFFFL;
		if (n > max) {
			throw new LinkException(LinkListener.Reason.PROTOCOL, "frame troppo grande: " + n + " byte (massimo " + max + ")");
		}
		byte[] content = new byte[(int) n];
		in.readFully(content);
		return content;
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Handshake (in chiaro)

	/** Messaggi dell'handshake: HELLO (peer), CHALLENGE (hub), PROOF (peer), ACCEPT o REJECT (hub). */
	public sealed interface Handshake permits Hello, Challenge, Proof, Accept, Reject {
	}

	public record Hello(int version, long instanceId, byte[] nonce) implements Handshake {
	}

	/** Risposta dell'hub: la sua prova del token sui due nonce. */
	public record Challenge(int version, long hubId, byte[] nonce, byte[] proof) implements Handshake {
	}

	public record Proof(byte[] proof) implements Handshake {
	}

	public record Accept() implements Handshake {
	}

	/** Rifiuto dell'hub con il motivo, la sua versione del protocollo e un testo per il log. */
	public record Reject(LinkListener.Reason reason, int version, String text) implements Handshake {
	}

	public static byte[] encodeHandshake(Handshake m) {
		Writer w = new Writer();
		switch (m) {
			case Hello h -> {
				w.u8(H_HELLO);
				w.i32(MAGIC);
				w.u16(h.version());
				w.i64(h.instanceId());
				w.bytes(h.nonce());
			}
			case Challenge c -> {
				w.u8(H_CHALLENGE);
				w.u16(c.version());
				w.i64(c.hubId());
				w.bytes(c.nonce());
				w.bytes(c.proof());
			}
			case Proof p -> {
				w.u8(H_PROOF);
				w.bytes(p.proof());
			}
			case Accept a -> w.u8(H_ACCEPT);
			case Reject r -> {
				w.u8(H_REJECT);
				w.u8(r.reason().ordinal());
				w.u16(r.version());
				w.str(r.text());
			}
		}
		return w.toByteArray();
	}

	public static Handshake decodeHandshake(byte[] data) throws LinkException {
		try {
			ByteBuffer b = ByteBuffer.wrap(data);
			byte type = b.get();
			Handshake m = switch (type) {
				case H_HELLO -> {
					if (b.getInt() != MAGIC) {
						throw new LinkException(LinkListener.Reason.PROTOCOL, "non è un peer di tEoE Map");
					}
					yield new Hello(b.getShort() & 0xFFFF, b.getLong(), bytes(b));
				}
				case H_CHALLENGE -> new Challenge(b.getShort() & 0xFFFF, b.getLong(), bytes(b), bytes(b));
				case H_PROOF -> new Proof(bytes(b));
				case H_ACCEPT -> new Accept();
				case H_REJECT -> {
					int r = b.get() & 0xFF;
					LinkListener.Reason[] all = LinkListener.Reason.values();
					yield new Reject(r < all.length ? all[r] : LinkListener.Reason.PROTOCOL, b.getShort() & 0xFFFF, str(b));
				}
				default -> throw new LinkException(LinkListener.Reason.PROTOCOL, "messaggio dell'handshake sconosciuto: " + type);
			};
			end(b);
			return m;
		} catch (BufferUnderflowException | IllegalArgumentException e) {
			throw new LinkException(LinkListener.Reason.PROTOCOL, "handshake malformato", e);
		}
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Messaggi (cifrati)

	/** Un messaggio dopo l'handshake. */
	public sealed interface Message permits HubInfo, Join, Leave, Members, Cells, SyncStart, Digests, DigestsEnd,
			TileRequest, TileData, Position, Ping, Pong, SyncDone, SyncStop, Direct, Queues, Unknown {
	}

	/** Hub → peer, subito dopo l'handshake: id dell'hub, giocatore e PC dell'istanza che lo ospita. */
	public record HubInfo(long hubId, String playerName, String machineName) implements Message {
	}

	/**
	 * Peer → hub: entra nella stanza {@code worldId} (esce da quella di prima). {@code joinToken} cambia a ogni
	 * ingresso e torna nei {@link Members}: il peer accetta i messaggi della stanza solo dopo averlo rivisto, così
	 * quelli ancora in viaggio della stanza di prima non finiscono nel mondo nuovo.
	 */
	public record Join(String worldId, String playerName, int joinToken) implements Message {
	}

	/** Peer → hub: esce dalla stanza. */
	public record Leave() implements Message {
	}

	/** Un membro di una stanza. */
	public record Member(long id, String playerName) {
	}

	/** Hub → peer: membri della stanza; {@code joinToken} è quello dell'ultimo {@link Join} del destinatario. */
	public record Members(String worldId, int joinToken, List<Member> members) implements Message {
	}

	/** Peer → hub → stanza: celle classificate dal mittente. */
	public record Cells(DimKey dim, CellBatch cells) implements Message {
	}

	/** Hub → nuovo e partner: inizia la sincronizzazione {@code syncId} con {@code otherId}. */
	public record SyncStart(long syncId, long otherId, boolean asNew) implements Message {
	}

	/** Nuovo ↔ partner: un blocco dei digest di una dimensione (una dimensione può averne più d'uno). */
	public record Digests(long syncId, DimKey dim, TileDigests digests) implements Message {
	}

	/** Nuovo ↔ partner: il mittente ha mandato tutti i suoi digest. */
	public record DigestsEnd(long syncId) implements Message {
	}

	/** Nuovo ↔ partner: chiede i tile {@code (tileX[i], tileZ[i])}. */
	public record TileRequest(long syncId, DimKey dim, int[] tileX, int[] tileZ) implements Message {
		public TileRequest {
			if (tileX.length != tileZ.length) {
				throw new IllegalArgumentException("tileX e tileZ di lunghezza diversa");
			}
		}
	}

	/**
	 * Un tile L0: {@link LinkStore#TILE_CELL_BYTES} byte compressi con Deflate ({@link #compressTile}); vuoto se il
	 * tile non c'è più. {@code syncId} 0 = tile del nuovo ripetuto dall'hub al resto della stanza.
	 */
	public record TileData(long syncId, DimKey dim, int tileX, int tileZ, byte[] compressed) implements Message {
	}

	/** Peer → hub → stanza: posizione (contenuto del WP-118); l'hub mette l'id vero del mittente. */
	public record Position(long senderId, byte[] payload) implements Message {
	}

	public record Ping() implements Message {
	}

	public record Pong() implements Message {
	}

	/** Peer → hub: la parte del mittente della sincronizzazione è finita. */
	public record SyncDone(long syncId) implements Message {
	}

	/** Hub → peer: la sincronizzazione è annullata (l'altro è uscito senza sostituti). */
	public record SyncStop(long syncId) implements Message {
	}

	/**
	 * Un messaggio per una sola istanza della stanza (WP-139); l'hub non legge il contenuto (al più {@link #MAX_DIRECT}
	 * byte).
	 *
	 * @param otherId dal peer all'hub il destinatario, dall'hub al peer il mittente vero
	 */
	public record Direct(long otherId, byte[] payload) implements Message {
	}

	/**
	 * Peer → hub → stanza: le code di navigazione (WP-145, contenuto di {@link QueueShare}, al più {@link #MAX_QUEUES}
	 * byte); l'hub mette l'id vero del mittente e non legge il contenuto.
	 */
	public record Queues(long senderId, byte[] payload) implements Message {
	}

	/** Un tipo che questa versione non conosce: si ignora. */
	public record Unknown(int type) implements Message {
	}

	public static byte[] encode(Message m) {
		Writer w = new Writer();
		switch (m) {
			case HubInfo h -> {
				w.u8(T_HUB_INFO);
				w.i64(h.hubId());
				w.str(h.playerName());
				w.str(h.machineName());
			}
			case Join j -> {
				w.u8(T_JOIN);
				w.str(j.worldId());
				w.str(j.playerName());
				w.i32(j.joinToken());
			}
			case Leave l -> w.u8(T_LEAVE);
			case Members ms -> {
				w.u8(T_MEMBERS);
				w.str(ms.worldId());
				w.i32(ms.joinToken());
				w.i32(ms.members().size());
				for (Member mb : ms.members()) {
					w.i64(mb.id());
					w.str(mb.playerName());
				}
			}
			case Cells c -> {
				w.u8(T_CELLS);
				w.str(c.dim().id());
				CellBatch cb = c.cells();
				w.i32(cb.size());
				for (long p : cb.positions()) {
					w.i64(p);
				}
				w.raw(cb.states());
			}
			case SyncStart s -> {
				w.u8(T_SYNC_START);
				w.i64(s.syncId());
				w.i64(s.otherId());
				w.u8(s.asNew() ? 1 : 0);
			}
			case Digests d -> {
				w.u8(T_DIGESTS);
				w.i64(d.syncId());
				w.str(d.dim().id());
				TileDigests td = d.digests();
				w.i32(td.size());
				for (int i = 0; i < td.size(); i++) {
					w.i32(td.tileX()[i]);
					w.i32(td.tileZ()[i]);
					w.i64(td.digest()[i]);
				}
			}
			case DigestsEnd d -> {
				w.u8(T_DIGESTS_END);
				w.i64(d.syncId());
			}
			case TileRequest r -> {
				w.u8(T_TILE_REQUEST);
				w.i64(r.syncId());
				w.str(r.dim().id());
				w.i32(r.tileX().length);
				for (int i = 0; i < r.tileX().length; i++) {
					w.i32(r.tileX()[i]);
					w.i32(r.tileZ()[i]);
				}
			}
			case TileData t -> {
				w.u8(T_TILE_DATA);
				w.i64(t.syncId());
				w.str(t.dim().id());
				w.i32(t.tileX());
				w.i32(t.tileZ());
				w.bytes32(t.compressed());
			}
			case Position p -> {
				w.u8(T_POSITION);
				w.i64(p.senderId());
				w.bytes32(p.payload());
			}
			case Ping p -> w.u8(T_PING);
			case Pong p -> w.u8(T_PONG);
			case SyncDone s -> {
				w.u8(T_SYNC_DONE);
				w.i64(s.syncId());
			}
			case SyncStop s -> {
				w.u8(T_SYNC_STOP);
				w.i64(s.syncId());
			}
			case Direct d -> {
				w.u8(T_DIRECT);
				w.i64(d.otherId());
				w.bytes32(d.payload());
			}
			case Queues q -> {
				w.u8(T_QUEUES);
				w.i64(q.senderId());
				w.bytes32(q.payload());
			}
			case Unknown u -> w.u8(u.type());
		}
		byte[] out = w.toByteArray();
		if (out.length > MAX_MESSAGE) {
			throw new IllegalArgumentException("messaggio troppo grande: " + out.length + " byte");
		}
		return out;
	}

	/** Decodifica un messaggio; {@link LinkException} ({@code PROTOCOL}) se è malformato. */
	public static Message decode(byte[] data) throws LinkException {
		try {
			ByteBuffer b = ByteBuffer.wrap(data);
			int type = b.get();
			Message m = switch (type) {
				case T_HUB_INFO -> new HubInfo(b.getLong(), str(b), str(b));
				case T_JOIN -> new Join(str(b), str(b), b.getInt());
				case T_LEAVE -> new Leave();
				case T_MEMBERS -> {
					String world = str(b);
					int token = b.getInt();
					int n = count(b, 10);
					List<Member> list = new ArrayList<>(n);
					for (int i = 0; i < n; i++) {
						list.add(new Member(b.getLong(), str(b)));
					}
					yield new Members(world, token, List.copyOf(list));
				}
				case T_CELLS -> {
					DimKey dim = new DimKey(str(b));
					int n = count(b, 9);
					long[] pos = new long[n];
					for (int i = 0; i < n; i++) {
						pos[i] = b.getLong();
					}
					byte[] states = new byte[n];
					b.get(states);
					yield new Cells(dim, new CellBatch(pos, states));
				}
				case T_SYNC_START -> new SyncStart(b.getLong(), b.getLong(), b.get() != 0);
				case T_DIGESTS -> {
					long sync = b.getLong();
					DimKey dim = new DimKey(str(b));
					int n = count(b, 16);
					int[] tx = new int[n];
					int[] tz = new int[n];
					long[] dg = new long[n];
					for (int i = 0; i < n; i++) {
						tx[i] = b.getInt();
						tz[i] = b.getInt();
						dg[i] = b.getLong();
					}
					yield new Digests(sync, dim, new TileDigests(tx, tz, dg));
				}
				case T_DIGESTS_END -> new DigestsEnd(b.getLong());
				case T_TILE_REQUEST -> {
					long sync = b.getLong();
					DimKey dim = new DimKey(str(b));
					int n = count(b, 8);
					int[] tx = new int[n];
					int[] tz = new int[n];
					for (int i = 0; i < n; i++) {
						tx[i] = b.getInt();
						tz[i] = b.getInt();
					}
					yield new TileRequest(sync, dim, tx, tz);
				}
				case T_TILE_DATA -> new TileData(b.getLong(), new DimKey(str(b)), b.getInt(), b.getInt(), bytes32(b));
				case T_POSITION -> new Position(b.getLong(), bytes32(b));
				case T_PING -> new Ping();
				case T_PONG -> new Pong();
				case T_SYNC_DONE -> new SyncDone(b.getLong());
				case T_SYNC_STOP -> new SyncStop(b.getLong());
				case T_DIRECT -> new Direct(b.getLong(), bytes32(b));
				case T_QUEUES -> new Queues(b.getLong(), bytes32(b));
				default -> new Unknown(type & 0xFF);
			};
			if (!(m instanceof Unknown)) {
				end(b);
			}
			return m;
		} catch (BufferUnderflowException | IllegalArgumentException e) {
			throw new LinkException(LinkListener.Reason.PROTOCOL, "messaggio malformato", e);
		}
	}

	/** Tipo di un messaggio codificato (0 se vuoto). */
	public static int typeOf(byte[] encoded) {
		return encoded.length == 0 ? 0 : encoded[0] & 0xFF;
	}

	/** {@code true} per i tipi che hanno l'id della sincronizzazione subito dopo il tipo. */
	public static boolean isSyncRouted(int type) {
		return type == T_DIGESTS || type == T_DIGESTS_END || type == T_TILE_REQUEST || type == T_TILE_DATA
				|| type == T_SYNC_DONE;
	}

	/** Id della sincronizzazione di un messaggio con {@link #isSyncRouted} vero. */
	public static long syncIdOf(byte[] encoded) {
		return ByteBuffer.wrap(encoded, 1, 8).getLong();
	}

	/** Copia di un messaggio instradato per sincronizzazione con un altro id. */
	public static byte[] withSyncId(byte[] encoded, long syncId) {
		byte[] copy = encoded.clone();
		ByteBuffer.wrap(copy, 1, 8).putLong(syncId);
		return copy;
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Tile

	/** Comprime le {@link LinkStore#TILE_CELL_BYTES} celle di un tile con Deflate. */
	public static byte[] compressTile(byte[] cells) {
		if (cells.length != LinkStore.TILE_CELL_BYTES) {
			throw new IllegalArgumentException("tile di " + cells.length + " byte");
		}
		Deflater d = new Deflater(Deflater.BEST_SPEED);
		try {
			d.setInput(cells);
			d.finish();
			ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
			byte[] buf = new byte[8192];
			while (!d.finished()) {
				int n = d.deflate(buf);
				out.write(buf, 0, n);
			}
			return out.toByteArray();
		} finally {
			d.end();
		}
	}

	/** Decomprime un tile; {@link LinkException} se non dà esattamente {@link LinkStore#TILE_CELL_BYTES} byte. */
	public static byte[] decompressTile(byte[] compressed) throws LinkException {
		Inflater inf = new Inflater();
		try {
			inf.setInput(compressed);
			byte[] cells = new byte[LinkStore.TILE_CELL_BYTES];
			int n = 0;
			while (n < cells.length && !inf.finished()) {
				int r = inf.inflate(cells, n, cells.length - n);
				if (r == 0 && (inf.needsInput() || inf.needsDictionary())) {
					break;
				}
				n += r;
			}
			if (n != cells.length || !inf.finished()) {
				throw new LinkException(LinkListener.Reason.PROTOCOL, "tile compresso non valido");
			}
			return cells;
		} catch (DataFormatException e) {
			throw new LinkException(LinkListener.Reason.PROTOCOL, "tile compresso non valido", e);
		} finally {
			inf.end();
		}
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Codifica

	private static final class Writer {
		private final ByteArrayOutputStream out = new ByteArrayOutputStream(64);

		void u8(int v) {
			out.write(v);
		}

		void u16(int v) {
			out.write(v >>> 8);
			out.write(v);
		}

		void i32(int v) {
			out.write(v >>> 24);
			out.write(v >>> 16);
			out.write(v >>> 8);
			out.write(v);
		}

		void i64(long v) {
			i32((int) (v >>> 32));
			i32((int) v);
		}

		void raw(byte[] b) {
			out.write(b, 0, b.length);
		}

		/** Byte con lunghezza {@code u16}. */
		void bytes(byte[] b) {
			if (b.length > 0xFFFF) {
				throw new IllegalArgumentException("blocco troppo lungo");
			}
			u16(b.length);
			raw(b);
		}

		/** Byte con lunghezza {@code i32}. */
		void bytes32(byte[] b) {
			i32(b.length);
			raw(b);
		}

		void str(String s) {
			byte[] b = s.getBytes(StandardCharsets.UTF_8);
			if (b.length > MAX_STRING) {
				throw new IllegalArgumentException("stringa troppo lunga");
			}
			bytes(b);
		}

		byte[] toByteArray() {
			return out.toByteArray();
		}
	}

	private static byte[] bytes(ByteBuffer b) {
		int n = b.getShort() & 0xFFFF;
		byte[] out = new byte[n];
		b.get(out);
		return out;
	}

	private static byte[] bytes32(ByteBuffer b) {
		int n = b.getInt();
		if (n < 0 || n > b.remaining()) {
			throw new IllegalArgumentException("lunghezza non valida: " + n);
		}
		byte[] out = new byte[n];
		b.get(out);
		return out;
	}

	private static String str(ByteBuffer b) {
		int n = b.getShort() & 0xFFFF;
		if (n > MAX_STRING) {
			throw new IllegalArgumentException("stringa troppo lunga");
		}
		byte[] out = new byte[n];
		b.get(out);
		return new String(out, StandardCharsets.UTF_8);
	}

	/** Un contatore di elementi da {@code minBytes} l'uno: mai più di quanti ne stanno nei byte rimasti. */
	private static int count(ByteBuffer b, int minBytes) {
		int n = b.getInt();
		if (n < 0 || (long) n * minBytes > b.remaining()) {
			throw new IllegalArgumentException("conteggio non valido: " + n);
		}
		return n;
	}

	private static void end(ByteBuffer b) {
		if (b.hasRemaining()) {
			throw new IllegalArgumentException(b.remaining() + " byte in più");
		}
	}
}
