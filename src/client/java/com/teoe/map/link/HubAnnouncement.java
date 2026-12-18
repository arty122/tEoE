package com.teoe.map.link;

import org.jetbrains.annotations.Nullable;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * L'annuncio UDP di un hub nel modo LAN (WP-116, guida §7.1): id dell'hub, istante di nascita (ms dell'orologio di
 * sistema), porta TCP e contatore, firmati con HMAC-SHA256 del token. Nessuna coordinata; l'indirizzo dell'hub è
 * quello da cui arriva il pacchetto.
 * <p>
 * Formato ({@value #SIZE} byte, big endian): magia {@code "tEoE"}, versione ({@value #VERSION}), id {@code u64},
 * nascita {@code i64}, porta {@code u16}, contatore {@code u64}, poi i 32 byte dell'HMAC dei byte precedenti. Un
 * pacchetto con un'altra lunghezza, un'altra magia, un'altra versione o la firma sbagliata (altro token) si scarta.
 */
public record HubAnnouncement(long hubId, long birthMillis, int port, long counter) {
	public static final int MAGIC = 0x74456F45; // "tEoE"
	public static final int VERSION = 1;
	private static final int BODY = 4 + 1 + 8 + 8 + 2 + 8;
	private static final int MAC_BYTES = 32;
	public static final int SIZE = BODY + MAC_BYTES;

	public HubAnnouncement {
		if (port < 1 || port > 0xFFFF) {
			throw new IllegalArgumentException("porta fuori intervallo: " + port);
		}
	}

	/**
	 * true se questo hub ha la precedenza su {@code other}: è nato prima o, a parità, ha l'id più basso (confronto
	 * senza segno). È un ordine totale: due hub che si scoprono arrivano alla stessa conclusione.
	 */
	public boolean outranks(HubAnnouncement other) {
		if (birthMillis != other.birthMillis) {
			return birthMillis < other.birthMillis;
		}
		return Long.compareUnsigned(hubId, other.hubId) < 0;
	}

	/** Codifica e firma l'annuncio con {@code token} (non vuoto). */
	public byte[] encode(String token) {
		ByteBuffer buf = ByteBuffer.allocate(SIZE);
		buf.putInt(MAGIC).put((byte) VERSION).putLong(hubId).putLong(birthMillis).putShort((short) port).putLong(counter);
		byte[] out = buf.array();
		byte[] mac = hmac(token, Arrays.copyOf(out, BODY));
		System.arraycopy(mac, 0, out, BODY, MAC_BYTES);
		return out;
	}

	/** L'annuncio in {@code data[offset, offset + length)}, o {@code null} se non è valido o non è firmato con {@code token}. */
	public static @Nullable HubAnnouncement decode(byte[] data, int offset, int length, String token) {
		if (length != SIZE || token.isEmpty()) {
			return null;
		}
		ByteBuffer buf = ByteBuffer.wrap(data, offset, length);
		if (buf.getInt() != MAGIC || buf.get() != VERSION) {
			return null;
		}
		byte[] expected = hmac(token, Arrays.copyOfRange(data, offset, offset + BODY));
		byte[] actual = Arrays.copyOfRange(data, offset + BODY, offset + SIZE);
		if (!MessageDigest.isEqual(expected, actual)) {
			return null;
		}
		long id = buf.getLong();
		long birth = buf.getLong();
		int port = Short.toUnsignedInt(buf.getShort());
		long counter = buf.getLong();
		if (port == 0) {
			return null;
		}
		return new HubAnnouncement(id, birth, port, counter);
	}

	/**
	 * HMAC-SHA256 di {@code data} con chiave i byte UTF-8 di {@code token}: stessa semantica di
	 * {@code LinkCrypto.hmac(token, data)} del WP-115, che lo sostituirà all'integrazione (qui per non dipendere dal
	 * WP-115, fatto in parallelo).
	 */
	private static byte[] hmac(String token, byte[] data) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(token.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			return mac.doFinal(data);
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("HmacSHA256 non disponibile", e);
		}
	}
}
