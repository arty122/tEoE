package com.teoe.map.storage;

import com.teoe.map.core.CellState;
import com.teoe.map.core.TileKey;
import com.teoe.map.lod.LodPyramid;

import java.util.List;

/** Snapshot di un tile L≥1: un bitmask di presenza (1 byte) per cella. */
public final class MaskTile implements TileSnapshot {
	private static final byte[] NONE = new byte[LodPyramid.MASK_BYTES];

	private final TileKey key;
	private final byte[] masks;
	private final boolean empty;

	MaskTile(TileKey key, byte[] masks) {
		if (key.level() == 0) {
			throw new IllegalArgumentException("MaskTile solo per i livelli ≥ 1: " + key);
		}
		this.key = key;
		this.masks = masks == null ? NONE : masks;
		this.empty = masks == null || Snapshots.allZero(masks);
	}

	@Override
	public TileKey key() {
		return key;
	}

	@Override
	public boolean isEmpty() {
		return empty;
	}

	public byte mask(int cellIndex) {
		return masks[cellIndex];
	}

	/** Stato da mostrare secondo la priorità: vedi {@link CellState#pick}. */
	public CellState pick(int cellIndex, List<CellState> priority) {
		return CellState.pick(masks[cellIndex], priority);
	}
}
