package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;

import org.junit.jupiter.api.Test;

import java.util.Random;

class HoverHighlightTest {
	private final ViewManager views = new ViewManager();

	/** Viewport 200×100, scala della GUI 1, centro in (0, 0): il chunk {@code c} sta in {@code [100 + c·ppc, …)}. */
	private static Camera camera(double ppc) {
		Camera c = new Camera();
		c.setViewport(200, 100, 1);
		c.centerOn(0, 0);
		c.setPixelsPerChunk(ppc);
		return c;
	}

	private static HoverHighlight.Cell cell(Camera cam, MapView view, DimKey player, double mx, double my) {
		return HoverHighlight.compute(false, false, cam, view, player, mx, my);
	}

	@Test
	void singleDimensionViewsHighlightTheirChunk() {
		Camera cam = camera(4);
		for (DimKey dim : new DimKey[] {DimKey.OVERWORLD, DimKey.NETHER, DimKey.END, new DimKey("mod:custom")}) {
			MapView view = views.viewFor(dim);
			// x = 100 + 4·3 + 1 → chunk 3; y = 50 + 4·5 + 2 → chunk 5. La dimensione del giocatore non conta.
			for (DimKey player : new DimKey[] {DimKey.OVERWORLD, DimKey.NETHER, DimKey.END}) {
				HoverHighlight.Cell c = cell(cam, view, player, 113, 72);
				assertNotNull(c, dim.id());
				assertEquals(new ChunkRect(3, 5, 3, 5), c.chunks(), dim.id());
				assertEquals(112, c.x0());
				assertEquals(116, c.x1());
				assertEquals(70, c.y0());
				assertEquals(74, c.y1());
			}
		}
	}

	@Test
	void drawModeHighlightsTheOverworldChunkInTheOverlayEvenFromTheNether() {
		// WP-95: in modalità disegno si disegna sui chunk OW, quindi la cella evidenziata è il chunk OW
		Camera cam = camera(2);
		MapView overlay = views.overlay();
		for (DimKey player : new DimKey[] {DimKey.NETHER, DimKey.OVERWORLD, DimKey.END}) {
			HoverHighlight.Cell c = HoverHighlight.compute(false, false, true, cam, overlay, player, 100 + 2 * 13 + 1,
					50 + 2 * 2 + 1);
			assertNotNull(c, player.id());
			assertEquals(new ChunkRect(13, 2, 13, 2), c.chunks(), player.id());
		}
		// fuori dalla modalità resta il chunk del Nether
		assertEquals(new ChunkRect(8, 0, 15, 7), HoverHighlight.compute(false, false, false, cam, overlay,
				DimKey.NETHER, 100 + 2 * 13 + 1, 50 + 2 * 2 + 1).chunks());
		// nella vista di una dimensione la modalità non cambia nulla
		assertEquals(new ChunkRect(13, 2, 13, 2), HoverHighlight.compute(false, false, true, cam,
				views.viewFor(DimKey.NETHER), DimKey.NETHER, 100 + 2 * 13 + 1, 50 + 2 * 2 + 1).chunks());
	}

	@Test
	void overlayFromTheNetherHighlightsTheNetherChunk() {
		Camera cam = camera(2);
		MapView overlay = views.overlay();
		// Chunk OW (13, 2) → chunk Nether (1, 0) → chunk OW 8..15 × 0..7.
		HoverHighlight.Cell c = cell(cam, overlay, DimKey.NETHER, 100 + 2 * 13 + 1, 50 + 2 * 2 + 1);
		assertNotNull(c);
		assertEquals(new ChunkRect(8, 0, 15, 7), c.chunks());
		assertEquals(100 + 16, c.x0());
		assertEquals(100 + 32, c.x1());
		assertEquals(50, c.y0());
		assertEquals(50 + 16, c.y1());
		// Negativi: chunk OW (−1, −9) → chunk Nether (−1, −2) → −8..−1 × −16..−9.
		c = cell(cam, overlay, DimKey.NETHER, 100 - 1, 50 - 2 * 9 + 1);
		assertEquals(new ChunkRect(-8, -16, -1, -9), c.chunks());
		// Sempre 8×8 e allineato ai multipli di 8.
		Random r = new Random(24);
		for (int i = 0; i < 1000; i++) {
			double mx = r.nextDouble() * 200;
			double my = r.nextDouble() * 100;
			ChunkRect rect = cell(cam, overlay, DimKey.NETHER, mx, my).chunks();
			assertEquals(8, rect.width());
			assertEquals(8, rect.height());
			assertEquals(0, Math.floorMod(rect.minX(), 8));
			assertEquals(0, Math.floorMod(rect.minZ(), 8));
		}
	}

	@Test
	void overlayFromOverworldOrEndHighlightsTheOverworldChunk() {
		Camera cam = camera(2);
		MapView overlay = views.overlay();
		for (DimKey player : new DimKey[] {DimKey.OVERWORLD, DimKey.END, new DimKey("mod:custom"), null}) {
			HoverHighlight.Cell c = cell(cam, overlay, player, 100 + 2 * 13 + 1, 50 - 2 * 3 + 1);
			assertNotNull(c);
			assertEquals(new ChunkRect(13, -3, 13, -3), c.chunks(), String.valueOf(player));
			assertEquals(126, c.x0());
			assertEquals(128, c.x1() - 1); // 2 px < 3: quadrato di 3 px centrato (vedi minimumSize)
		}
	}

	@Test
	void negativeCoordinatesUseFloor() {
		Camera cam = camera(4);
		MapView ow = views.viewFor(DimKey.OVERWORLD);
		// Un quarto di chunk a sinistra/sopra dell'origine: chunk −1, non 0 (troncamento).
		HoverHighlight.Cell c = cell(cam, ow, DimKey.OVERWORLD, 99, 49);
		assertEquals(new ChunkRect(-1, -1, -1, -1), c.chunks());
		assertEquals(96, c.x0());
		assertEquals(100, c.x1());
		// Lontano dall'origine.
		cam.centerOn(-1000.75, -0.25);
		c = cell(cam, ow, DimKey.OVERWORLD, 100, 50);
		assertEquals(new ChunkRect(-1001, -1, -1001, -1), c.chunks());
		// Nell'overlay dal Nether: chunk OW −1001 → Nether −126 → −1008..−1001.
		c = cell(cam, views.overlay(), DimKey.NETHER, 100, 50);
		assertEquals(new ChunkRect(-1008, -8, -1001, -1), c.chunks());
	}

	@Test
	void minimumSizeIsThreePixelsCenteredOnTheCell() {
		Camera cam = camera(0.5);
		MapView ow = views.viewFor(DimKey.OVERWORLD);
		// Chunk 10 a 0,5 px per chunk: [105, 105,5), centro 105,25 → quadrato 104..107.
		HoverHighlight.Cell c = cell(cam, ow, DimKey.OVERWORLD, 105.2, 50.2);
		assertEquals(new ChunkRect(10, 0, 10, 0), c.chunks());
		assertEquals(HoverHighlight.MIN_SIZE_PX, c.width());
		assertEquals(HoverHighlight.MIN_SIZE_PX, c.height());
		assertEquals(104, c.x0());
		assertEquals(49, c.y0());
		// Al massimo zoom-out resta di 3 px, anche nell'overlay dal Nether (8 chunk = 1/32 px).
		cam.setPixelsPerChunk(1e-9);
		c = cell(cam, views.overlay(), DimKey.NETHER, 150, 20);
		assertEquals(3, c.width());
		assertEquals(3, c.height());
		assertTrue(Math.abs((c.x0() + c.x1()) / 2.0 - cam.chunkToScreenX(c.chunks().minX() + 4.0)) <= 1);
		// Una cella di 3 px o più non si allarga: Nether ×8 a 0,5 px per chunk = 4 px.
		cam.setPixelsPerChunk(0.5);
		c = cell(cam, views.overlay(), DimKey.NETHER, 101, 51);
		assertEquals(new ChunkRect(0, 0, 7, 7), c.chunks());
		assertEquals(100, c.x0());
		assertEquals(104, c.x1());
	}

	@Test
	void hiddenWhileDraggingWithPopupOrOutside() {
		Camera cam = camera(4);
		MapView ow = views.viewFor(DimKey.OVERWORLD);
		assertNotNull(HoverHighlight.compute(false, false, cam, ow, DimKey.OVERWORLD, 10, 10));
		assertNull(HoverHighlight.compute(true, false, cam, ow, DimKey.OVERWORLD, 10, 10), "trascinamento");
		assertNull(HoverHighlight.compute(false, true, cam, ow, DimKey.OVERWORLD, 10, 10), "popup aperto");
		assertNull(HoverHighlight.compute(false, false, cam, ow, DimKey.OVERWORLD, -1, 10));
		assertNull(HoverHighlight.compute(false, false, cam, ow, DimKey.OVERWORLD, 200, 10));
		assertNull(HoverHighlight.compute(false, false, cam, ow, DimKey.OVERWORLD, 10, 100));
		assertNull(HoverHighlight.compute(false, false, cam, ow, DimKey.OVERWORLD, Double.NaN, 10));
	}

	@Test
	void sameCellAsTheInfoBarAndTheContextMenu() {
		// Stessa formula di MapHud.drawInfoBar e MapActions (floor delle conversioni della camera; Nether floorDiv 8).
		Random r = new Random(7);
		Camera cam = new Camera();
		cam.setViewport(854, 480, 2);
		for (int i = 0; i < 2000; i++) {
			cam.centerOn((r.nextDouble() - 0.5) * 2e6, (r.nextDouble() - 0.5) * 2e6);
			cam.setPixelsPerChunk(Math.pow(2, r.nextDouble() * 14 - 9));
			double mx = r.nextDouble() * 854;
			double my = r.nextDouble() * 480;
			int cx = (int) Math.floor(cam.screenToChunkX(mx));
			int cz = (int) Math.floor(cam.screenToChunkZ(my));
			assertEquals(new ChunkRect(cx, cz, cx, cz),
					cell(cam, views.viewFor(DimKey.NETHER), DimKey.NETHER, mx, my).chunks());
			ChunkRect nether = cell(cam, views.overlay(), DimKey.NETHER, mx, my).chunks();
			assertEquals(DimTransform.overworldToNether(cx), nether.minX() / 8);
			assertEquals(DimTransform.overworldToNether(cz), nether.minZ() / 8);
			assertTrue(nether.contains(cx, cz));
		}
	}
}
