package com.teoe.map.storage;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.TileKey;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Predicate;

/** Per i test di altri package: snapshot costruiti a mano e uno store finto in sola lettura. */
public final class TestSnapshots {
	private TestSnapshots() {
	}

	/** Snapshot di {@code data} (L0: nibble di stato; L≥1: bitmask); {@code null} = vuoto. */
	public static TileSnapshot of(TileKey key, byte[] data) {
		return Snapshots.of(key, data);
	}

	/**
	 * Uno store in sola lettura: {@code hasTile} vero per ogni tile, {@code loadTile} restituisce il risultato di
	 * {@code tiles} (una copia nuova a ogni chiamata, come lo store vero). Le scritture lanciano.
	 */
	public static DimensionStore readOnlyStore(DimKey dim, Function<TileKey, byte[]> tiles) {
		return readOnlyStore(dim, tiles, key -> true);
	}

	/** Come {@link #readOnlyStore(DimKey, Function)}, con {@code hasTile} dato da {@code present} (WP-19). */
	public static DimensionStore readOnlyStore(DimKey dim, Function<TileKey, byte[]> tiles, Predicate<TileKey> present) {
		return new DimensionStore() {
			@Override
			public DimKey dim() {
				return dim;
			}

			@Override
			public boolean reportInitial(int cx, int cz, CellState s) {
				throw new UnsupportedOperationException();
			}

			@Override
			public boolean reportLateNew(int cx, int cz) {
				throw new UnsupportedOperationException();
			}

			@Override
			public boolean reportRecentOld(int cx, int cz) {
				throw new UnsupportedOperationException();
			}

			@Override
			public void onChunkUnload(int cx, int cz) {
			}

			@Override
			public CellState get(int cx, int cz) {
				return CellState.EMPTY;
			}

			@Override
			public CompletableFuture<TileSnapshot> loadTile(TileKey key) {
				byte[] data = tiles.apply(key);
				return CompletableFuture.completedFuture(Snapshots.of(key, data == null ? null : data.clone()));
			}

			@Override
			public boolean hasTile(TileKey key) {
				return present.test(key);
			}

			@Override
			public void addListener(TileChangeListener l) {
			}

			@Override
			public CompletableFuture<Void> flush() {
				return CompletableFuture.completedFuture(null);
			}

			@Override
			public CompletableFuture<Void> rebuildPyramid() {
				return CompletableFuture.completedFuture(null);
			}

			@Override
			public CompletableFuture<Void> closeAsync() {
				return CompletableFuture.completedFuture(null);
			}
		};
	}
}
