package com.teoe.map.select;

import com.teoe.map.action.AreaContext;
import com.teoe.map.action.MapAction;

import net.minecraft.network.chat.Component;

/**
 * <i>Screenshot</i> (azione d'area, SPEC §10): esporta l'area selezionata in un PNG con 1 pixel per cella, generato
 * dai dati con i layer chunk della vista. Il lavoro lo fa {@link ScreenshotJob}; una seconda richiesta durante
 * un'esportazione viene rifiutata con un toast.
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

	@Override
	public void execute(AreaContext ctx) {
		ScreenshotJob.start(ctx);
	}
}
