package com.teoe.map.console;

import com.teoe.map.link.GoalMessage;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Gli esiti definitivi dei comandi che richiedono un calcolo (WP-151, guida §7.2): la richiesta HTTP riceve subito
 * {@code PLANNING}, l'esito vero arriva più tardi dal main thread e si tiene per la sola sessione che l'ha chiesto, finché
 * la pagina non chiede lo stato. Ognuno si consegna una volta. Java puro, da qualunque thread.
 */
final class LateOutcomes {
	/** Esiti tenuti per sessione: oltre, si perde il più vecchio. Per sessione, così una non toglie quelli di un'altra. */
	static final int MAX = 16;
	/** Per quanto si tiene un esito, da quando arriva. */
	static final long KEEP_MILLIS = 180_000;

	/**
	 * @param id     quello della risposta {@code PLANNING}
	 * @param player {@link ConsoleState.Player#id}
	 * @param name   il nome del giocatore alla richiesta: intanto può essere uscito
	 * @param order  il comando: da questo dipende che cosa l'esito dice del giocatore ({@link ConsoleState#hides})
	 */
	record Late(long id, String player, String name, GoalMessage.Order order, GoalMessage.Outcome outcome) {
	}

	private record Kept(Late late, long until) {
	}

	private final LongSupplier clock;
	private final AtomicLong ids = new AtomicLong();
	/** Sessione → esiti, dal più vecchio. */
	private final Map<String, ArrayDeque<Kept>> kept = new HashMap<>();

	LateOutcomes(LongSupplier clock) {
		this.clock = clock;
	}

	/** L'id di un comando, da prendere prima di mandarlo: l'esito definitivo può arrivare prima della risposta HTTP. */
	long nextId() {
		return ids.incrementAndGet();
	}

	synchronized void add(String session, Late late) {
		long now = clock.getAsLong();
		expire(now);
		ArrayDeque<Kept> q = kept.computeIfAbsent(session, s -> new ArrayDeque<>());
		if (q.size() >= MAX) {
			q.removeFirst();
		}
		q.add(new Kept(late, now + KEEP_MILLIS));
	}

	/** Gli esiti arrivati per {@code session}, dal più vecchio: chi li prende li toglie. */
	synchronized List<Late> take(String session) {
		expire(clock.getAsLong());
		ArrayDeque<Kept> q = kept.remove(session);
		return q == null ? List.of() : q.stream().map(Kept::late).toList();
	}

	/** Dimentica una sessione chiusa. */
	synchronized void forget(String session) {
		kept.remove(session);
	}

	synchronized void clear() {
		kept.clear();
	}

	private void expire(long now) {
		kept.values().removeIf(q -> {
			q.removeIf(k -> now >= k.until());
			return q.isEmpty();
		});
	}
}
