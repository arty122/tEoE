package com.teoe.map.classify;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;

/**
 * Destinazione dei risultati del classificatore (GUIDE §6). Thread-safe: i report da altri thread vengono riaccodati
 * sul main thread. I report che arrivano dopo la fine della sessione vengono scartati.
 */
public interface ClassificationSink {
	/** Classificazione iniziale; {@code state} non può essere {@link CellState#EMPTY}. */
	void initial(DimKey dim, int cx, int cz, CellState state);

	/** Segnale tardivo di NEW (fluidi); ha effetto solo nella finestra di GUIDE §5.2. Oggi non usato (GUIDE §6). */
	void lateNew(DimKey dim, int cx, int cz);

	/**
	 * Fluidi che scorrono in un chunk appena caricato (WP-26): se il chunk è OLD, classificato da pochi secondi ed è
	 * ancora caricato diventa {@link CellState#OLD_RECENT}. Le condizioni (Nether, finestra di tempo, opzione) le
	 * controlla il sink.
	 */
	void recentlyLoaded(DimKey dim, int cx, int cz);
}
