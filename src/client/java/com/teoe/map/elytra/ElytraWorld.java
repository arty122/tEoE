/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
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

package com.teoe.map.elytra;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.Chunks;
import com.teoe.map.compat.LevelEvents;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.elytra.pathfinder.NetherPathfinder;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;

/**
 * Il contesto del pathfinder elytra della sessione (WP-32): al massimo uno, legato al {@code ClientLevel} del Nether,
 * creato solo quando serve ({@link #acquire()}) e alimentato con i chunk e i block update che arrivano. Riprende da
 * {@code ElytraProcess} di Baritone {@code getNpfContext}, {@code repackChunks}, la distruzione asincrona con il
 * semaforo e, da {@code ElytraBehavior}, l'inoltro di chunk e block update e il culling periodico.
 * <ul>
 * <li>Creazione: impacchetta i chunk già caricati entro {@value #REPACK_RADIUS} chunk dal giocatore; poi
 * {@code CHUNK_LOAD} (chunk già applicato al level) e i block/section update da {@code PacketHooks}.</li>
 * <li>Culling: ogni {@link ElytraSettings#timeBetweenCacheCullSecs()} secondi si scartano i chunk oltre
 * {@link ElytraSettings#cacheCullDistance()} blocchi dal giocatore.</li>
 * <li>Distruzione (cambio di level, disconnessione, chiusura del gioco, impostazioni cambiate): fuori dal main
 * thread; un contesto nuovo aspetta che il vecchio sia chiuso (semaforo, come in Baritone).</li>
 * </ul>
 * Solo main thread.
 */
public final class ElytraWorld {
	/** Raggio, in chunk, dei chunk già caricati impacchettati alla creazione ({@code repackChunks} di Baritone). */
	static final int REPACK_RADIUS = 40;
	/** Chi distrugge un contesto (un thread per volta, di vita breve). */
	static final String DESTROY_THREAD_NAME = "teoe-map-elytra-destroy";

	/** Un solo contesto vivo alla volta: si rilascia quando il precedente è chiuso del tutto. */
	private static final Semaphore CONTEXT_SEMA = new Semaphore(1);

	private static @Nullable NetherPathfinderContext context;
	/** Il level per cui è stato creato {@link #context}. */
	private static @Nullable ClientLevel contextLevel;
	private static long lastCullMillis;

	private ElytraWorld() {
	}

	/** Chiamato una volta da {@code onInitializeClient}. */
	public static void init() {
		ClientChunkEvents.CHUNK_LOAD.register(ElytraWorld::onChunkLoad);
		ClientTickEvents.END_CLIENT_TICK.register(ElytraWorld::tick);
		LevelEvents.registerAfterLevelChange((client, level) -> {
			if (level != contextLevel) {
				destroy();
			}
		});
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(ElytraWorld::destroy));
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> destroy());
	}

	/**
	 * Il contesto del level attuale, creato se manca o se le impostazioni della config sono cambiate; {@code null}
	 * fuori dal Nether o senza level e giocatore.
	 */
	public static @Nullable NetherPathfinderContext acquire() {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		LocalPlayer player = mc.player;
		if (level == null || player == null || level.dimension() != Level.NETHER) {
			return null;
		}
		TeoeMapConfig cfg = TeoeMapConfig.get();
		ElytraSettings wanted = ElytraSettings.of(cfg.elytraNetherSeed, cfg.elytraPredictTerrain);
		NetherPathfinderContext c = context;
		if (c != null && (contextLevel != level || !c.getSettings().equals(wanted))) {
			destroy();
			c = null;
		}
		if (c == null) {
			// Come Baritone: aspetta che il contesto precedente sia chiuso (destroy annulla la ricerca, quindi è breve).
			CONTEXT_SEMA.acquireUninterruptibly();
			try {
				c = new NetherPathfinderContext(wanted, NetherPathfinder.Dimension.NETHER,
						level.dimensionType().minY(), level.dimensionType().height());
			} catch (RuntimeException | Error e) {
				CONTEXT_SEMA.release();
				throw e;
			}
			context = c;
			contextLevel = level;
			lastCullMillis = System.currentTimeMillis();
			int packed = repack(c, level, player);
			TeoeMapClient.LOGGER.info("Elytra: contesto del pathfinder creato ({} chunk da impacchettare, {})", packed,
					wanted);
		}
		return c;
	}

	/** Il contesto attuale, senza crearlo; {@code null} se non c'è. */
	public static @Nullable NetherPathfinderContext current() {
		return context;
	}

	/** Chiude il contesto (fuori dal main thread) e cancella l'anteprima. Senza contesto non fa nulla di più. */
	public static void destroy() {
		ElytraPathPreview.clear();
		NetherPathfinderContext c = context;
		if (c == null) {
			return;
		}
		context = null;
		contextLevel = null;
		Thread t = new Thread(() -> {
			try {
				c.destroy();
			} catch (RuntimeException e) {
				TeoeMapClient.LOGGER.error("Elytra: errore nella chiusura del contesto del pathfinder", e);
			} finally {
				CONTEXT_SEMA.release();
			}
		}, DESTROY_THREAD_NAME);
		t.setDaemon(true);
		t.start();
		TeoeMapClient.LOGGER.info("Elytra: contesto del pathfinder chiuso");
	}

	/**
	 * La posizione dei piedi del giocatore come la intende Baritone ({@code IPlayerContext.playerFeet}): un po' sopra
	 * i piedi (anima di sabbia) e, sopra una lastra, il blocco sopra.
	 */
	public static BlockPos playerFeet(LocalPlayer player) {
		Vec3 p = player.position();
		BlockPos feet = BlockPos.containing(p.x, p.y + 0.1251, p.z);
		if (player.level().getBlockState(feet).getBlock() instanceof SlabBlock) {
			return feet.above();
		}
		return feet;
	}

	/** Da {@code PacketHooks}, prima che il pacchetto si applichi: i dati vengono dal pacchetto. */
	public static void onBlockUpdate(ClientLevel level, ClientboundBlockUpdatePacket packet) {
		NetherPathfinderContext c = context;
		if (c == null || level != contextLevel) {
			return;
		}
		BlockPos pos = packet.getPos().immutable();
		c.queueBlockUpdate(new BlockChanges(pos.getX() >> 4, pos.getZ() >> 4,
				List.of(new BlockChanges.Change(pos, !packet.getBlockState().isAir()))));
	}

	/** Da {@code PacketHooks}, come {@link #onBlockUpdate}; un section update sta tutto in un chunk. */
	public static void onSectionUpdate(ClientLevel level, ClientboundSectionBlocksUpdatePacket packet) {
		NetherPathfinderContext c = context;
		if (c == null || level != contextLevel) {
			return;
		}
		List<BlockChanges.Change> changes = new ArrayList<>();
		packet.runUpdates((pos, state) -> changes.add(new BlockChanges.Change(pos.immutable(), !state.isAir())));
		if (changes.isEmpty()) {
			return;
		}
		BlockPos first = changes.getFirst().pos();
		c.queueBlockUpdate(new BlockChanges(first.getX() >> 4, first.getZ() >> 4, changes));
	}

	private static void onChunkLoad(ClientLevel level, LevelChunk chunk) {
		NetherPathfinderContext c = context;
		if (c != null && level == contextLevel) {
			c.queueForPacking(chunk);
		}
	}

	private static void tick(Minecraft mc) {
		NetherPathfinderContext c = context;
		if (c == null) {
			return;
		}
		if (mc.level != contextLevel || mc.player == null) {
			destroy();
			return;
		}
		long now = System.currentTimeMillis();
		if ((now - lastCullMillis) / 1000 > c.getSettings().timeBetweenCacheCullSecs()) {
			ChunkPos p = mc.player.chunkPosition();
			c.queueCacheCulling(Chunks.x(p), Chunks.z(p), c.getSettings().cacheCullDistance());
			lastCullMillis = now;
		}
	}

	private static int repack(NetherPathfinderContext c, ClientLevel level, LocalPlayer player) {
		ChunkPos center = player.chunkPosition();
		int count = 0;
		for (int x = Chunks.x(center) - REPACK_RADIUS; x <= Chunks.x(center) + REPACK_RADIUS; x++) {
			for (int z = Chunks.z(center) - REPACK_RADIUS; z <= Chunks.z(center) + REPACK_RADIUS; z++) {
				LevelChunk chunk = level.getChunkSource().getChunk(x, z, false);
				if (chunk != null && !chunk.isEmpty()) {
					c.queueForPacking(chunk);
					count++;
				}
			}
		}
		return count;
	}
}
