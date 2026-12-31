package com.teoe.map.nav;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Le code di navigazione di un mondo (WP-20, SPEC §15.1): una {@link NavQueue} per ciascuna delle dimensioni
 * {@link #DIMS} (Overworld, Nether, End), ognuna con solo azioni della sua dimensione. Le dimensioni custom non hanno
 * una coda.
 * <p>
 * <b>Navigazione attiva / in pausa</b> (WP-28): uno stato solo per mondo ({@link #isRunning()}), che il giocatore
 * accende con {@link #resume(DimKey)} e spegne con {@link #pause()}. Con la navigazione attiva {@link NavRunner} esegue
 * la coda della dimensione del giocatore; le altre restano ferme finché il giocatore non entra nella loro dimensione.
 * Lo stato sopravvive al cambio di dimensione e al rientro nel mondo ({@link NavQueueStore}); lo spegne da solo solo il
 * runner (coda corrente finita o svuotata, <i>Finisci qui</i>, errore del driver).
 * <p>
 * Java puro, stesse regole di thread di {@link NavQueue}: lo stato si cambia dal main thread e si legge da qualsiasi
 * thread.
 */
public final class NavQueues {
	/** Le dimensioni con una coda, nell'ordine del file, del layer e dei messaggi. */
	public static final List<DimKey> DIMS = List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END);

	/** L'esito di {@link #resume(DimKey)}. */
	public enum ResumeResult {
		/** La navigazione è partita. */
		STARTED,
		/** Rifiutato: la coda della dimensione del giocatore è vuota. */
		EMPTY,
		/** Rifiutato: la dimensione del giocatore non ha una coda (custom, o nessuna dimensione). */
		NO_QUEUE,
		/** La navigazione era già attiva: niente. */
		ALREADY_RUNNING
	}

	private final Map<DimKey, NavQueue> queues = new LinkedHashMap<>();
	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	private final Runnable persister;
	private volatile boolean running;

	/** Tre code vuote, senza persistenza (per i test). */
	public NavQueues() {
		this(() -> {
		});
	}

	/** @param persister chiamato a ogni modifica di una qualsiasi coda (il salvataggio di {@link NavQueueStore}) */
	NavQueues(Runnable persister) {
		this.persister = Objects.requireNonNull(persister, "persister");
		for (DimKey d : DIMS) {
			queues.put(d, new NavQueue(d, persister));
		}
	}

	/** {@code true} se {@code dim} ha una coda (Overworld, Nether, End). */
	public static boolean hasQueue(@Nullable DimKey dim) {
		return dim != null && DIMS.contains(dim);
	}

	/** La coda di {@code dim}; {@code null} per una dimensione custom (o {@code null}). */
	public @Nullable NavQueue get(@Nullable DimKey dim) {
		return dim == null ? null : queues.get(dim);
	}

	/** Le code, nell'ordine di {@link #DIMS}. */
	public List<NavQueue> all() {
		return List.copyOf(queues.values());
	}

	/** Il numero di azioni in tutte le code. */
	public int taskCount() {
		int n = 0;
		for (NavQueue q : queues.values()) {
			n += q.tasks().size();
		}
		return n;
	}

	/** Il goal non ancora raggiunto con questo id in una qualsiasi coda ({@link NavQueue#goalFor}). Qualsiasi thread. */
	public NavQueue.@Nullable GoalRef goalFor(UUID goalId) {
		for (NavQueue q : queues.values()) {
			NavQueue.GoalRef ref = q.goalFor(goalId);
			if (ref != null) {
				return ref;
			}
		}
		return null;
	}

	/** La coda che contiene il goal {@code ref} (quella della dimensione della sua azione). */
	public NavQueue queueOf(NavQueue.GoalRef ref) {
		return Objects.requireNonNull(get(ref.task().dim()), "nessuna coda per il goal");
	}

	/** {@code true} se la navigazione è attiva. Qualsiasi thread. */
	public boolean isRunning() {
		return running;
	}

	/**
	 * Accende la navigazione (tasto <i>pausa/riprendi</i>), solo se la coda di {@code playerDim} esiste e non è vuota;
	 * altrimenti la rifiuta. Main thread.
	 */
	public ResumeResult resume(@Nullable DimKey playerDim) {
		if (running) {
			return ResumeResult.ALREADY_RUNNING;
		}
		NavQueue q = get(playerDim);
		if (q == null) {
			return ResumeResult.NO_QUEUE;
		}
		if (q.isEmpty()) {
			return ResumeResult.EMPTY;
		}
		setRunning(true);
		return ResumeResult.STARTED;
	}

	/**
	 * Mette in pausa la navigazione (il runner ferma il driver al tick successivo). Main thread.
	 *
	 * @return {@code true} se era attiva
	 */
	public boolean pause() {
		if (!running) {
			return false;
		}
		setRunning(false);
		return true;
	}

	/** {@link NavQueueStore}, main thread: lo stato letto dal file, senza salvare né notificare. */
	void load(boolean running) {
		this.running = running;
	}

	/**
	 * Registra {@code r} su tutte le code ({@link NavQueue#addListener}) e sullo stato della navigazione: chiamato sul
	 * main thread a ogni modifica di una coda e a ogni accensione o pausa.
	 */
	public void addListener(Runnable r) {
		listeners.add(Objects.requireNonNull(r));
		for (NavQueue q : queues.values()) {
			q.addListener(r);
		}
	}

	/** Registra {@code l} su tutte le code: riceve ogni azione nuova ({@link NavQueue#addTaskAddedListener}, WP-157). */
	public void addTaskAddedListener(Consumer<NavTask> l) {
		for (NavQueue q : queues.values()) {
			q.addTaskAddedListener(l);
		}
	}

	private void setRunning(boolean value) {
		running = value;
		try {
			persister.run();
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Impossibile salvare lo stato della navigazione", e);
		}
		for (Runnable l : listeners) {
			try {
				l.run();
			} catch (RuntimeException e) {
				TeoeMapClient.LOGGER.error("Errore in un listener della navigazione", e);
			}
		}
	}
}
