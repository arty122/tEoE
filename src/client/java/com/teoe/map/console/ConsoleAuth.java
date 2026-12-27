package com.teoe.map.console;

import com.teoe.map.link.LinkClient;
import com.teoe.map.link.LinkCrypto;

import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * L'accesso alla console (WP-134): il token della condivisione si prova con un HMAC e non passa mai in rete.
 * <ol>
 *   <li>{@link #challenge}: un numero casuale, valido una volta sola, per {@value #CHALLENGE_MILLIS} ms e solo per
 *   l'indirizzo che l'ha chiesto;</li>
 *   <li>la pagina ne aggiunge uno suo e manda {@code HMAC-SHA256(token, }{@link #LABEL}{@code  ‖ numero dell'istanza ‖
 *   numero della pagina)}. L'etichetta separa questa prova da quelle della condivisione;</li>
 *   <li>{@link #login}: con la prova giusta, una sessione (il valore del cookie).</li>
 * </ol>
 * Java puro, orologio passato da chi chiama (millisecondi monotoni). Thread-safe: ogni metodo sotto il monitor.
 */
public final class ConsoleAuth {
	/** Etichetta della prova; la stessa stringa è in {@code app.js}. */
	static final String LABEL = "teoe-console v1 login";
	static final int NONCE_BYTES = 32;
	static final long CHALLENGE_MILLIS = 60_000;
	/** Numeri in attesa per indirizzo e in tutto: chi ne chiede tanti fa scadere solo i propri (WP-137). */
	static final int MAX_CHALLENGES_PER_ADDRESS = 8;
	static final int MAX_CHALLENGES = 512;
	/** Una sessione scade dopo questo tempo senza richieste. */
	static final long SESSION_MILLIS = 12 * 3_600_000L;
	static final int MAX_SESSIONS = 16;
	/** Prove sbagliate in {@value #FAILURE_MILLIS} ms dallo stesso indirizzo prima del blocco, lungo altrettanto. */
	static final int MAX_FAILURES = 5;
	static final long FAILURE_MILLIS = 60_000;
	/** Indirizzi ricordati al massimo (il più vecchio si dimentica). */
	private static final int MAX_ADDRESSES = 1024;

	/** L'esito di un accesso. */
	public enum Result {
		OK,
		DENIED,
		/** Troppe prove sbagliate da questo indirizzo. */
		BLOCKED
	}

	/** Esito e, con {@link Result#OK}, il valore del cookie. */
	public record Login(Result result, @Nullable String session) {
	}

	/** Le prove sbagliate di un indirizzo dalla prima; {@code blockedUntil} vale con {@code count == MAX_FAILURES}. */
	private record Failures(int count, long since, long blockedUntil) {
		boolean over(long now) {
			return count >= MAX_FAILURES ? now >= blockedUntil : now - since >= FAILURE_MILLIS;
		}
	}

	/** Un numero in attesa: chi l'ha chiesto e quando scade. */
	private record Challenge(String address, long until) {
	}

	private final byte[] token;
	private final LongSupplier clock;
	/** I numeri in attesa, dal più vecchio. */
	private final Map<String, Challenge> challenges = new LinkedHashMap<>();
	/** Sessione → ultima richiesta. */
	private final Map<String, Long> sessions = new HashMap<>();
	private final Map<String, Failures> failures = new LinkedHashMap<>();

	public ConsoleAuth(String token, LongSupplier clock) {
		String t = LinkClient.normalizeToken(token);
		if (!LinkClient.validToken(t)) {
			throw new IllegalArgumentException("token non valido");
		}
		this.token = t.getBytes(StandardCharsets.UTF_8);
		this.clock = clock;
	}

	/**
	 * Un numero nuovo per un accesso da {@code address}. Con {@value #MAX_CHALLENGES_PER_ADDRESS} già in attesa per lo
	 * stesso indirizzo il più vecchio dei suoi non vale più; con {@value #MAX_CHALLENGES} in tutto, il più vecchio
	 * dell'indirizzo che ne ha di più.
	 */
	public synchronized String challenge(String address) {
		long now = clock.getAsLong();
		challenges.values().removeIf(c -> now >= c.until());
		Map<String, Integer> waiting = new HashMap<>();
		challenges.values().forEach(c -> waiting.merge(c.address(), 1, Integer::sum));
		if (waiting.getOrDefault(address, 0) >= MAX_CHALLENGES_PER_ADDRESS) {
			dropOldest(address::equals);
		} else if (challenges.size() >= MAX_CHALLENGES) {
			int most = Collections.max(waiting.values());
			dropOldest(a -> waiting.get(a) == most);
		}
		String c = random();
		challenges.put(c, new Challenge(address, now + CHALLENGE_MILLIS));
		return c;
	}

	/**
	 * Un tentativo di accesso da {@code address}. Il numero dell'istanza si consuma comunque, ma quello chiesto da un
	 * altro indirizzo resta com'è e qui non vale; contano come sbagliate solo le prove su un numero valido.
	 */
	public synchronized Login login(String address, String challenge, String nonce, String proof) {
		long now = clock.getAsLong();
		failures.values().removeIf(f -> f.over(now));
		Failures f = failures.get(address);
		if (f != null && f.count() >= MAX_FAILURES) {
			return new Login(Result.BLOCKED, null);
		}
		Challenge asked = challenges.get(challenge);
		if (asked == null || !asked.address().equals(address)) {
			return new Login(Result.DENIED, null);
		}
		challenges.remove(challenge);
		byte[] page = decode(nonce);
		byte[] given = decode(proof);
		if (now >= asked.until() || page == null || page.length != NONCE_BYTES || given == null) {
			return new Login(Result.DENIED, null);
		}
		if (!LinkCrypto.equal(proof(token, decode(challenge), page), given)) {
			fail(address, f, now);
			return new Login(Result.DENIED, null);
		}
		failures.remove(address);
		expireSessions(now);
		if (sessions.size() >= MAX_SESSIONS) {
			sessions.entrySet().stream().min(Map.Entry.comparingByValue()).map(Map.Entry::getKey)
					.ifPresent(sessions::remove);
		}
		String s = random();
		sessions.put(s, now);
		return new Login(Result.OK, s);
	}

	/** Toglie il numero più vecchio tra quelli degli indirizzi scelti. */
	private void dropOldest(Predicate<String> address) {
		Iterator<Challenge> it = challenges.values().iterator();
		while (it.hasNext()) {
			if (address.test(it.next().address())) {
				it.remove();
				return;
			}
		}
	}

	private void fail(String address, @Nullable Failures f, long now) {
		if (f == null && failures.size() >= MAX_ADDRESSES) {
			dropFirst(failures);
		}
		int count = f == null ? 1 : f.count() + 1;
		failures.put(address, new Failures(count, f == null ? now : f.since(), now + FAILURE_MILLIS));
	}

	/** {@code true} se la sessione è aperta; la richiesta ne sposta la scadenza. */
	public synchronized boolean valid(@Nullable String session) {
		long now = clock.getAsLong();
		expireSessions(now);
		return session != null && sessions.replace(session, now) != null;
	}

	/** Chiude una sessione sola. */
	public synchronized void logout(@Nullable String session) {
		sessions.remove(session);
	}

	/** Chiude tutte le sessioni (<i>Chiudi gli accessi</i>). */
	public synchronized void closeAll() {
		sessions.clear();
	}

	/** Gli accessi aperti. */
	public synchronized int sessions() {
		expireSessions(clock.getAsLong());
		return sessions.size();
	}

	private void expireSessions(long now) {
		sessions.values().removeIf(last -> now - last >= SESSION_MILLIS);
	}

	/** La prova del token per i due numeri. */
	static byte[] proof(byte[] token, byte[] challenge, byte[] nonce) {
		return LinkCrypto.hmac(token, LABEL.getBytes(StandardCharsets.UTF_8), challenge, nonce);
	}

	private static String random() {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(LinkCrypto.randomBytes(NONCE_BYTES));
	}

	private static byte @Nullable [] decode(String base64url) {
		try {
			return Base64.getUrlDecoder().decode(base64url);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static void dropFirst(Map<?, ?> map) {
		Iterator<?> it = map.keySet().iterator();
		it.next();
		it.remove();
	}
}
