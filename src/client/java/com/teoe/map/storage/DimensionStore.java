package com.teoe.map.storage;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.TileKey;

import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CompletableFuture;

/**
 * Celle di una dimensione di un mondo, organizzate in tile e livelli (SPEC §5). Uno per (WorldId, DimKey).
 * <p>
 * <b>Thread:</b> i metodi di scrittura si chiamano dal main thread; tutti i metodi sono comunque thread-safe
 * (lock interno, tenuto per tempi brevi). L'IO avviene sul thread di IO, salvo {@link #get} con
 * {@link StorageOptions#syncLoads()} (solo nei test).
 * <p>
 * <b>Tile non in RAM (in gioco):</b> un report su un tile che non è in RAM lo crea vuoto e accoda la lettura del
 * file. Quando la lettura termina, i dati su disco vengono uniti a quelli in RAM: OR per i livelli ≥ 1, "vince la
 * prima" per L0 (un valore non vuoto su disco prevale, perché è più vecchio). Se il disco prevale su una cella
 * scritta nel frattempo, la catena dei genitori viene ricalcolata e la posizione esce da {@code upgradeable}: in
 * quel caso {@link #reportInitial} può aver restituito {@code true} per una scrittura poi annullata.
 */
public interface DimensionStore extends AutoCloseable {
	DimKey dim();

	/**
	 * Classificazione iniziale: scrive solo se la cella è EMPTY e in quel caso rende la posizione upgradeable.
	 * @return true se ha cambiato qualcosa
	 */
	boolean reportInitial(int cx, int cz, CellState s);

	/**
	 * Upgrade tardivo a NEW: solo se {@code (cx, cz)} è nell'insieme upgradeable (SPEC §4.3).
	 * Se qualche tile della catena non è in RAM l'upgrade viene completato sul thread di IO.
	 * @return true se la cella è stata portata a NEW o se l'upgrade è stato accodato
	 */
	boolean reportLateNew(int cx, int cz);

	/**
	 * Old chunk "caricato da poco" (WP-26): porta la cella a {@link CellState#SOFT_OLD}, solo se è {@link CellState#OLD}
	 * e {@code (cx, cz)} è nell'insieme upgradeable, come {@link #reportLateNew}. La finestra di tempo la controlla
	 * il chiamante. Se qualche tile della catena non è in RAM l'upgrade viene completato sul thread di IO.
	 * @return true se la cella è stata portata a SOFT_OLD o se l'upgrade è stato accodato
	 */
	boolean reportSoftOld(int cx, int cz);

	/**
	 * {@code SOFT_OLD} arrivato da un'altra istanza (WP-114, merge remoto, GUIDE §7.1): porta la cella a
	 * {@link CellState#SOFT_OLD} solo se è {@link CellState#OLD}, <b>senza</b> il controllo di {@code upgradeable}
	 * (che non cambia); ogni altro stato, {@code EMPTY} compreso, resta com'è. La catena dei livelli ≥ 1 si ricalcola
	 * come in {@link #reportSoftOld}. Il controllo "solo nel Nether" è di chi chiama.
	 * <p>
	 * Dal thread di IO la catena mancante si legge subito e il risultato è esatto; da un altro thread, se qualche tile
	 * della catena non è in RAM, l'upgrade si completa sul thread di IO.
	 * <p>
	 * Default: {@link UnsupportedOperationException} (per gli store di prova, che non lo usano).
	 * @return true se la cella è stata portata a SOFT_OLD o se l'upgrade è stato accodato
	 */
	default boolean reportRemoteSoftOld(int cx, int cz) {
		throw new UnsupportedOperationException("reportRemoteSoftOld");
	}

	/** Rimuove la posizione da upgradeable. */
	void onChunkUnload(int cx, int cz);

	/**
	 * Stato di un chunk, per i tooltip e le azioni. Con {@link StorageOptions#syncLoads()} legge il tile dal disco se
	 * serve; in gioco non fa IO: se il tile non è in RAM restituisce EMPTY, se è in caricamento solo i dati in RAM.
	 */
	CellState get(int cx, int cz);

	/**
	 * Stato di un chunk dai soli dati in RAM, senza IO nemmeno con {@link StorageOptions#syncLoads()} (WP-49, API
	 * pubblica): {@code null} se il tile L0 non è in RAM o è ancora in caricamento (i dati su disco potrebbero
	 * cambiarlo); {@link CellState#EMPTY} se è in RAM e la cella è vuota. Qualsiasi thread.
	 * <p>
	 * Default: {@link #get} (per gli store di prova che hanno tutto in RAM).
	 */
	default @Nullable CellState getIfLoaded(int cx, int cz) {
		return get(cx, cz);
	}

	/**
	 * Lettura asincrona di un tile (sul thread di IO). Il risultato è uno snapshot immutabile; vuoto se manca.
	 * Chiamato dal thread di IO legge subito e restituisce un future già completato.
	 */
	CompletableFuture<TileSnapshot> loadTile(TileKey key);

	/** Dall'indice, senza IO. Prima che l'indice sia stato letto conosce solo i tile creati in questa sessione. */
	boolean hasTile(TileKey key);

	/**
	 * I tile L0 dell'indice (WP-114, digest della condivisione tra istanze), impacchettati con {@code tileX} nei 32
	 * bit alti e {@code tileZ} nei bassi; compresi quelli creati in questa sessione e non ancora scritti. Senza IO.
	 * Va chiamato dal thread di IO: lì, per l'ordine FIFO, l'indice del disco è già stato letto (da un altro thread
	 * potrebbe mancare).
	 * <p>
	 * Default: {@link UnsupportedOperationException} (per gli store di prova, che non lo usano).
	 */
	default long[] tilesL0() {
		throw new UnsupportedOperationException("tilesL0");
	}

	/**
	 * {@code true} se il tile ha modifiche in RAM che il suo file non ha ancora, o non si sa (WP-157): con {@code false} il
	 * file, se c'è, è il dato. Senza IO, da qualsiasi thread. I listener sono avvisati di una modifica dopo che qui è già
	 * {@code true}.
	 * <p>
	 * Default: {@code true} (per gli store di prova).
	 */
	default boolean isUnsaved(TileKey key) {
		return true;
	}

	/** Notifica i {@link TileKey} (tutti i livelli) modificati. */
	void addListener(TileChangeListener l);

	/** Scrive i tile dirty (L0, poi i livelli crescenti, infine l'indice). Non blocca: lo snapshot è una copia. */
	CompletableFuture<Void> flush();

	/** Ricostruisce i livelli ≥ 1 da L0, poi fa un {@link #flush}. */
	CompletableFuture<Void> rebuildPyramid();

	/** Flush finale e chiusura; non blocca. Dopo la chiusura i report lanciano {@link IllegalStateException}. */
	CompletableFuture<Void> closeAsync();

	/** Equivale a {@link #closeAsync()} senza attendere. */
	@Override
	default void close() {
		closeAsync();
	}
}
