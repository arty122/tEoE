package com.teoe.map.select;

import com.teoe.map.action.AreaContext;
import com.teoe.map.action.MapAction;

import net.minecraft.network.chat.Component;

/**
 * <i>Screenshot</i> (azione d'area, SPEC §10): esporta l'area selezionata in un PNG generato dai dati con i layer
 * chunk della vista, 1 pixel per cella o, con chunk mappati nell'area, 1 pixel per blocco (WP-129). Il lavoro lo fa {@link ScreenshotJob}; una seconda richiesta durante
 * un'esportazione viene rifiutata con un errore in chat. Con un poligono (WP-84) l'immagine è quella del rettangolo che
 * lo contiene, con le celle fuori trasparenti.
 */
public final class ScreenshotAction implements MapAction<AreaContext> {
	public static final String ID = "teoe_map:screenshot";

	@Override
	public String id() {
		return ID;
	}

	@Override
	public Component label(AreaContext ctx) {
		return Component.translatable("teoe_map.action.screenshot");
	}

	/** WP-84: con un poligono le celle fuori sono trasparenti. */
	@Override
	public boolean supportsShape() {
		return true;
	}

	@Override
	public void execute(AreaContext ctx) {
		ScreenshotJob.start(ctx);
	}
}
