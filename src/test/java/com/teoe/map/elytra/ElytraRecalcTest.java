package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

/** WP-42: il percorso dopo un ricalcolo ({@code ElytraBehavior.joinRecalc}). */
class ElytraRecalcTest {
	private static final List<BlockPos> AFTER = List.of(new BlockPos(30, 70, 0), new BlockPos(40, 70, 0));

	private static UnpackedSegment segment(boolean finished) {
		return new UnpackedSegment(Stream.of(new BlockPos(0, 70, 0), new BlockPos(10, 70, 0)), finished);
	}

	@Test
	void aFinishedSegmentToANodeKeepsTheRestOfThePath() {
		UnpackedSegment joined = ElytraBehavior.joinRecalc(segment(true), AFTER, true, true);
		assertEquals(4, joined.collect().size());
		assertTrue(joined.isFinished(), "completo come il vecchio percorso");
		assertFalse(ElytraBehavior.joinRecalc(segment(true), AFTER, false, true).isFinished());
	}

	/** Il caso del dump: il pezzo non finito attaccato al resto lasciava un salto attraverso il terreno. */
	@Test
	void anUnfinishedSegmentToANodeStaysAlone() {
		UnpackedSegment joined = ElytraBehavior.joinRecalc(segment(false), AFTER, true, true);
		assertEquals(List.of(new BlockPos(0, 70, 0), new BlockPos(10, 70, 0)), joined.collect());
		assertFalse(joined.isFinished(), "il segmento dopo parte dal suo ultimo nodo");
	}

	@Test
	void towardsTheDestinationOnlyAFinishedSegmentIsComplete() {
		assertTrue(ElytraBehavior.joinRecalc(segment(true), List.of(), false, false).isFinished());
		assertFalse(ElytraBehavior.joinRecalc(segment(false), List.of(), true, false).isFinished(),
				"Baritone lo dava completo se lo era il vecchio");
	}
}
