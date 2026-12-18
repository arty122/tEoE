package com.teoe.map.link;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.StandardSocketOptions;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Ascolto UDP degli annunci degli hub nel modo LAN (WP-116, guida §7.1): socket multicast sulla porta
 * {@code <porta TCP> + 1} con {@code SO_REUSEADDR} (più istanze dello stesso PC ascoltano insieme), iscritto al gruppo
 * {@link #GROUP} su ogni interfaccia di {@link #multicastInterfaces()} (le iscrizioni che falliscono si saltano).
 * Restituisce solo gli annunci firmati con il token giusto; gli altri pacchetti si ignorano.
 * <p>
 * <b>Thread:</b> lo usa solo il thread {@value HubElection#THREAD_NAME}.
 */
public final class HubDiscovery implements HubElection.AnnouncementReceiver {
	private static final Logger LOG = LoggerFactory.getLogger("teoe_map/link");

	/** Gruppo multicast degli annunci, nell'intervallo amministrativo locale ({@code 239.255.0.0/16}). */
	public static final InetAddress GROUP = ipv4(239, 255, 84, 69);

	private final MulticastSocket socket;
	private final String token;
	private final byte[] buffer = new byte[512];

	/** Apre il socket e si iscrive al gruppo; {@link IOException} se non c'è nessuna interfaccia con il multicast. */
	public HubDiscovery(int udpPort, String token) throws IOException {
		this.token = token;
		MulticastSocket s = new MulticastSocket(null);
		try {
			s.setReuseAddress(true);
			s.bind(new InetSocketAddress(udpPort));
			s.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true);
			int joined = 0;
			IOException last = null;
			for (NetworkInterface nif : multicastInterfaces()) {
				try {
					s.joinGroup(new InetSocketAddress(GROUP, 0), nif);
					joined++;
				} catch (IOException e) {
					last = e;
					LOG.debug("Iscrizione al gruppo multicast fallita su {}: {}", nif.getName(), e.toString());
				}
			}
			if (joined == 0) {
				throw last != null ? last : new SocketException("nessuna interfaccia di rete con il multicast");
			}
		} catch (IOException | RuntimeException e) {
			s.close();
			throw e;
		}
		socket = s;
	}

	@Override
	public HubElection.@Nullable Received receive(int timeoutMs) throws IOException {
		// SO_TIMEOUT 0 vorrebbe dire "aspetta per sempre"
		socket.setSoTimeout(Math.max(1, timeoutMs));
		DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
		try {
			socket.receive(packet);
		} catch (SocketTimeoutException e) {
			return null;
		}
		HubAnnouncement a = HubAnnouncement.decode(packet.getData(), packet.getOffset(), packet.getLength(), token);
		return a == null ? null : new HubElection.Received(a, packet.getAddress());
	}

	@Override
	public void close() {
		socket.close();
	}

	/**
	 * Le interfacce su cui ascoltare e annunciare, lette ora: quelle attive con il multicast e almeno un indirizzo
	 * IPv4 (il gruppo è IPv4), più in testa l'interfaccia di loopback. Il loopback (su Linux senza il flag
	 * {@code MULTICAST}, ma il multicast ci passa) fa trovare l'hub alle istanze dello stesso PC anche quando un firewall
	 * scarta gli UDP in entrata sulla scheda di rete (sulla macchina di sviluppo ufw lo fa: la copia rimandata in
	 * loopback di un pacchetto uscito dalla scheda arriva come traffico di quella scheda). Lista vuota se non c'è
	 * nessuna interfaccia di rete oltre al loopback (modo LAN non disponibile).
	 */
	static List<NetworkInterface> multicastInterfaces() throws SocketException {
		List<NetworkInterface> loopback = new ArrayList<>();
		List<NetworkInterface> lan = new ArrayList<>();
		for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
			if (!nif.isUp() || nif.isVirtual() || !hasIpv4(nif)) {
				continue;
			}
			if (nif.isLoopback()) {
				loopback.add(nif);
			} else if (nif.supportsMulticast()) {
				lan.add(nif);
			}
		}
		if (lan.isEmpty()) {
			return List.of();
		}
		loopback.addAll(lan);
		return loopback;
	}

	private static boolean hasIpv4(NetworkInterface nif) {
		return Collections.list(nif.getInetAddresses()).stream().anyMatch(a -> a instanceof Inet4Address);
	}

	static InetAddress ipv4(int a, int b, int c, int d) {
		try {
			return InetAddress.getByAddress(new byte[]{(byte) a, (byte) b, (byte) c, (byte) d});
		} catch (UnknownHostException e) {
			throw new IllegalStateException(e);
		}
	}
}
