package com.teoe.map.link;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.StandardSocketOptions;
import java.util.List;

/**
 * Invio UDP degli annunci di un hub nel modo LAN (WP-116, guida §7.1): un pacchetto firmato al gruppo
 * {@link HubDiscovery#GROUP} sulla porta {@code <porta TCP> + 1}, una copia per ogni interfaccia di
 * {@link HubDiscovery#multicastInterfaces()} (con più schede di rete il sistema ne userebbe una sola), prima quella di
 * loopback: le istanze dello stesso PC sentono per prima la copia da {@code 127.0.0.1}. TTL 1: l'annuncio non esce
 * dalla LAN. Il loopback del multicast è acceso, così le istanze dello stesso PC sentono anche le altre copie.
 * <p>
 * <b>Thread:</b> lo usa solo il thread {@value HubElection#THREAD_NAME}.
 */
public final class HubAnnouncer implements HubElection.AnnouncementSender {
	private final MulticastSocket socket;
	private final List<NetworkInterface> interfaces;
	private final int udpPort;
	private final String token;

	/** Apre il socket di invio (porta scelta dal sistema); {@link IOException} se non c'è nessuna interfaccia con il multicast. */
	public HubAnnouncer(int udpPort, String token) throws IOException {
		this.udpPort = udpPort;
		this.token = token;
		interfaces = HubDiscovery.multicastInterfaces();
		if (interfaces.isEmpty()) {
			throw new SocketException("nessuna interfaccia di rete con il multicast");
		}
		MulticastSocket s = new MulticastSocket();
		try {
			s.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 1);
			s.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true);
		} catch (IOException | RuntimeException e) {
			s.close();
			throw e;
		}
		socket = s;
	}

	/** Manda l'annuncio su ogni interfaccia; {@link IOException} solo se non è partito da nessuna. */
	@Override
	public void send(HubAnnouncement announcement) throws IOException {
		byte[] data = announcement.encode(token);
		IOException last = null;
		int sent = 0;
		for (NetworkInterface nif : interfaces) {
			try {
				socket.setOption(StandardSocketOptions.IP_MULTICAST_IF, nif);
				socket.send(new DatagramPacket(data, data.length, HubDiscovery.GROUP, udpPort));
				sent++;
			} catch (IOException e) {
				last = e;
			}
		}
		if (sent == 0) {
			throw last != null ? last : new SocketException("annuncio non inviato");
		}
	}

	@Override
	public void close() {
		socket.close();
	}
}
