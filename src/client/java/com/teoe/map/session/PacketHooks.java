package com.teoe.map.session;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.blocks.BlockMapping;
import com.teoe.map.classify.Classifiers;
import com.teoe.map.elytra.ElytraWorld;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;

/**
 * Punto d'ingresso dei mixin su {@code ClientPacketListener}: main thread, dopo
 * {@code PacketUtils.ensureRunningOnSameThread}, prima che il pacchetto venga applicato al level. Senza una sessione
 * aperta il classificatore ignora i pacchetti; i block update vanno comunque al pathfinder elytra ({@link ElytraWorld},
 * WP-32), che li usa solo se ha un contesto. Un'eccezione del classificatore viene loggata e non interrompe la gestione del
 * pacchetto.
 */
public final class PacketHooks {
	private PacketHooks() {
	}

	public static void onChunkData(ClientLevel level, ClientboundLevelChunkWithLightPacket packet) {
		MapSession session = MapSession.current().orElse(null);
		if (session == null || level == null) {
			return;
		}
		try {
			var ctx = session.contextFor(level);
			session.onChunkData(packet.getX(), packet.getZ());
			Classifiers.get().onChunkData(packet, ctx);
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Errore nella classificazione del chunk {}, {}", packet.getX(), packet.getZ(), e);
		}
	}

	public static void onBlockUpdate(ClientLevel level, ClientboundBlockUpdatePacket packet) {
		try {
			ElytraWorld.onBlockUpdate(level, packet); // pathfinder elytra (WP-32), anche senza sessione
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Errore nell'inoltro di un block update al pathfinder elytra", e);
		}
		MapSession session = MapSession.current().orElse(null);
		if (session == null || level == null) {
			return;
		}
		try {
			BlockMapping.onBlockUpdate(level, packet); // blocchi mappati (WP-127)
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Errore nell'inoltro di un block update ai blocchi mappati", e);
		}
		try {
			Classifiers.get().onBlockUpdate(packet, session.contextFor(level));
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Errore nella classificazione di un block update", e);
		}
	}

	public static void onSectionUpdate(ClientLevel level, ClientboundSectionBlocksUpdatePacket packet) {
		try {
			ElytraWorld.onSectionUpdate(level, packet); // pathfinder elytra (WP-32), anche senza sessione
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Errore nell'inoltro di un section update al pathfinder elytra", e);
		}
		MapSession session = MapSession.current().orElse(null);
		if (session == null || level == null) {
			return;
		}
		try {
			BlockMapping.onSectionUpdate(level, packet); // blocchi mappati (WP-127)
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Errore nell'inoltro di un section update ai blocchi mappati", e);
		}
		try {
			Classifiers.get().onSectionUpdate(packet, session.contextFor(level));
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Errore nella classificazione di un section update", e);
		}
	}
}
