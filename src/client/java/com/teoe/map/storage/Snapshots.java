package com.teoe.map.storage;

import com.teoe.map.core.TileKey;

final class Snapshots {
	private Snapshots() {
	}

	/** Snapshot di {@code data} (di cui prende possesso); {@code null} = tile vuoto. */
	static TileSnapshot of(TileKey key, byte[] data) {
		return key.level() == 0 ? new StateTile(key, data) : new MaskTile(key, data);
	}

	static boolean allZero(byte[] data) {
		for (byte b : data) {
			if (b != 0) {
				return false;
			}
		}
		return true;
	}
}
