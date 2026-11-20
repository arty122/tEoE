/*
 * Questo file fa parte di tEoE Map: mixin derivato da MixinMinecraft di Baritone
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

import com.teoe.map.elytra.look.RotationControl;

import net.minecraft.client.Minecraft;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Pilota elytra (WP-33): dopo il tick di tutte le entità (fuochi d'artificio compresi, che spingono nella direzione in
 * cui guarda il giocatore) finisce l'uso del bersaglio del tick: con il free look torna la telecamera
 * ({@code PlayerUpdateEvent} POST di Baritone). Target verificato sul bytecode Mojmap 1.21.11
 * ({@code ClientLevel.tickEntities()V}, una chiamata in {@code tick}).
 */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	@Inject(method = "tick", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/multiplayer/ClientLevel;tickEntities()V", shift = At.Shift.AFTER))
	private void teoe_map$afterTickEntities(CallbackInfo ci) {
		RotationControl.onEntitiesTicked();
	}
}
