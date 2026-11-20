package com.teoe.map.nav.plan;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link TrailAngle} (WP-47): la stima cella per cella dà lo stesso angolo e gli stessi conteggi di
 * {@link TrailGapFiller#estimateAngle} sugli stessi dati (sorgenti = tutte le celle OLD, fuori dalla griglia non noto);
 * le celle non note non contano.
 */
class TrailAngleTest {
	@Test
	void sameEstimateAsTheGapFillerOnRandomGrids() {
		Random rnd = new Random(2747);
		for (int round = 0; round < 40; round++) {
			int w = 1 + rnd.nextInt(90);
			int h = 1 + rnd.nextInt(90);
			TrailGapFiller.Cells cells = new TrailGapFiller.Cells(w, h);
			int pOld = rnd.nextInt(100);
			int pNew = rnd.nextInt(100);
			for (int z = 0; z < h; z++) {
				for (int x = 0; x < w; x++) {
					int r = rnd.nextInt(100);
					cells.set(x, z, r < pOld / 2 ? TrailGapFiller.OLD : r < (pOld + pNew) / 2 ? TrailGapFiller.NEW
							: TrailGapFiller.EMPTY);
				}
			}
			assertSame(cells, "giro " + round);
		}
	}

	@Test
	void sameEstimateAsTheGapFillerOnTheTestImages() throws IOException {
		for (int i = 1; i <= 4; i++) {
			BufferedImage img = TrailGapFillerTest.image(i + "input.png");
			TrailGapFiller.Cells cells = new TrailGapFiller.Cells(img.getWidth(), img.getHeight());
			for (int z = 0; z < img.getHeight(); z++) {
				for (int x = 0; x < img.getWidth(); x++) {
					cells.set(x, z, TrailGapFillerTest.classOf(img.getRGB(x, z)));
				}
			}
			assertSame(cells, "immagine " + i);
		}
	}

	@Test
	void unknownCellsDoNotCount() {
		// Una sorgente con una sola cella nota a 6 chunk lungo X: una coppia, a 0°, trail.
		TrailGapFiller.Angle a = TrailAngle.estimate(new int[]{0}, new int[]{0}, 1,
				(x, z) -> x == 6 && z == 0 ? TrailAngle.TRAIL : TrailAngle.UNKNOWN);
		assertNotNull(a);
		assertEquals(0, a.degrees());
		assertEquals(1, a.hits());
		assertEquals(1, a.pairs());
		assertNull(TrailAngle.estimate(new int[]{0}, new int[]{0}, 1, (x, z) -> TrailAngle.UNKNOWN));
		assertNull(TrailAngle.estimate(new int[0], new int[0], 0, (x, z) -> TrailAngle.TRAIL));
	}

	@Test
	void constantsAreThoseOfTheGapFiller() {
		assertEquals(TrailGapFiller.ANGLE_STEP, TrailAngle.STEP);
		assertEquals(TrailAngle.MAX_DISTANCE, TrailAngle.DISTANCES[TrailAngle.DISTANCES.length - 1]);
		assertEquals(TrailAngle.READS_PER_SOURCE, TrailAngle.ANGLES * TrailAngle.DISTANCES.length * 2);
	}

	private static void assertSame(TrailGapFiller.Cells cells, String what) {
		int w = cells.width();
		int h = cells.height();
		int n = 0;
		int[] xs = new int[w * h];
		int[] zs = new int[w * h];
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				if (cells.get(x, z) == TrailGapFiller.OLD) {
					xs[n] = x;
					zs[n] = z;
					n++;
				}
			}
		}
		TrailGapFiller.Angle bits = TrailGapFiller.estimateAngle(cells);
		TrailGapFiller.Angle perCell = TrailAngle.estimate(xs, zs, n, (x, z) -> {
			if (x < 0 || z < 0 || x >= w || z >= h) {
				return TrailAngle.UNKNOWN;
			}
			byte c = cells.get(x, z);
			return c == TrailGapFiller.EMPTY ? TrailAngle.UNKNOWN
					: c == TrailGapFiller.OLD ? TrailAngle.TRAIL : TrailAngle.OTHER;
		});
		assertEquals(bits, perCell, what);
	}
}
