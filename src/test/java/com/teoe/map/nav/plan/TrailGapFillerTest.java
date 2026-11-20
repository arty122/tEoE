package com.teoe.map.nav.plan;

import com.teoe.map.nav.plan.TrailGapFiller.Cells;
import com.teoe.map.nav.plan.TrailGapFiller.Result;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Il riempimento dei buchi delle trail (WP-27): equivalenza con lo script dell'operatore {@code ContinueRiversDirect}
 * (portato qui come {@link #reference}), ricerca ad anelli = confronto completo, stima dell'angolo, regole.
 * <p>
 * Le immagini di prova ({@code src/test/resources/trailfill/}) sono screenshot della vista Nether: trasparente = buco,
 * rosso = NEW, verde e blu semitrasparente ({@code OLD_RECENT}) = OLD.
 */
public class TrailGapFillerTest {
	private static final int[] SCRIPT_ANGLES = {90, 90, 90, 135};

	// ---------------------------------------------------------------------------------------------------------------
	// Equivalenza con lo script

	@ParameterizedTest
	@ValueSource(ints = {1, 2, 3, 4})
	void sameCellsAsTheScriptOnTheTestImages(int image) throws IOException {
		Cells cells = load(image + "input.png");
		int angle = SCRIPT_ANGLES[image - 1];
		byte[] expected = reference(cells, angle);
		Result got = TrailGapFiller.fillAtAngle(cells, angle);
		assertArrayEquals(expected, generated(got), "immagine " + image);
		assertTrue(got.oldCount() > 0 && got.newCount() > 0, "immagine " + image);
	}

	/** Le uscite 1–3 sono dello script con r = 14, xw = 3, angolo 90: l'angolo stimato è lo stesso. */
	@ParameterizedTest
	@ValueSource(ints = {1, 2, 3})
	void estimatedFillMatchesTheScriptOutputs(int image) throws IOException {
		Cells cells = load(image + "input.png");
		BufferedImage out = image(image + "output.png");
		Result got = TrailGapFiller.fill(cells);
		assertNotNull(got.angle());
		assertEquals(90, got.angle().degrees());
		for (int z = 0; z < cells.height(); z++) {
			for (int x = 0; x < cells.width(); x++) {
				if (cells.get(x, z) != TrailGapFiller.EMPTY) {
					continue;
				}
				byte want = classOf(out.getRGB(x, z));
				byte have = got.isOld(x, z) ? TrailGapFiller.OLD
						: got.isNew(x, z) ? TrailGapFiller.NEW : TrailGapFiller.EMPTY;
				assertEquals(want, have, "immagine " + image + " cella " + x + "," + z);
			}
		}
	}

	@Test
	void ringSearchEqualsFullComparisonIncludingTies() {
		Random rnd = new Random(27);
		List<Integer> angles = new ArrayList<>();
		for (int a = 0; a < 180; a += 5) {
			angles.add(a);
		}
		angles.addAll(List.of(1, 37, 89, 91, 134, 179));
		for (int round = 0; round < 12; round++) {
			int w = 5 + rnd.nextInt(50);
			int h = 5 + rnd.nextInt(40);
			double known = 0.01 + rnd.nextDouble() * 0.4;
			byte[] cls = new byte[w * h];
			for (int i = 0; i < cls.length; i++) {
				if (rnd.nextDouble() < known) {
					cls[i] = rnd.nextBoolean() ? TrailGapFiller.OLD : TrailGapFiller.NEW;
				}
			}
			TrailGapFiller.Index ix = new TrailGapFiller.Index(cls, w, h);
			for (int angle : angles) {
				TrailGapFiller.Metric m = new TrailGapFiller.Metric(angle);
				for (int z = 0; z < h; z++) {
					for (int x = 0; x < w; x++) {
						String at = "giro " + round + " angolo " + angle + " cella " + x + "," + z;
						int full = TrailGapFiller.nearestFull(cls, w, h, x, z, m);
						assertEquals(full, TrailGapFiller.nearest(ix, x, z, m), at);
						TrailGapFiller.Search rings = new TrailGapFiller.Search();
						if (TrailGapFiller.nearestRing(cls, w, h, x, z, m, Integer.MAX_VALUE, rings)) {
							assertEquals(full, rings.bestIdx, "solo anelli, " + at);
						}
						TrailGapFiller.Search pyramid = new TrailGapFiller.Search();
						TrailGapFiller.nearestPyramid(ix, x, z, m, pyramid);
						assertEquals(full, pyramid.bestIdx, "solo piramide, " + at);
					}
				}
			}
		}
	}

	/** Un interno mai visto più largo degli anelli: la ricerca passa alla piramide e resta uguale al confronto completo. */
	@Test
	void largeHolesUseThePyramidWithTheSameResult() {
		int side = 90;
		byte[] cls = new byte[side * side];
		Random rnd = new Random(8);
		for (int z = 0; z < side; z++) {
			for (int x = 0; x < side; x++) {
				boolean ring = x < 6 || z < 6 || x >= side - 6 || z >= side - 6;
				if (ring || rnd.nextInt(400) == 0) {
					cls[z * side + x] = x % 9 < 3 ? TrailGapFiller.OLD : TrailGapFiller.NEW;
				}
			}
		}
		TrailGapFiller.Index ix = new TrailGapFiller.Index(cls, side, side);
		for (int angle : new int[]{0, 35, 90, 135, 170}) {
			TrailGapFiller.Metric m = new TrailGapFiller.Metric(angle);
			for (int z = 0; z < side; z++) {
				for (int x = 0; x < side; x++) {
					assertEquals(TrailGapFiller.nearestFull(cls, side, side, x, z, m), TrailGapFiller.nearest(ix, x, z, m),
							"angolo " + angle + " cella " + x + "," + z);
				}
			}
		}
	}

	@Test
	void ringSearchWithNoKnownCell() {
		byte[] cls = new byte[20];
		TrailGapFiller.Metric m = new TrailGapFiller.Metric(90);
		assertEquals(-1, TrailGapFiller.nearest(cls, 5, 4, 2, 2, m));
		assertEquals(-1, TrailGapFiller.nearestFull(cls, 5, 4, 2, 2, m));
	}

	@Test
	void areaEqualsTheScriptClosureOnRandomGrids() {
		Random rnd = new Random(14);
		for (int round = 0; round < 20; round++) {
			int w = 1 + rnd.nextInt(90);
			int h = 1 + rnd.nextInt(70);
			Cells cells = randomBlobs(rnd, w, h);
			assertArrayEquals(referenceArea(cells), TrailGapFiller.area(cells), "giro " + round);
		}
	}

	/** WP-57: con ogni raggio l'area è la chiusura dello script con quel raggio. */
	@ParameterizedTest
	@ValueSource(ints = {TrailGapFiller.MIN_RADIUS, 2, 5, 9, 20, 33, TrailGapFiller.MAX_RADIUS})
	void areaEqualsTheScriptClosureWithAnyRadius(int r) {
		Random rnd = new Random(r);
		for (int round = 0; round < 6; round++) {
			Cells cells = randomBlobs(rnd, 1 + rnd.nextInt(150), 1 + rnd.nextInt(120));
			assertArrayEquals(referenceArea(cells, r), TrailGapFiller.area(cells, r), "raggio " + r + " giro " + round);
		}
	}

	/** WP-57: il default è il raggio dello script; un raggio più grande copre almeno la stessa area. */
	@Test
	void largerRadiusCoversWiderGaps() throws IOException {
		assertEquals(14, TrailGapFiller.DEFAULT_RADIUS);
		Cells cells = load("3input.png");
		assertArrayEquals(TrailGapFiller.area(cells), TrailGapFiller.area(cells, TrailGapFiller.DEFAULT_RADIUS));
		// due zone note separate da una striscia mai vista larga 30 (oltre 2 × 14): coperta con r = 20, non con 14
		Cells gap = new Cells(70, 120);
		for (int z = 0; z < 120; z++) {
			for (int x = 0; x < 70; x++) {
				if (x < 20 || x >= 50) {
					gap.set(x, z, TrailGapFiller.OLD);
				}
			}
		}
		Result narrow = TrailGapFiller.fill(gap, TrailGapFiller.DEFAULT_RADIUS);
		assertEquals(0, narrow.oldCount() + narrow.newCount());
		Result wide = TrailGapFiller.fill(gap, 20);
		assertEquals(0, wide.newCount());
		for (int z = 25; z < 95; z++) {
			for (int x = 20; x < 50; x++) {
				assertTrue(wide.isOld(x, z), "cella " + x + "," + z);
			}
		}
		long small = TrailGapFiller.fill(cells, 5).area();
		long def = TrailGapFiller.fill(cells).area();
		long big = TrailGapFiller.fill(cells, 30).area();
		assertTrue(small <= def && def <= big, small + " " + def + " " + big);
	}

	@Test
	void radiusOutOfRangeIsRejected() {
		Cells cells = new Cells(5, 5);
		assertThrows(IllegalArgumentException.class, () -> TrailGapFiller.fill(cells, TrailGapFiller.MIN_RADIUS - 1));
		assertThrows(IllegalArgumentException.class, () -> TrailGapFiller.fill(cells, TrailGapFiller.MAX_RADIUS + 1));
		assertThrows(IllegalArgumentException.class, () -> TrailGapFiller.area(cells, 0));
	}

	@Test
	void fullFillEqualsTheScriptOnRandomGrids() {
		Random rnd = new Random(3);
		for (int round = 0; round < 8; round++) {
			Cells cells = randomBlobs(rnd, 20 + rnd.nextInt(60), 20 + rnd.nextInt(60));
			int angle = rnd.nextInt(36) * 5;
			assertArrayEquals(reference(cells, angle), generated(TrailGapFiller.fillAtAngle(cells, angle)),
					"giro " + round + " angolo " + angle);
		}
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Angolo

	@ParameterizedTest
	@CsvSource({"1, 90", "2, 90", "3, 90", "4, 135"})
	void estimatedAngleOnTheTestImages(int image, int expected) throws IOException {
		TrailGapFiller.Angle a = TrailGapFiller.estimateAngle(load(image + "input.png"));
		assertNotNull(a);
		assertEquals(expected, a.degrees());
		assertTrue(a.continuity() > 0.8, "continuità " + a.continuity());
	}

	@ParameterizedTest
	@ValueSource(ints = {0, 45, 90, 135})
	void straightSyntheticTrails(int angle) {
		Cells cells = stripes(200, 160, angle, null);
		TrailGapFiller.Angle a = TrailGapFiller.estimateAngle(cells);
		assertNotNull(a);
		assertEquals(angle, a.degrees());
	}

	@Test
	void emptyCellsDoNotCountInTheEstimate() {
		// trail verticali con buchi a righe orizzontali (le righe di volo): resta 90
		Cells cells = stripes(200, 200, 90, (x, z) -> z % 25 < 9);
		TrailGapFiller.Angle a = TrailGapFiller.estimateAngle(cells);
		assertNotNull(a);
		assertEquals(90, a.degrees());
	}

	@Test
	void noOldSourceMeansNoFill() {
		Cells cells = new Cells(60, 60);
		for (int z = 0; z < 60; z++) {
			for (int x = 0; x < 60; x++) {
				if ((x + z) % 7 == 0) {
					cells.set(x, z, TrailGapFiller.NEW);
				}
			}
		}
		assertNull(TrailGapFiller.estimateAngle(cells));
		Result r = TrailGapFiller.fill(cells);
		assertNull(r.angle());
		assertTrue(r.isEmpty());
		assertNull(TrailGapFiller.estimateAngle(new Cells(10, 10)));
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Regole

	@Test
	void straightTrailWithAHoleIsFilledAsOld() {
		// trail verticale larga 6 tra due fasce NEW, con un buco di 10 chunk in mezzo
		Cells cells = new Cells(60, 80);
		for (int z = 0; z < 80; z++) {
			for (int x = 10; x < 50; x++) {
				boolean hole = z >= 35 && z < 45;
				if (!hole) {
					cells.set(x, z, x >= 27 && x < 33 ? TrailGapFiller.OLD : TrailGapFiller.NEW);
				}
			}
		}
		Result r = TrailGapFiller.fill(cells);
		assertNotNull(r.angle());
		assertEquals(90, r.angle().degrees());
		// ai lati della fascia (vicino al vuoto fuori) la chiusura non arriva, come nello script: si guarda il centro
		for (int z = 35; z < 45; z++) {
			for (int x = 20; x < 40; x++) {
				boolean trail = x >= 27 && x < 33;
				assertEquals(trail, r.isOld(x, z), "cella " + x + "," + z);
				assertEquals(!trail, r.isNew(x, z), "cella " + x + "," + z);
			}
		}
	}

	@Test
	void knownCellsAndCellsOutsideTheAreaNeverChange() throws IOException {
		Cells cells = load("3input.png");
		Result r = TrailGapFiller.fill(cells);
		boolean[] area = TrailGapFiller.area(cells);
		long generated = 0;
		for (int z = 0; z < cells.height(); z++) {
			for (int x = 0; x < cells.width(); x++) {
				boolean g = r.isOld(x, z) || r.isNew(x, z);
				assertFalse(r.isOld(x, z) && r.isNew(x, z));
				if (cells.get(x, z) != TrailGapFiller.EMPTY || !area[z * cells.width() + x]) {
					assertFalse(g, "cella " + x + "," + z);
				}
				if (g) {
					generated++;
				}
			}
		}
		assertEquals(r.oldCount() + r.newCount(), generated);
	}

	@Test
	void deterministic() throws IOException {
		Cells cells = load("4input.png");
		Result a = TrailGapFiller.fill(cells);
		Result b = TrailGapFiller.fill(cells);
		assertEquals(a.angle(), b.angle());
		assertArrayEquals(a.oldBits(), b.oldBits());
		assertArrayEquals(a.newBits(), b.newBits());
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Riferimento: lo script portato com'è (O(buchi × celle note))

	/** Le classi generate dallo script: per ogni cella OLD/NEW se riempita, altrimenti EMPTY. */
	static byte[] reference(Cells c, int angle) {
		int w = c.width();
		int h = c.height();
		boolean[] closed = referenceArea(c);
		double rad = Math.toRadians(angle);
		double ux = Math.cos(rad);
		double uy = -Math.sin(rad);
		double xw2 = TrailGapFiller.ANISOTROPY * TrailGapFiller.ANISOTROPY;
		int nSolid = 0;
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				if (c.get(x, z) != TrailGapFiller.EMPTY) {
					nSolid++;
				}
			}
		}
		int[] sx = new int[nSolid];
		int[] sy = new int[nSolid];
		for (int i = 0, k = 0; i < w * h; i++) {
			if (c.get(i % w, i / w) != TrailGapFiller.EMPTY) {
				sx[k] = i % w;
				sy[k] = i / w;
				k++;
			}
		}
		byte[] out = new byte[w * h];
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int i = y * w + x;
				if (!closed[i] || c.get(x, y) != TrailGapFiller.EMPTY) {
					continue;
				}
				double best = Double.MAX_VALUE;
				int bestK = -1;
				for (int k = 0; k < nSolid; k++) {
					double dx = sx[k] - x, dy = sy[k] - y;
					double along = dx * ux + dy * uy;
					double perp = -dx * uy + dy * ux;
					double d = along * along + xw2 * perp * perp;
					if (d < best) {
						best = d;
						bestK = k;
					}
				}
				if (bestK >= 0) {
					out[i] = c.get(sx[bestK], sy[bestK]);
				}
			}
		}
		return out;
	}

	/** L'area dello script: chiusura con il disco sul rettangolo col padding, poi {@code fillHoles}. */
	static boolean[] referenceArea(Cells c) {
		return referenceArea(c, TrailGapFiller.DEFAULT_RADIUS);
	}

	/** Come {@link #referenceArea(Cells)} con il raggio {@code r} (WP-57). */
	static boolean[] referenceArea(Cells c, int r) {
		int w = c.width();
		int h = c.height();
		int pad = r + 2, pw = w + 2 * pad, ph = h + 2 * pad;
		boolean[] p = new boolean[pw * ph];
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				p[(y + pad) * pw + x + pad] = c.get(x, y) != TrailGapFiller.EMPTY;
			}
		}
		List<int[]> disk = new ArrayList<>();
		for (int dy = -r; dy <= r; dy++) {
			for (int dx = -r; dx <= r; dx++) {
				if (dx * dx + dy * dy <= r * r) {
					disk.add(new int[]{dx, dy});
				}
			}
		}
		boolean[] dil = new boolean[pw * ph];
		for (int y = 0; y < ph; y++) {
			for (int x = 0; x < pw; x++) {
				if (!p[y * pw + x]) {
					continue;
				}
				for (int[] d : disk) {
					int nx = x + d[0], ny = y + d[1];
					if (nx >= 0 && ny >= 0 && nx < pw && ny < ph) {
						dil[ny * pw + nx] = true;
					}
				}
			}
		}
		boolean[] closed = new boolean[w * h];
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				boolean keep = true;
				for (int[] d : disk) {
					int nx = x + pad + d[0], ny = y + pad + d[1];
					if (nx < 0 || ny < 0 || nx >= pw || ny >= ph || !dil[ny * pw + nx]) {
						keep = false;
						break;
					}
				}
				closed[y * w + x] = keep;
			}
		}
		boolean[] outside = new boolean[w * h];
		ArrayDeque<Integer> q = new ArrayDeque<>();
		for (int x = 0; x < w; x++) {
			seed(closed, outside, q, x);
			seed(closed, outside, q, (h - 1) * w + x);
		}
		for (int y = 0; y < h; y++) {
			seed(closed, outside, q, y * w);
			seed(closed, outside, q, y * w + w - 1);
		}
		int[] dx = {1, -1, 0, 0}, dy = {0, 0, 1, -1};
		while (!q.isEmpty()) {
			int i = q.poll(), x = i % w, y = i / w;
			for (int k = 0; k < 4; k++) {
				int nx = x + dx[k], ny = y + dy[k];
				if (nx >= 0 && ny >= 0 && nx < w && ny < h) {
					seed(closed, outside, q, ny * w + nx);
				}
			}
		}
		for (int i = 0; i < closed.length; i++) {
			if (!outside[i]) {
				closed[i] = true;
			}
		}
		return closed;
	}

	private static void seed(boolean[] m, boolean[] outside, ArrayDeque<Integer> q, int i) {
		if (!m[i] && !outside[i]) {
			outside[i] = true;
			q.add(i);
		}
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Aiuti

	/** Le classi generate di un esito, per cella. */
	static byte[] generated(Result r) {
		byte[] out = new byte[r.width() * r.height()];
		for (int z = 0; z < r.height(); z++) {
			for (int x = 0; x < r.width(); x++) {
				out[z * r.width() + x] = r.isOld(x, z) ? TrailGapFiller.OLD
						: r.isNew(x, z) ? TrailGapFiller.NEW : TrailGapFiller.EMPTY;
			}
		}
		return out;
	}

	/** La classe di un pixel dello screenshot: trasparente = buco, semitrasparente = OLD, verde = OLD, rosso = NEW. */
	static byte classOf(int argb) {
		int a = argb >>> 24;
		if (a == 0) {
			return TrailGapFiller.EMPTY;
		}
		int r = (argb >> 16) & 0xFF;
		int g = (argb >> 8) & 0xFF;
		return a < 255 || g > r ? TrailGapFiller.OLD : TrailGapFiller.NEW;
	}

	static BufferedImage image(String name) throws IOException {
		try (InputStream in = TrailGapFillerTest.class.getResourceAsStream("/trailfill/" + name)) {
			assertNotNull(in, name);
			return ImageIO.read(in);
		}
	}

	public static Cells load(String name) throws IOException {
		BufferedImage img = image(name);
		Cells cells = new Cells(img.getWidth(), img.getHeight());
		for (int z = 0; z < img.getHeight(); z++) {
			for (int x = 0; x < img.getWidth(); x++) {
				cells.set(x, z, classOf(img.getRGB(x, z)));
			}
		}
		return cells;
	}

	/** Trail parallele all'angolo dato (larghe 6, passo 20) su NEW; {@code hole} = celle lasciate EMPTY. */
	static Cells stripes(int w, int h, int angle, CellTest hole) {
		Cells cells = new Cells(w, h);
		double rad = Math.toRadians(angle);
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				if (hole != null && hole.test(x, z)) {
					continue;
				}
				double s = x * Math.sin(rad) + z * Math.cos(rad); // distanza dalla retta per l'origine lungo l'angolo
				cells.set(x, z, Math.floorMod((long) Math.floor(s), 20) < 6 ? TrailGapFiller.OLD : TrailGapFiller.NEW);
			}
		}
		return cells;
	}

	/** Macchie casuali di celle note (OLD e NEW) con buchi, per i confronti con lo script. */
	static Cells randomBlobs(Random rnd, int w, int h) {
		Cells cells = new Cells(w, h);
		int blobs = 1 + rnd.nextInt(12);
		for (int b = 0; b < blobs; b++) {
			int cx = rnd.nextInt(w);
			int cz = rnd.nextInt(h);
			int rx = 1 + rnd.nextInt(Math.max(1, w / 3));
			int rz = 1 + rnd.nextInt(Math.max(1, h / 3));
			byte c = rnd.nextBoolean() ? TrailGapFiller.OLD : TrailGapFiller.NEW;
			for (int z = Math.max(0, cz - rz); z <= Math.min(h - 1, cz + rz); z++) {
				for (int x = Math.max(0, cx - rx); x <= Math.min(w - 1, cx + rx); x++) {
					if (rnd.nextInt(10) > 0) {
						cells.set(x, z, c);
					}
				}
			}
		}
		return cells;
	}

	@FunctionalInterface
	interface CellTest {
		boolean test(int x, int z);
	}
}
