package com.teoe.map.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.storage.DimensionStore;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Texture GPU dei tile per il renderer (SPEC §7.2): {@link TileCache} con texture {@link DynamicTexture} 256×256
 * RGBA registrate nel {@code TextureManager}. La conversione in pixel gira sul thread daemon {@value #THREAD_NAME}.
 * <p>
 * <b>Thread:</b> tutti i metodi vanno chiamati dal render thread. Le texture espulse vengono rilasciate solo dentro
 * {@link #tickUploads}, {@link #clear} e {@link #close}: chiamando {@code tickUploads} all'inizio del frame, le texture
 * restituite durante il frame restano valide fino alla fine del frame.
 */
public final class TileTextureCache implements AutoCloseable {
	public static final String THREAD_NAME = "teoe-map-tiles";
	private static final int MAX_LOGGED_ERRORS = 10;

	private final ExecutorService converter;
	private final TileCache<TileTexture> core;

	public TileTextureCache() {
		this(TileCacheOptions.DEFAULT);
	}

	public TileTextureCache(TileCacheOptions options) {
		converter = Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, THREAD_NAME);
			t.setDaemon(true);
			return t;
		});
		core = new TileCache<>(options, ColorPalette.defaults(), converter, new GpuBackend(), TileTexture.EMPTY);
	}

	/**
	 * Non blocca mai. Ritorna la texture se pronta, altrimenti programma il caricamento e ritorna {@code null}.
	 * Per i tile senza dati ritorna {@link TileTexture#EMPTY}, senza IO.
	 */
	public @Nullable TileTexture get(DimensionStore store, TileKey key) {
		return core.get(store, key);
	}

	/**
	 * Fallback: il più vicino antenato già pronto (per evitare buchi). La texture restituita può essere di un livello
	 * superiore: si disegna con {@link TileBlit#drawAs}.
	 */
	public @Nullable TileTexture getBestAvailable(DimensionStore store, TileKey key) {
		return core.getBestAvailable(store, key);
	}

	/** Invalida tutte le texture (restano visibili finché non sono ricaricate), non i dati. */
	public void setPalette(ColorPalette p) {
		core.setPalette(p);
	}

	public ColorPalette palette() {
		return core.palette();
	}

	/** Cambia budget e upload per frame; si applica al prossimo {@link #tickUploads} (vedi {@link TileCache#setOptions}). */
	public void setOptions(TileCacheOptions options) {
		core.setOptions(options);
	}

	/** Le opzioni attuali (quelle chieste con {@link #setOptions}, anche se non ancora applicate). */
	public TileCacheOptions options() {
		return core.options();
	}

	/** Render thread, una volta per frame prima di disegnare: al massimo N upload. */
	public void tickUploads() {
		core.tickUploads();
	}

	public CacheStats stats() {
		return core.stats();
	}

	/** Vedi {@link TileCache#hits()} (WP12). */
	public long hits() {
		return core.hits();
	}

	/** Vedi {@link TileCache#misses()} (WP12). */
	public long misses() {
		return core.misses();
	}

	/** Vedi {@link TileCache#dataHits()} (WP12). */
	public long dataHits() {
		return core.dataHits();
	}

	/** Rilascia tutte le texture e svuota le cache (es. alla disconnessione). */
	public void clear() {
		core.clear();
	}

	@Override
	public void close() {
		core.close();
		converter.shutdownNow();
	}

	/** {@link DynamicTexture} con campionamento nearest e senza ripetizione ai bordi. */
	private static final class TileDynamicTexture extends DynamicTexture {
		TileDynamicTexture(String label) {
			super(() -> label, Lod.TILE_SIZE, Lod.TILE_SIZE, false);
			sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
		}

		void write(int[] abgr) {
			NativeImage pixels = getPixels();
			MemoryUtil.memIntBuffer(pixels.getPointer(), TilePixels.COUNT).put(0, abgr);
			upload();
		}
	}

	private static final class GpuBackend implements TileCache.Backend<TileTexture> {
		private final Map<Identifier, TileDynamicTexture> textures = new HashMap<>();
		private int nextId;
		private int loggedErrors;

		@Override
		public TileTexture create(TileKey key, int[] abgr) {
			Identifier id = Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "tile/" + nextId++);
			TileDynamicTexture texture = new TileDynamicTexture(id.toString());
			texture.write(abgr);
			Minecraft.getInstance().getTextureManager().register(id, texture);
			textures.put(id, texture);
			return new TileTexture(key, id);
		}

		@Override
		public void update(TileTexture handle, int[] abgr) {
			textures.get(handle.id()).write(abgr);
		}

		@Override
		public void release(TileTexture handle) {
			textures.remove(handle.id());
			Minecraft.getInstance().getTextureManager().release(handle.id()); // chiude la texture
		}

		@Override
		public void loadFailed(TileKey key, Throwable error) {
			if (loggedErrors < MAX_LOGGED_ERRORS) {
				loggedErrors++;
				TeoeMapClient.LOGGER.warn("Lettura del tile {} fallita", key, error);
			}
		}
	}
}
