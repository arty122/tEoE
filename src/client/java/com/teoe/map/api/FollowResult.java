package com.teoe.map.api;

/**
 * L'esito di {@link NavigationApi#followTrail()}.
 * <p>
 * <b>Compatibilità:</b> versioni future possono aggiungere costanti: uno {@code switch} deve avere un ramo
 * {@code default}.
 */
public enum FollowResult {
	/** Il trail follower è partito: un'azione {@link NavAction.Kind#TRAIL_FOLLOW} è in coda. */
	STARTED,
	/** Rifiutato: nessuna sessione o nessun giocatore. */
	NO_SESSION,
	/** Rifiutato: il giocatore non è in Overworld né nel Nether. */
	WRONG_DIM,
	/** Rifiutato: la coda della dimensione del giocatore non è vuota. */
	QUEUE_NOT_EMPTY,
	/** Rifiutato: il registro dei chunk della dimensione non è ancora caricato (subito dopo l'ingresso). */
	NOT_LOADED,
	/** Rifiutato: il giocatore non ha ancora volato abbastanza lungo la trail per stimarne la direzione. */
	WARMUP,
	/** Rifiutato: nessuna trail vicina. */
	NO_TRAIL
}
