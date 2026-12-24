package com.teoe.map.blocks;

import com.teoe.map.core.ChunkShape;
import com.teoe.map.hide.HiddenMask;

import java.util.concurrent.CompletableFuture;

/** Le letture di un {@link BlockStore} che servono agli screenshot (WP-129); un'interfaccia per provarli senza file. */
public interface BlockTiles {
	/** {@code true} se il tile ha almeno un pixel catturato; senza IO. */
	boolean hasTile(BlockTile.Key key);

	/** Una fotografia del tile; dal thread di IO è già completa. */
	CompletableFuture<BlockTile> loadTile(BlockTile.Key key);

	/** {@code true} se almeno un chunk catturato è dentro {@code shape} e non è nascosto da {@code hidden}. */
	CompletableFuture<Boolean> anyCaptured(ChunkShape shape, HiddenMask hidden);
}
