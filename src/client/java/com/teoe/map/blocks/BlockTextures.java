package com.teoe.map.blocks;

import com.teoe.map.core.DimKey;
import com.teoe.map.core.TileKey;
import com.teoe.map.hide.HiddenAreas;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.render.PixelTextures;
import com.teoe.map.render.TileTexture;
import com.teoe.map.session.MapSession;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.TileSnapshot;

import net.minecraft.world.level.material.MapColor;

import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Le texture dei blocchi mappati in gioco (WP-128): la {@link BlockTileCache} con le texture di Minecraft, collegata agli
 * store della sessione. Una sola, condivisa da mappa e minimappa (che non si disegnano mai nello stesso frame). Solo
 * render thread.
 */
public final class BlockTextures {
	private static final String THREAD_NAME = "teoe-map-blocks";
	/** Texture tenute, 256 KB di VRAM l'una, più quelle a schermo quando sono di più (4K tutto mappato, da lontano). */
	private static final int BUDGET = 192;

	private static @Nullable BlockTileCache<TileTexture> cache;
	private static final Map<DimKey, StoreSource> SOURCES = new HashMap<>();

	private BlockTextures() {
	}

	/** Prepara il frame per {@code dim} e dà la cache: prima di ogni disegno del layer. */
	static BlockTileCache<TileTexture> frame(MapSession session, DimKey dim, ColorPalette palette) {
		BlockTileCache<TileTexture> c = cache;
		if (c == null) {
			c = create();
			cache = c;
		}
		BlockStore blocks = session.blocks(dim);
		DimensionStore states = session.storage().dimension(dim);
		StoreSource old = SOURCES.get(dim);
		if (old == null || old.blocks != blocks || old.states != states) {
			StoreSource source = new StoreSource(blocks, states);
			SOURCES.put(dim, source);
			c.setSource(dim, source);
			BlockTileCache<TileTexture> target = c;
			// Gli store vivono quanto la sessione (gli stati fino a un wipe): i listener non si tolgono.
			if (old == null || old.blocks != blocks) {
				blocks.addListener(key -> target.blocksChanged(dim, key));
			}
			if (old == null || old.states != states) {
				states.addListener(key -> target.statesChanged(dim, key));
			}
		}
		c.tick(palette, HiddenAreas.mask(), System.nanoTime() / 1_000_000L);
		return c;
	}

	/** Rilascia le texture (disconnessione). */
	public static void clear() {
		SOURCES.clear();
		if (cache != null) {
			cache.clear();
		}
	}

	private static BlockTileCache<TileTexture> create() {
		ExecutorService converter = Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, THREAD_NAME);
			t.setDaemon(true);
			return t;
		});
		PixelTextures textures = new PixelTextures("blocks");
		return new BlockTileCache<>(new BlockTileCache.Backend<>() {
			@Override
			public TileTexture create(int[] abgr) {
				return new TileTexture(null, textures.create(abgr));
			}

			@Override
			public void update(TileTexture handle, int[] abgr) {
				textures.update(handle.id(), abgr);
			}

			@Override
			public void release(TileTexture handle) {
				textures.release(handle.id());
			}
		}, converter, mapColors(), BUDGET);
	}

	/** I colori ARGB dei 256 valori di un pixel di {@link BlockTile}. */
	public static int[] mapColors() {
		int[] argb = new int[256];
		for (int i = 0; i < argb.length; i++) {
			argb[i] = MapColor.getColorFromPackedId(i);
		}
		return argb;
	}

	private record StoreSource(BlockStore blocks, DimensionStore states) implements BlockTileCache.Source {
		@Override
		public boolean hasTile(BlockTile.Key key) {
			return blocks.hasTile(key);
		}

		@Override
		public CompletableFuture<BlockTile> blocks(BlockTile.Key key) {
			return blocks.loadTile(key);
		}

		@Override
		public CompletableFuture<TileSnapshot> states(TileKey key) {
			return states.loadTile(key);
		}
	}
}
