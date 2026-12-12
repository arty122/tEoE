package com.teoe.map.action;

import com.teoe.map.checkpoint.CheckpointActions;
import com.teoe.map.hide.HideAreaAction;
import com.teoe.map.pin.PinActions;
import com.teoe.map.select.ScreenshotAction;

/**
 * Le azioni di tEoE Map del package {@code action} (<i>Copia coordinate</i>, le azioni dei checkpoint, quelle dei pin
 * (WP-79), lo <i>Screenshot</i> di un'area e <i>Nascondi l'area</i>, WP-108), registrate da {@link MapActions#init()}. Fino al WP-48 erano un plugin dell'API
 * pubblica; dal WP-49 le azioni del menu sono interne. Quelle della navigazione le registra {@code nav.NavActions}.
 */
public final class DefaultActions {
	private DefaultActions() {
	}

	public static void register(ActionRegistry registry) {
		registry.registerPoint(new CopyCoordsAction());
		CheckpointActions.all().forEach(registry::registerPoint);
		PinActions.all().forEach(registry::registerPoint);
		registry.registerArea(new ScreenshotAction());
		registry.registerArea(new HideAreaAction());
	}
}
