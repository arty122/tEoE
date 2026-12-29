package com.teoe.map.core;

import org.jetbrains.annotations.Nullable;

import java.net.Inet4Address;
import java.net.InetAddress;

/**
 * Gli indirizzi della rete locale da cui la mod accetta connessioni (WP-142, guida §7.1 e §7.2): solo IPv4. La regola è
 * {@link #isLocal}, la stessa per la condivisione tra istanze e per la console web, che ammette in più {@code ::1}.
 * {@code 100.64.0.0/10} è fuori (WP-143): lo usano Tailscale, che non trasporta il multicast con cui si trova l'hub, e
 * le reti di alcuni operatori, dove gli altri clienti non sono la rete locale. Java puro.
 */
public final class LanAddresses {
	private LanAddresses() {
	}

	/**
	 * {@code true} per {@code 127.0.0.0/8}, {@code 10.0.0.0/8}, {@code 172.16.0.0/12}, {@code 192.168.0.0/16} e
	 * {@code 169.254.0.0/16}, anche scritti come IPv6 ({@code ::ffff:…}). Ogni IPv6 vero no, nemmeno {@code ::1}.
	 */
	public static boolean isLocal(InetAddress address) {
		byte[] b = ipv4(address);
		if (b == null) {
			return false;
		}
		int second = b[1] & 0xFF;
		return switch (b[0] & 0xFF) {
			case 10, 127 -> true;
			case 172 -> second >= 16 && second <= 31;
			case 192 -> second == 168;
			case 169 -> second == 254;
			default -> false;
		};
	}

	/** I 4 byte di un IPv4, anche scritto come IPv6; {@code null} per un IPv6 vero. */
	public static byte @Nullable [] ipv4(InetAddress address) {
		byte[] b = address.getAddress();
		if (address instanceof Inet4Address) {
			return b;
		}
		for (int i = 0; i < 12; i++) {
			if (b[i] != (i < 10 ? 0 : (byte) 0xFF)) {
				return null;
			}
		}
		return new byte[]{b[12], b[13], b[14], b[15]};
	}
}
