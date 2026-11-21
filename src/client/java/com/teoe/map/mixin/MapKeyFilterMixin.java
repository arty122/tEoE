package com.teoe.map.mixin;

import com.teoe.map.elytra.ElytraInput;
import com.teoe.map.view.MapInputHooks;
import com.teoe.map.view.MapKeyFilter;

import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.KeyboardInput;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Accovacciarsi e scattare non arrivano al giocatore con la mappa aperta (WP-78): dopo che {@code KeyboardInput.tick()}
 * ha letto la tastiera, {@code keyPresses} (campo pubblico di {@code ClientInput}) passa per {@link MapKeyFilter#apply}
 * con lo stato della mappa ({@link MapInputHooks#filtersMovementKeys()}). Accovacciarsi forzato dal pilota elytra
 * ({@code KeyboardInputMixin}, stesso punto) vince, in qualunque ordine Mixin applichi le due iniezioni. A mappa chiusa
 * non cambia nulla.
 */
@Mixin(KeyboardInput.class)
abstract class MapKeyFilterMixin {
	@Inject(method = "tick", at = @At("RETURN"))
	private void teoe_map$filterMapKeys(CallbackInfo ci) {
		ClientInput self = (ClientInput) (Object) this;
		self.keyPresses = MapKeyFilter.apply(self.keyPresses, MapInputHooks.filtersMovementKeys(),
				ElytraInput.isForced(ElytraInput.Key.SNEAK));
	}
}
