package com.teoe.map.hide;

import com.teoe.map.action.AreaContext;
import com.teoe.map.action.MapAction;
import com.teoe.map.action.MapMessages;
import com.teoe.map.compat.Client;

import net.minecraft.network.chat.Component;

/**
 * <i>Nascondi l'area</i> (WP-108, azione d'area, rettangolo e poligono): apre {@link HideAreaScreen} per dare un nome
 * all'area; da lì l'area si crea già nascosta. La dimensione è quella dello spazio della vista
 * ({@code MapView.spaceDim()}: overlay → Overworld), la forma quella della selezione. Disponibile con una sessione e le
 * aree nascoste del mondo caricate.
 */
public final class HideAreaAction implements MapAction<AreaContext> {
	public static final String ID = "teoe_map:hide_area";

	@Override
	public String id() {
		return ID;
	}

	@Override
	public Component label(AreaContext ctx) {
		return Component.translatable("teoe_map.hide.action");
	}

	@Override
	public boolean isAvailable(AreaContext ctx) {
		HiddenAreaStore store = HiddenAreas.current();
		return store != null && store.isLoaded();
	}

	/** In fondo al menu dell'area, dopo screenshot e scansioni. */
	@Override
	public int order() {
		return 50;
	}

	@Override
	public boolean supportsShape() {
		return true;
	}

	@Override
	public void execute(AreaContext ctx) {
		if (!HiddenArea.withinLimits(ctx.shape())) {
			MapMessages.error(Component.translatable("teoe_map.hide.out_of_bounds"));
			return;
		}
		Client.setScreen(new HideAreaScreen(ctx.view().spaceDim(), ctx.shape()));
	}
}
