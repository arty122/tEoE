package com.teoe.map.select;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.ChunkShape;
import com.teoe.map.view.Camera;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * L'etichetta delle dimensioni della selezione resta dentro lo schermo anche con un'area più grande (WP-78). Il
 * riempimento del poligono (WP-84): righe dei chunk da vicino, righe di schermo da lontano, sempre dentro lo schermo e
 * senza sovrapposizioni; il ritaglio dei lati.
 */
class AreaSelectionTest {
	private static final int LINE = 9;
	private static final int H = 600;
	private static final int W = 800;

	@Test
	void labelGoesAboveWhenThereIsRoom() {
		assertEquals(100 - LINE - 3, AreaSelection.labelY(100, 200, LINE, H));
	}

	@Test
	void labelGoesBelowWhenTheTopIsOffScreen() {
		assertEquals(203, AreaSelection.labelY(-2, 200, LINE, H));
		assertEquals(203, AreaSelection.labelY(5, 200, LINE, H));
	}

	@Test
	void labelGoesInsideWhenTheAreaCoversTheScreen() {
		assertEquals(4, AreaSelection.labelY(-2, H + 2, LINE, H));
		assertEquals(14, AreaSelection.labelY(10, H + 2, LINE, H));
	}

	@Test
	void labelStaysOnAVeryShortScreen() {
		assertEquals(2, AreaSelection.labelY(-2, 14, LINE, 12));
	}

	// ------------------------------------------------------------------ poligono (WP-84)

	private static Camera camera(double ppc, double cx, double cz) {
		Camera c = new Camera();
		c.setViewport(W, H, 1);
		c.setPixelsPerChunk(ppc);
		c.centerOn(cx, cz);
		return c;
	}

	/** I pixel coperti dal riempimento, controllando che stiano nello schermo e che nessuno sia coperto due volte. */
	private static boolean[][] fill(Camera cam, ChunkShape.Polygon p, List<int[]> rects) {
		boolean[][] px = new boolean[H][W];
		AreaSelection.fillRows(cam, p, W, H, (x0, y0, x1, y1) -> {
			rects.add(new int[] {x0, y0, x1, y1});
			assertTrue(x0 >= 0 && y0 >= 0 && x1 <= W && y1 <= H && x1 > x0 && y1 > y0, "dentro lo schermo");
			for (int y = y0; y < y1; y++) {
				for (int x = x0; x < x1; x++) {
					assertFalse(px[y][x], "pixel coperto due volte " + x + "," + y);
					px[y][x] = true;
				}
			}
		});
		return px;
	}

	@Test
	void closeUpTheFillCoversExactlyTheChunksInside() {
		// 4 px per chunk, il chunk (0, 0) in (400, 300)
		Camera cam = camera(4, 0, 0);
		ChunkShape.Polygon u = ChunkShape.polygon(new int[] {0, 3, 3, 7, 7, 10, 10, 0},
				new int[] {0, 0, 7, 7, 0, 0, 10, 10});
		List<int[]> rects = new ArrayList<>();
		boolean[][] px = fill(cam, u, rects);
		for (int cz = -2; cz < 12; cz++) {
			for (int cx = -2; cx < 12; cx++) {
				boolean in = u.contains(cx, cz);
				for (int dy = 0; dy < 4; dy++) {
					for (int dx = 0; dx < 4; dx++) {
						assertEquals(in, px[300 + 4 * cz + dy][400 + 4 * cx + dx], cx + "," + cz);
					}
				}
			}
		}
		assertEquals(7 * 2 + 3, rects.size(), "un rettangolo per intervallo per riga di chunk");
	}

	@Test
	void fromFarTheFillHasOneRowPerScreenPixel() {
		// 1/16 di px per chunk: un triangolo di 6400 chunk di lato sono 400 px
		Camera cam = camera(1.0 / 16, 0, 0);
		ChunkShape.Polygon tri = ChunkShape.polygon(new int[] {0, 6400, 0}, new int[] {0, 0, 6400});
		List<int[]> rects = new ArrayList<>();
		boolean[][] px = fill(cam, tri, rects);
		for (int[] r : rects) {
			assertEquals(1, r[3] - r[1], "una riga di schermo");
		}
		assertTrue(rects.size() <= 300, "al più una riga per riga di schermo visibile");
		assertTrue(px[310][410], "vicino all'angolo retto");
		assertFalse(px[590][790], "oltre l'ipotenusa");
	}

	@Test
	void aHugePolygonIsClippedToTheScreen() {
		Camera cam = camera(8, 0, 0);
		ChunkShape.Polygon big = ChunkShape.polygon(new int[] {-1_000_000, 1_000_000, 0},
				new int[] {-1_000_000, -1_000_000, 1_000_000});
		List<int[]> rects = new ArrayList<>();
		boolean[][] px = fill(cam, big, rects);
		assertTrue(px[0][400] && px[599][400], "copre lo schermo al centro");
		assertTrue(rects.size() <= H / 8 + 2, "una riga per riga di chunk visibile");
	}

	@Test
	void segmentsAreClippedToTheRectangle() {
		assertArrayEquals(new double[] {0, 5, 10, 5}, AreaSelection.clip(-10, 5, 20, 5, 0, 0, 10, 10), 1e-9);
		assertArrayEquals(new double[] {2, 2, 4, 4}, AreaSelection.clip(2, 2, 4, 4, 0, 0, 10, 10), 1e-9);
		assertNull(AreaSelection.clip(-5, -5, -1, 20, 0, 0, 10, 10));
		assertNull(AreaSelection.clip(20, 0, 20, 10, 0, 0, 10, 10));
	}
}
