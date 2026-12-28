package com.teoe.map.core;

import org.jetbrains.annotations.Nullable;

import java.net.Inet4Address;
import java.net.InetAddress;

/**
 * Gli indirizzi della rete locale da cui la mod accetta connessioni (WP-142, guida §7.1 e §7.2): solo IPv4. La console
 * web usa {@link #isLocal}, la condivisione tra istanze {@link #isLocalOrShared}. Java puro.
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

	/** Come {@link #isLocal}, più {@code 100.64.0.0/10} (Tailscale e altre VPN, ma anche le reti di alcuni operatori). */
	public static boolean isLocalOrShared(InetAddress address) {
		byte[] b = ipv4(address);
		return b != null && b[0] == 100 && (b[1] & 0xC0) == 64 || isLocal(address);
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
