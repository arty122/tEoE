package com.teoe.map.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.Lod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import org.lwjgl.system.MemoryUtil;

import java.util.HashMap;
import java.util.Map;

/**
 * Texture 256×256 RGBA della mappa registrate nel {@code TextureManager}, con campionamento nearest e senza ripetizione
 * ai bordi: quelle dei tile dei chunk ({@link TileTextureCache}) e, dal WP-128, quelle dei blocchi mappati. Solo render
 * thread.
 */
public final class PixelTextures {
	private final String prefix;
	private final Map<Identifier, TileDynamicTexture> textures = new HashMap<>();
	private int nextId;

	/** @param prefix il percorso delle texture ({@code teoe_map:<prefix>/<numero>}), diverso per ogni istanza */
	public PixelTextures(String prefix) {
		this.prefix = prefix;
	}

	/** Una texture nuova con i pixel ABGR dati (copiati). */
	public Identifier create(int[] abgr) {
		Identifier id = Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, prefix + "/" + nextId++);
		TileDynamicTexture texture = new TileDynamicTexture(id.toString());
		texture.write(abgr);
		Minecraft.getInstance().getTextureManager().register(id, texture);
		textures.put(id, texture);
		return id;
	}

	public void update(Identifier id, int[] abgr) {
		textures.get(id).write(abgr);
	}

	public void release(Identifier id) {
		textures.remove(id);
		Minecraft.getInstance().getTextureManager().release(id); // chiude la texture
	}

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
}
