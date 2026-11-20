package com.teoe.map.classify;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;

import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;

/**
 * Classificatore di prova: ogni chunk riceve uno stato pseudo-casuale deterministico che dipende solo da
 * {@code (dim, cx, cz)}. Serve a sviluppare la mappa senza il classificatore reale (WP11).
 * <p>
 * Lo stato è costante su blocchi di 4×4 chunk, con circa un chunk su 16 diverso dal suo blocco, così sulla mappa si
 * vedono sia zone uniformi sia celle isolate. Il calcolo gira sul worker per esercitare il percorso asincrono del
 * sink. Non genera upgrade tardivi.
 */
public final class DebugStubClassifier implements ChunkClassifier {
	@Override
	public void onChunkData(ClientboundLevelChunkWithLightPacket packet, ClassifyContext ctx) {
		int cx = packet.getX();
		int cz = packet.getZ();
		DimKey dim = ctx.dim();
		ClassificationSink sink = ctx.sink();
		ctx.worker().execute(() -> sink.initial(dim, cx, cz, stateFor(dim, cx, cz)));
	}

	@Override
	public void onBlockUpdate(ClientboundBlockUpdatePacket packet, ClassifyContext ctx) {
	}

	@Override
	public void onSectionUpdate(ClientboundSectionBlocksUpdatePacket packet, ClassifyContext ctx) {
	}

	@Override
	public String toString() {
		return "stub";
	}

	/** Stato deterministico del chunk; mai {@link CellState#EMPTY}. */
	public static CellState stateFor(DimKey dim, int cx, int cz) {
		long seed = dim.id().hashCode();
		long chunk = mix(seed ^ pack(cx, cz));
		long h = (chunk & 0xF) == 0 ? chunk >>> 4 : mix(seed ^ pack(cx >> 2, cz >> 2) ^ 0x5DEECE66DL);
		int r = (int) Long.remainderUnsigned(h, 100);
		if (r < 45) {
			return CellState.OLD;
		}
		return r < 85 ? CellState.NEW : CellState.OLD_GEN;
	}

	private static long pack(int x, int z) {
		return ((long) x << 32) | (z & 0xFFFFFFFFL);
	}

	/** Finalizzatore di SplitMix64. */
	private static long mix(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}
}
