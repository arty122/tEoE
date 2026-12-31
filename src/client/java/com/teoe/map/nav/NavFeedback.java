package com.teoe.map.nav;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

/**
 * I messaggi del {@link NavRunner} per il giocatore. In gioco li mostra {@link Navigation} (chat e action bar); nei
 * test si registrano. Main thread.
 */
public interface NavFeedback {
	/**
	 * La testa della coda non è della dimensione del giocatore: la navigazione è in pausa (errore in chat). Dal WP-20
	 * ogni coda ha solo azioni della sua dimensione e si esegue solo nella sua dimensione: resta come difesa.
	 */
	void wrongDimension(NavTask head, DimKey playerDim);

	/** Non c'è un driver per la modalità della testa (difesa): la navigazione è in pausa (errore in chat). */
	void driverUnavailable(NavTask head);

	/** Il driver ha rinunciato al goal {@code goal}: la navigazione è in pausa (errore in chat). */
	void driverFailed(NavTask head, BlockXZ goal);

	/**
	 * Il giocatore ha cambiato dimensione (o level, come un respawn) con la navigazione attiva, che resta attiva (WP-28):
	 * la coda di {@code playerDim} parte dopo l'attesa a mondo pronto ({@link NavReadyGate}).
	 *
	 * @param queue la coda di {@code playerDim}, anche vuota; {@code null} per una dimensione senza coda
	 */
	void stillRunning(@Nullable NavQueue queue, DimKey playerDim);

	/**
	 * Raggiunto l'ultimo goal della coda {@code queue} della dimensione del giocatore: navigazione in pausa (WP-28).
	 * Solo sotto la soglia di {@link #queueFinishedDisconnect}.
	 */
	void queueFinished(NavQueue queue);

	/**
	 * Raggiunto l'ultimo goal {@code goal} della coda della dimensione del giocatore con la navigazione attiva da almeno
	 * la soglia (WP-124), al posto di {@link #taskCompleted} e {@link #queueFinished}: come in {@link #finishReached} il
	 * driver è già fermo, la navigazione è in pausa e l'azione è tolta; chi riceve il callback disconnette dal mondo,
	 * fuori dal giro del runner. Una volta per coda finita.
	 *
	 * @param activeMillis    da quanto la navigazione era attiva
	 * @param thresholdMillis la soglia della config
	 */
	void queueFinishedDisconnect(NavTask task, BlockXZ goal, long activeMillis, long thresholdMillis);

	/**
	 * La coda {@code queue} della dimensione del giocatore si è svuotata per un'azione del giocatore (svuota, salta,
	 * annulla, rimuovi goal) con la navigazione attiva: navigazione in pausa (WP-28).
	 */
	void queueEmptied(NavQueue queue);

	/**
	 * Raggiunto il goal corrente {@code goal} di {@code task}, prima di avanzare la coda e degli altri callback dell'arrivo
	 * (WP-157, le statistiche). Una volta per goal; un goal saltato non lo chiama.
	 */
	default void goalReached(NavTask task, BlockXZ goal) {
	}

	/** L'azione {@code task} è finita (tutti i goal raggiunti). */
	void taskCompleted(NavTask task);

	/**
	 * Raggiunto il goal {@code goal} di un'azione {@link NavTask.Kind#FINISH} (WP-22): il driver è già fermo
	 * ({@link NavDriver#cancel()}), l'azione è tolta dalla coda e la navigazione è in pausa. Chi riceve il callback
	 * disconnette dal mondo, fuori dal giro del runner. Una volta per ogni <i>Finisci qui</i> raggiunto.
	 */
	void finishReached(NavTask task, BlockXZ goal);
}
