package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

/** {@link NavTask}: il colore dell'azione (WP-74). */
class NavTaskTest {
	private static NavTask spiral() {
		return NavTask.create(NavTask.Kind.SPIRAL, DimKey.NETHER, NavTask.Mode.ELYTRA, "S",
				List.of(new BlockXZ(0, 0), new BlockXZ(96, 0), new BlockXZ(96, 96)));
	}

	@Test
	void aNewTaskHasNoColorUntilItIsQueued() {
		NavTask t = spiral();
		assertEquals(NavTask.NO_COLOR, t.color());
		assertFalse(t.hasColor());
		NavTask c = t.withColor(9);
		assertEquals(9, c.color());
		assertTrue(c.hasColor());
		assertEquals(t.id(), c.id());
		assertEquals(t.waypoints(), c.waypoints());
	}

	@Test
	void theColorIsKeptByEveryCopy() {
		NavTask t = spiral().withColor(12);
		assertEquals(12, t.withIndex(2).color());
		NavTask rest = t.withoutGoal(0);
		assertNotNull(rest);
		assertEquals(12, rest.color());
		assertEquals(12, t.withColor(12).color());
	}

	@Test
	void colorsOutOfTheRangeAreRejected() {
		NavTask t = spiral();
		assertThrows(IllegalArgumentException.class, () -> t.withColor(NavTask.COLORS));
		assertThrows(IllegalArgumentException.class, () -> t.withColor(-2));
		assertThrows(IllegalArgumentException.class, () -> new NavTask(UUID.randomUUID(), NavTask.Kind.GOTO,
				DimKey.OVERWORLD, NavTask.Mode.LOOK, "G", List.of(new BlockXZ(1, 1)), 0, 16));
		assertEquals(NavTask.COLORS - 1, t.withColor(NavTask.COLORS - 1).color());
		assertEquals(16, NavTask.COLORS);
	}
}
