package com.teoe.map.link;

import com.teoe.map.link.LinkCrypto.FrameCipher;
import com.teoe.map.link.LinkProtocol.Accept;
import com.teoe.map.link.LinkProtocol.Challenge;
import com.teoe.map.link.LinkProtocol.Handshake;
import com.teoe.map.link.LinkProtocol.Hello;
import com.teoe.map.link.LinkProtocol.LinkException;
import com.teoe.map.link.LinkProtocol.Proof;
import com.teoe.map.link.LinkProtocol.Reject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Frame cifrati su un socket TCP (WP-115, guida §7.1). Si crea con l'handshake: {@link #connect} dal peer,
 * {@link #accept} dall'hub.
 * <p>
 * <b>Handshake</b> (in chiaro, frame di al massimo {@link LinkProtocol#MAX_HANDSHAKE_FRAME} byte): il peer manda
 * {@code HELLO} (versione, id, nonce); l'hub risponde {@code CHALLENGE} (versione, id, nonce, prova) o {@code REJECT}
 * se la versione è diversa; il peer controlla la prova dell'hub e manda la sua; l'hub risponde {@code ACCEPT} o
 * {@code REJECT}. Una prova è l'HMAC del token su etichetta, versione, i due id e i due nonce: il token non passa mai
 * in rete e la prova di una parte non vale per l'altra.
 * <p>
 * Dopo l'handshake ogni frame è AES-256-GCM con la chiave della sua direzione ({@link LinkCrypto#sessionKey}).
 * <p>
 * <b>Thread:</b> {@link #send} e {@link #receive} si possono chiamare da due thread diversi (uno scrive, uno legge);
 * ognuno dei due è sincronizzato per conto suo.
 */
public final class FrameChannel implements AutoCloseable {
	/**
	 * Il peer ha chiuso dopo il {@code CHALLENGE} senza mandare la sua prova: è la verifica di un hub annunciato
	 * ({@link HubProbe}, WP-141), che è normale, o un token diverso.
	 */
	static final class PeerLeftException extends LinkException {
		private PeerLeftException(IOException cause) {
			super(LinkListener.Reason.TOKEN, "il peer ha chiuso durante l'handshake (verifica dell'hub o token diverso)",
					cause);
		}
	}

	private final Socket socket;
	private final DataInputStream in;
	private final OutputStream out;
	private final FrameCipher sealer;
	private final FrameCipher opener;
	private final long remoteId;
	private final Object sendLock = new Object();
	private final Object receiveLock = new Object();

	private FrameChannel(Socket socket, DataInputStream in, OutputStream out, FrameCipher sealer, FrameCipher opener,
			long remoteId) {
		this.socket = socket;
		this.in = in;
		this.out = out;
		this.sealer = sealer;
		this.opener = opener;
		this.remoteId = remoteId;
	}

	/**
	 * Handshake dalla parte del peer su un socket già connesso; se non riesce il socket si chiude.
	 *
	 * @param timeoutMillis tempo massimo di ogni lettura dell'handshake
	 * @throws LinkException con il motivo se l'hub rifiuta (versione, token) o la sua prova non è valida
	 */
	public static FrameChannel connect(Socket socket, String token, long instanceId, int version, int timeoutMillis)
			throws IOException {
		try {
			return peerHandshake(socket, token, instanceId, version, timeoutMillis);
		} catch (IOException | RuntimeException e) {
			socket.close();
			throw e;
		}
	}

	/**
	 * Solo la prima metà di {@link #connect}, per sapere se dall'altra parte c'è un hub con questo token (WP-141): si
	 * ferma al {@code CHALLENGE} controllato, senza mandare la prova del peer. Il socket lo chiude chi chiama.
	 *
	 * @return l'id dell'hub
	 * @throws LinkException come {@link #connect}
	 */
	static long probe(Socket socket, String token, long instanceId, int version, int timeoutMillis) throws IOException {
		return greetHub(socket, token, instanceId, version, timeoutMillis).challenge().hubId();
	}

	/** La prima metà dell'handshake del peer: {@code challenge} ha la prova dell'hub già controllata. */
	private record Greeting(DataInputStream in, OutputStream out, byte[] peerNonce, Challenge challenge) {
	}

	private static Greeting greetHub(Socket socket, String token, long instanceId, int version, int timeoutMillis)
			throws IOException {
		socket.setSoTimeout(timeoutMillis);
		socket.setTcpNoDelay(true);
		DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
		OutputStream out = new BufferedOutputStream(socket.getOutputStream());
		byte[] peerNonce = LinkCrypto.randomBytes(LinkCrypto.NONCE_BYTES);
		writePlain(out, new Hello(version, instanceId, peerNonce));

		Handshake first = readPlain(in);
		if (first instanceof Reject r) {
			throw rejected(r);
		}
		if (!(first instanceof Challenge c)) {
			throw new LinkException(LinkListener.Reason.PROTOCOL, "risposta inattesa dell'hub: " + first);
		}
		if (c.version() != version) {
			throw new LinkException(LinkListener.Reason.VERSION,
					"versione del protocollo " + version + ", l'hub ha la " + c.version());
		}
		if (c.nonce().length != LinkCrypto.NONCE_BYTES) {
			throw new LinkException(LinkListener.Reason.PROTOCOL, "nonce dell'hub non valido");
		}
		byte[] expected = proof(token, "hub", version, instanceId, c.hubId(), peerNonce, c.nonce());
		if (!LinkCrypto.equal(expected, c.proof())) {
			throw new LinkException(LinkListener.Reason.TOKEN, "l'hub ha un altro token");
		}
		return new Greeting(in, out, peerNonce, c);
	}

	private static FrameChannel peerHandshake(Socket socket, String token, long instanceId, int version,
			int timeoutMillis) throws IOException {
		Greeting g = greetHub(socket, token, instanceId, version, timeoutMillis);
		DataInputStream in = g.in();
		OutputStream out = g.out();
		byte[] peerNonce = g.peerNonce();
		Challenge c = g.challenge();
		writePlain(out, new Proof(proof(token, "peer", version, instanceId, c.hubId(), peerNonce, c.nonce())));

		Handshake result = readPlain(in);
		if (result instanceof Reject r) {
			throw rejected(r);
		}
		if (!(result instanceof Accept)) {
			throw new LinkException(LinkListener.Reason.PROTOCOL, "risposta inattesa dell'hub: " + result);
		}
		return new FrameChannel(socket, in, out,
				FrameCipher.sealer(LinkCrypto.sessionKey(token, peerNonce, c.nonce(), true)),
				FrameCipher.opener(LinkCrypto.sessionKey(token, peerNonce, c.nonce(), false)),
				c.hubId());
	}

	/**
	 * Handshake dalla parte dell'hub su un socket appena accettato (chiuso se non riesce). Rifiuta il peer (con un {@code REJECT} che dice il
	 * motivo) se la versione o il token sono diversi.
	 *
	 * @throws LinkException con il motivo del rifiuto
	 */
	public static FrameChannel accept(Socket socket, String token, long hubId, int version, int timeoutMillis)
			throws IOException {
		try {
			return hubHandshake(socket, token, hubId, version, timeoutMillis);
		} catch (IOException | RuntimeException e) {
			socket.close();
			throw e;
		}
	}

	private static FrameChannel hubHandshake(Socket socket, String token, long hubId, int version, int timeoutMillis)
			throws IOException {
		socket.setSoTimeout(timeoutMillis);
		socket.setTcpNoDelay(true);
		DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
		OutputStream out = new BufferedOutputStream(socket.getOutputStream());

		Handshake first = readPlain(in);
		if (!(first instanceof Hello h)) {
			throw new LinkException(LinkListener.Reason.PROTOCOL, "primo messaggio inatteso: " + first);
		}
		if (h.version() != version) {
			String text = "versione del protocollo " + h.version() + ", l'hub ha la " + version;
			writePlain(out, new Reject(LinkListener.Reason.VERSION, version, text));
			throw new LinkException(LinkListener.Reason.VERSION, text);
		}
		if (h.nonce().length != LinkCrypto.NONCE_BYTES) {
			throw new LinkException(LinkListener.Reason.PROTOCOL, "nonce del peer non valido");
		}
		byte[] hubNonce = LinkCrypto.randomBytes(LinkCrypto.NONCE_BYTES);
		byte[] hubProof = proof(token, "hub", version, h.instanceId(), hubId, h.nonce(), hubNonce);
		writePlain(out, new Challenge(version, hubId, hubNonce, hubProof));

		Handshake second;
		try {
			second = readPlain(in);
		} catch (EOFException | SocketException e) {
			// Il peer chiude senza prova quando voleva solo verificare l'hub (WP-141) o quando la nostra non torna.
			throw new PeerLeftException(e);
		}
		if (!(second instanceof Proof p)) {
			throw new LinkException(LinkListener.Reason.PROTOCOL, "messaggio inatteso: " + second);
		}
		byte[] expected = proof(token, "peer", version, h.instanceId(), hubId, h.nonce(), hubNonce);
		if (!LinkCrypto.equal(expected, p.proof())) {
			writePlain(out, new Reject(LinkListener.Reason.TOKEN, version, "token diverso"));
			throw new LinkException(LinkListener.Reason.TOKEN, "il peer ha un altro token");
		}
		writePlain(out, new Accept());
		return new FrameChannel(socket, in, out,
				FrameCipher.sealer(LinkCrypto.sessionKey(token, h.nonce(), hubNonce, false)),
				FrameCipher.opener(LinkCrypto.sessionKey(token, h.nonce(), hubNonce, true)),
				h.instanceId());
	}

	/** Id dell'altra parte (id dell'istanza per l'hub, id dell'hub per il peer). */
	public long remoteId() {
		return remoteId;
	}

	public Socket socket() {
		return socket;
	}

	/** Cifra e manda un messaggio già codificato ({@link LinkProtocol#encode}), con flush. */
	public void send(byte[] message) throws IOException {
		synchronized (sendLock) {
			LinkProtocol.writeFrame(out, sealer.seal(message));
			out.flush();
		}
	}

	/** Riceve e decifra il prossimo messaggio (codificato). Blocca fino al timeout del socket. */
	public byte[] receive() throws IOException {
		synchronized (receiveLock) {
			byte[] frame = LinkProtocol.readFrame(in, LinkProtocol.MAX_FRAME);
			return opener.open(frame);
		}
	}

	@Override
	public void close() {
		try {
			socket.close();
		} catch (IOException ignored) {
			// chiusura: niente da fare
		}
	}

	private static LinkException rejected(Reject r) {
		return new LinkException(r.reason(), "rifiutato dall'hub: " + r.text());
	}

	private static byte[] proof(String token, String label, int version, long peerId, long hubId, byte[] peerNonce,
			byte[] hubNonce) {
		byte[] l = ("teoe-link " + label).getBytes(StandardCharsets.UTF_8);
		ByteBuffer b = ByteBuffer.allocate(l.length + 2 + 16 + peerNonce.length + hubNonce.length);
		b.put(l).putShort((short) version).putLong(peerId).putLong(hubId).put(peerNonce).put(hubNonce);
		return LinkCrypto.hmac(token, b.array());
	}

	private static void writePlain(OutputStream out, Handshake m) throws IOException {
		LinkProtocol.writeFrame(out, LinkProtocol.encodeHandshake(m));
		out.flush();
	}

	private static Handshake readPlain(DataInputStream in) throws IOException {
		return LinkProtocol.decodeHandshake(LinkProtocol.readFrame(in, LinkProtocol.MAX_HANDSHAKE_FRAME));
	}
}
