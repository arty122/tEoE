package com.teoe.map.storage;

import com.teoe.map.core.TileKey;

/**
 * Copia immutabile del contenuto di un tile, ottenuta con {@link DimensionStore#loadTile}.
 * {@link StateTile} per L0, {@link MaskTile} per L≥1. Gli indici di cella sono quelli di {@code Lod.cellIndex}.
 */
public sealed interface TileSnapshot permits StateTile, MaskTile {
	TileKey key();

	/** true se nessuna cella del tile è valorizzata. */
	boolean isEmpty();
}
