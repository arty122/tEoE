package com.teoe.map.nav;

import com.teoe.map.core.BlockXZ;

/**
 * Chi porta il giocatore verso il goal corrente (SPEC §15.2): {@link LookDriver} (yaw bloccato) o
 * {@link ElytraDriver} (pilota elytra della mod nel Nether). Lo comanda {@link NavRunner}, solo dal main thread; il
 * raggiungimento del goal lo decide il runner, non il driver.
 */
public interface NavDriver {
	/** Il risultato di un {@link #tick()}. */
	enum Status {
		/** Il driver sta lavorando (o non ha un goal). */
		OK,
		/** Il driver ha rinunciato al goal: il runner mette la navigazione in pausa con un messaggio di errore. */
		FAILED
	}

	/** Inizia (o cambia) il goal da inseguire. */
	void start(BlockXZ goal);

	/** Un tick del client con questo driver attivo. */
	Status tick();

	/** Ferma il driver: il giocatore torna libero (pausa, annullamento, svuotamento o cambio di modalità). */
	void cancel();

	/**
	 * Raggiunto l'ultimo goal dell'ultima azione della coda: il driver smette di inseguire goal. Di default è
	 * {@link #cancel()}; il pilota elytra invece continua fino al goal e atterra (SPEC §15.2).
	 */
	default void finish() {
		cancel();
	}
}
