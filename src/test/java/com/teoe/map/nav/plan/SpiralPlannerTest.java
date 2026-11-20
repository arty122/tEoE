package com.teoe.map.nav.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.teoe.map.core.BlockXZ;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** La spirale quadrata del Nether (SPEC §15.5, WP-17). */
class SpiralPlannerTest {
	private static final BlockXZ CENTER = new BlockXZ(1000, -2000);

	@Test
	void goalCountAndCenterFirst() {
		for (int turns = 1; turns <= 100; turns++) {
			for (int gap : new int[] {1, 12, 64}) {
				List<BlockXZ> goals = SpiralPlanner.plan(CENTER, turns, gap);
				assertEquals(1 + 4 * turns, goals.size(), turns + " giri, gap " + gap);
				assertEquals(CENTER, goals.getFirst());
			}
		}
	}

	@Test
	void twoTurnsWithGap1() {
		// Lati 1,1,2,2,3,3,4,4 × 16 blocchi: +X, +Z, −X, −Z, …
		assertEquals(List.of(
				new BlockXZ(0, 0),
				new BlockXZ(16, 0), new BlockXZ(16, 16), new BlockXZ(-16, 16), new BlockXZ(-16, -16),
				new BlockXZ(32, -16), new BlockXZ(32, 32), new BlockXZ(-32, 32), new BlockXZ(-32, -32)),
				SpiralPlanner.plan(new BlockXZ(0, 0), 2, 1));
	}

	@Test
	void sidesAre1122TimesTheGapInRotatingDirections() {
		int gap = 12;
		int step = gap * 16;
		List<BlockXZ> goals = SpiralPlanner.plan(CENTER, 7, gap);
		int[][] dirs = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}};
		for (int k = 1; k < goals.size(); k++) {
			BlockXZ a = goals.get(k - 1);
			BlockXZ b = goals.get(k);
			int length = (k + 1) / 2;
			int[] d = dirs[(k - 1) % 4];
			assertEquals(d[0] * length * step, b.x() - a.x(), "lato " + k + " in X");
			assertEquals(d[1] * length * step, b.z() - a.z(), "lato " + k + " in Z");
			assertEquals(length, SpiralPlanner.sideLength(k));
		}
	}

	@Test
	void consecutiveRingsAreOneGapApart() {
		int gap = 5;
		int step = gap * 16;
		int turns = 10;
		List<BlockXZ> goals = SpiralPlanner.plan(CENTER, turns, gap);
		// Lo stesso angolo (stessa direzione) di due giri consecutivi dista un passo per asse: gli anelli (i quadrati
		// dei lati paralleli) sono distanti esattamente gap × 16 blocchi.
		for (int k = 1; k + 4 < goals.size(); k++) {
			BlockXZ a = goals.get(k);
			BlockXZ b = goals.get(k + 4);
			assertEquals(step, Math.abs(b.x() - a.x()), "goal " + k + " → " + (k + 4));
			assertEquals(step, Math.abs(b.z() - a.z()), "goal " + k + " → " + (k + 4));
		}
		// Lati paralleli successivi nella stessa direzione: la loro distanza (sull'asse perpendicolare) è un passo.
		for (int k = 1; k + 4 <= 4 * turns; k++) {
			BlockXZ a0 = goals.get(k - 1);
			BlockXZ a1 = goals.get(k);
			BlockXZ b0 = goals.get(k + 3);
			BlockXZ b1 = goals.get(k + 4);
			if (a0.z() == a1.z()) { // lato lungo X
				assertEquals(b0.z(), b1.z());
				assertEquals(step, Math.abs(b0.z() - a0.z()), "lato " + k);
			} else { // lato lungo Z
				assertEquals(b0.x(), b1.x());
				assertEquals(step, Math.abs(b0.x() - a0.x()), "lato " + k);
			}
		}
	}

	@Test
	void noRepeatedGoals() {
		for (int turns : new int[] {1, 2, 5, 100}) {
			List<BlockXZ> goals = SpiralPlanner.plan(CENTER, turns, 1);
			Set<BlockXZ> unique = new HashSet<>(goals);
			assertEquals(goals.size(), unique.size(), turns + " giri");
		}
	}

	@Test
	void lengthIsTheSumOfTheSides() {
		for (int turns : new int[] {1, 2, 5, 100}) {
			for (int gap : new int[] {1, 12, 64}) {
				List<BlockXZ> goals = SpiralPlanner.plan(CENTER, turns, gap);
				long sum = 0;
				for (int k = 1; k < goals.size(); k++) {
					sum += Math.abs(goals.get(k).x() - goals.get(k - 1).x())
							+ Math.abs(goals.get(k).z() - goals.get(k - 1).z());
				}
				assertEquals(sum, SpiralPlanner.length(turns, gap), turns + " giri, gap " + gap);
			}
		}
		assertEquals(10 * 11 * 12 * 16, SpiralPlanner.length(5, 12)); // 21 120 blocchi coi default
	}

	@Test
	void invalidArgumentsAreRejected() {
		assertThrows(IllegalArgumentException.class, () -> SpiralPlanner.plan(CENTER, 0, 1));
		assertThrows(IllegalArgumentException.class, () -> SpiralPlanner.plan(CENTER, 1, 0));
		assertThrows(IllegalArgumentException.class, () -> SpiralPlanner.length(0, 1));
		assertThrows(ArithmeticException.class,
				() -> SpiralPlanner.plan(new BlockXZ(Integer.MAX_VALUE - 10, 0), 1, 1));
	}
}
