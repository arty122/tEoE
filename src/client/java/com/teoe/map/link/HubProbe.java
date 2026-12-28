package com.teoe.map.link;

import com.teoe.map.link.LinkProtocol.LinkException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.function.Consumer;

/**
 * Verifica di un hub annunciato in LAN (WP-141, guida §7.1): una connessione TCP all'indirizzo da cui è arrivato
 * l'annuncio e l'handshake fino al {@code CHALLENGE}. La prova dell'hub copre il nonce generato qui, quindi chi ha
 * registrato un annuncio, o un handshake, non può rifarla. Riuscita se la prova è valida e l'id è quello dell'annuncio;
 * poi si chiude, senza mandare la propria prova.
 * <p>
 * {@code HELLO} porta un id casuale, non quello dell'istanza: l'hub chiude la connessione vecchia di chi si ricollega con
 * lo stesso id.
 * <p>
 * <b>Thread:</b> il lavoro sta su {@value #THREAD_NAME}, che finisce con la verifica. Il tempo massimo di ogni attesa
 * non limita la durata in tutto (un byte alla volta le rinnova): quella la conta {@link HubElection}, che allo scadere
 * chiama {@link #close()}.
 */
final class HubProbe implements HubElection.Probe {
	static final String THREAD_NAME = "teoe-map-probe";

	private final InetSocketAddress hub;
	private final long hubId;
	private final String token;
	private final int timeoutMillis;
	private final Consumer<HubElection.ProbeResult> done;
	private final Socket socket = new Socket();

	private HubProbe(InetSocketAddress hub, long hubId, String token, int timeoutMillis,
			Consumer<HubElection.ProbeResult> done) {
		this.hub = hub;
		this.hubId = hubId;
		this.token = token;
		this.timeoutMillis = timeoutMillis;
		this.done = done;
	}

	/**
	 * Avvia la verifica e torna subito.
	 *
	 * @param done chiamato una volta sul thread della verifica, anche dopo {@link #close()}
	 */
	static HubProbe start(InetSocketAddress hub, long hubId, String token, int timeoutMillis,
			Consumer<HubElection.ProbeResult> done) {
		HubProbe p = new HubProbe(hub, hubId, token, timeoutMillis, done);
		Thread t = new Thread(() -> p.done.accept(p.run()), THREAD_NAME);
		t.setDaemon(true);
		t.start();
		return p;
	}

	private HubElection.ProbeResult run() {
		try (socket) {
			socket.connect(hub, timeoutMillis);
			long id = FrameChannel.probe(socket, token, LinkCrypto.randomLong(), LinkProtocol.VERSION, timeoutMillis);
			return id == hubId ? HubElection.ProbeResult.OK
					: new HubElection.ProbeResult(LinkListener.Reason.PROTOCOL, "risponde un hub con un altro id");
		} catch (LinkException e) {
			return new HubElection.ProbeResult(e.reason(), e.getMessage());
		} catch (SocketTimeoutException e) {
			return new HubElection.ProbeResult(LinkListener.Reason.TIMEOUT, e.toString());
		} catch (IOException e) {
			return new HubElection.ProbeResult(LinkListener.Reason.IO, e.toString());
		} catch (RuntimeException e) {
			return new HubElection.ProbeResult(LinkListener.Reason.PROTOCOL, e.toString());
		}
	}

	/** Interrompe la verifica chiudendo il socket; non aspetta. */
	@Override
	public void close() {
		try {
			socket.close();
		} catch (IOException ignored) {
			// chiusura
		}
	}
}
