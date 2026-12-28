package com.teoe.map.console;

import org.jetbrains.annotations.Nullable;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;

/**
 * Chi può collegarsi alla console e con quanti thread insieme (WP-137, guida §7.2).
 * <p>
 * <b>Indirizzi:</b> solo questo PC e gli IPv4 delle reti locali ({@link #allowed}); la porta aperta in LAN accetta anche
 * IPv6, quindi il filtro sta qui e non nel socket.
 * <p>
 * <b>Conto:</b> il server del JDK dà a ogni connessione nuova un thread dall'handshake alla fine della prima richiesta. Il
 * lavoro passa da {@link #run}; quando si conosce l'indirizzo, sullo stesso thread, {@link #enter} lo conta, e alla fine
 * del lavoro il posto si libera sempre, anche con un errore. Java puro, thread-safe.
 */
final class ConsoleClients {
	/** Connessioni servite insieme per indirizzo: i browser ne aprono al più 6 alla volta. */
	static final int MAX_PER_ADDRESS = 8;

	private final Map<String, Integer> active = new HashMap<>();
	/** L'indirizzo contato dal lavoro in corso su questo thread. */
	private final ThreadLocal<String> counted = new ThreadLocal<>();

	/**
	 * {@code true} per {@code 127.0.0.0/8}, {@code 10.0.0.0/8}, {@code 172.16.0.0/12}, {@code 192.168.0.0/16} e
	 * {@code 169.254.0.0/16}, anche scritti come IPv6 ({@code ::ffff:…}), e per {@code ::1}: è questo PC, e {@code localhost}
	 * di solito diventa quello. Ogni altro IPv6 no.
	 */
	static boolean allowed(InetAddress address) {
		byte[] b = ipv4(address);
		if (b == null) {
			return false;
		}
		int first = b[0] & 0xFF;
		int second = b[1] & 0xFF;
		return switch (first) {
			case 10, 127 -> true;
			case 172 -> second >= 16 && second <= 31;
			case 192 -> second == 168;
			case 169 -> second == 254;
			default -> false;
		};
	}

	/** L'indirizzo come chiave dei limiti: un IPv4 scritto come IPv6 è lo stesso indirizzo, e {@code ::1} è {@code 127.0.0.1}. */
	static String key(InetAddress address) {
		byte[] b = ipv4(address);
		return b == null ? address.getHostAddress()
				: (b[0] & 0xFF) + "." + (b[1] & 0xFF) + "." + (b[2] & 0xFF) + "." + (b[3] & 0xFF);
	}

	/** I 4 byte di un IPv4, anche dentro un IPv6; {@code 127.0.0.1} per {@code ::1}; {@code null} per un altro IPv6. */
	private static byte @Nullable [] ipv4(InetAddress address) {
		byte[] b = address.getAddress();
		if (address instanceof Inet4Address) {
			return b;
		}
		if (address.isLoopbackAddress()) {
			return new byte[]{127, 0, 0, 1};
		}
		for (int i = 0; i < 12; i++) {
			if (b[i] != (i < 10 ? 0 : (byte) 0xFF)) {
				return null;
			}
		}
		return new byte[]{b[12], b[13], b[14], b[15]};
	}

	/** Esegue un lavoro del server e alla fine libera il posto preso con {@link #enter}, se c'è. */
	void run(Runnable work) {
		try {
			work.run();
		} finally {
			String key = counted.get();
			if (key != null) {
				counted.remove();
				leave(key);
			}
		}
	}

	/**
	 * Prende un posto per {@code address} fino alla fine del lavoro in corso. Solo dentro {@link #run}, una volta.
	 *
	 * @return {@code false} se l'indirizzo ne ha già {@value #MAX_PER_ADDRESS}
	 */
	boolean enter(InetAddress address) {
		if (counted.get() != null) {
			throw new IllegalStateException("posto già preso da questo lavoro");
		}
		String key = key(address);
		synchronized (this) {
			int n = active.getOrDefault(key, 0);
			if (n >= MAX_PER_ADDRESS) {
				return false;
			}
			active.put(key, n + 1);
		}
		counted.set(key);
		return true;
	}

	private synchronized void leave(String key) {
		active.computeIfPresent(key, (k, n) -> n == 1 ? null : n - 1);
	}

	/** I posti presi in tutto. */
	synchronized int active() {
		return active.values().stream().mapToInt(Integer::intValue).sum();
	}
}
