package com.teoe.map.stats;

import com.teoe.map.core.CellState;
import com.teoe.map.core.Lod;
import com.teoe.map.storage.StateTile;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.function.BooleanSupplier;

/**
 * I chunk di una dimensione contati per tile (WP-157): per ogni tile il numero di chunk di ogni tipo, più le somme. Un
 * tile cambiato ({@link #markChanged}) resta da ricontare fino al prossimo {@link #refresh}, che sostituisce il suo
 * conteggio: un chunk passato da un tipo all'altro non conta due volte.
 * <p>
 * Java puro, thread-safe. {@link #refresh} da un thread solo alla volta; la lettura dei tile avviene senza tenere il
 * lock, quindi {@link #markChanged} (che gli store chiamano tenendo il proprio) non aspetta mai.
 */
public final class ChunkCounts {
	/** I tipi di {@link #ofStates}: uno per ogni {@link CellState}, all'indice {@code ordinal()}. */
	public static final int STATES = CellState.values().length;

	/** Da dove si leggono i tile, sul thread di {@link #refresh}. Un tile è {@link #pack impacchettato} in un long. */
	public interface Source {
		/** I tile che esistono adesso. */
		long[] tiles() throws Exception;

		/** I chunk del tile, uno per tipo. L'array non si modifica più. */
		int[] count(long tile) throws Exception;

		/**
		 * I conteggi già noti e ancora validi, dal conteggio di una sessione prima ({@link ChunkCountCache}). Chiesti una
		 * volta, dopo {@link #tiles()}; un tile segnato con {@link ChunkCounts#markChanged} nel frattempo si riconta.
		 */
		default Long2ObjectMap<int[]> known() throws Exception {
			return Long2ObjectMaps.emptyMap();
		}
	}

	private final Long2ObjectOpenHashMap<int[]> byTile = new Long2ObjectOpenHashMap<>();
	private final LongOpenHashSet stale = new LongOpenHashSet();
	private final long[] totals;
	private boolean listed;
	private boolean ready;

	/** @param kinds quanti tipi di chunk si contano */
	public ChunkCounts(int kinds) {
		totals = new long[kinds];
	}

	/** Il tile {@code (x, z)} in un long, {@code x} nei 32 bit alti (come {@code DimensionStore.tilesL0}). */
	public static long pack(int x, int z) {
		return (long) x << 32 | z & 0xFFFF_FFFFL;
	}

	public static int unpackX(long tile) {
		return (int) (tile >> 32);
	}

	public static int unpackZ(long tile) {
		return (int) tile;
	}

	/** Le celle non vuote di un tile L0, per stato; un id riservato vale vuoto, come sulla mappa. */
	public static int[] ofStates(StateTile tile) {
		int[] out = new int[STATES];
		if (!tile.isEmpty()) {
			int[] byId = new int[16]; // un id è di 4 bit; dall'id allo stato una volta sola, non per ogni cella
			for (int i = 0; i < Lod.TILE_SIZE * Lod.TILE_SIZE; i++) {
				byId[tile.stateId(i)]++;
			}
			for (int id = 0; id < byId.length; id++) {
				out[CellState.fromIdOrEmpty(id).ordinal()] += byId[id];
			}
			out[CellState.EMPTY.ordinal()] = 0;
		}
		return out;
	}

	/** Il tile è cambiato: si riconta al prossimo {@link #refresh}. Qualsiasi thread. */
	public synchronized void markChanged(long tile) {
		stale.add(tile);
	}

	/**
	 * Conta i tile cambiati dall'ultima volta; la prima volta tutti quelli della sorgente non {@link Source#known noti}. I tile che cambiano intanto
	 * restano per la prossima volta. Con {@code stop} vero, o con un errore della sorgente, quelli non ancora contati
	 * restano da contare.
	 *
	 * @return quanti tile ha contato
	 */
	public int refresh(Source source, BooleanSupplier stop) throws Exception {
		if (!listed) {
			long[] tiles = source.tiles();
			Long2ObjectMap<int[]> known = source.known();
			synchronized (this) {
				for (long tile : tiles) {
					int[] counts = known.get(tile);
					if (counts == null) {
						stale.add(tile);
					} else {
						put(tile, counts); // se intanto è cambiato è già tra quelli da ricontare
					}
				}
				listed = true;
			}
		}
		long[] batch;
		synchronized (this) {
			batch = stale.toLongArray();
		}
		int counted = 0;
		for (long tile : batch) {
			if (stop.getAsBoolean()) {
				return counted;
			}
			synchronized (this) {
				stale.remove(tile); // prima di leggere: un cambiamento durante la lettura lo rimette
			}
			int[] counts;
			try {
				counts = source.count(tile);
			} catch (Exception e) {
				markChanged(tile);
				throw e;
			}
			put(tile, counts);
			counted++;
		}
		synchronized (this) {
			ready = true;
		}
		return counted;
	}

	private synchronized void put(long tile, int[] counts) {
		int[] old = byTile.put(tile, counts);
		for (int i = 0; i < totals.length; i++) {
			totals[i] += counts[i] - (old == null ? 0 : old[i]);
		}
	}

	/** {@code true} dopo il primo conteggio completo: prima le somme sono parziali. */
	public synchronized boolean ready() {
		return ready;
	}

	/** I chunk di tutti i tipi. */
	public synchronized long total() {
		long sum = 0;
		for (long t : totals) {
			sum += t;
		}
		return sum;
	}

	/** I chunk del tipo {@code kind}. */
	public synchronized long count(int kind) {
		return totals[kind];
	}

	/** I chunk in uno stato, con i conteggi di {@link #ofStates}. */
	public long count(CellState state) {
		return count(state.ordinal());
	}

	/** Quanti tile sono contati. */
	public synchronized int tiles() {
		return byTile.size();
	}
}
