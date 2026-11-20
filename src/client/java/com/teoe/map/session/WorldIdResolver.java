package com.teoe.map.session;

import com.teoe.map.core.WorldId;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.storage.LevelResource;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Path;

/** Calcola il {@link WorldId} della connessione attuale (SPEC §6.1). */
public final class WorldIdResolver {
	private WorldIdResolver() {
	}

	/**
	 * Singleplayer (server integrato): {@code sp_<cartella del mondo>}. Multiplayer: {@code ServerData.ip}. Se manca
	 * {@code ServerData} si usa l'indirizzo remoto della connessione.
	 */
	public static WorldId resolve(Minecraft client, ClientPacketListener handler) {
		IntegratedServer integrated = client.getSingleplayerServer();
		if (integrated != null) {
			Path folder = integrated.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
			return WorldId.ofSingleplayer(folder != null ? folder.toString() : "world");
		}
		ServerData server = client.getCurrentServer();
		if (server == null) {
			server = handler.getServerData();
		}
		if (server != null && server.ip != null && !server.ip.isBlank()) {
			return WorldId.ofServer(server.ip);
		}
		SocketAddress remote = handler.getConnection().getRemoteAddress();
		if (remote instanceof InetSocketAddress inet) {
			String host = inet.getHostString();
			return WorldId.ofServer(host.contains(":") ? "[" + host + "]:" + inet.getPort() : host + ":" + inet.getPort());
		}
		return WorldId.ofServer(remote != null ? remote.toString() : "unknown");
	}
}
