package com.teoe.map.classify.scan;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.classify.ChunkClassifier;
import com.teoe.map.classify.ClassificationSink;
import com.teoe.map.classify.ClassifyContext;
import com.teoe.map.classify.RecentOldFilter;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.material.FluidState;

/**
 * Classificatore dei chunk della mod (WP-71, GUIDE §6): NEW, OLD, OLD_GEN o nessun esito dalle regole di
 * {@link ScanRules}, più il segnale "caricato da poco" del Nether.
 * <ul>
 *   <li>Main thread, per ogni pacchetto di chunk: se il {@code ClientLevel} ha già un chunk a quelle coordinate il
 *   pacchetto è un reinvio e si ignora; altrimenti si catturano i dati del pacchetto senza copiarli (immutabili) con
 *   dimensione, altezze e fabbrica dei contenitori del level.</li>
 *   <li>Worker ({@link ClassifyContext#worker()}): decodifica ({@link PacketChunkReader}), analisi e
 *   {@code sink.initial} solo se c'è un esito. Un'eccezione si logga con le coordinate e il chunk resta senza
 *   esito.</li>
 *   <li>Block update e section update, solo nel Nether: un fluido che scorre che passa {@link RecentOldFilter#signals}
 *   dà {@code sink.recentlyLoaded} (al più uno per pacchetto). Non danno mai altri esiti.</li>
 * </ul>
 * Ogni {@value ScanTimings#WINDOW} chunk il log di debug riporta i tempi ({@link ScanTimings}).
 */
public final class ScanClassifier implements ChunkClassifier {
	private final ScanTimings timings = new ScanTimings();
	/** Un lettore per thread del worker: la tabella degli stati si costruisce alla prima analisi. */
	private final ThreadLocal<PacketChunkReader> readers = ThreadLocal.withInitial(PacketChunkReader::new);

	@Override
	public void onChunkData(ClientboundLevelChunkWithLightPacket packet, ClassifyContext ctx) {
		long start = System.nanoTime();
		try {
			capture(packet, ctx);
		} finally {
			ScanTimings.Report report = timings.recordMain(System.nanoTime() - start);
			if (report != null && TeoeMapClient.LOGGER.isDebugEnabled()) {
				TeoeMapClient.LOGGER.debug(report.format());
			}
		}
	}

	private void capture(ClientboundLevelChunkWithLightPacket packet, ClassifyContext ctx) {
		ClientLevel level = ctx.level();
		int cx = packet.getX();
		int cz = packet.getZ();
		if (level.getChunkSource().hasChunk(cx, cz)) {
			return; // reinvio di un chunk già presente: non si classifica
		}
		ClientboundLevelChunkPacketData data = packet.getChunkData();
		DimKey dim = ctx.dim();
		ScanDimension dimension = ScanDimension.of(dim.id());
		int minY = level.getMinY();
		int maxY = level.getMaxY();
		int sectionCount = level.getSectionsCount();
		PalettedContainerFactory factory = level.palettedContainerFactory();
		ClassificationSink sink = ctx.sink();
		ctx.worker().execute(() -> analyze(data, factory, sectionCount, dimension, minY, maxY, dim, cx, cz, sink));
	}

	/** Worker: decodifica e analisi di un chunk. */
	private void analyze(ClientboundLevelChunkPacketData data, PalettedContainerFactory factory, int sectionCount,
			ScanDimension dimension, int minY, int maxY, DimKey dim, int cx, int cz, ClassificationSink sink) {
		long start = System.nanoTime();
		CellState state;
		try {
			ScanChunk chunk = readers.get().read(data, factory, sectionCount, dimension, minY, maxY, cx, cz);
			state = ScanRules.classify(chunk);
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("scan: errore nell'analisi del chunk {}, {} in {}", cx, cz, dim.id(), e);
			return;
		} finally {
			timings.recordWorker(System.nanoTime() - start);
		}
		if (state != null) {
			sink.initial(dim, cx, cz, state);
		}
	}

	@Override
	public void onBlockUpdate(ClientboundBlockUpdatePacket packet, ClassifyContext ctx) {
		if (!ctx.dim().isNether()) {
			return;
		}
		BlockPos pos = packet.getPos();
		FluidState fluid = packet.getBlockState().getFluidState();
		LocalPlayer player = Minecraft.getInstance().player;
		if (signals(fluid, pos.getX(), pos.getY(), pos.getZ(), player, ctx)) {
			ctx.sink().recentlyLoaded(ctx.dim(), pos.getX() >> 4, pos.getZ() >> 4);
		}
	}

	@Override
	public void onSectionUpdate(ClientboundSectionBlocksUpdatePacket packet, ClassifyContext ctx) {
		if (!ctx.dim().isNether()) {
			return;
		}
		LocalPlayer player = Minecraft.getInstance().player;
		boolean[] reported = {false};
		// La posizione passata da runUpdates è riusata: si leggono subito le coordinate.
		packet.runUpdates((pos, state) -> {
			if (!reported[0] && signals(state.getFluidState(), pos.getX(), pos.getY(), pos.getZ(), player, ctx)) {
				reported[0] = true;
				ctx.sink().recentlyLoaded(ctx.dim(), pos.getX() >> 4, pos.getZ() >> 4);
			}
		});
	}

	private static boolean signals(FluidState fluid, int x, int y, int z, LocalPlayer player, ClassifyContext ctx) {
		if (fluid.isEmpty() || fluid.isSource()) {
			return false; // lo stesso controllo del filtro, prima di creare il riferimento a stateAt
		}
		boolean hasPlayer = player != null;
		return RecentOldFilter.signals(fluid.isEmpty(), fluid.isSource(), x, y, z, hasPlayer,
				hasPlayer ? player.getX() : 0, hasPlayer ? player.getY() : 0, hasPlayer ? player.getZ() : 0,
				RecentOldFilter.PLAYER_RADIUS, ctx::stateAt);
	}

	@Override
	public String toString() {
		return "scan";
	}
}
