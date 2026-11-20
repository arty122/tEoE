/*
 * Questo file fa parte di tEoE Map: mixin derivato da MixinClientPlayerEntity di Baritone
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

import com.teoe.map.elytra.ElytraPilot;
import com.teoe.map.elytra.look.RotationControl;

import net.minecraft.client.player.LocalPlayer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Pilota elytra (WP-33): dopo il tick dell'entità ({@code AbstractClientPlayer.tick()}, movimento compreso) e prima di
 * {@code sendPosition}, il giocatore prende la rotazione del bersaglio, così il server la riceve
 * ({@code PlayerUpdateEvent} PRE di Baritone). Senza bersaglio non fa nulla. Target verificato sul bytecode Mojmap
 * 1.21.11 ({@code invokespecial AbstractClientPlayer.tick()V} prima di {@code sendPosition()V}).
 * <p>
 * WP-41 ({@code PACKET}): a {@code HEAD} e a ogni uscita di {@code sendPosition} il pilota manda i
 * {@code START_FALL_FLYING} che aprono e chiudono l'elytra attorno al pacchetto di posizione
 * ({@code ElytraPilot.beforeSendPosition}/{@code afterSendPosition}). {@code sendPosition()V} (privato) manda tutti i
 * pacchetti di movimento del giocatore non su un veicolo ({@code PosRot}, {@code Pos}, {@code Rot},
 * {@code StatusOnly}); {@code tick} lo chiama una volta, dopo il tick dell'entità.
 */
@Mixin(LocalPlayer.class)
abstract class LocalPlayerMixin {
	@Inject(method = "tick", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/player/AbstractClientPlayer;tick()V", shift = At.Shift.AFTER))
	private void teoe_map$afterEntityTick(CallbackInfo ci) {
		RotationControl.onPlayerTickPre((LocalPlayer) (Object) this);
	}

	@Inject(method = "sendPosition", at = @At("HEAD"))
	private void teoe_map$beforeSendPosition(CallbackInfo ci) {
		ElytraPilot.get().beforeSendPosition((LocalPlayer) (Object) this);
	}

	@Inject(method = "sendPosition", at = @At("RETURN"))
	private void teoe_map$afterSendPosition(CallbackInfo ci) {
		ElytraPilot.get().afterSendPosition((LocalPlayer) (Object) this);
	}
}
