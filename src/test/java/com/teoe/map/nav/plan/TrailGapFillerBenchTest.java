package com.teoe.map.nav.plan;

import com.teoe.map.nav.plan.TrailGapFiller.Cells;
import com.teoe.map.nav.plan.TrailGapFiller.Mode;
import com.teoe.map.nav.plan.TrailGapFiller.Result;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tempo di {@link TrailGapFiller} (WP-27), da cui viene {@link TrailGapFiller#MAX_FILL_CELLS}. Due ingressi:
 * <ul>
 * <li><b>mosaico</b>: le 4 immagini di prova ripetute fino al lato dato (trail reali con i loro buchi, il caso
 * d'uso);</li>
 * <li><b>perimetro</b>: un anello esplorato largo 40 chunk con trail verticali attorno a un interno mai visto (il caso
 * peggiore: l'interno è un buco chiuso, ogni cella cerca lontano).</li>
 * </ul>
 * Con il raggio di default; il mosaico al limite si misura anche con raggi più grandi ({@code navTrailFillRadius},
 * WP-57). Ogni misura con le due modalità (WP-103, {@link Mode}).
 * Migliore di due esecuzioni dopo un riscaldamento. {@code @Tag("bench")}: gira con {@code ./gradlew benchTest}.
 */
@Tag("bench")
class TrailGapFillerBenchTest {
	/** Il tempo massimo accettato al limite, sul mosaico. */
	static final long MAX_MILLIS = 60_000;
	/** Il tempo massimo accettato al limite nel caso peggiore (perimetro), solo contro le regressioni. */
	static final long MAX_MILLIS_WORST = 300_000;

	@Test
	void mosaicOfTheTestImages() throws IOException {
		int limitSide = (int) Math.sqrt((double) TrailGapFiller.MAX_FILL_CELLS);
		for (int side : new int[]{512, 1024, 2048, limitSide}) {
			Cells cells = mosaic(side);
			for (Mode mode : Mode.values()) {
				long ms = best(cells, "mosaico " + side, TrailGapFiller.DEFAULT_RADIUS, mode);
				if (side == limitSide) {
					assertTrue(ms < MAX_MILLIS, "mosaico al limite, " + mode + ": " + ms + " ms");
				}
			}
		}
	}

	/** WP-57: il mosaico al limite con raggi più grandi del default. */
	@Test
	void mosaicAtTheLimitWithLargerRadii() throws IOException {
		Cells cells = mosaic((int) Math.sqrt((double) TrailGapFiller.MAX_FILL_CELLS));
		for (int r : new int[]{32, TrailGapFiller.MAX_RADIUS}) {
			for (Mode mode : Mode.values()) {
				long ms = best(cells, "mosaico al limite", r, mode);
				assertTrue(ms < MAX_MILLIS, "mosaico al limite, raggio " + r + ", " + mode + ": " + ms + " ms");
			}
		}
	}

	/** Le righe di immagini: ogni immagine ripetuta in orizzontale, le quattro alternate in verticale. */
	private static Cells mosaic(int side) throws IOException {
		BufferedImage[] tiles = new BufferedImage[4];
		for (int i = 0; i < 4; i++) {
			tiles[i] = TrailGapFillerTest.image((i + 1) + "input.png");
		}
		Cells cells = new Cells(side, side);
		int z = 0;
		int row = 0;
		while (z < side) {
			BufferedImage img = tiles[row++ % 4];
			for (int dz = 0; dz < img.getHeight() && z + dz < side; dz++) {
				for (int x = 0; x < side; x++) {
					cells.set(x, z + dz, TrailGapFillerTest.classOf(img.getRGB(x % img.getWidth(), dz)));
				}
			}
			z += img.getHeight();
		}
		return cells;
	}

	@Test
	void exploredRingAroundAnUnexploredInterior() {
		for (int side : new int[]{256, 512, 1024, 2048, (int) Math.sqrt((double) TrailGapFiller.MAX_FILL_CELLS)}) {
			Cells cells = new Cells(side, side);
			int ring = 40;
			for (int z = 0; z < side; z++) {
				for (int x = 0; x < side; x++) {
					boolean inRing = x < ring || z < ring || x >= side - ring || z >= side - ring;
					if (inRing) {
						cells.set(x, z, x % 20 < 6 ? TrailGapFiller.OLD : TrailGapFiller.NEW);
					}
				}
			}
			for (Mode mode : Mode.values()) {
				long ms = best(cells, "perimetro " + side, TrailGapFiller.DEFAULT_RADIUS, mode);
				if ((long) side * side == TrailGapFiller.MAX_FILL_CELLS) {
					assertTrue(ms < MAX_MILLIS_WORST, "perimetro al limite, " + mode + ": " + ms + " ms");
				}
			}
		}
	}

	private static long best(Cells cells, String name, int radius, Mode mode) {
		Result r = TrailGapFiller.fill(cells, radius, mode); // riscaldamento
		long best = Long.MAX_VALUE;
		for (int run = 0; run < 2; run++) {
			long s = System.nanoTime();
			r = TrailGapFiller.fill(cells, radius, mode);
			best = Math.min(best, (System.nanoTime() - s) / 1_000_000);
		}
		assertNotNull(r.angle());
		long cellsCount = (long) cells.width() * cells.height();
		System.out.printf("[WP-27] %s (%d celle), raggio %d, %s: %d ms (migliore di 2), angolo %d (%.2f), area %d, "
						+ "OLD presunte %d, NEW presunte %d, tolte dal ponte %d%n", name, cellsCount, radius, mode, best,
				r.angle().degrees(), r.angle().continuity(), r.area(), r.oldCount(), r.newCount(), r.bridged());
		return best;
	}
}
