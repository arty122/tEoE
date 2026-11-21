package com.teoe.map.api;

/**
 * Lo stato di un chunk sulla mappa.
 * <p>
 * <b>Compatibilità:</b> versioni future di tEoE Map possono aggiungere costanti (la mappa ha posto per altri stati).
 * Uno {@code switch} su questo enum deve avere un ramo {@code default}.
 */
public enum ChunkState {
	/** Nessuna classificazione nota per il chunk. */
	UNKNOWN,
	/** Chunk generato per la prima volta adesso (nessun giocatore c'era stato prima). */
	NEW,
	/** Chunk già generato in passato. */
	OLD,
	/** Chunk generato prima della 1.12 (old chunk "antico"). */
	OLD_GEN,
	/**
	 * Old chunk del Nether caricato da poco da qualcun altro: un {@link #OLD} in cui, nei primi secondi dopo l'arrivo,
	 * i fluidi si stavano ancora assestando. Si raggiunge solo da {@link #OLD} con una riconsiderazione
	 * ({@link ChunkReclassified}).
	 * <p>
	 * Fino alla 2.0.0 si chiamava {@code OLD_RECENT} (rinominata nella 3.0.0: una mod compilata contro la 2.0.0 che usa
	 * la costante va ricompilata).
	 */
	SOFT_OLD
}
