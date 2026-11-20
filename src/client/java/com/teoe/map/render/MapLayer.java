package com.teoe.map.render;

import com.teoe.map.compat.GuiCanvas;

/**
 * Uno strato della mappa (SPEC §3, §7.3): chunk di una dimensione, griglia, giocatore, checkpoint, selezione… Una
 * {@link com.teoe.map.view.MapView} disegna i suoi layer in ordine, dal basso verso l'alto, a ogni frame in cui la
 * mappa è aperta. Si chiama dal render thread.
 */
public interface MapLayer {
	/** Identificativo stabile, es. {@code "teoe_map:grid"}. */
	String id();

	void render(GuiCanvas g, LayerRenderContext ctx);

	default boolean isEnabled() {
		return true;
	}
}
