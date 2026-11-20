package com.teoe.map.mixin;

import com.teoe.map.nav.Navigation;
import com.teoe.map.view.MapInputHooks;

import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mouse verso la mappa aperta (WP-05, SPEC §7.4). Con la mappa aperta e nessuna {@code Screen}: i click premuti e la
 * rotellina vanno alla mappa e si annullano per il gioco (niente attacco o uso, niente cambio di slot, e
 * {@code onButton} non riaggancia il mouse); la visuale non ruota.
 * <p>
 * Navigazione (WP-15, SPEC §15.2): dopo ogni {@code turnPlayer} lo yaw torna sul goal se il lock della modalità LOOK
 * è attivo (il pitch resta del mouse).
 */
@Mixin(MouseHandler.class)
abstract class MouseHandlerMixin {
	@Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
	private void teoe_map$onButton(long window, MouseButtonInfo info, int action, CallbackInfo ci) {
		if (MapInputHooks.onMouseButton(window, info.button(), action, info.modifiers())) {
			ci.cancel();
		}
	}

	@Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
	private void teoe_map$onScroll(long window, double xOffset, double yOffset, CallbackInfo ci) {
		if (MapInputHooks.onScroll(window, yOffset)) {
			ci.cancel();
		}
	}

	@Inject(method = "turnPlayer", at = @At("HEAD"), cancellable = true)
	private void teoe_map$turnPlayer(double movementTime, CallbackInfo ci) {
		if (MapInputHooks.blockTurnPlayer()) {
			ci.cancel();
		}
	}

	@Inject(method = "turnPlayer", at = @At("TAIL"))
	private void teoe_map$afterTurnPlayer(double movementTime, CallbackInfo ci) {
		Navigation.afterTurnPlayer();
	}
}
