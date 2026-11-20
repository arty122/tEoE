package com.teoe.map.storage;

import com.teoe.map.core.CellState;
import com.teoe.map.core.TileKey;
import com.teoe.map.lod.LodPyramid;

/** Snapshot di un tile L0: uno stato (4 bit) per cella. */
public final class StateTile implements TileSnapshot {
	private static final byte[] NONE = new byte[LodPyramid.STATE_BYTES];

	private final TileKey key;
	private final byte[] states;
	private final boolean empty;

	StateTile(TileKey key, byte[] states) {
		if (key.level() != 0) {
			throw new IllegalArgumentException("StateTile solo per il livello 0: " + key);
		}
		this.key = key;
		this.states = states == null ? NONE : states;
		this.empty = states == null || Snapshots.allZero(states);
	}

	@Override
	public TileKey key() {
		return key;
	}

	@Override
	public boolean isEmpty() {
		return empty;
	}

	/** Stato della cella; un id riservato (versione successiva) vale {@link CellState#EMPTY}. */
	public CellState get(int cellIndex) {
		return CellState.fromIdOrEmpty(stateId(cellIndex));
	}

	/** Id dello stato, senza passare dall'enum. */
	public int stateId(int cellIndex) {
		return LodPyramid.stateId(states, cellIndex);
	}
}
