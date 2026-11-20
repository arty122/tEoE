package com.teoe.map.nav;

import com.teoe.map.core.CellState;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.nav.plan.TrailLoadedFilter;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.StateTile;
import com.teoe.map.storage.TileSnapshot;

import java.util.List;
import java.util.Objects;

/**
 * La lettura dei chunk già caricati in Overworld (WP-66) per {@link TrailLoadedFilter}, <b>un tile alla volta</b> come
 * {@link TrailGridReader}: Java puro, gira sul thread di IO, dove {@link DimensionStore#loadTile} legge subito. Un chunk
 * è caricato se ha uno stato diverso da {@link CellState#EMPTY}: {@code NEW}, {@code OLD}, {@code OLD_GEN}; un id
 * riservato vale {@code EMPTY}. Quello che la mod non ha registrato non esiste per il filtro.
 * <p>
 * Non thread-safe: si usa da un thread alla volta (il thread di IO, tile dopo tile).
 */
final class TrailLoadedReader {
	private final DimensionStore store;
	private final List<TileKey> tiles;
	private final TrailLoadedFilter.Chunks chunks = new TrailLoadedFilter.Chunks();
	private int read;

	/**
	 * @param store i dati dell'Overworld
	 * @param tiles i tile L0 da leggere ({@link TrailLoadedFilter#tiles})
	 */
	TrailLoadedReader(DimensionStore store, List<TileKey> tiles) {
		this.store = Objects.requireNonNull(store, "store");
		this.tiles = List.copyOf(tiles);
	}

	/** I tile da leggere. */
	int tiles() {
		return tiles.size();
	}

	/** I tile già letti. */
	int read() {
		return read;
	}

	boolean done() {
		return read >= tiles.size();
	}

	/** Legge il prossimo tile (sul thread di IO) e ne segna i chunk caricati. */
	void readNext() {
		TileKey key = tiles.get(read++);
		TileSnapshot t = store.loadTile(key).join();
		if (t.isEmpty() || !(t instanceof StateTile tile)) {
			return;
		}
		long[] bits = new long[TrailLoadedFilter.Chunks.TILE_WORDS];
		boolean any = false;
		for (int i = 0; i < Lod.TILE_SIZE * Lod.TILE_SIZE; i++) {
			if (tile.get(i) != CellState.EMPTY) {
				bits[i >>> 6] |= 1L << i;
				any = true;
			}
		}
		if (any) {
			chunks.put(key.x(), key.z(), bits);
		}
	}

	/** I chunk caricati letti finora (completi quando {@link #done()}). */
	TrailLoadedFilter.Chunks chunks() {
		return chunks;
	}
}
