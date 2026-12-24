package com.teoe.map.blocks;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.Chunks;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.session.MapSession;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

/**
 * La cattura dei blocchi nelle aree mappate (WP-127): collante tra il level, le aree ({@link BlockAreas}) e il
 * {@link BlockStore} della dimensione ({@link MapSession#blocks}).
 * <ul>
 *   <li><b>Chunk ricevuto</b> ({@code CHUNK_LOAD}, già applicato al level): si cattura subito; se quello a sud è mappato
 *       e caricato se ne rifà la prima riga, che dipende dalle altezze di questo (anche quando questo è fuori dalle
 *       aree).</li>
 *   <li><b>Blocchi cambiati:</b> il chunk si rifà un secondo dopo il primo cambio ({@link CaptureQueue}); un cambio
 *       nell'ultima riga rifà anche la prima del chunk a sud.</li>
 *   <li><b>Area nuova:</b> i suoi chunk già caricati passano dalla stessa coda, {@value #CAPTURES_PER_TICK} per tick.</li>
 *   <li><b>Chunk scaricato</b> con qualcosa in coda: si cattura in quel momento.</li>
 *   <li><b>Area eliminata:</b> lo store toglie i chunk che nessun'altra area copre.</li>
 * </ul>
 * Solo main thread; scritture e file sul thread di IO.
 */
public final class BlockMapping {
	/** Catture dalla coda per tick. */
	static final int CAPTURES_PER_TICK = 8;

	private static BlockAreas areas = BlockAreas.NONE;
	private static final CaptureQueue QUEUE = new CaptureQueue();
	/**
	 * Le forme delle aree della sessione, dal listener: a un'eliminazione il thread di IO le confronta con i chunk da
	 * togliere. {@link BlockAreas#contains} lì non va bene: uscendo dal mondo risponde {@code false} per tutti.
	 */
	private static final Map<DimKey, List<ChunkShape>> SHAPES = new HashMap<>();
	private static @Nullable MapSession session;
	private static @Nullable ClientLevel level;
	private static @Nullable DimKey dim;
	private static long tick;

	private BlockMapping() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@code SessionManager.init}. */
	public static void init(BlockAreas mapped) {
		areas = mapped;
		mapped.addListener(new BlockAreas.Listener() {
			@Override
			public void added(DimKey dim, ChunkShape shape) {
				onAdded(dim, shape);
			}

			@Override
			public void removed(DimKey dim, ChunkShape shape) {
				onRemoved(dim, shape);
			}
		});
		ClientChunkEvents.CHUNK_LOAD.register(BlockMapping::onChunkLoad);
		ClientChunkEvents.CHUNK_UNLOAD.register(BlockMapping::onChunkUnload);
		ClientTickEvents.END_CLIENT_TICK.register(BlockMapping::onTick);
	}

	/** Allinea lo stato al level e alla sessione attuali; {@code false} se manca uno dei due. */
	private static boolean sync(@Nullable ClientLevel current) {
		MapSession s = MapSession.current().orElse(null);
		if (s != session) {
			session = s;
			SHAPES.clear();
			QUEUE.clear();
		}
		if (current != level) {
			level = current;
			dim = current == null ? null : MapSession.dimOf(current);
			QUEUE.clear();
		}
		return session != null && level != null;
	}

	// ------------------------------------------------------------------ aree

	private static void onAdded(DimKey areaDim, ChunkShape shape) {
		boolean active = sync(Minecraft.getInstance().level);
		SHAPES.computeIfAbsent(areaDim, d -> new ArrayList<>()).add(shape);
		if (active && areaDim.equals(dim)) {
			session.forEachLoaded(chunk -> {
				if (shape.contains(ChunkPos.getX(chunk), ChunkPos.getZ(chunk))) {
					QUEUE.add(chunk);
				}
			});
		}
	}

	private static void onRemoved(DimKey areaDim, ChunkShape shape) {
		sync(Minecraft.getInstance().level);
		List<ChunkShape> kept = SHAPES.getOrDefault(areaDim, new ArrayList<>());
		kept.remove(shape); // una sola: due aree possono avere la stessa forma
		if (session != null) {
			session.blocks(areaDim).remove(shape, kept).exceptionally(t -> {
				TeoeMapClient.LOGGER.error("Blocchi di un'area eliminata in {} non tolti del tutto", areaDim.id(), t);
				return null;
			});
		}
	}

	// ------------------------------------------------------------------ chunk e blocchi

	private static void onChunkLoad(ClientLevel from, LevelChunk chunk) {
		if (!sync(from)) {
			return;
		}
		int cx = Chunks.x(chunk.getPos());
		int cz = Chunks.z(chunk.getPos());
		QUEUE.take(Chunks.asLong(cx, cz)); // quello che c'era da rifare è superato
		if (areas.contains(dim, cx, cz)) {
			capture(chunk, CaptureQueue.FULL);
		}
		if (areas.contains(dim, cx, cz + 1)) {
			LevelChunk south = loaded(cx, cz + 1);
			if (south != null) {
				capture(south, CaptureQueue.FIRST_ROW);
			}
		}
	}

	private static void onChunkUnload(ClientLevel from, LevelChunk chunk) {
		if (from != level || !sync(from)) {
			return;
		}
		int cx = Chunks.x(chunk.getPos());
		int cz = Chunks.z(chunk.getPos());
		int what = QUEUE.take(Chunks.asLong(cx, cz));
		if (what != CaptureQueue.NONE && areas.contains(dim, cx, cz)) {
			capture(chunk, what);
		}
	}

	/** Da {@code PacketHooks}, prima che il pacchetto si applichi: la cattura arriva un secondo dopo. */
	public static void onBlockUpdate(ClientLevel from, ClientboundBlockUpdatePacket packet) {
		if (sync(from)) {
			BlockPos pos = packet.getPos();
			changed(pos.getX() >> 4, pos.getZ() >> 4, (pos.getZ() & 15) == 15);
		}
	}

	/** Da {@code PacketHooks}, come {@link #onBlockUpdate}; un section update sta tutto in un chunk. */
	public static void onSectionUpdate(ClientLevel from, ClientboundSectionBlocksUpdatePacket packet) {
		if (!sync(from)) {
			return;
		}
		int[] seen = new int[4]; // almeno un blocco, chunk x e z, ultima riga
		packet.runUpdates((pos, state) -> {
			seen[0] = 1;
			seen[1] = pos.getX() >> 4;
			seen[2] = pos.getZ() >> 4;
			seen[3] |= (pos.getZ() & 15) == 15 ? 1 : 0;
		});
		if (seen[0] != 0) {
			changed(seen[1], seen[2], seen[3] != 0);
		}
	}

	private static void changed(int cx, int cz, boolean lastRow) {
		if (areas.contains(dim, cx, cz)) {
			QUEUE.change(Chunks.asLong(cx, cz), CaptureQueue.FULL, tick);
		}
		if (lastRow && areas.contains(dim, cx, cz + 1)) {
			QUEUE.change(Chunks.asLong(cx, cz + 1), CaptureQueue.FIRST_ROW, tick);
		}
	}

	private static void onTick(Minecraft mc) {
		tick++;
		if (!sync(mc.level)) {
			return;
		}
		for (int n = 0; n < CAPTURES_PER_TICK; ) {
			int what = QUEUE.poll(tick);
			if (what == CaptureQueue.NONE) {
				return;
			}
			int cx = ChunkPos.getX(QUEUE.polled());
			int cz = ChunkPos.getZ(QUEUE.polled());
			LevelChunk chunk = areas.contains(dim, cx, cz) ? loaded(cx, cz) : null;
			if (chunk != null) {
				capture(chunk, what);
				n++;
			}
		}
	}

	private static @Nullable LevelChunk loaded(int cx, int cz) {
		LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, false);
		return chunk == null || chunk.isEmpty() ? null : chunk;
	}

	/** Un errore si scrive nel log e non interrompe il gioco (gli eventi di Fabric lo farebbero cadere). */
	private static void capture(LevelChunk chunk, int what) {
		int cx = Chunks.x(chunk.getPos());
		int cz = Chunks.z(chunk.getPos());
		try {
			LevelChunk north = loaded(cx, cz - 1);
			BlockStore store = session.blocks(dim);
			if (what == CaptureQueue.FULL) {
				store.putChunk(cx, cz, BlockCapture.capture(level, chunk, north, BlockCapture.SIDE), north != null);
			} else if (north != null) {
				store.putFirstRow(cx, cz, BlockCapture.capture(level, chunk, north, 1));
			}
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Errore nella cattura dei blocchi del chunk {}, {}", cx, cz, e);
		}
	}
}
