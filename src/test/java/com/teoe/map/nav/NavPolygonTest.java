package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.action.ActionRegistry;
import com.teoe.map.action.AreaContext;
import com.teoe.map.action.MapAction;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.plan.TrailGapFiller;
import com.teoe.map.nav.plan.TrailGrid;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.ChunkLayerStyle;
import com.teoe.map.select.ScreenshotAction;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.TestSnapshots;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * La selezione a poligono nelle azioni d'area (WP-84): voci del menu ({@link MapAction#supportsShape}), contesto,
 * scansione a righe, lettura delle trail con la maschera (vista Nether e overlay, livelli, celle NEW fuori dal poligono,
 * riempimento dei buchi).
 */
class NavPolygonTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");
	private static final List<CellState> TRAIL_STATES = List.of(CellState.OLD, CellState.OLD_GEN);

	private static MapView view(String id, DimKey spaceDim, DimKey... data) {
		List<com.teoe.map.render.MapLayer> layers = new ArrayList<>();
		for (DimKey d : data) {
			layers.add(new ChunkLayer(d, ChunkLayerStyle.DEFAULT));
		}
		return new MapView(id, Component.literal(id), spaceDim, layers);
	}

	private static final MapView NETHER = view("nether", DimKey.NETHER, DimKey.NETHER);
	private static final MapView OVERLAY = view("overlay", DimKey.OVERWORLD, DimKey.NETHER, DimKey.OVERWORLD);

	private static ChunkShape.Polygon poly(int... xz) {
		int[] xs = new int[xz.length / 2];
		int[] zs = new int[xz.length / 2];
		for (int i = 0; i < xs.length; i++) {
			xs[i] = xz[2 * i];
			zs[i] = xz[2 * i + 1];
		}
		return ChunkShape.polygon(xs, zs);
	}

	/** Un'azione d'area finta. */
	private record Fake(String id, boolean supportsShape) implements MapAction<AreaContext> {
		@Override
		public Component label(AreaContext ctx) {
			return Component.literal(id);
		}

		@Override
		public void execute(AreaContext ctx) {
		}
	}

	// ------------------------------------------------------------------ menu e contesto

	@Test
	void withAPolygonOnlyTheActionsThatSupportTheShapeAreShown() {
		ActionRegistry r = new ActionRegistry();
		r.registerArea(new Fake("t:rect_only", false));
		r.registerArea(new Fake("t:shape", true));
		ChunkShape.Polygon tri = poly(0, 0, 10, 0, 0, 10);
		assertEquals(List.of("t:shape"),
				r.available(new AreaContext(WORLD, NETHER, tri)).stream().map(MapAction::id).toList());
		assertEquals(List.of("t:rect_only", "t:shape"),
				r.available(new AreaContext(WORLD, NETHER, new ChunkRect(0, 0, 9, 9))).stream().map(MapAction::id)
						.toList());
	}

	@Test
	void theThreeAreaActionsSupportTheShape() {
		assertTrue(new ScreenshotAction().supportsShape());
		assertTrue(new NavActions.AreaScanAction().supportsShape());
		assertTrue(new NavActions.TrailScanAction().supportsShape());
		assertFalse(new Fake("t:default", false).supportsShape());
		MapAction<AreaContext> plain = new MapAction<>() {
			@Override
			public String id() {
				return "t:plain";
			}

			@Override
			public Component label(AreaContext ctx) {
				return Component.empty();
			}

			@Override
			public void execute(AreaContext ctx) {
			}
		};
		assertFalse(plain.supportsShape(), "di default un'azione non vede il poligono");
	}

	@Test
	void theContextKeepsTheBoundsOfTheShape() {
		ChunkShape.Polygon tri = poly(-4, 2, 6, 2, -4, 12);
		AreaContext ctx = new AreaContext(WORLD, NETHER, tri);
		assertEquals(tri.bounds(), ctx.rectInViewSpace());
		assertEquals(tri, ctx.shape());
		AreaContext rect = new AreaContext(WORLD, NETHER, new ChunkRect(0, 0, 3, 3));
		assertTrue(rect.shape().isRect());
		assertThrows(IllegalArgumentException.class,
				() -> new AreaContext(WORLD, NETHER, new ChunkRect(0, 0, 3, 3), tri));
	}

	// ------------------------------------------------------------------ scansione a righe

	@Test
	void theAreaScanOfAPolygonStaysInside() {
		ChunkShape.Polygon u = poly(0, 0, 10, 0, 10, 14, 30, 14, 30, 0, 40, 0, 40, 20, 0, 20);
		NavTask task = NavActions.areaScanTask(DimKey.OVERWORLD, u, 4, new BlockXZ(0, 0));
		assertFalse(task.waypoints().isEmpty());
		for (BlockXZ w : task.waypoints()) {
			assertTrue(u.contains(Math.floorDiv(w.x(), 16), Math.floorDiv(w.z(), 16)), w.toString());
		}
		ChunkRect rect = new ChunkRect(0, 0, 39, 19);
		assertEquals(NavActions.areaScanTask(DimKey.OVERWORLD, rect, 4, new BlockXZ(0, 0)).waypoints(),
				NavActions.areaScanTask(DimKey.OVERWORLD, ChunkShape.rect(rect), 4, new BlockXZ(0, 0)).waypoints());
	}

	/** WP-93: nella vista Nether la "U" ha gli stessi goal dell'Overworld, tutti dentro, con l'elytra. */
	@Test
	void theNetherAreaScanOfAPolygonIsTheOverworldOne() {
		ChunkShape.Polygon u = poly(0, 0, 10, 0, 10, 14, 30, 14, 30, 0, 40, 0, 40, 20, 0, 20);
		NavTask nether = NavActions.areaScanTask(DimKey.NETHER, u, 4, new BlockXZ(0, 0));
		assertEquals(NavTask.Mode.ELYTRA, nether.mode());
		assertEquals(NavActions.areaScanTask(DimKey.OVERWORLD, u, 4, new BlockXZ(0, 0)).waypoints(),
				nether.waypoints());
		for (BlockXZ w : nether.waypoints()) {
			assertTrue(u.contains(Math.floorDiv(w.x(), 16), Math.floorDiv(w.z(), 16)), w.toString());
		}
	}

	// ------------------------------------------------------------------ trail con la maschera

	private static TrailGridReader read(DimensionStore store, ChunkRect rect, TrailGridReader.Mask mask, int level,
			int edgeChunks, boolean fill) {
		TrailGridReader reader = new TrailGridReader(store, rect, mask, level, TRAIL_STATES, edgeChunks, fill);
		while (!reader.done()) {
			reader.readNext();
		}
		return reader;
	}

	private static DimensionStore allOld() {
		return TestSnapshots.readOnlyStore(DimKey.NETHER,
				key -> NavTrailScanTest.tile(key, (cx, cz) -> CellState.OLD));
	}

	@Test
	void inTheNetherViewTheCellsOutsideThePolygonAreEmpty() {
		// un triangolo che attraversa più tile, anche con coordinate negative
		ChunkShape.Polygon tri = poly(-300, -20, 280, -20, -300, 270);
		TrailGridReader.Mask mask = TrailGridReader.Mask.of(NETHER, tri);
		assertNotNull(mask);
		assertEquals(0, mask.extraShift());
		ChunkRect rect = TrailGridReader.netherRect(NETHER, tri.bounds());
		TrailGrid grid = read(allOld(), rect, mask, 0, 0, false).grid();
		long expected = 0;
		for (int z = 0; z < grid.height(); z++) {
			for (int x = 0; x < grid.width(); x++) {
				boolean in = tri.contains(rect.minX() + x, rect.minZ() + z);
				assertEquals(in, grid.get(x, z), x + "," + z);
				expected += in ? 1 : 0;
			}
		}
		assertEquals(tri.chunkCount(), expected);
		assertEquals(expected, grid.count());
	}

	@Test
	void inTheOverlayANetherCellIsInsideByItsCenterInOverworldChunks() {
		ChunkShape.Polygon tri = poly(0, 0, 800, 0, 0, 600); // chunk dell'Overworld
		TrailGridReader.Mask mask = TrailGridReader.Mask.of(OVERLAY, tri);
		assertNotNull(mask);
		assertEquals(3, mask.extraShift());
		ChunkRect rect = TrailGridReader.netherRect(OVERLAY, tri.bounds());
		assertEquals(new ChunkRect(0, 0, 99, 74), rect);
		TrailGrid grid = read(allOld(), rect, mask, 0, 0, false).grid();
		for (int z = 0; z < grid.height(); z++) {
			for (int x = 0; x < grid.width(); x++) {
				assertEquals(tri.cellContains(x, z, 3), grid.get(x, z), x + "," + z);
			}
		}
		assertTrue(grid.get(10, 10));
		assertFalse(grid.get(90, 70));
	}

	@Test
	void coarseLevelsMaskTheCellsToo() {
		ChunkShape.Polygon tri = poly(0, 0, 400, 0, 0, 400);
		TrailGridReader.Mask mask = TrailGridReader.Mask.of(NETHER, tri);
		ChunkRect rect = tri.bounds();
		TrailGrid grid = read(allOld(), rect, mask, 2, 0, false).grid();
		for (int z = 0; z < grid.height(); z++) {
			for (int x = 0; x < grid.width(); x++) {
				assertEquals(tri.cellContains(grid.originX() + x, grid.originZ() + z, 2), grid.get(x, z), x + "," + z);
			}
		}
	}

	@Test
	void aRectangleHasNoMaskAndTheSameGrid() {
		assertNull(TrailGridReader.Mask.of(NETHER, ChunkShape.rect(new ChunkRect(0, 0, 9, 9))));
		ChunkRect rect = new ChunkRect(-300, -20, 280, 270);
		ChunkShape.Polygon same = poly(-300, -20, 281, -20, 281, 271, -300, 271);
		TrailGrid a = NavTrailScanTest.read(NavTrailScanTest.store(), rect, 0);
		TrailGridReader b = new TrailGridReader(NavTrailScanTest.store(), rect, TrailGridReader.Mask.of(NETHER, same), 0,
				TRAIL_STATES, 0, false);
		while (!b.done()) {
			b.readNext();
		}
		for (int z = 0; z < a.height(); z++) {
			for (int x = 0; x < a.width(); x++) {
				assertEquals(a.get(x, z), b.grid().get(x, z));
			}
		}
	}

	@Test
	void newChunksOutsideThePolygonStillExcludeTheEdge() {
		// OLD ovunque tranne la colonna 50, NEW: fuori dal poligono (x < 50 per z < 50, poi fino a 100)
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.NETHER, key -> NavTrailScanTest.tile(key,
				(cx, cz) -> cx == 50 ? CellState.NEW : CellState.OLD));
		ChunkShape.Polygon l = poly(0, 0, 50, 0, 50, 50, 100, 50, 100, 100, 0, 100);
		TrailGridReader reader = read(store, l.bounds(), TrailGridReader.Mask.of(NETHER, l), 0, 1, false);
		TrailGrid grid = reader.grid();
		assertTrue(grid.get(49, 10), "accanto al NEW, prima dell'esclusione");
		grid.excludeNearNew(reader.edgeCells());
		assertFalse(grid.get(49, 10), "il NEW della colonna 50, fuori dal poligono, esclude il bordo");
		assertTrue(grid.get(48, 10));
		assertFalse(grid.get(70, 10), "fuori dal poligono");
		assertTrue(grid.get(70, 60));
	}

	@Test
	void theFilledCellsOutsideThePolygonAreRemoved() {
		// trail verticale (colonne 20..25) tra fasce NEW con un buco nelle righe 40..49, come in NavTrailFillTest
		DimensionStore store = TestSnapshots.readOnlyStore(DimKey.NETHER, key -> NavTrailScanTest.tile(key, (cx, cz) -> {
			if (cx < 0 || cx > 49 || cz < 0 || cz > 99 || (cz >= 40 && cz < 50)) {
				return CellState.EMPTY;
			}
			return cx >= 20 && cx <= 25 ? CellState.OLD : CellState.NEW;
		}));
		// lo stesso rettangolo come poligono: lo stesso riempimento
		ChunkShape.Polygon whole = poly(0, 0, 50, 0, 50, 100, 0, 100);
		TrailGridReader a = read(store, whole.bounds(), TrailGridReader.Mask.of(NETHER, whole), 0, 0, true);
		TrailScanJob.Scan sa = TrailScanJob.plan(a, TrailGapFiller.DEFAULT_RADIUS, 12, new BlockXZ(0, 0));
		TrailGapFiller.Result fa = sa.fill();
		assertNotNull(fa);
		assertTrue(fa.oldCount() > 0, "il buco si riempie");
		// un poligono che lascia fuori le colonne 23..49 delle righe 30..59
		ChunkShape.Polygon notch = poly(0, 0, 50, 0, 50, 30, 23, 30, 23, 60, 50, 60, 50, 100, 0, 100);
		TrailGridReader b = read(store, notch.bounds(), TrailGridReader.Mask.of(NETHER, notch), 0, 0, true);
		TrailScanJob.Scan sb = TrailScanJob.plan(b, TrailGapFiller.DEFAULT_RADIUS, 12, new BlockXZ(0, 0));
		TrailGapFiller.Result fb = sb.fill();
		assertNotNull(fb);
		long old = 0;
		for (int z = 0; z < fb.height(); z++) {
			for (int x = 0; x < fb.width(); x++) {
				if (!notch.contains(x, z)) {
					assertFalse(fb.isOld(x, z), "OLD presunta fuori " + x + "," + z);
					assertFalse(fb.isNew(x, z), "NEW presunta fuori " + x + "," + z);
					assertFalse(b.grid().get(x, z), "bersaglio fuori " + x + "," + z);
				}
				old += fb.isOld(x, z) ? 1 : 0;
			}
		}
		assertEquals(old, fb.oldCount());
	}

	@Test
	void theMaskRowsOfTheBitsFollowTheSpans() {
		long[] bits = TrailGridReader.rowMask(new int[] {-5, 2, 10, 70, 200, 300}, 0, 100, 2);
		for (int x = 0; x < 128; x++) {
			boolean in = x <= 2 || x >= 10 && x <= 70;
			assertEquals(in, (bits[x >>> 6] & (1L << x)) != 0, "colonna " + x);
		}
	}
}
