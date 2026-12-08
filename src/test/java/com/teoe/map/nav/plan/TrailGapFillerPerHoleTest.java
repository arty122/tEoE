package com.teoe.map.nav.plan;

import com.teoe.map.nav.plan.TrailGapFiller.Cells;
import com.teoe.map.nav.plan.TrailGapFiller.Mode;
import com.teoe.map.nav.plan.TrailGapFiller.Result;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Il riempimento con l'angolo per buco e il ponte (WP-103, {@link Mode#PER_HOLE}): uguale a un riferimento diretto
 * (somme della finestra con le tabelle cumulative, confronto con tutte le celle note, ponte cella per cella, come la
 * variante {@code perBuco} con il ponte dell'esperimento {@code sim/exp/fill}); i casi del ponte; un incrocio di due
 * famiglie di trail; {@link Mode#GLOBAL} come prima.
 */
public class TrailGapFillerPerHoleTest {
	private static final int ANGLES = 36;

	// ---------------------------------------------------------------------------------------------------------------
	// Equivalenza con il riferimento

	@Test
	void perHoleEqualsTheReferenceOnRandomGrids() {
		Random rnd = new Random(103);
		for (int round = 0; round < 12; round++) {
			Cells cells = TrailGapFillerTest.randomBlobs(rnd, 20 + rnd.nextInt(70), 20 + rnd.nextInt(70));
			int radius = 1 + rnd.nextInt(20);
			Result got = TrailGapFiller.fill(cells, radius, Mode.PER_HOLE);
			if (got.angle() == null) {
				assertTrue(got.isEmpty(), "giro " + round);
				continue;
			}
			assertEquals(Mode.PER_HOLE, got.mode());
			Reference ref = reference(cells, radius, 1);
			assertArrayEquals(ref.cells, TrailGapFillerTest.generated(got), "giro " + round + " raggio " + radius);
			assertEquals(ref.bridged, got.bridged(), "giro " + round);
		}
	}

	/**
	 * Le trail parallele con le righe di volo nascoste e due famiglie incrociate, di dimensioni che non sono multipli
	 * dei blocchi di righe: stesse celle del riferimento.
	 */
	@Test
	void perHoleEqualsTheReferenceOnStripesAndCrossings() {
		for (int angle : new int[] {0, 30, 90, 135}) {
			Cells cells = TrailGapFillerTest.stripes(150, 290, angle, (x, z) -> z % 40 >= 24);
			assertSameAsReference(cells, 1, "strisce " + angle);
		}
		assertSameAsReference(crossing(140, 270), 1, "incrocio");
	}

	/** Le 4 immagini di prova: angoli dei buchi e ponte uguali al riferimento ovunque, la classe su un buco ogni 5. */
	@ParameterizedTest
	@ValueSource(ints = {1, 2, 3, 4})
	void perHoleEqualsTheReferenceOnTheTestImages(int image) throws IOException {
		Cells cells = TrailGapFillerTest.load(image + "input.png");
		Result got = TrailGapFiller.fill(cells, TrailGapFiller.DEFAULT_RADIUS, Mode.PER_HOLE);
		assertNotNull(got.angle());
		int w = cells.width();
		int h = cells.height();
		boolean[] area = TrailGapFiller.area(cells, TrailGapFiller.DEFAULT_RADIUS);
		byte[] cls = classes(cells);
		int global = got.angle().degrees() / 5;
		assertArrayEquals(referenceAngles(cls, w, h, area, global), TrailGapFiller.holeAngles(cls, w, h, area, global),
				"immagine " + image);
		Reference ref = reference(cells, TrailGapFiller.DEFAULT_RADIUS, 5);
		byte[] have = TrailGapFillerTest.generated(got);
		for (int i = 0; i < have.length; i++) {
			if (ref.checked[i]) {
				assertEquals(ref.cells[i], have[i], "immagine " + image + " cella " + i % w + "," + i / w);
			}
		}
		assertTrue(got.oldCount() > 0 && got.newCount() > 0, "immagine " + image);
	}

	private static void assertSameAsReference(Cells cells, int stride, String what) {
		Result got = TrailGapFiller.fill(cells, TrailGapFiller.DEFAULT_RADIUS, Mode.PER_HOLE);
		Reference ref = reference(cells, TrailGapFiller.DEFAULT_RADIUS, stride);
		assertArrayEquals(ref.cells, TrailGapFillerTest.generated(got), what);
		assertEquals(ref.bridged, got.bridged(), what);
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Ponte e direzioni

	/**
	 * Una trail est-ovest in alto, NEW sotto e ai lati, un buco grande in mezzo: con un angolo solo il verde scende dal
	 * fianco della trail nel buco; con il ponte no (sotto c'è il NEW), e le celle tolte si contano.
	 */
	@Test
	void theBridgeRemovesTonguesIntoAHoleClosedByNew() {
		Cells cells = new Cells(80, 80);
		for (int z = 0; z < 80; z++) {
			for (int x = 0; x < 80; x++) {
				boolean hole = z >= 20 && z < 60 && x >= 10 && x < 70;
				if (!hole) {
					cells.set(x, z, z >= 10 && z < 20 ? TrailGapFiller.OLD : TrailGapFiller.NEW);
				}
			}
		}
		Result global = TrailGapFiller.fill(cells, TrailGapFiller.DEFAULT_RADIUS, Mode.GLOBAL);
		Result perHole = TrailGapFiller.fill(cells, TrailGapFiller.DEFAULT_RADIUS, Mode.PER_HOLE);
		assertTrue(global.oldCount() > 100, "un angolo: OLD presunte " + global.oldCount());
		assertEquals(0, perHole.oldCount(), "con il ponte nessuna OLD presunta");
		assertTrue(perHole.bridged() > 0);
		assertEquals(global.oldCount() + global.newCount(), perHole.oldCount() + perHole.newCount(),
				"stesse celle riempite");
	}

	/** Una trail che attraversa una striscia mai vista: la sua continuazione resta OLD con il ponte. */
	@ParameterizedTest
	@ValueSource(ints = {0, 45, 90, 120})
	void aTrailCrossingAHiddenStripStaysOld(int angle) {
		int size = 160;
		Cells cells = new Cells(size, size);
		double rad = Math.toRadians(angle);
		double ux = Math.cos(rad);
		double uz = -Math.sin(rad);
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				double across = -(x - size / 2.0) * uz + (z - size / 2.0) * ux;
				// la striscia nascosta: verticale per la trail lungo X, altrimenti orizzontale
				boolean hidden = Math.abs(angle == 0 ? x - size / 2 : z - size / 2) < 8;
				if (!hidden) {
					cells.set(x, z, Math.abs(across) < 4 ? TrailGapFiller.OLD : TrailGapFiller.NEW);
				}
			}
		}
		Result r = TrailGapFiller.fill(cells, TrailGapFiller.DEFAULT_RADIUS, Mode.PER_HOLE);
		// il centro della trail dentro la striscia
		int onTrail = 0;
		int old = 0;
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				double across = -(x - size / 2.0) * uz + (z - size / 2.0) * ux;
				if (cells.get(x, z) == TrailGapFiller.EMPTY && Math.abs(across) < 1.5) {
					onTrail++;
					if (r.isOld(x, z)) {
						old++;
					}
				}
			}
		}
		assertTrue(onTrail > 10, "celle della trail nella striscia: " + onTrail);
		assertEquals(onTrail, old, "angolo " + angle);
	}

	/**
	 * Due famiglie di trail a 45° e 135° (a ~57 chunk l'una dall'altra) con le righe di volo nascoste: con un angolo
	 * solo una famiglia attraversa le strisce; per buco entrambe (IoU OLD sui buchi molto più alta). Limite noto: con
	 * trail incrociate a meno di ~30 chunk la finestra vede sempre due direzioni e per buco va peggio (GUIDE §19).
	 */
	@Test
	void crossingTrailsAreFilledInBothDirections() {
		int w = 240;
		int h = 240;
		byte[] truth = crossingTruth(w, h);
		Cells cells = new Cells(w, h);
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				if (z % 40 < 24) {
					cells.set(x, z, truth[z * w + x]);
				}
			}
		}
		double global = iou(cells, truth, TrailGapFiller.fill(cells, TrailGapFiller.DEFAULT_RADIUS, Mode.GLOBAL));
		double perHole = iou(cells, truth, TrailGapFiller.fill(cells, TrailGapFiller.DEFAULT_RADIUS, Mode.PER_HOLE));
		assertTrue(perHole > global + 0.15, "IoU un angolo " + global + ", per buco " + perHole);
	}

	@Test
	void globalIsTheFillOfBefore() throws IOException {
		Cells cells = TrailGapFillerTest.load("2input.png");
		Result before = TrailGapFiller.fill(cells, 20);
		Result global = TrailGapFiller.fill(cells, 20, Mode.GLOBAL);
		assertEquals(Mode.GLOBAL, before.mode());
		assertEquals(0, global.bridged());
		assertEquals(before.angle(), global.angle());
		assertArrayEquals(before.oldBits(), global.oldBits());
		assertArrayEquals(before.newBits(), global.newBits());
	}

	@Test
	void perHoleIsDeterministic() throws IOException {
		Cells cells = TrailGapFillerTest.load("4input.png");
		Result a = TrailGapFiller.fill(cells, TrailGapFiller.DEFAULT_RADIUS, Mode.PER_HOLE);
		Result b = TrailGapFiller.fill(cells, TrailGapFiller.DEFAULT_RADIUS, Mode.PER_HOLE);
		assertArrayEquals(a.oldBits(), b.oldBits());
		assertArrayEquals(a.newBits(), b.newBits());
		assertEquals(a.bridged(), b.bridged());
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Riferimento

	/** L'esito del riferimento: le classi generate e, con un passo, le celle confrontate. */
	record Reference(byte[] cells, boolean[] checked, long bridged) {
	}

	/**
	 * {@link Mode#PER_HOLE} senza scorciatoie: area dello script, angolo dei buchi da {@link #referenceAngles}, la cella
	 * nota più vicina con il confronto completo ({@link TrailGapFiller#nearestFull}) e il ponte cella per cella. Con
	 * {@code stride > 1} solo un buco ogni {@code stride} (gli altri restano {@code EMPTY} e non si confrontano).
	 */
	static Reference reference(Cells c, int radius, int stride) {
		int w = c.width();
		int h = c.height();
		byte[] cls = classes(c);
		byte[] out = new byte[w * h];
		boolean[] checked = new boolean[w * h];
		TrailGapFiller.Angle angle = TrailGapFiller.estimateAngle(c);
		if (angle == null) {
			return new Reference(out, checked, 0);
		}
		boolean[] area = TrailGapFillerTest.referenceArea(c, radius);
		byte[] holeAngle = referenceAngles(cls, w, h, area, angle.degrees() / 5);
		long bridged = 0;
		int holes = 0;
		for (int i = 0; i < cls.length; i++) {
			if (!area[i] || cls[i] != TrailGapFiller.EMPTY || holes++ % stride != 0) {
				continue;
			}
			int x = i % w;
			int z = i / w;
			int best = TrailGapFiller.nearestFull(cls, w, h, x, z, new TrailGapFiller.Metric(holeAngle[i] * 5));
			byte v = cls[best];
			if (v == TrailGapFiller.OLD && !referenceBridge(cls, w, h, x, z)) {
				v = TrailGapFiller.NEW;
				bridged++;
			}
			out[i] = v;
			checked[i] = true;
		}
		if (stride == 1) {
			for (int i = 0; i < checked.length; i++) {
				checked[i] = true;
			}
		}
		return new Reference(out, checked, bridged);
	}

	/**
	 * Gli angoli dei buchi come {@code windowAngles} dell'esperimento: continuità propria a 2..20 per ogni cella OLD,
	 * somme nella finestra di raggio 12 con tabelle cumulative, il migliore con un confronto tra rapporti in virgola
	 * mobile, almeno 8 coppie; gli altri {@code global}.
	 */
	static byte[] referenceAngles(byte[] cls, int w, int h, boolean[] area, int global) {
		int n = w * h;
		byte[] best = new byte[n];
		double[] bestC = new double[n];
		java.util.Arrays.fill(best, (byte) global);
		java.util.Arrays.fill(bestC, -1);
		for (int a = 0; a < ANGLES; a++) {
			double rad = Math.toRadians(a * 5);
			long[] hits = new long[n];
			long[] pairs = new long[n];
			for (int z = 0; z < h; z++) {
				for (int x = 0; x < w; x++) {
					if (cls[z * w + x] != TrailGapFiller.OLD) {
						continue;
					}
					for (int d = 2; d <= 20; d += 2) {
						int ox = (int) Math.round(Math.cos(rad) * d);
						int oz = (int) Math.round(-Math.sin(rad) * d);
						for (int sgn = -1; sgn <= 1; sgn += 2) {
							int xx = x + sgn * ox;
							int zz = z + sgn * oz;
							if (xx < 0 || zz < 0 || xx >= w || zz >= h || cls[zz * w + xx] == TrailGapFiller.EMPTY) {
								continue;
							}
							pairs[z * w + x]++;
							if (cls[zz * w + xx] == TrailGapFiller.OLD) {
								hits[z * w + x]++;
							}
						}
					}
				}
			}
			long[] sh = sat(hits, w, h);
			long[] sp = sat(pairs, w, h);
			for (int z = 0; z < h; z++) {
				for (int x = 0; x < w; x++) {
					int i = z * w + x;
					if (!area[i] || cls[i] != TrailGapFiller.EMPTY) {
						continue;
					}
					long p = box(sp, w, h, x, z, 12);
					if (p < 8) {
						continue;
					}
					double cc = (double) box(sh, w, h, x, z, 12) / p;
					if (cc > bestC[i] + 1e-12) {
						bestC[i] = cc;
						best[i] = (byte) a;
					}
				}
			}
		}
		// fuori dai buchi dell'area l'angolo non conta: come nella mod resta globale
		return best;
	}

	/** Il ponte per il buco {@code (x, z)}: lungo qualche angolo la prima cella nota da entrambe le parti è OLD. */
	static boolean referenceBridge(byte[] cls, int w, int h, int x, int z) {
		for (int a = 0; a < ANGLES; a++) {
			double rad = Math.toRadians(a * 5);
			boolean both = true;
			for (int sgn = -1; sgn <= 1 && both; sgn += 2) {
				boolean old = false;
				for (int k = 1; k <= 60; k++) {
					int xx = x + sgn * (int) Math.round(Math.cos(rad) * k);
					int zz = z + sgn * (int) Math.round(-Math.sin(rad) * k);
					if (xx < 0 || zz < 0 || xx >= w || zz >= h) {
						break;
					}
					byte v = cls[zz * w + xx];
					if (v != TrailGapFiller.EMPTY) {
						old = v == TrailGapFiller.OLD;
						break;
					}
				}
				both = old;
			}
			if (both) {
				return true;
			}
		}
		return false;
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Aiuti

	static byte[] classes(Cells c) {
		byte[] cls = new byte[c.width() * c.height()];
		for (int z = 0; z < c.height(); z++) {
			for (int x = 0; x < c.width(); x++) {
				cls[z * c.width() + x] = c.get(x, z);
			}
		}
		return cls;
	}

	private static long[] sat(long[] v, int w, int h) {
		long[] s = new long[(w + 1) * (h + 1)];
		for (int z = 0; z < h; z++) {
			long row = 0;
			for (int x = 0; x < w; x++) {
				row += v[z * w + x];
				s[(z + 1) * (w + 1) + x + 1] = s[z * (w + 1) + x + 1] + row;
			}
		}
		return s;
	}

	private static long box(long[] s, int w, int h, int x, int z, int r) {
		int x0 = Math.max(0, x - r);
		int z0 = Math.max(0, z - r);
		int x1 = Math.min(w, x + r + 1);
		int z1 = Math.min(h, z + r + 1);
		int ww = w + 1;
		return s[z1 * ww + x1] - s[z0 * ww + x1] - s[z1 * ww + x0] + s[z0 * ww + x0];
	}

	/** Due famiglie di trail a 45° e 135° (passo 80 in {@code x ± z}, larghe 6) su NEW. */
	static byte[] crossingTruth(int w, int h) {
		byte[] t = new byte[w * h];
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				boolean a = Math.floorMod(x + z, 80) < 6;
				boolean b = Math.floorMod(x - z, 80) < 6;
				t[z * w + x] = a || b ? TrailGapFiller.OLD : TrailGapFiller.NEW;
			}
		}
		return t;
	}

	/** {@link #crossingTruth} con le righe di volo nascoste (24 viste su 40). */
	static Cells crossing(int w, int h) {
		byte[] t = crossingTruth(w, h);
		Cells cells = new Cells(w, h);
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				if (z % 40 < 24) {
					cells.set(x, z, t[z * w + x]);
				}
			}
		}
		return cells;
	}

	/** L'IoU delle OLD sui buchi riempiti. */
	static double iou(Cells cells, byte[] truth, Result r) {
		long tp = 0;
		long union = 0;
		for (int z = 0; z < cells.height(); z++) {
			for (int x = 0; x < cells.width(); x++) {
				if (cells.get(x, z) != TrailGapFiller.EMPTY || !(r.isOld(x, z) || r.isNew(x, z))) {
					continue;
				}
				boolean t = truth[z * cells.width() + x] == TrailGapFiller.OLD;
				boolean p = r.isOld(x, z);
				if (t && p) {
					tp++;
				}
				if (t || p) {
					union++;
				}
			}
		}
		return union == 0 ? 1 : (double) tp / union;
	}
}
