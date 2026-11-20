package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

/** {@link ElytraPathPreview} e {@link UnpackedSegment} (WP-32): limiti di quota, lunghezza, unione dei segmenti. */
class ElytraPathPreviewTest {
	@Test
	void onlyPositionsUnderTheRoofAreSupported() {
		assertTrue(ElytraPathPreview.isSupported(new BlockPos(0, 0, 0), 0));
		assertTrue(ElytraPathPreview.isSupported(new BlockPos(0, 126, 0), 0));
		assertFalse(ElytraPathPreview.isSupported(new BlockPos(0, 127, 0), 0), "il tetto è a 127");
		assertFalse(ElytraPathPreview.isSupported(new BlockPos(0, 200, 0), 0));
		assertFalse(ElytraPathPreview.isSupported(new BlockPos(0, -1, 0), 0));
	}

	@Test
	void lengthSumsTheSegments() {
		assertEquals(0, ElytraPathPreview.length(List.of()));
		assertEquals(0, ElytraPathPreview.length(List.of(new BlockPos(1, 2, 3))));
		assertEquals(15, ElytraPathPreview.length(List.of(new BlockPos(0, 0, 0), new BlockPos(3, 4, 0),
				new BlockPos(3, 4, 10))), 1e-9);
	}

	@Test
	void theNextSegmentJoinsAtTheLastNodeWithoutDuplicates() {
		// come pathNextSegment: il segmento nuovo parte dall'ultimo nodo del precedente
		List<BlockPos> before = List.of(new BlockPos(0, 64, 0), new BlockPos(10, 64, 0));
		UnpackedSegment next = new UnpackedSegment(Stream.of(new BlockPos(10, 64, 0), new BlockPos(20, 64, 0)), true);
		List<BlockPos> full = next.prepend(before.stream()).collect();
		assertEquals(List.of(new BlockPos(0, 64, 0), new BlockPos(10, 64, 0), new BlockPos(20, 64, 0)), full);
	}

	@Test
	void collectCutsLoops() {
		// A B C B D C → A B D C (commento di Baritone: un ritorno taglia il giro)
		BlockPos a = new BlockPos(0, 0, 0);
		BlockPos b = new BlockPos(1, 0, 0);
		BlockPos c = new BlockPos(2, 0, 0);
		BlockPos d = new BlockPos(3, 0, 0);
		assertEquals(List.of(a, b, d, c), new UnpackedSegment(Stream.of(a, b, c, b, d, c), true).collect());
	}
}
