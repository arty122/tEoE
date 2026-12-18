package com.teoe.map.link;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * Primitive crittografiche del trasporto (WP-115), solo {@code javax.crypto}: HMAC-SHA256 del token, HKDF-SHA256 per
 * le chiavi di sessione e AES-256-GCM con un contatore come nonce.
 * <p>
 * Le chiavi di sessione sono due, una per direzione, derivate da token e nonce dell'handshake: un frame mandato in
 * una direzione non si decifra nell'altra, e i due contatori partono entrambi da 0 senza riusare una coppia
 * chiave–nonce. Guida §7.1.
 */
public final class LinkCrypto {
	/** Byte delle chiavi di sessione (AES-256). */
	public static final int KEY_BYTES = 32;
	/** Byte dei nonce casuali dell'handshake. */
	public static final int NONCE_BYTES = 32;
	/** Byte del tag di autenticazione di GCM aggiunti a ogni frame cifrato. */
	public static final int TAG_BYTES = 16;
	/** Frame cifrati al massimo per direzione: oltre la connessione si chiude e si riapre con chiavi nuove. */
	public static final long MAX_FRAMES = 1L << 32;

	private static final String HMAC = "HmacSHA256";
	private static final SecureRandom RANDOM = new SecureRandom();

	private LinkCrypto() {
	}

	/** HMAC-SHA256 di {@code data} con chiave i byte UTF-8 di {@code token}. Contratto con il WP-116. */
	public static byte[] hmac(String token, byte[] data) {
		return hmac(token.getBytes(StandardCharsets.UTF_8), data);
	}

	/** HMAC-SHA256 della concatenazione di {@code parts} con chiave {@code key}. */
	public static byte[] hmac(byte[] key, byte[]... parts) {
		try {
			Mac mac = Mac.getInstance(HMAC);
			// Una chiave vuota non è ammessa da SecretKeySpec: HMAC la tratta come un blocco di zeri, stesso risultato.
			mac.init(new SecretKeySpec(key.length == 0 ? new byte[1] : key, HMAC));
			for (byte[] part : parts) {
				mac.update(part);
			}
			return mac.doFinal();
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("HmacSHA256 non disponibile", e);
		}
	}

	/** HKDF-SHA256 (RFC 5869): estrazione con {@code salt}, espansione con {@code info} fino a {@code length} byte. */
	public static byte[] hkdf(byte[] ikm, byte[] salt, byte[] info, int length) {
		if (length <= 0 || length > 255 * 32) {
			throw new IllegalArgumentException("lunghezza HKDF non valida: " + length);
		}
		byte[] prk = hmac(salt.length == 0 ? new byte[32] : salt, ikm);
		byte[] out = new byte[length];
		byte[] block = new byte[0];
		int done = 0;
		for (int i = 1; done < length; i++) {
			block = hmac(prk, block, info, new byte[]{(byte) i});
			int n = Math.min(block.length, length - done);
			System.arraycopy(block, 0, out, done, n);
			done += n;
		}
		return out;
	}

	/** {@code n} byte casuali da {@link SecureRandom}. */
	public static byte[] randomBytes(int n) {
		byte[] b = new byte[n];
		RANDOM.nextBytes(b);
		return b;
	}

	/** Un {@code long} casuale da {@link SecureRandom} (id delle istanze e delle sincronizzazioni). */
	public static long randomLong() {
		return RANDOM.nextLong();
	}

	/** Confronto in tempo costante. */
	public static boolean equal(byte[] a, byte[] b) {
		return MessageDigest.isEqual(a, b);
	}

	/**
	 * Chiave di sessione di una direzione: HKDF del token con i due nonce come sale e la direzione come {@code info}.
	 *
	 * @param peerToHub {@code true} per i frame dal peer all'hub
	 */
	public static byte[] sessionKey(String token, byte[] peerNonce, byte[] hubNonce, boolean peerToHub) {
		byte[] salt = new byte[peerNonce.length + hubNonce.length];
		System.arraycopy(peerNonce, 0, salt, 0, peerNonce.length);
		System.arraycopy(hubNonce, 0, salt, peerNonce.length, hubNonce.length);
		String info = peerToHub ? "teoe-link v1 peer->hub" : "teoe-link v1 hub->peer";
		return hkdf(token.getBytes(StandardCharsets.UTF_8), salt, info.getBytes(StandardCharsets.UTF_8), KEY_BYTES);
	}

	/** Nonce GCM di 12 byte per il frame {@code counter}: 4 byte a zero e il contatore a 64 bit (big-endian). */
	static byte[] gcmNonce(long counter) {
		byte[] iv = new byte[12];
		for (int i = 0; i < 8; i++) {
			iv[11 - i] = (byte) (counter >>> (8 * i));
		}
		return iv;
	}

	/** Un frame cifrato che non si decifra (alterato, riordinato, ripetuto o con un'altra chiave). */
	public static final class BadFrameException extends IOException {
		public BadFrameException(String message, Throwable cause) {
			super(message, cause);
		}
	}

	/** Il contatore di una direzione è arrivato al limite: la connessione va chiusa e riaperta. */
	public static final class CounterExhaustedException extends IOException {
		public CounterExhaustedException() {
			super("contatore dei frame esaurito");
		}
	}

	/**
	 * AES-256-GCM per una direzione, con il contatore dei frame come nonce (implicito: TCP non riordina, quindi chi
	 * riceve conta come chi manda). Non thread-safe: una direzione la usa un thread alla volta.
	 */
	public static final class FrameCipher {
		private final SecretKeySpec key;
		private final Cipher cipher;
		private final int mode;
		private final long limit;
		private long counter;

		private FrameCipher(byte[] key, int mode, long limit) {
			this.key = new SecretKeySpec(key, "AES");
			this.mode = mode;
			this.limit = limit;
			try {
				this.cipher = Cipher.getInstance("AES/GCM/NoPadding");
			} catch (GeneralSecurityException e) {
				throw new IllegalStateException("AES/GCM non disponibile", e);
			}
		}

		/** Cifra i frame in uscita. */
		public static FrameCipher sealer(byte[] key) {
			return new FrameCipher(key, Cipher.ENCRYPT_MODE, MAX_FRAMES);
		}

		/** Decifra i frame in entrata. */
		public static FrameCipher opener(byte[] key) {
			return new FrameCipher(key, Cipher.DECRYPT_MODE, MAX_FRAMES);
		}

		/** Come {@link #sealer}/{@link #opener} con un limite di frame più basso (test). */
		static FrameCipher withLimit(byte[] key, boolean seal, long limit) {
			return new FrameCipher(key, seal ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, limit);
		}

		/** Frame già cifrati o decifrati con questa chiave (= contatore del prossimo). */
		public long counter() {
			return counter;
		}

		/** Cifra {@code plain} con il prossimo nonce; il risultato ha {@link #TAG_BYTES} byte in più. */
		public byte[] seal(byte[] plain) throws IOException {
			if (mode != Cipher.ENCRYPT_MODE) {
				throw new IllegalStateException("cifrario di sola decifratura");
			}
			return run(plain);
		}

		/** Decifra il prossimo frame; {@link BadFrameException} se non è autentico. */
		public byte[] open(byte[] sealed) throws IOException {
			if (mode != Cipher.DECRYPT_MODE) {
				throw new IllegalStateException("cifrario di sola cifratura");
			}
			return run(sealed);
		}

		private byte[] run(byte[] in) throws IOException {
			if (counter >= limit) {
				throw new CounterExhaustedException();
			}
			// Il contatore avanza anche se il frame non si decifra: la connessione si chiude comunque.
			long n = counter++;
			try {
				cipher.init(mode, key, new GCMParameterSpec(TAG_BYTES * 8, gcmNonce(n)));
				return cipher.doFinal(in);
			} catch (AEADBadTagException e) {
				throw new BadFrameException("frame non autentico", e);
			} catch (GeneralSecurityException e) {
				throw new BadFrameException("frame non decifrabile", e);
			}
		}
	}
}
