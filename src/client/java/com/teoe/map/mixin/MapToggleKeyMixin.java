package com.teoe.map.mixin;

import com.teoe.map.view.MapInputHooks;
import com.teoe.map.view.MapKeyFilter;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.ToggleKeyMapping;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Accovacciarsi e scattare <i>a interruttore</i> con la mappa aperta (WP-78): la pressione del tasto non inverte lo
 * stato ({@link MapKeyFilter#ignoresTogglePress}), così lo {@code Shift} della selezione non lascia il giocatore
 * accovacciato alla chiusura della mappa. Solo per {@code keyShift} e {@code keySprint} con la loro opzione
 * <i>interruttore</i>; gli altri tasti e la modalità <i>tieni premuto</i> non cambiano.
 */
@Mixin(ToggleKeyMapping.class)
abstract class MapToggleKeyMixin {
	@Inject(method = "setDown", at = @At("HEAD"), cancellable = true)
	private void teoe_map$keepToggleWithMap(boolean down, CallbackInfo ci) {
		if (MapInputHooks.ignoresTogglePress((KeyMapping) (Object) this, down)) {
			ci.cancel();
		}
	}
}
