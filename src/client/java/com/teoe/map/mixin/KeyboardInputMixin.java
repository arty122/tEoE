/*
 * Questo file fa parte di tEoE Map: mixin derivato da InputOverrideHandler e PlayerMovementInput di Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.teoe.map.mixin;

import com.teoe.map.elytra.ElytraInput;

import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.KeyboardInput;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tasti forzati dal pilota elytra (WP-33): dopo che {@code KeyboardInput.tick()} ha letto la tastiera,
 * {@code keyPresses} (campo pubblico di {@code ClientInput}) passa per {@link ElytraInput#apply}. Baritone invece
 * sostituisce {@code player.input} con un suo {@code PlayerMovementInput}; l'effetto sui tasti è lo stesso. Senza tasti
 * forzati non cambia nulla.
 */
@Mixin(KeyboardInput.class)
abstract class KeyboardInputMixin {
	@Inject(method = "tick", at = @At("RETURN"))
	private void teoe_map$forcedKeys(CallbackInfo ci) {
		ClientInput self = (ClientInput) (Object) this;
		self.keyPresses = ElytraInput.apply(self.keyPresses);
	}
}
