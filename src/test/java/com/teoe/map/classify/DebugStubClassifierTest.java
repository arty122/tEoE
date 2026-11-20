package com.teoe.map.classify;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;

import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DebugStubClassifierTest {
	@Test
	void deterministicAndNeverEmpty() {
		Map<CellState, Integer> counts = new EnumMap<>(CellState.class);
		for (int cx = -300; cx < 300; cx++) {
			for (int cz = -300; cz < 300; cz++) {
				CellState s = DebugStubClassifier.stateFor(DimKey.OVERWORLD, cx, cz);
				assertNotEquals(CellState.EMPTY, s);
				assertEquals(s, DebugStubClassifier.stateFor(new DimKey("minecraft:overworld"), cx, cz));
				counts.merge(s, 1, Integer::sum);
			}
		}
		// Tutti e tre gli stati compaiono in proporzioni ragionevoli.
		for (CellState s : new CellState[] {CellState.NEW, CellState.OLD, CellState.OLD_GEN}) {
			assertTrue(counts.getOrDefault(s, 0) > 360_000 / 20, s + ": " + counts);
		}
	}

	@Test
	void dimensionsDiffer() {
		int differ = 0;
		for (int cx = 0; cx < 256; cx++) {
			if (DebugStubClassifier.stateFor(DimKey.OVERWORLD, cx, 7) != DebugStubClassifier.stateFor(DimKey.NETHER, cx, 7)) {
				differ++;
			}
		}
		assertTrue(differ > 50, "differ=" + differ);
	}
}
