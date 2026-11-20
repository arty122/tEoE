package com.teoe.map.api;

/**
 * L'esito di {@link NavigationApi#resume()}.
 * <p>
 * <b>Compatibilità:</b> versioni future possono aggiungere costanti: uno {@code switch} deve avere un ramo
 * {@code default}.
 */
public enum ResumeResult {
	/** La navigazione è partita. */
	STARTED,
	/** Rifiutato: la coda della dimensione del giocatore è vuota. */
	EMPTY,
	/** Rifiutato: la dimensione del giocatore non ha una coda (dimensione custom). */
	NO_QUEUE,
	/** La navigazione era già attiva: niente. */
	ALREADY_RUNNING,
	/** Rifiutato: nessuna sessione, nessun giocatore o code non ancora caricate. */
	NO_SESSION
}
