package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** {@link LandingSearch} (WP-33, da {@code ElytraProcess}) su un terreno finto. */
class LandingSearchTest {
	private static final long NO_DEADLINE = Long.MAX_VALUE;

	/** Un pavimento sicuro a y = {@code floorY} in un quadrato di lato {@code 2·half + 1}; fuori e sotto è solido. */
	private static final class Floor implements LandingSearch.Terrain {
		final int floorY;
		final int half;
		final Map<BlockPos, Kind> overrides = new HashMap<>();

		Floor(int floorY, int half) {
			this.floorY = floorY;
			this.half = half;
		}

		@Override
		public Kind kind(int x, int y, int z) {
			Kind o = overrides.get(new BlockPos(x, y, z));
			if (o != null) {
				return o;
			}
			if (Math.abs(x) > half || Math.abs(z) > half || y < floorY) {
				return Kind.OTHER;
			}
			return y == floorY ? Kind.SAFE : Kind.AIR;
		}

		@Override
		public boolean isChunkLoaded(int chunkX, int chunkZ) {
			return true;
		}

		@Override
		public int motionBlockingHeight(int x, int z) {
			return floorY; // nel gioco è la quota del primo blocco libero sopra il pavimento meno uno
		}

		@Override
		public int minY() {
			return 0;
		}

		@Override
		public int maxYExclusive() {
			return 127;
		}
	}

	@Test
	void undergroundTheSpotIsTheFloorRaisedByTheShortColumn() {
		Floor t = new Floor(30, 20);
		BlockPos origin = new BlockPos(0, 60, 0);
		LandingSearch s = new LandingSearch(t, origin, origin, false, new HashSet<>());
		BlockPos spot = s.advance(NO_DEADLINE, 60);
		assertEquals(new BlockPos(0, 30 + LandingSearch.SHORT_LANDING_COLUMN_HEIGHT, 0), spot);
		assertEquals(LandingSearch.SHORT_LANDING_COLUMN_HEIGHT, s.landingColumnHeight());
	}

	@Test
	void fromHighAboveTheHeightmapUsesTheLongColumn() {
		Floor t = new Floor(30, 20);
		BlockPos origin = new BlockPos(0, 100, 0);
		LandingSearch s = new LandingSearch(t, origin, origin, true, new HashSet<>());
		BlockPos spot = s.advance(NO_DEADLINE, 100);
		assertEquals(new BlockPos(0, 30 + LandingSearch.LONG_LANDING_COLUMN_HEIGHT, 0), spot);
		assertEquals(LandingSearch.LONG_LANDING_COLUMN_HEIGHT, s.landingColumnHeight());
	}

	@Test
	void aBadSpotIsSkipped() {
		Floor t = new Floor(30, 20);
		BlockPos origin = new BlockPos(0, 60, 0);
		Set<BlockPos> bad = new HashSet<>(Set.of(new BlockPos(0, 45, 0)));
		BlockPos spot = new LandingSearch(t, origin, origin, false, bad).advance(NO_DEADLINE, 60);
		assertNotNull(spot);
		assertNotEquals(new BlockPos(0, 45, 0), spot);
	}

	@Test
	void theEdgeOfTheFloorIsNotSafe() {
		// pavimento di un solo blocco: ogni punto è sul bordo
		Floor t = new Floor(30, 0);
		BlockPos origin = new BlockPos(0, 60, 0);
		LandingSearch s = new LandingSearch(t, origin, origin, false, new HashSet<>());
		assertNull(s.advance(NO_DEADLINE, 60));
		assertTrue(s.isExhausted());
	}

	@Test
	void caveAirStopsTheDescentButCountsAsAirForTheColumn() {
		Floor t = new Floor(30, 20);
		// cave air sulla verticale dell'origine: la discesa da lì si ferma, il punto si trova accanto
		t.overrides.put(new BlockPos(0, 40, 0), LandingSearch.Terrain.Kind.OTHER_AIR);
		BlockPos origin = new BlockPos(0, 60, 0);
		BlockPos spot = new LandingSearch(t, origin, origin, false, new HashSet<>()).advance(NO_DEADLINE, 60);
		assertNotNull(spot);
		assertNotEquals(new BlockPos(0, 45, 0), spot);
		assertEquals(45, spot.getY());
	}

	@Test
	void anExpiredBudgetReturnsNothingYet() {
		Floor t = new Floor(30, 20);
		BlockPos origin = new BlockPos(0, 60, 0);
		LandingSearch s = new LandingSearch(t, origin, origin, false, new HashSet<>());
		assertNull(s.advance(0, 60));
		assertEquals(new BlockPos(0, 45, 0), s.advance(NO_DEADLINE, 60), "riprende al tick dopo");
	}

	@Test
	void movingMoreThanAChunkRestartsTheSearch() {
		Floor t = new Floor(30, 20);
		BlockPos origin = new BlockPos(0, 60, 0);
		LandingSearch s = new LandingSearch(t, origin, origin, false, new HashSet<>());
		assertTrue(s.isCompatible(new BlockPos(10, 60, 10), false));
		assertTrue(!s.isCompatible(new BlockPos(17, 60, 0), false));
		assertTrue(!s.isCompatible(origin, true), "cambiare modalità ricomincia");
	}
}
