package com.teoe.map.nav.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * L'esclusione del bordo delle trail (modifica del WP-19 del 2026-10-11, {@code navTrailEdgeExclusion}):
 * {@link TrailGrid#excludeNearNew} toglie i bersagli entro N passi a 4 vicini da una cella NEW, anche quelle del
 * margine; i bordi verso celle vuote restano. Le celle e il campione per la stima dell'angolo (WP-65).
 */
class TrailGridExclusionTest {
	/** Una trail verticale larga 5 (colonne 10..14) con new chunk ai lati (colonne 9 e 15), griglia 40 × 30. */
	private static TrailGrid wideTrailBetweenNew(int margin) {
		TrailGrid g = new TrailGrid(0, 0, 0, 40, 30, margin);
		for (int z = 0; z < 30; z++) {
			for (int x = 10; x <= 14; x++) {
				g.set(x, z);
			}
			g.setNew(9, z);
			g.setNew(15, z);
		}
		return g;
	}

	private static String columns(TrailGrid g) {
		StringBuilder sb = new StringBuilder();
		for (int x = 0; x < g.width(); x++) {
			boolean all = true;
			boolean any = false;
			for (int z = 0; z < g.height(); z++) {
				all &= g.get(x, z);
				any |= g.get(x, z);
			}
			assertEquals(all, any, "colonna " + x + " non uniforme");
			if (all) {
				sb.append(sb.isEmpty() ? "" : ",").append(x);
			}
		}
		return sb.toString();
	}

	@Test
	void aWideTrailBetweenNewChunksShrinksByNOnEachSide() {
		TrailGrid g0 = wideTrailBetweenNew(3);
		assertEquals(0, g0.excludeNearNew(0));
		assertEquals("10,11,12,13,14", columns(g0));

		TrailGrid g1 = wideTrailBetweenNew(3);
		assertEquals(2 * 30, g1.excludeNearNew(1));
		assertEquals("11,12,13", columns(g1));

		TrailGrid g2 = wideTrailBetweenNew(3);
		assertEquals(4 * 30, g2.excludeNearNew(2));
		assertEquals("12", columns(g2));

		TrailGrid g3 = wideTrailBetweenNew(3);
		assertEquals(5 * 30, g3.excludeNearNew(3));
		assertEquals("", columns(g3));
		assertEquals(0, g3.count());
	}

	@Test
	void edgesTowardsEmptyCellsAreKept() {
		TrailGrid g = new TrailGrid(0, 0, 0, 40, 30, 4);
		for (int z = 0; z < 30; z++) {
			for (int x = 10; x <= 14; x++) {
				g.set(x, z);
			}
			g.setNew(9, z); // new chunk solo a sinistra; a destra celle vuote (non viste)
		}
		g.excludeNearNew(4);
		assertEquals("14", columns(g), "il bordo verso le celle vuote resta");

		TrailGrid none = new TrailGrid(0, 0, 0, 40, 30, 4);
		for (int z = 0; z < 30; z++) {
			for (int x = 10; x <= 14; x++) {
				none.set(x, z);
			}
		}
		assertEquals(0, none.excludeNearNew(4), "nessun new chunk: niente da togliere");
		assertEquals(150, none.count());
	}

	@Test
	void diagonalNewChunksDoNotExcludeWithOneStep() {
		TrailGrid g = new TrailGrid(0, 0, 0, 20, 20, 2);
		g.set(10, 10);
		g.setNew(9, 9);
		g.setNew(11, 9);
		g.setNew(9, 11);
		g.setNew(11, 11);
		TrailGrid g2 = g.copy();
		assertEquals(0, g.excludeNearNew(1), "4 vicini: le diagonali sono a 2 passi");
		assertTrue(g.get(10, 10));
		assertEquals(1, g2.excludeNearNew(2));
		assertFalse(g2.get(10, 10));
	}

	@Test
	void newChunksInTheMarginExcludeTheInnerEdge() {
		TrailGrid g = new TrailGrid(100, 200, 0, 20, 10, 2);
		for (int z = 0; z < 10; z++) {
			for (int x = 0; x < 20; x++) {
				g.set(x, z);
			}
		}
		g.setNew(-1, 3); // appena fuori dal rettangolo, a ovest
		g.setNew(19, -2); // due righe sopra, nel margine
		assertTrue(g.isNew(-1, 3));
		assertFalse(g.isNew(0, 3));
		TrailGrid g2 = g.copy();
		assertEquals(1, g.excludeNearNew(1)); // solo (0, 3): il vicino del new chunk a nord è (19, -1), fuori
		assertFalse(g.get(0, 3));
		assertTrue(g.get(1, 3));
		assertTrue(g.get(19, 0), "a 2 passi dal new chunk del margine");
		// con 2 passi: (0,3) (1,3) (0,2) (0,4) da ovest, (19,0) da nord
		assertEquals(5, g2.excludeNearNew(2));
		assertFalse(g2.get(1, 3));
		assertFalse(g2.get(0, 2));
		assertFalse(g2.get(0, 4));
		assertFalse(g2.get(19, 0));
		assertTrue(g2.get(18, 0));
	}

	@Test
	void theExclusionIsTheManhattanBallAroundNewCells() {
		Random r = new Random(19);
		// larghezze a cavallo delle parole e un margine oltre 64 (scorrimento di parola nell'estrazione)
		int[][] shapes = {{130, 37, 5}, {64, 20, 1}, {63, 9, 3}, {200, 12, 70}, {1, 1, 2}, {65, 3, 16}};
		for (int[] shape : shapes) {
			int w = shape[0];
			int h = shape[1];
			int m = shape[2];
			TrailGrid base = new TrailGrid(-7, 3, 0, w, h, m);
			boolean[][] fresh = new boolean[h + 2 * m][w + 2 * m];
			for (int z = -m; z < h + m; z++) {
				for (int x = -m; x < w + m; x++) {
					double v = r.nextDouble();
					boolean inside = x >= 0 && x < w && z >= 0 && z < h;
					if (v < 0.01) {
						base.setNew(x, z);
						fresh[z + m][x + m] = true;
					} else if (inside && v < 0.6) {
						base.set(x, z);
					}
				}
			}
			for (int n = 0; n <= Math.min(m, 6); n++) {
				TrailGrid g = base.copy();
				long removed = g.excludeNearNew(n);
				long expectedRemoved = 0;
				for (int z = 0; z < h; z++) {
					for (int x = 0; x < w; x++) {
						if (!base.get(x, z)) {
							assertFalse(g.get(x, z));
							continue;
						}
						boolean near = false;
						for (int dz = -n; dz <= n && !near; dz++) {
							for (int dx = -(n - Math.abs(dz)); dx <= n - Math.abs(dz) && !near; dx++) {
								int fz = z + dz + m;
								int fx = x + dx + m;
								near = fz >= 0 && fz < h + 2 * m && fx >= 0 && fx < w + 2 * m && fresh[fz][fx];
							}
						}
						assertEquals(!near, g.get(x, z), w + "×" + h + " m" + m + " n" + n + " (" + x + ", " + z + ")");
						expectedRemoved += near ? 1 : 0;
					}
				}
				assertEquals(expectedRemoved, removed);
			}
		}
	}

	@Test
	void marginsAndStateChecks() {
		assertEquals(0, TrailGrid.marginCells(0, 0));
		assertEquals(1, TrailGrid.marginCells(1, 0));
		assertEquals(16, TrailGrid.marginCells(16, 0));
		assertEquals(1, TrailGrid.marginCells(1, 2));
		assertEquals(1, TrailGrid.marginCells(4, 2));
		assertEquals(2, TrailGrid.marginCells(5, 2));
		assertEquals(1, TrailGrid.marginCells(16, 4));
		assertThrows(IllegalArgumentException.class, () -> TrailGrid.marginCells(-1, 0));

		TrailGrid plain = new TrailGrid(0, 0, 0, 10, 10);
		assertEquals(0, plain.margin());
		assertThrows(IllegalStateException.class, () -> plain.setNew(0, 0));
		plain.set(3, 3);
		assertEquals(0, plain.excludeNearNew(5), "senza piano NEW non si toglie nulla");
		assertEquals(1, plain.count());

		TrailGrid g = TrailGrid.covering(new ChunkRect(0, 0, 9, 9), 0, 2);
		assertEquals(2, g.margin());
		g.setNew(-2, 11);
		assertThrows(IndexOutOfBoundsException.class, () -> g.setNew(-3, 0));
		assertThrows(IndexOutOfBoundsException.class, () -> g.setNew(0, 12));
		assertThrows(IllegalArgumentException.class, () -> g.excludeNearNew(-1));
		g.excludeNearNew(1);
		assertThrows(IllegalStateException.class, () -> g.isNew(0, 0), "il piano NEW si libera dopo l'esclusione");

		// il margine conta nel limite di celle
		assertTrue(TrailGrid.fits(23_170, 23_170));
		assertThrows(IllegalArgumentException.class, () -> new TrailGrid(0, 0, 0, 23_170, 23_170, 1));
		assertThrows(IllegalArgumentException.class, () -> new TrailGrid(0, 0, 0, 10, 10, -1));
	}

	@Test
	void withoutExclusionThePlanIsUnchanged() {
		// la stessa trail con e senza il piano NEW (vuoto) dà lo stesso percorso
		TrailGrid a = new TrailGrid(0, 0, 0, 300, 200);
		TrailGrid b = new TrailGrid(0, 0, 0, 300, 200, 3);
		for (int x = 0; x < 300; x++) {
			int z = 50 + x / 3;
			for (int dz = 0; dz < 3; dz++) {
				a.set(x, z + dz);
				b.set(x, z + dz);
			}
		}
		assertEquals(0, b.excludeNearNew(3));
		BlockXZ start = new BlockXZ(0, 0);
		assertEquals(TrailLinePlanner.plan(a, 12, start), TrailLinePlanner.plan(b, 12, start));
	}

	@Test
	void aTrailFullyExcludedGivesAnEmptyPlan() {
		TrailGrid g = new TrailGrid(0, 0, 0, 200, 60, 3);
		for (int x = 0; x < 200; x++) {
			for (int z = 20; z <= 24; z++) {
				g.set(x, z);
			}
			g.setNew(x, 19);
			g.setNew(x, 25);
		}
		BlockXZ start = new BlockXZ(0, 0);
		TrailGrid g1 = g.copy();
		g1.excludeNearNew(1);
		TrailLinePlanner.Plan p1 = TrailLinePlanner.plan(g1, 12, start);
		assertFalse(p1.isEmpty(), "con N = 1 restano 3 righe");
		g.excludeNearNew(3);
		assertTrue(TrailLinePlanner.plan(g, 12, start).isEmpty(), "con N = 3 la trail sparisce");
	}

	/** WP-27: le OLD presunte diventano bersagli, le NEW presunte celle NEW che escludono come le vere. */
	@Test
	void presumedCellsAreAddedBeforeTheExclusion() {
		int w = 70;
		int h = 3;
		int wpr = (w + 63) >>> 6;
		long[] old = new long[wpr * h];
		long[] nw = new long[wpr * h];
		for (int x = 60; x < 66; x++) {
			old[wpr + (x >>> 6)] |= 1L << x; // riga 1, colonne 60..65 (a cavallo di due parole)
		}
		nw[wpr + 1] |= 1L << (66 - 64); // riga 1, colonna 66
		TrailGapFiller.Result fill = new TrailGapFiller.Result(w, h, null, 0, old, nw, 6, 1, 0);

		TrailGrid g = new TrailGrid(0, 0, 0, w, h, 1);
		g.set(59, 1);
		g.addFilled(fill);
		assertEquals(7, g.count());
		assertTrue(g.get(63, 1));
		assertTrue(g.isNew(66, 1));
		assertFalse(g.get(66, 1), "una NEW presunta non è un bersaglio");
		assertEquals(1, g.excludeNearNew(1), "la colonna 65 accanto alla NEW presunta");
		assertFalse(g.get(65, 1));

		TrailGrid plain = new TrailGrid(0, 0, 0, w, h);
		plain.addFilled(fill); // senza piano NEW le NEW presunte non servono
		assertEquals(6, plain.count());
		assertThrows(IllegalArgumentException.class, () -> new TrailGrid(0, 0, 0, w + 1, h).addFilled(fill));
		assertThrows(IllegalArgumentException.class, () -> new TrailGrid(0, 0, 1, w, h).addFilled(fill));
	}

	// ------------------------------------------------------------------ stima dell'angolo (WP-65)

	@Test
	void theCellsOfTheAngleAreTheFinalTargetsAndTheNewCellsNotDilated() {
		TrailGrid g = wideTrailBetweenNew(2);
		g.setNew(-1, 3); // nel margine: fuori dal rettangolo non conta
		assertEquals(TrailAngle.TRAIL, g.angleClass(10, 5));
		assertEquals(TrailAngle.OTHER, g.angleClass(9, 5));
		assertEquals(TrailAngle.UNKNOWN, g.angleClass(5, 5));
		assertEquals(TrailAngle.UNKNOWN, g.angleClass(-1, 3));
		assertEquals(TrailAngle.UNKNOWN, g.angleClass(40, 5));
		g.excludeNearNew(2);
		assertEquals(TrailAngle.UNKNOWN, g.angleClass(10, 5), "un bersaglio tolto non è più noto");
		assertEquals(TrailAngle.TRAIL, g.angleClass(12, 5));
		assertEquals(TrailAngle.OTHER, g.angleClass(9, 5), "il NEW resta dopo l'esclusione");
		assertEquals(TrailAngle.UNKNOWN, g.angleClass(8, 5), "e non si dilata");
		assertEquals(TrailAngle.OTHER, g.copy().angleClass(15, 5));
	}

	@Test
	void theNewCellsOfTheAngleDoNotExcludeAndNeedNoMargin() {
		TrailGrid g = new TrailGrid(0, 0, 0, 10, 10);
		g.set(3, 3);
		g.setSeenNew(4, 3);
		assertEquals(TrailAngle.OTHER, g.angleClass(4, 3));
		assertEquals(0, g.excludeNearNew(1));
		assertTrue(g.get(3, 3));
		assertThrows(IndexOutOfBoundsException.class, () -> g.setSeenNew(10, 0));
	}

	@Test
	void presumedNewCellsCountForTheAngleWithAndWithoutAMargin() {
		TrailGapFiller.Cells cells = new TrailGapFiller.Cells(30, 30);
		for (int z = 0; z < 30; z++) {
			for (int x = 0; x < 30; x++) {
				if (z != 15) { // un buco in mezzo: la riga 15 si riempie
					cells.set(x, z, x < 15 ? TrailGapFiller.OLD : TrailGapFiller.NEW);
				}
			}
		}
		TrailGapFiller.Result fill = TrailGapFiller.fill(cells);
		for (int margin : new int[] {0, 1}) {
			TrailGrid g = new TrailGrid(0, 0, 0, 30, 30, margin);
			g.addFilled(fill);
			assertEquals(TrailAngle.TRAIL, g.angleClass(5, 15));
			assertEquals(TrailAngle.OTHER, g.angleClass(25, 15));
		}
	}

	@Test
	void theSampleTakesEveryTargetUnderTheLimitAndAFixedStrideOver() {
		TrailGrid g = new TrailGrid(3, -4, 1, 100, 100);
		Random rnd = new Random(65);
		List<Long> targets = new ArrayList<>();
		for (int z = 0; z < 100; z++) {
			for (int x = 0; x < 100; x++) {
				if (rnd.nextInt(3) == 0) {
					g.set(x, z);
					targets.add((long) z << 32 | x);
				}
			}
		}
		int n = targets.size();
		for (int limit : new int[] {n, n + 1, n - 1, n / 2, n / 3, 100, 7, 1}) {
			TrailGrid.Sample s = g.sampleTargets(limit);
			int stride = (n + limit - 1) / limit;
			assertEquals((n + stride - 1) / stride, s.count());
			assertTrue(s.count() <= limit);
			assertEquals(n, s.targets());
			for (int i = 0; i < s.count(); i++) {
				assertEquals(targets.get(i * stride), (long) s.zs()[i] << 32 | s.xs()[i], "voce " + i);
			}
		}
		assertEquals(0, new TrailGrid(0, 0, 0, 5, 5).sampleTargets(10).count());
		assertThrows(IllegalArgumentException.class, () -> g.sampleTargets(0));
	}
}
