package com.teoe.map.session;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapMessages;
import com.teoe.map.compat.Chunks;
import com.teoe.map.compat.LevelEvents;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.DimKey;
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
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/**
 * Ciclo di vita delle {@link MapSession} (SPEC §5.4, §6): registra gli eventi di Fabric API e possiede gli executor
 * condivisi da tutto il client (il thread di IO e il worker del classificatore).
 * <p>
 * <b>Lock della cartella</b> (WP-119, {@link FolderLock}): al JOIN, prima di aprire la sessione, si prende il lock di
 * {@code .minecraft/teoe_map/session.lock} e lo si tiene fino alla chiusura del client. Se un altro client sulla stessa
 * {@code .minecraft} lo tiene, la sessione non si apre (la mod non scrive nulla nella cartella) e un messaggio in chat
 * lo dice; si riprova a ogni JOIN. Con un errore di IO (file system di sola lettura o senza lock) si continua senza
 * lock, con un warning.
 * <p>
 * <b>Condivisione tra istanze</b> (WP-117, {@link LinkBinding}): al JOIN di un server, dopo l'apertura della sessione,
 * si entra nella stanza del mondo (in singleplayer no); al DISCONNECT (e al cambio di mondo) si esce prima di chiudere
 * lo storage; dagli altri si accettano solo le dimensioni che il server dichiara al login (WP-136); a
 * {@code CLIENT_STOPPING} si chiudono peer e hub prima del flush finale.
 */
public final class SessionManager {
	public static final String WORKER_THREAD_NAME = "teoe-map-classify";
	private static final long CLOSE_TIMEOUT_SEC = 30;
	/** Intervallo del flush periodico dei tile in RAM, in secondi (fino al WP-45 opzione della config). */
	public static final int FLUSH_INTERVAL_SEC = 30;

	private static IoExecutor io;
	private static ExecutorService worker;
	/** Lock della cartella {@code teoe_map/} (WP-119): creato e preso al primo JOIN. Main thread. */
	private static FolderLock folderLock;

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

	/**
	 * {@code true} se all'ultimo JOIN la cartella {@code teoe_map/} era occupata da un altro client (WP-119): non c'è
	 * sessione per questo motivo. Main thread.
	 */
	public static boolean folderBusy() {
		return folderLock != null && folderLock.busy();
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
				old.setServerDimensions(serverDimensions(handler)); // WP-136: possono essere altre
				old.syncLevel(handler.getLevel());
				return;
			}
			LinkBinding.leaveWorld(old); // WP-117: LEAVE prima della chiusura dello storage
			closeQuietly(old);
		}
		if (!lockFolder(client)) {
			return;
		}
		Path root = client.gameDirectory.toPath().resolve(TeoeMapClient.MOD_ID).resolve(worldId.folderName());
		TrailLogs trailLogs = new TrailLogs(root, io, TeoeMapConfig.get().navFollowLogSize, client::execute);
		MapSession session = new MapSession(worldId, new MapStorage(root, io), worker, trailLogs);
		session.setServerDimensions(serverDimensions(handler)); // WP-136: prima della stanza
		session.syncLevel(handler.getLevel());
		MapSession.setCurrent(session);
		session.startTrailLogs();
		TeoeMapClient.LOGGER.info("Sessione aperta: {} ({})", worldId.id(), root);
		LinkBinding.enterWorld(session, client.hasSingleplayerServer()); // WP-117: stanza solo in multiplayer
	}

	/** Le dimensioni dichiarate dal server nel pacchetto di login (WP-136). */
	private static Set<DimKey> serverDimensions(ClientPacketListener handler) {
		return handler.levels().stream().map(MapSession::dimOf).collect(Collectors.toUnmodifiableSet());
	}

	/**
	 * Prende il lock della cartella se non è già preso (WP-119). Operazione breve sul main thread (apertura di un file e
	 * {@code tryLock} senza attesa).
	 *
	 * @return {@code false} se la cartella è occupata da un altro client: la sessione non si apre
	 */
	private static boolean lockFolder(Minecraft client) {
		if (folderLock == null) {
			folderLock = FolderLock.in(client.gameDirectory.toPath().resolve(TeoeMapClient.MOD_ID));
		}
		if (folderLock.state() == FolderLock.State.HELD) {
			return true;
		}
		long started = System.nanoTime();
		FolderLock.State state = folderLock.acquire();
		long micros = (System.nanoTime() - started) / 1_000L;
		switch (state) {
			case HELD -> TeoeMapClient.LOGGER.info("Lock della cartella preso: {} ({} µs)", folderLock.file(), micros);
			case BUSY -> {
				// Chat in rosso e warning nel log (MapMessages.error), a ogni JOIN.
				MapMessages.error(Component.translatable("teoe_map.lock.busy"));
				return false;
			}
			default -> TeoeMapClient.LOGGER.warn("Lock della cartella non disponibile ({}): si continua senza",
					folderLock.file(), folderLock.lastError());
		}
		return true;
	}

	private static void onDisconnect() {
		MapSession.current().ifPresent(s -> {
			LinkBinding.leaveWorld(s); // WP-117: LEAVE prima della chiusura dello storage
			closeQuietly(s);
		});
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
		ConsoleBinding.stop(); // WP-134: porta e accessi chiusi con un'attesa breve
		LinkBinding.stop(); // WP-117: peer, hub ed elezione chiusi con un'attesa breve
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
