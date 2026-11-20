package com.teoe.map.session;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.Chunks;
import com.teoe.map.compat.LevelEvents;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.follow.TrailLogs;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.level.ChunkPos;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Ciclo di vita delle {@link MapSession} (SPEC §5.4, §6): registra gli eventi di Fabric API e possiede gli executor
 * condivisi da tutto il client (il thread di IO e il worker del classificatore).
 */
public final class SessionManager {
	public static final String WORKER_THREAD_NAME = "teoe-map-classify";
	private static final long CLOSE_TIMEOUT_SEC = 30;
	/** Intervallo del flush periodico dei tile in RAM, in secondi (fino al WP-45 opzione della config). */
	public static final int FLUSH_INTERVAL_SEC = 30;

	private static IoExecutor io;
	private static ExecutorService worker;

	private SessionManager() {
	}

	/** Chiamato una volta da {@code onInitializeClient}. */
	public static void init() {
		io = new IoExecutor();
		worker = Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, WORKER_THREAD_NAME);
			t.setDaemon(true);
			return t;
		});

		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> onJoin(client, handler));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> onDisconnect());
		LevelEvents.registerAfterLevelChange((client, level) ->
				MapSession.current().ifPresent(s -> s.syncLevel(level)));
		ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
			MapSession session = MapSession.current().orElse(null);
			if (session != null) {
				ChunkPos pos = chunk.getPos();
				session.onChunkUnload(level, Chunks.x(pos), Chunks.z(pos));
			}
		});
		// Flush periodico ogni FLUSH_INTERVAL_SEC secondi.
		ClientTickEvents.END_CLIENT_TICK.register(client -> MapSession.current().ifPresent(s ->
				s.tickFlush(TimeUnit.SECONDS.toNanos(FLUSH_INTERVAL_SEC))));
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> onStopping());
	}

	public static IoExecutor io() {
		return io;
	}

	private static void onJoin(Minecraft client, ClientPacketListener handler) {
		WorldId worldId;
		try {
			worldId = WorldIdResolver.resolve(client, handler);
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Impossibile determinare il WorldId: la mappa resta inattiva", e);
			return;
		}
		MapSession old = MapSession.current().orElse(null);
		if (old != null) {
			if (old.worldId().equals(worldId)) {
				// Secondo pacchetto di login sulla stessa connessione (es. proxy): la sessione continua.
				old.syncLevel(handler.getLevel());
				return;
			}
			closeQuietly(old);
		}
		Path root = client.gameDirectory.toPath().resolve(TeoeMapClient.MOD_ID).resolve(worldId.folderName());
		TrailLogs trailLogs = new TrailLogs(root, io, TeoeMapConfig.get().navFollowLogSize, client::execute);
		MapSession session = new MapSession(worldId, new MapStorage(root, io), worker, trailLogs);
		session.syncLevel(handler.getLevel());
		MapSession.setCurrent(session);
		session.startTrailLogs();
		TeoeMapClient.LOGGER.info("Sessione aperta: {} ({})", worldId.id(), root);
	}

	private static void onDisconnect() {
		MapSession.current().ifPresent(SessionManager::closeQuietly);
	}

	/** Flush finale senza attendere (SPEC §5.4). */
	private static void closeQuietly(MapSession session) {
		TeoeMapClient.LOGGER.info("Sessione chiusa: {}", session.worldId().id());
		session.close().exceptionally(t -> {
			TeoeMapClient.LOGGER.error("Flush finale fallito per {}", session.worldId().id(), t);
			return null;
		});
	}

	/** Alla chiusura del client si attende il flush: il thread di IO è daemon e le ultime scritture andrebbero perse. */
	private static void onStopping() {
		MapSession session = MapSession.current().orElse(null);
		if (session != null) {
			TeoeMapClient.LOGGER.info("Chiusura del client: flush di {}", session.worldId().id());
			try {
				session.close().get(CLOSE_TIMEOUT_SEC, TimeUnit.SECONDS);
			} catch (TimeoutException e) {
				TeoeMapClient.LOGGER.error("Flush finale non terminato entro {} s", CLOSE_TIMEOUT_SEC);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (Exception e) {
				TeoeMapClient.LOGGER.error("Flush finale fallito", e);
			}
		}
		worker.shutdownNow();
		io.close();
	}
}
