package com.teoe.map.mixin;

import com.teoe.map.elytra.ElytraPilot;
import com.teoe.map.session.PacketHooks;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Pacchetti dei chunk verso il classificatore (WP-03) e il setback del server verso il pilota elytra (WP-33). Ogni
 * iniezione sta subito dopo {@code PacketUtils.ensureRunningOnSameThread}: il primo passaggio (sul thread di rete)
 * lancia un'eccezione per rimandare il pacchetto al main thread, quindi il codice qui gira solo sul main thread e una
 * volta sola, prima che il pacchetto venga applicato al level (per il chunk data: prima di {@code updateLevelChunk}).
 */
@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerMixin {
	private static final String ENSURE_SAME_THREAD = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread"
			+ "(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V";

	@Inject(method = "handleLevelChunkWithLight", at = @At(value = "INVOKE", target = ENSURE_SAME_THREAD, shift = At.Shift.AFTER))
	private void teoe_map$onChunkData(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
		PacketHooks.onChunkData(((ClientPacketListener) (Object) this).getLevel(), packet);
	}

	@Inject(method = "handleBlockUpdate", at = @At(value = "INVOKE", target = ENSURE_SAME_THREAD, shift = At.Shift.AFTER))
	private void teoe_map$onBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
		PacketHooks.onBlockUpdate(((ClientPacketListener) (Object) this).getLevel(), packet);
	}

	@Inject(method = "handleChunkBlocksUpdate", at = @At(value = "INVOKE", target = ENSURE_SAME_THREAD, shift = At.Shift.AFTER))
	private void teoe_map$onSectionUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
		PacketHooks.onSectionUpdate(((ClientPacketListener) (Object) this).getLevel(), packet);
	}

	/** WP-33: il server ha rimesso a posto il giocatore (setback): il pilota elytra non usa fuochi per un po'. */
	@Inject(method = "handleMovePlayer", at = @At(value = "INVOKE", target = ENSURE_SAME_THREAD, shift = At.Shift.AFTER))
	private void teoe_map$onMovePlayer(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
		ElytraPilot.get().onSetback();
	}
}
