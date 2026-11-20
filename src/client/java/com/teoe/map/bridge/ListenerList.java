package com.teoe.map.bridge;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.api.Subscription;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * I listener di un evento dell'API, di tutte le mod. Registrazione e {@link Subscription#close()} da qualsiasi thread;
 * {@link #dispatch} dal thread che emette l'evento (il main thread). Un'eccezione di un listener si logga (al massimo
 * una volta ogni {@value #ERROR_LOG_INTERVAL_SEC} s per listener, per non riempire il log) e non ferma gli altri.
 *
 * @param <L> il tipo del listener
 */
final class ListenerList<L> {
	static final long ERROR_LOG_INTERVAL_SEC = 60;
	private static final long ERROR_LOG_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(ERROR_LOG_INTERVAL_SEC);

	private final String event;
	private final LongSupplier nanoTime;
	private final List<Entry<L>> entries = new CopyOnWriteArrayList<>();

	/** Un listener registrato, con il mod id per il log e l'ultimo errore loggato. */
	private static final class Entry<L> {
		final String owner;
		final L listener;
		boolean errorLogged;
		long lastErrorLog;

		Entry(String owner, L listener) {
			this.owner = owner;
			this.listener = listener;
		}
	}

	/** @param event il nome dell'evento per il log */
	ListenerList(String event) {
		this(event, System::nanoTime);
	}

	ListenerList(String event, LongSupplier nanoTime) {
		this.event = Objects.requireNonNull(event, "event");
		this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
	}

	/** Registra {@code listener} della mod {@code owner}. */
	Subscription add(String owner, L listener) {
		Entry<L> e = new Entry<>(owner, Objects.requireNonNull(listener, "listener"));
		entries.add(e);
		return () -> entries.remove(e);
	}

	/** {@code true} senza listener: chi emette eventi frequenti lo controlla prima di creare l'evento. */
	boolean isEmpty() {
		return entries.isEmpty();
	}

	int size() {
		return entries.size();
	}

	/** Chiama {@code call} su ogni listener, nell'ordine di registrazione. */
	void dispatch(Consumer<? super L> call) {
		for (Entry<L> e : entries) {
			try {
				call.accept(e.listener);
			} catch (RuntimeException | LinkageError ex) {
				long now = nanoTime.getAsLong();
				if (!e.errorLogged || now - e.lastErrorLog >= ERROR_LOG_INTERVAL_NANOS) {
					e.errorLogged = true;
					e.lastErrorLog = now;
					TeoeMapClient.LOGGER.error("Errore in un listener {} della mod {} (i successivi entro {} s non si "
							+ "loggano)", event, e.owner, ERROR_LOG_INTERVAL_SEC, ex);
				}
			}
		}
	}
}
