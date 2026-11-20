/*
 * Questo file fa parte di tEoE Map: mixin derivato da MixinNetworkManager di Baritone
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

import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.protocol.Packet;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Pacchetti inviati al server (WP-33): {@link RotationControl} ricorda la rotazione dell'ultimo pacchetto di movimento
 * (l'{@code onSendPacket} di {@code LookBehavior}). Baritone aggancia {@code Connection.sendPacket} e filtra la
 * connessione e il verso; qui si aggancia {@code ClientCommonPacketListenerImpl.send(Packet)}, da cui passano i
 * pacchetti di gioco del client (anche {@code LocalPlayer.sendPosition}; {@code ClientPacketListener} non lo ridefinisce,
 * verificato sul bytecode Mojmap 1.21.11), senza filtri.
 */
@Mixin(ClientCommonPacketListenerImpl.class)
abstract class ClientCommonPacketListenerImplMixin {
	@Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"))
	private void teoe_map$onSend(Packet<?> packet, CallbackInfo ci) {
		RotationControl.onPacketSent(packet);
	}
}
