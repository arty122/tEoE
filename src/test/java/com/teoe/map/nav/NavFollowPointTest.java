package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.teoe.map.action.PointContext;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.follow.TrailFollower;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

/**
 * La regola vista/dimensione del giocatore di <i>Segui la trail</i> (WP-92, {@link NavActions#followPoint}): dalla
 * vista End il punto vale solo con il giocatore nell'End; dalle viste Overworld e Nether e dall'overlay solo con il
 * giocatore in Overworld o nel Nether. Negli altri casi il menu rifiuta con {@code teoe_map.nav.follow.wrong_view}.
 */
class NavFollowPointTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");
	private static final DimKey MOON = new DimKey("mymod:moon");

	private static PointContext point(DimKey viewDim, Set<DimKey> dataDims, int x, int z) {
		return new PointContext(WORLD, viewDim, dataDims, x, z, CellState.OLD, null);
	}

	private static final PointContext OW = point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 1608, -40);
	private static final PointContext NETHER = point(DimKey.NETHER, Set.of(DimKey.NETHER), 200, -9);
	private static final PointContext END = point(DimKey.END, Set.of(DimKey.END), 1000, -8);
	private static final PointContext OVERLAY = point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD, DimKey.NETHER),
			1608, -40);
	private static final PointContext CUSTOM = point(MOON, Set.of(MOON), 0, 0);

	@Test
	void fromTheEndViewOnlyWithThePlayerInTheEnd() {
		assertEquals(new BlockXZ(1000, -8), NavActions.followPoint(END, DimKey.END), "coordinate dell'End, identità");
		assertNull(NavActions.followPoint(END, DimKey.OVERWORLD));
		assertNull(NavActions.followPoint(END, DimKey.NETHER));
		assertNull(NavActions.followPoint(END, MOON));
	}

	@Test
	void fromTheOverworldNetherAndOverlayViewsOnlyWithThePlayerInTheOverworldOrTheNether() {
		// Come prima del WP-92: il punto si converte nella dimensione del giocatore (÷8, ×8).
		assertEquals(new BlockXZ(1608, -40), NavActions.followPoint(OW, DimKey.OVERWORLD));
		assertEquals(new BlockXZ(201, -5), NavActions.followPoint(OW, DimKey.NETHER));
		assertEquals(new BlockXZ(200, -9), NavActions.followPoint(NETHER, DimKey.NETHER));
		assertEquals(new BlockXZ(1600, -72), NavActions.followPoint(NETHER, DimKey.OVERWORLD));
		assertEquals(new BlockXZ(1608, -40), NavActions.followPoint(OVERLAY, DimKey.OVERWORLD));
		assertEquals(new BlockXZ(201, -5), NavActions.followPoint(OVERLAY, DimKey.NETHER));
		for (PointContext p : List.of(OW, NETHER, OVERLAY)) {
			assertNull(NavActions.followPoint(p, DimKey.END), "giocatore nell'End: " + p.viewDim().id());
			assertNull(NavActions.followPoint(p, MOON), "giocatore in una dimensione custom");
		}
	}

	@Test
	void customViewsNeverGiveAPoint() {
		for (DimKey player : List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END, MOON)) {
			assertNull(NavActions.followPoint(CUSTOM, player), player.id());
		}
	}

	/** Il rifiuto del menu è un esito senza azione (per l'API vale {@code WRONG_DIM}: {@code ConversionsTest}). */
	@Test
	void wrongViewIsARefusalWithoutAnAction() {
		TrailFollower.Start r = TrailFollower.Start.error(TrailFollower.StartError.WRONG_VIEW);
		assertNull(r.task());
		assertEquals(TrailFollower.StartError.WRONG_VIEW, r.error());
	}
}
