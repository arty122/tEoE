package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

/** Il tratto vicino del percorso disegnato nel mondo (WP-36, {@code visiblePath} di Baritone). */
class ElytraVisiblePathTest {
	private static List<Integer> path(int n) {
		return IntStream.range(0, n).boxed().toList();
	}

	@Test
	void inTheMiddleThirtyBehindAndAHundredAhead() {
		List<Integer> v = ElytraBehavior.visibleRange(path(1000), 500);
		assertEquals(130, v.size());
		assertEquals(470, v.get(0));
		assertEquals(599, v.get(v.size() - 1));
	}

	@Test
	void atTheStartTheRangeBeginsAtTheFirstNode() {
		List<Integer> v = ElytraBehavior.visibleRange(path(1000), 10);
		assertEquals(0, v.get(0));
		assertEquals(109, v.get(v.size() - 1));
	}

	@Test
	void atTheEndTheRangeStopsAtTheLastNode() {
		List<Integer> v = ElytraBehavior.visibleRange(path(1000), 990);
		assertEquals(960, v.get(0));
		assertEquals(999, v.get(v.size() - 1));
	}

	@Test
	void aShortPathIsShownWhole() {
		assertEquals(path(20), ElytraBehavior.visibleRange(path(20), 5));
		assertEquals(List.of(0), ElytraBehavior.visibleRange(path(1), 0));
		assertTrue(ElytraBehavior.visibleRange(path(0), 0).isEmpty());
	}
}
