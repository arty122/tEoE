package com.teoe.map.classify.scan;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.classify.ChunkClassifier;
import com.teoe.map.classify.ClassificationSink;
import com.teoe.map.classify.ClassifyContext;
import com.teoe.map.classify.SoftOldFilter;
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

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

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
 *   <li>Block update e section update, solo nel Nether: un fluido che scorre che passa {@link SoftOldFilter#signals}
 *   dà {@code sink.softOld} (al più uno per pacchetto). Non danno mai altri esiti.</li>
 * </ul>
 * Ogni {@value ScanTimings#WINDOW} chunk il log di debug riporta i tempi ({@link ScanTimings}) e quanti esiti ha
 * cambiato il segnale C.
 * <p>
 * Segnale C (WP-101, palette non compattati): acceso salvo {@code -D}{@value #COMPACTED_PROPERTY}{@code =off}, letta
 * una volta. Ogni esito che C cambia (OLD → NEW) dà una riga INFO con le sezioni fresche; con C spento la riga si
 * scrive lo stesso (prefisso {@code scan: C (spento)}) e l'esito resta quello del WP-71.
 */
public final class ScanClassifier implements ChunkClassifier {
	/** Proprietà di sistema del segnale C: {@code on} (default, anche per un valore sconosciuto) oppure {@code off}. */
	public static final String COMPACTED_PROPERTY = "teoe_map.scan.compacted";
	private static final boolean COMPACTED = compactedEnabled(System.getProperty(COMPACTED_PROPERTY));

	private final ScanTimings timings = new ScanTimings();
	/** Esiti cambiati da C dall'avvio (anche con C spento: quelli che cambierebbe). */
	private final AtomicLong compactedChanges = new AtomicLong();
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
				TeoeMapClient.LOGGER.debug("scan: C{} ha cambiato {} esiti OLD→NEW su {} chunk analizzati",
						COMPACTED ? "" : " (spento)", compactedChanges.get(), report.workerChunks());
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
			ScanRules.Outcome outcome = ScanRules.evaluate(chunk);
			if (outcome.compactedNew()) {
				compactedChanges.incrementAndGet();
				logCompacted(ScanRules.freshCount(chunk), dim, cx, cz);
			}
			state = outcome.state(COMPACTED);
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

	/** Riga INFO di un esito cambiato da C (WP-101). */
	private static void logCompacted(ScanRules.FreshCount count, DimKey dim, int cx, int cz) {
		TeoeMapClient.LOGGER.info("scan: C{} {} {}, {}: fresche {}/{} (blocchi {}, biomi {})",
				COMPACTED ? " OLD→NEW" : " (spento)", dim.id(), cx, cz, count.fresh(), count.nonEmpty(),
				count.blocks(), count.biomes());
	}

	/** Valore di {@value #COMPACTED_PROPERTY}: spento solo con {@code off}; {@code null} o altro = acceso. */
	static boolean compactedEnabled(String value) {
		return value == null || !value.strip().toLowerCase(Locale.ROOT).equals("off");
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
			ctx.sink().softOld(ctx.dim(), pos.getX() >> 4, pos.getZ() >> 4);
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
				ctx.sink().softOld(ctx.dim(), pos.getX() >> 4, pos.getZ() >> 4);
			}
		});
	}

	private static boolean signals(FluidState fluid, int x, int y, int z, LocalPlayer player, ClassifyContext ctx) {
		if (fluid.isEmpty() || fluid.isSource()) {
			return false; // lo stesso controllo del filtro, prima di creare il riferimento a stateAt
		}
		boolean hasPlayer = player != null;
		return SoftOldFilter.signals(fluid.isEmpty(), fluid.isSource(), x, y, z, hasPlayer,
				hasPlayer ? player.getX() : 0, hasPlayer ? player.getY() : 0, hasPlayer ? player.getZ() : 0,
				SoftOldFilter.PLAYER_RADIUS, ctx::stateAt);
	}

	@Override
	public String toString() {
		return COMPACTED ? "scan" : "scan (segnale C spento)";
	}
}
