package com.teoe.map.bridge;

import com.teoe.map.api.ChunkApi;
import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.ChunkClassifiedListener;
import com.teoe.map.api.ChunkGrid;
import com.teoe.map.api.ChunkReclassifiedListener;
import com.teoe.map.api.ChunkState;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.Subscription;
import com.teoe.map.core.CellState;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StateTile;
import com.teoe.map.storage.TileSnapshot;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * {@link ChunkApi} (WP-49): eventi da {@link ChunkEvents}, letture dallo storage della sessione. {@link #stateAt} usa
 * solo i dati in RAM ({@link DimensionStore#getIfLoaded}); {@link #query} legge i tile L0 sul thread di IO (dove
 * {@code loadTile} restituisce un future già completato) e completa sul main thread. Java puro.
 */
final class ChunkApiImpl implements ChunkApi {
	private static final ChunkState[] BY_CELL_ID = new ChunkState[16];

	static {
		for (int id = 0; id < BY_CELL_ID.length; id++) {
			BY_CELL_ID[id] = Conversions.toApi(CellState.fromIdOrEmpty(id));
		}
	}

	private final String modId;
	private final ApiRuntime runtime;

	ChunkApiImpl(String modId, ApiRuntime runtime) {
		this.modId = modId;
		this.runtime = runtime;
	}

	@Override
	public Subscription onClassified(ChunkClassifiedListener listener) {
		return ChunkEvents.onClassified(modId, listener);
	}

	@Override
	public Subscription onReclassified(ChunkReclassifiedListener listener) {
		return ChunkEvents.onReclassified(modId, listener);
	}

	@Override
	public Optional<ChunkState> stateAt(MapDimension dim, int cx, int cz) {
		Objects.requireNonNull(dim, "dim");
		MapStorage storage = runtime.host.storage();
		if (storage == null) {
			return Optional.empty();
		}
		try {
			CellState s = storage.dimension(Conversions.toInternal(dim)).getIfLoaded(cx, cz);
			return s == null ? Optional.empty() : Optional.of(Conversions.toApi(s));
		} catch (IllegalStateException e) { // storage chiuso nel frattempo
			return Optional.empty();
		}
	}

	@Override
	public CompletableFuture<ChunkGrid> query(MapDimension dim, ChunkArea area) {
		Objects.requireNonNull(dim, "dim");
		Objects.requireNonNull(area, "area");
		if (area.width() > MAX_QUERY_SIDE || area.height() > MAX_QUERY_SIDE) {
			throw new IllegalArgumentException("Area di " + area.width() + "×" + area.height() + " chunk: al massimo "
					+ MAX_QUERY_SIDE + "×" + MAX_QUERY_SIDE);
		}
		MapStorage storage = runtime.host.storage();
		IoExecutor io = runtime.host.io();
		if (storage == null || io == null) {
			return CompletableFuture.failedFuture(ApiRuntime.noSession());
		}
		DimensionStore store;
		try {
			store = storage.dimension(Conversions.toInternal(dim));
		} catch (IllegalStateException e) {
			return CompletableFuture.failedFuture(ApiRuntime.noSession());
		}
		CompletableFuture<ChunkGrid> out = new CompletableFuture<>();
		io.submit(() -> read(store, area)).whenCompleteAsync((grid, e) -> {
			if (e != null) {
				out.completeExceptionally(e);
			} else if (runtime.host.storage() != storage) {
				out.completeExceptionally(new IllegalStateException("Sessione finita prima del risultato"));
			} else {
				out.complete(grid);
			}
		}, runtime.host.mainThread());
		return out;
	}

	/** Thread di IO: gli stati di {@code area} dai tile L0 (immediati da qui). */
	static ChunkGrid read(DimensionStore store, ChunkArea area) {
		int w = area.width();
		byte[] states = new byte[Math.toIntExact(area.chunkCount())];
		int tx0 = Lod.tileCoord(0, area.minX());
		int tx1 = Lod.tileCoord(0, area.maxX());
		int tz0 = Lod.tileCoord(0, area.minZ());
		int tz1 = Lod.tileCoord(0, area.maxZ());
		for (int tz = tz0; tz <= tz1; tz++) {
			for (int tx = tx0; tx <= tx1; tx++) {
				TileSnapshot snap = store.loadTile(new TileKey(0, tx, tz)).join();
				if (!(snap instanceof StateTile tile) || tile.isEmpty()) {
					continue; // tutto UNKNOWN (ordinal 0)
				}
				int minX = Math.max(area.minX(), tx << Lod.TILE_SHIFT);
				int maxX = Math.min(area.maxX(), (tx << Lod.TILE_SHIFT) + Lod.TILE_SIZE - 1);
				int minZ = Math.max(area.minZ(), tz << Lod.TILE_SHIFT);
				int maxZ = Math.min(area.maxZ(), (tz << Lod.TILE_SHIFT) + Lod.TILE_SIZE - 1);
				for (int cz = minZ; cz <= maxZ; cz++) {
					int row = (cz - area.minZ()) * w;
					for (int cx = minX; cx <= maxX; cx++) {
						int id = tile.stateId(Lod.cellIndex(0, cx, cz));
						states[row + cx - area.minX()] = (byte) BY_CELL_ID[id & 0xF].ordinal();
					}
				}
			}
		}
		return new ChunkGrid(area, states);
	}
}
