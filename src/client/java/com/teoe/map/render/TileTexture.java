package com.teoe.map.render;

import com.teoe.map.core.TileKey;

import net.minecraft.resources.Identifier;

/**
 * Texture 256×256 di un tile (1 pixel = 1 cella), registrata nel {@code TextureManager} con {@code id}. Valida solo
 * nel frame in cui {@link TileTextureCache} la restituisce: va richiesta di nuovo a ogni frame.
 * <p>
 * {@link #EMPTY} è condivisa da tutti i tile senza dati: non ha né chiave né texture e non si disegna.
 * In 1.21.11 (Mojmap) {@code ResourceLocation} si chiama {@link Identifier}.
 */
public record TileTexture(TileKey key, Identifier id) {
	public static final TileTexture EMPTY = new TileTexture(null, null);

	public boolean isEmpty() {
		return id == null;
	}
}
