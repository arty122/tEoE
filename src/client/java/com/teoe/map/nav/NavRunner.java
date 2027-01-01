package com.teoe.map.nav;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.ToIntFunction;

/**
 * Esegue le {@link NavQueues} di un mondo (SPEC §15.2, WP-20, WP-28). Java puro: in gioco lo chiama {@link Navigation}
 * a ogni {@code END_CLIENT_TICK} con la dimensione e la posizione del giocatore; nei test con driver finti e una
 * posizione simulata.
 * <p>
 * Con la navigazione attiva ({@link NavQueues#isRunning()}) si esegue <b>la coda della dimensione del giocatore</b>; le
 * altre restano ferme finché il giocatore non entra nella loro dimensione. Al <b>cambio di dimensione</b> (la dimensione
 * passata a {@link #tick} cambia, oppure {@link Navigation} segnala un nuovo {@code ClientLevel} con
 * {@link #levelChanged()}) il driver si ferma ma la navigazione <b>resta com'è</b> (WP-28): se è attiva
 * {@link NavFeedback#stillRunning} e la coda della nuova dimensione parte dopo l'attesa a mondo pronto
 * ({@link NavReadyGate}), che vale anche dopo il JOIN. Senza il cancello aperto il driver resta fermo.
 * <p>
 * Lo stato si spegne da solo solo in questi casi, tutti sulla coda della dimensione del giocatore:
 * <ol>
 * <li>raggiunto l'ultimo goal della coda → {@link NavDriver#finish()} (il pilota elytra atterra), pausa e
 * {@link NavFeedback#queueFinished}; se la navigazione è attiva da almeno la soglia della config (WP-124,
 * {@link RunningTime}) si disconnette come con un <i>Finisci qui</i>: {@link NavDriver#cancel()}, pausa, azione tolta e
 * {@link NavFeedback#queueFinishedDisconnect};</li>
 * <li>raggiunto un <i>Finisci qui</i> ({@link NavTask.Kind#FINISH}, WP-22) → {@link NavDriver#cancel()}, pausa (prima
 * di togliere l'azione), azione tolta e {@link NavFeedback#finishReached}, che disconnette;</li>
 * <li>la coda si svuota per un'azione del giocatore (svuota, salta, annulla, rimuovi goal): il runner ricorda se nel
 * tick precedente, nella stessa dimensione e nello stesso level, la coda non era vuota; se ora lo è → pausa e
 * {@link NavFeedback#queueEmptied}. Il ricordo si azzera al cambio di dimensione o di level, così entrare in una
 * dimensione con la coda vuota non mette in pausa;</li>
 * <li>errore: driver mancante, driver che rinuncia, testa di un'altra dimensione (difesa) → pausa con il
 * messaggio di errore.</li>
 * </ol>
 * Con la navigazione in pausa, con la coda vuota, senza coda (dimensione custom), con il cancello chiuso o con la testa
 * cambiata da fuori il driver attivo si ferma con {@link NavDriver#cancel()}. Senza dimensione del giocatore (mondo in
 * caricamento) il driver si ferma e l'attesa ricomincia.
 * <p>
 * Solo main thread.
 */
public final class NavRunner {
	private final NavQueues queues;
	private final Function<NavTask.Mode, @Nullable NavDriver> driverFactory;
	private final ToIntFunction<NavTask> reachRadius;
	private final NavFeedback feedback;
	private final NavReadyGate gate;
	private final LongSupplier activeMillis;
	private final LongSupplier disconnectAfterMillis;

	private @Nullable DimKey lastDim;
	/** Nuovo {@code ClientLevel} segnalato da {@link #levelChanged()}, da gestire al prossimo tick. */
	private boolean levelChanged;
	/** {@code true} se nel tick precedente, nella stessa dimensione e level, la coda del giocatore non era vuota. */
	private boolean hadTasks;
	private @Nullable NavDriver active;
	/** La modalità di {@link #active}. */
	private NavTask.Mode activeMode = NavTask.Mode.LOOK;
	private @Nullable UUID activeTask;
	private @Nullable BlockXZ activeGoal;

	/** Un runner senza attesa a mondo pronto (per i test: il driver lavora dal primo tick pronto). */
	public NavRunner(NavQueues queues, Function<NavTask.Mode, @Nullable NavDriver> driverFactory,
			ToIntFunction<NavTask> reachRadius, NavFeedback feedback) {
		this(queues, driverFactory, reachRadius, feedback, new NavReadyGate(0));
	}

	/** Un runner che a fine coda non disconnette mai (per i test). */
	public NavRunner(NavQueues queues, Function<NavTask.Mode, @Nullable NavDriver> driverFactory,
			ToIntFunction<NavTask> reachRadius, NavFeedback feedback, NavReadyGate gate) {
		this(queues, driverFactory, reachRadius, feedback, gate, () -> 0, () -> Long.MAX_VALUE);
	}

	/**
	 * @param driverFactory il driver di una modalità, chiesto quando un driver parte (non a ogni goal: il driver attivo
	 *                      continua finché la modalità non cambia o il runner non lo ferma; WP-83); {@code null} se
	 *                      non è disponibile
	 * @param reachRadius   il raggio in blocchi entro cui il goal corrente dell'azione è raggiunto (letto a ogni tick):
	 *                      quello della modalità, o il raggio ridotto del trail follower (WP-58)
	 * @param gate          l'attesa a mondo pronto prima del driver (in gioco {@link NavReadyGate#WAIT_TICKS})
	 * @param activeMillis  da quanti millisecondi la navigazione è attiva ({@link RunningTime}); letto a fine coda,
	 *                      prima della pausa che lo azzera
	 * @param disconnectAfterMillis il tempo di navigazione attiva da cui la fine della coda disconnette (WP-124), letto
	 *                      a ogni fine della coda
	 */
	public NavRunner(NavQueues queues, Function<NavTask.Mode, @Nullable NavDriver> driverFactory,
			ToIntFunction<NavTask> reachRadius, NavFeedback feedback, NavReadyGate gate, LongSupplier activeMillis,
			LongSupplier disconnectAfterMillis) {
		this.activeMillis = Objects.requireNonNull(activeMillis, "activeMillis");
		this.disconnectAfterMillis = Objects.requireNonNull(disconnectAfterMillis, "disconnectAfterMillis");
		this.gate = Objects.requireNonNull(gate, "gate");
		this.queues = Objects.requireNonNull(queues, "queues");
		this.driverFactory = Objects.requireNonNull(driverFactory, "driverFactory");
		this.reachRadius = Objects.requireNonNull(reachRadius, "reachRadius");
		this.feedback = Objects.requireNonNull(feedback, "feedback");
	}

	public NavQueues queues() {
		return queues;
	}

	/** Il driver che sta inseguendo un goal, se c'è. */
	public @Nullable NavDriver activeDriver() {
		return active;
	}

	/** Un tick a mondo pronto ({@link #tick(DimKey, boolean, double, double)}). */
	public void tick(@Nullable DimKey playerDim, double x, double z) {
		tick(playerDim, true, x, z);
	}

	/**
	 * Un tick.
	 *
	 * @param playerDim  la dimensione del giocatore; {@code null} se non c'è un level (driver fermo, attesa azzerata)
	 * @param worldReady nessuna schermata di caricamento del mondo (store, level e giocatore li garantisce chi chiama)
	 * @param x          X del giocatore in blocchi
	 * @param z          Z del giocatore in blocchi
	 */
	public void tick(@Nullable DimKey playerDim, boolean worldReady, double x, double z) {
		if (playerDim == null) {
			worldNotReady();
			return;
		}
		if (levelChanged || (lastDim != null && !lastDim.equals(playerDim))) {
			levelChanged = false;
			stop();
			gate.reset();
			hadTasks = false;
			if (queues.isRunning()) {
				feedback.stillRunning(queues.get(playerDim), playerDim);
			}
		}
		lastDim = playerDim;
		boolean ready = gate.tick(worldReady, playerDim);
		NavQueue queue = queues.get(playerDim);
		NavTask head = queue == null ? null : queue.head();
		if (head == null && hadTasks && queues.isRunning()) {
			hadTasks = false;
			stop();
			queues.pause();
			feedback.queueEmptied(queue);
			return;
		}
		hadTasks = head != null;
		if (head == null || !queues.isRunning() || !ready) {
			stop();
			return;
		}
		if (!head.dim().equals(playerDim)) {
			stop();
			queues.pause();
			feedback.wrongDimension(head, playerDim);
			return;
		}
		BlockXZ goal = head.currentGoal();
		if (reached(head, goal, x, z)) {
			feedback.goalReached(head, goal);
			if (head.kind() == NavTask.Kind.FINISH) {
				finishReached(queue, head, goal);
				return;
			}
			boolean lastOfQueue = queue.tasks().size() == 1 && head.onLastGoal();
			if (lastOfQueue) {
				long active = activeMillis.getAsLong();
				long threshold = disconnectAfterMillis.getAsLong();
				if (active >= threshold) {
					stopForDisconnect(queue, head);
					feedback.queueFinishedDisconnect(head, goal, active, threshold);
					return;
				}
			}
			queue.advance();
			if (head.onLastGoal()) {
				feedback.taskCompleted(head);
			}
			if (lastOfQueue) {
				finish();
				hadTasks = false;
				queues.pause();
				feedback.queueFinished(queue);
			}
			return;
		}
		NavDriver driver = driverFor(head.mode());
		if (driver == null) {
			stop();
			queues.pause();
			feedback.driverUnavailable(head);
			return;
		}
		if (driver != active) {
			stop();
			active = driver;
			activeMode = head.mode();
		}
		NavDriver.Status status;
		try {
			if (!head.id().equals(activeTask) || !goal.equals(activeGoal)) {
				activeTask = head.id();
				activeGoal = goal;
				driver.start(goal);
			}
			status = driver.tick();
		} catch (RuntimeException | LinkageError e) {
			TeoeMapClient.LOGGER.error("Errore del driver di navigazione {}", head.mode(), e);
			status = NavDriver.Status.FAILED;
		}
		if (status == NavDriver.Status.FAILED) {
			stop();
			queues.pause();
			feedback.driverFailed(head, goal);
		}
	}

	/**
	 * Nuovo {@code ClientLevel} (cambio di dimensione o respawn nella stessa): il driver si ferma subito; al prossimo
	 * tick l'attesa a mondo pronto ricomincia e, con la navigazione attiva, {@link NavFeedback#stillRunning}. La
	 * navigazione non va in pausa (WP-28).
	 */
	public void levelChanged() {
		stop();
		levelChanged = true;
	}

	/** Mondo non pronto (store non caricato, niente level o giocatore): il driver si ferma e l'attesa ricomincia. */
	public void worldNotReady() {
		stop();
		gate.reset();
	}

	/**
	 * <i>Finisci qui</i> raggiunto (WP-22): il driver si ferma con {@link NavDriver#cancel()} (nessun atterraggio: la
	 * disconnessione è subito, anche in volo), la navigazione va in pausa (prima di togliere l'azione: così il file non
	 * scrive più {@code "running"}), l'azione si toglie dalla coda (tutta, anche con più waypoint in un file scritto a
	 * mano) e si chiede la disconnessione. Le azioni dopo il <i>Finisci qui</i> restano in coda.
	 */
	private void finishReached(NavQueue queue, NavTask head, BlockXZ goal) {
		stopForDisconnect(queue, head);
		feedback.finishReached(head, goal);
	}

	/** Driver fermato con {@code cancel}, pausa e azione tolta, in quest'ordine ({@link #finishReached}). */
	private void stopForDisconnect(NavQueue queue, NavTask head) {
		stop();
		queues.pause();
		queue.cancelTask(head.id());
		hadTasks = !queue.isEmpty();
	}

	/** Ferma il driver attivo, se c'è (pausa, cambio di dimensione, disconnessione o chiusura). */
	public void stop() {
		NavDriver d = release();
		if (d != null) {
			try {
				d.cancel();
			} catch (RuntimeException | LinkageError e) {
				TeoeMapClient.LOGGER.error("Errore nel fermare il driver di navigazione", e);
			}
		}
	}

	/** Coda finita: {@link NavDriver#finish()} sul driver attivo, se c'è. */
	private void finish() {
		NavDriver d = release();
		if (d != null) {
			try {
				d.finish();
			} catch (RuntimeException | LinkageError e) {
				TeoeMapClient.LOGGER.error("Errore nel fermare il driver di navigazione", e);
			}
		}
	}

	/** {@code true} se il punto {@code (x, z)} è entro il raggio di {@code task} dal centro del blocco {@code goal}. */
	boolean reached(NavTask task, BlockXZ goal, double x, double z) {
		return horizontalDistance(goal, x, z) < reachRadius.applyAsInt(task);
	}

	/** Distanza orizzontale dal centro del blocco {@code goal}. */
	public static double horizontalDistance(BlockXZ goal, double x, double z) {
		return Math.hypot(goal.x() + 0.5 - x, goal.z() + 0.5 - z);
	}

	/** Dimentica il driver attivo e lo restituisce. */
	private @Nullable NavDriver release() {
		NavDriver d = active;
		active = null;
		activeTask = null;
		activeGoal = null;
		return d;
	}

	/**
	 * Il driver della modalità: quello attivo se è della stessa modalità (goal dopo goal, azione dopo azione),
	 * altrimenti uno nuovo dalla fabbrica (WP-83: così la scelta del motore dell'elytra vale dalla prossima partenza di
	 * un driver, non a navigazione attiva).
	 */
	private @Nullable NavDriver driverFor(NavTask.Mode mode) {
		NavDriver d = active;
		if (d != null && mode == activeMode) {
			return d;
		}
		return driverFactory.apply(mode);
	}
}
