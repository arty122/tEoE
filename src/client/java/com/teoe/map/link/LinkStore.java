package com.teoe.map.link;

import com.teoe.map.core.DimKey;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * I dati della mappa visti dal trasporto (WP-115): digest e celle dei tile L0 da mandare, merge di quelli ricevuti.
 * Implementazione in gioco: {@code WorldLinkStore}; nei test del trasporto un falso in memoria.
 * <p>
 * <b>Thread:</b> si chiama da qualunque thread e non aspetta mai (tranne {@link #applyTile}, sotto): il lavoro va sul
 * thread di IO.
 */
public interface LinkStore {
	/** Byte delle celle di un tile L0: 256 × 256 celle da 4 bit, stesso layout di {@code StateTile}. */
	int TILE_CELL_BYTES = 256 * 256 / 2;

	/**
	 * {@code true} se {@code dim} è una dimensione che esiste sul server (WP-136). L'id arriva dalla rete: per una non
	 * ammessa gli altri metodi non leggono né scrivono nulla ({@link #digests} vuoti, {@link #tileCells} {@code null},
	 * merge scartati).
	 */
	boolean accepts(DimKey dim);

	/** Digest dei tile L0 della dimensione con almeno una cella piena. */
	CompletableFuture<TileDigests> digests(DimKey dim);

	/** Le {@link #TILE_CELL_BYTES} celle del tile L0; il future dà {@code null} se il tile non c'è. */
	CompletableFuture<byte[]> tileCells(DimKey dim, int tileX, int tileZ);

	/** Accoda il merge di celle remote (classificate in tempo reale da un'altra istanza). */
	void applyCells(DimKey dim, CellBatch cells);

	/**
	 * Accoda il merge di un tile L0 remoto intero ({@link #TILE_CELL_BYTES} byte, sincronizzazione all'ingresso). Può
	 * aspettare un po' se il merge è indietro (WP-117: contropressione verso il peer, che lo chiama dal thread di rete):
	 * mai dal main thread.
	 */
	void applyTile(DimKey dim, int tileX, int tileZ, byte[] cells);

	/** Le dimensioni con dati nella cartella del mondo. */
	Set<DimKey> dimensions();
}
