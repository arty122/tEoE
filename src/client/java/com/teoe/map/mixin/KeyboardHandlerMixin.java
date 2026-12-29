package com.teoe.map.mixin;

import com.teoe.map.view.MapInputHooks;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@code ESC} con la mappa aperta: annulla un gesto o una modalità, o chiude la mappa, invece di aprire il menu di pausa
 * (WP-05, SPEC §7.4); {@code Canc} nel Goal Manager (WP-144).
 */
@Mixin(KeyboardHandler.class)
abstract class KeyboardHandlerMixin {
	@Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
	private void teoe_map$keyPress(long window, int action, KeyEvent event, CallbackInfo ci) {
		if (MapInputHooks.onKeyPress(window, action, event.key())) {
			ci.cancel();
		}
	}
}
