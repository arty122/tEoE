package com.teoe.map.draw;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.DimKey;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.ChunkLayerStyle;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * La geometria delle forme (WP-95) senza Minecraft: segmento, retta allungata e ritagliata, rettangolo e cerchio a
 * celle, strisce per riga di celle e per riga di pixel, minimo 1 px, coordinate enormi, overlay ×8, celle di 2 blocchi
 * nella vista Nether e sui chunk OW nell'overlay, hit-test e la più recente vince. WP-97: bordo di rettangolo e
 * cerchio (il contorno esatto, ogni pixel una volta, niente bordo dove lo schermo taglia la forma, poche {@code fill}
 * per riga) e contorno di segmento e retta.
 */
class DrawingGeometryTest {
	private static final double EPS = 1e-6;
	private static final int W = 200;
	private static final int H = 100;
	private static final MapView OVERWORLD = new MapView("ow", Component.literal("OW"), DimKey.OVERWORLD,
			List.of(new ChunkLayer(DimKey.OVERWORLD, ChunkLayerStyle.DEFAULT)));
	private static final MapView NETHER = new MapView("nether", Component.literal("N"), DimKey.NETHER,
			List.of(new ChunkLayer(DimKey.NETHER, ChunkLayerStyle.DEFAULT)));
	private static final MapView OVERLAY = new MapView("overlay", Component.literal("+"), DimKey.OVERWORLD, List.of(
			new ChunkLayer(DimKey.NETHER, new ChunkLayerStyle(0.5f, 1f, 8)),
			new ChunkLayer(DimKey.OVERWORLD, new ChunkLayerStyle(1f, 0.4f, 1))));

	/** 200 × 100 px, {@code ppc} px per chunk, centro in (0, 0): il chunk {@code c} parte da {@code 100 + c·ppc}. */
	private static Camera camera(double ppc) {
		Camera cam = new Camera();
		cam.setViewport(W, H, 1);
		cam.setPixelsPerChunk(ppc);
		cam.centerOn(0, 0);
		return cam;
	}

	private static Drawing drawing(DrawingKind kind, DimKey dim, int cell, int x1, int z1, int x2, int z2, int width) {
		return new Drawing(UUID.randomUUID(), kind, dim, cell, x1, z1, x2, z2, 0xFF00FF00, width, 0);
	}

	@Test
	void scaleInEveryView() {
		assertEquals(1, DrawingGeometry.scale(DimKey.OVERWORLD, 16, OVERWORLD), EPS);
		assertEquals(8, DrawingGeometry.scale(DimKey.NETHER, 16, OVERLAY), EPS, "overlay ×8");
		assertEquals(1, DrawingGeometry.scale(DimKey.NETHER, 2, OVERLAY), EPS, "celle di 2 blocchi: i chunk OW");
		assertEquals(1 / 8.0, DrawingGeometry.scale(DimKey.NETHER, 2, NETHER), EPS);
		assertEquals(1, DrawingGeometry.scale(DimKey.NETHER, 16, NETHER), EPS);
		assertEquals(0, DrawingGeometry.scale(DimKey.OVERWORLD, 16, NETHER), EPS, "la vista Nether non mostra l'OW");
		assertEquals(0, DrawingGeometry.scale(DimKey.END, 16, OVERLAY), EPS);
	}

	@Test
	void segmentGoesFromCenterToCenter() {
		Camera cam = camera(4);
		DrawingGeometry.Line l = DrawingGeometry.line(DrawingKind.SEGMENT, 1, 0, 0, 10, -2, 2, cam, W, H);
		assertNotNull(l);
		assertEquals(102, l.x0(), EPS);
		assertEquals(52, l.y0(), EPS);
		assertEquals(142, l.x1(), EPS);
		assertEquals(44, l.y1(), EPS);
		assertNull(DrawingGeometry.line(DrawingKind.SEGMENT, 1, 3, 3, 3, 3, 2, cam, W, H), "A = B");
		assertNull(DrawingGeometry.line(DrawingKind.SEGMENT, 1, 500, 0, 600, 0, 2, cam, W, H), "fuori dallo schermo");
	}

	@Test
	void lineIsExtendedAndClippedToTheScreen() {
		Camera cam = camera(4);
		// orizzontale per i centri di (0, 0) e (1, 0): da bordo a bordo, margine 2 + metà spessore
		DrawingGeometry.Line l = DrawingGeometry.line(DrawingKind.LINE, 1, 0, 0, 1, 0, 4, cam, W, H);
		assertNotNull(l);
		double m = 2 + 2;
		assertEquals(-m, Math.min(l.x0(), l.x1()), EPS);
		assertEquals(W + m, Math.max(l.x0(), l.x1()), EPS);
		assertEquals(52, l.y0(), EPS);
		// una retta i cui punti sono lontanissimi passa comunque dallo schermo
		DrawingGeometry.Line far = DrawingGeometry.line(DrawingKind.LINE, 1, -Drawing.MAX_INDEX, -Drawing.MAX_INDEX,
				-Drawing.MAX_INDEX + 1, -Drawing.MAX_INDEX + 1, 2, cam, W, H);
		assertNotNull(far, "la diagonale passa per il centro");
		for (double v : new double[] {far.x0(), far.x1()}) {
			assertTrue(v >= -3 - EPS && v <= W + 3 + EPS, "x nello schermo: " + v);
		}
		for (double v : new double[] {far.y0(), far.y1()}) {
			assertTrue(v >= -3 - EPS && v <= H + 3 + EPS, "y nello schermo: " + v);
		}
		// un segmento lungo come tutto il mondo si ritaglia allo schermo
		DrawingGeometry.Line huge = DrawingGeometry.line(DrawingKind.SEGMENT, 1, -Drawing.MAX_INDEX, 0,
				Drawing.MAX_INDEX, 0, 2, cam, W, H);
		assertNotNull(huge);
		assertEquals(-3, huge.x0(), EPS);
		assertEquals(W + 3, huge.x1(), EPS);
	}

	@Test
	void rectCoversWholeCells() {
		Camera cam = camera(4);
		assertArrayEquals(new int[] {100, 50, 108, 62}, DrawingGeometry.rect(1, 0, 0, 1, 2, cam, W, H));
		assertArrayEquals(new int[] {100, 50, 108, 62}, DrawingGeometry.rect(1, 1, 2, 0, 0, cam, W, H),
				"estremi in qualsiasi ordine");
		assertArrayEquals(new int[] {96, 46, 100, 50}, DrawingGeometry.rect(1, -1, -1, -1, -1, cam, W, H),
				"una cella");
		assertNull(DrawingGeometry.rect(1, 100, 0, 101, 0, cam, W, H));
		assertArrayEquals(new int[] {-1, -1, W + 1, H + 1}, DrawingGeometry.rect(1, -Drawing.MAX_INDEX,
				-Drawing.MAX_INDEX, Drawing.MAX_INDEX, Drawing.MAX_INDEX, cam, W, H), "enorme: ritagliato");
		// da lontano almeno 1 × 1 px
		int[] tiny = DrawingGeometry.rect(1, 3, 3, 3, 3, camera(0.01), W, H);
		assertNotNull(tiny);
		assertEquals(1, tiny[2] - tiny[0]);
		assertEquals(1, tiny[3] - tiny[1]);
	}

	@Test
	void overlayAndNetherCellsOfTwoBlocks() {
		// una forma del Nether di 16 blocchi nell'overlay: ×8
		Camera cam = camera(1);
		assertArrayEquals(new int[] {108, 50, 116, 58},
				DrawingGeometry.rect(DrawingGeometry.scale(DimKey.NETHER, 16, OVERLAY), 1, 0, 1, 0, cam, W, H));
		// celle 8..15 di 2 blocchi = blocchi del Nether 16..31 = chunk del Nether 1, cioè i chunk OW 8..15
		Camera c4 = camera(4);
		assertArrayEquals(new int[] {104, 50, 108, 54},
				DrawingGeometry.rect(DrawingGeometry.scale(DimKey.NETHER, 2, NETHER), 8, 0, 15, 7, c4, W, H),
				"nella vista Nether");
		assertArrayEquals(new int[] {100 + 8, 50, 100 + 16, 58},
				DrawingGeometry.rect(DrawingGeometry.scale(DimKey.NETHER, 2, OVERLAY), 8, 0, 15, 7, cam, W, H),
				"nell'overlay esattamente sui chunk OW");
	}

	@Test
	void circleByCellRows() {
		Camera cam = camera(4);
		// raggio 2: righe -2..2 con mezze larghezze 0, 1, 2, 1, 0
		List<int[]> strips = DrawingGeometry.circleStrips(1, 0, 0, 2, 0, cam, W, H);
		assertEquals(5, strips.size());
		int[] halves = {0, 1, 2, 1, 0};
		for (int i = 0; i < 5; i++) {
			int j = i - 2;
			assertArrayEquals(new int[] {100 - 4 * halves[i], 50 + 4 * j, 104 + 4 * halves[i], 54 + 4 * j},
					strips.get(i), "riga " + j);
		}
		// ogni cella col centro entro il raggio, e solo quelle
		for (int i = -3; i <= 3; i++) {
			for (int j = -3; j <= 3; j++) {
				assertEquals(i * i + j * j <= 4, DrawingGeometry.inCircle(i, j, 0, 0, 2, 0), i + "," + j);
			}
		}
		// A = B: una cella
		assertEquals(List.of(List.of(100, 50, 104, 54)), asLists(DrawingGeometry.circleStrips(1, 0, 0, 0, 0, cam, W, H)));
	}

	@Test
	void circleByPixelRowsFromFarAway() {
		// celle di 0,25 px, raggio 1000 celle (500 px di diametro): una striscia per riga di pixel dello schermo
		Camera cam = camera(0.25);
		List<int[]> strips = DrawingGeometry.circleStrips(1, 0, 0, 1000, 0, cam, W, H);
		assertEquals(H, strips.size());
		for (int[] s : strips) {
			assertEquals(1, s[3] - s[1]);
			long j = (long) Math.floor(cam.screenToChunkZ(s[1] + 0.5));
			long half = DrawingGeometry.isqrt(1_000_000L - j * j);
			int[] expected = DrawingGeometry.span(cam.chunkToScreenX(-half), cam.chunkToScreenX(half + 1), W);
			assertEquals(expected[0], s[0]);
			assertEquals(expected[1], s[2]);
		}
		// minimo 1 × 1 px per un cerchio piccolissimo
		List<int[]> tiny = DrawingGeometry.circleStrips(1, 5, 5, 6, 5, camera(0.01), W, H);
		assertEquals(1, tiny.size());
		assertEquals(1, tiny.getFirst()[2] - tiny.getFirst()[0]);
		assertEquals(1, tiny.getFirst()[3] - tiny.getFirst()[1]);
	}

	@Test
	void hugeCircleHasAtMostOneStripPerScreenRow() {
		for (double ppc : new double[] {32, 4, 0.01}) {
			Camera cam = camera(ppc);
			List<int[]> strips = DrawingGeometry.circleStrips(1, Drawing.MAX_INDEX, 0, -Drawing.MAX_INDEX,
					Drawing.MAX_INDEX, cam, W, H);
			assertTrue(strips.size() <= H + 2, ppc + ": " + strips.size());
			int lastBottom = Integer.MIN_VALUE;
			for (int[] s : strips) {
				assertTrue(s[0] >= -1 && s[2] <= W + 1 && s[1] >= -1 && s[3] <= H + 1, "ritagliata");
				assertTrue(s[1] >= lastBottom, "nessun pixel coperto due volte");
				lastBottom = s[3];
			}
		}
		assertTrue(DrawingGeometry.circleStrips(1, Drawing.MAX_INDEX, Drawing.MAX_INDEX, Drawing.MAX_INDEX - 1,
				Drawing.MAX_INDEX, camera(4), W, H).isEmpty(), "fuori dallo schermo");
	}

	@Test
	void hitTestOfLines() {
		Camera cam = camera(4);
		Drawing seg = drawing(DrawingKind.SEGMENT, DimKey.OVERWORLD, 16, 0, 0, 10, 0, 4); // y = 52, x 102..142
		double k = DrawingGeometry.scale(seg, OVERWORLD);
		assertTrue(DrawingGeometry.hits(seg, k, cam, W, H, 120, 52));
		assertTrue(DrawingGeometry.hits(seg, k, cam, W, H, 120, 52 + 2 + 3), "entro metà spessore + 3 px");
		assertFalse(DrawingGeometry.hits(seg, k, cam, W, H, 120, 52 + 2 + 3.5));
		assertFalse(DrawingGeometry.hits(seg, k, cam, W, H, 160, 52), "oltre l'estremo del segmento");
		Drawing line = drawing(DrawingKind.LINE, DimKey.OVERWORLD, 16, 0, 0, 10, 0, 4);
		assertTrue(DrawingGeometry.hits(line, k, cam, W, H, 190, 52), "la retta continua");
	}

	@Test
	void hitTestOfAreasWithTheMarginOfSmallShapes() {
		Camera cam = camera(4);
		Drawing rect = drawing(DrawingKind.RECT, DimKey.OVERWORLD, 16, 0, 0, 4, 4, 0); // 100..120 × 50..70
		assertTrue(DrawingGeometry.hits(rect, 1, cam, W, H, 110, 60));
		assertFalse(DrawingGeometry.hits(rect, 1, cam, W, H, 121, 60), "forma grande: niente margine");
		Drawing small = drawing(DrawingKind.RECT, DimKey.OVERWORLD, 16, 0, 0, 0, 0, 0); // 100..104 × 50..54
		assertTrue(DrawingGeometry.hits(small, 1, cam, W, H, 105.5, 52), "forma piccola: 2 px intorno");
		assertFalse(DrawingGeometry.hits(small, 1, cam, W, H, 106.5, 52));
		Drawing circle = drawing(DrawingKind.CIRCLE, DimKey.OVERWORLD, 16, 0, 0, 3, 0, 0);
		assertTrue(DrawingGeometry.hits(circle, 1, cam, W, H, 100 + 4 * 2.5, 50 + 4 * 2.5), "cella (2, 2) dentro");
		assertFalse(DrawingGeometry.hits(circle, 1, cam, W, H, 100 + 4 * 3.5, 50 + 4 * 3.5), "cella (3, 3) fuori");
	}

	@Test
	void mostRecentWinsAndOtherDimensionsAreSkipped() {
		Camera cam = camera(4);
		Drawing older = drawing(DrawingKind.RECT, DimKey.OVERWORLD, 16, 0, 0, 4, 4, 0);
		Drawing newer = drawing(DrawingKind.CIRCLE, DimKey.OVERWORLD, 16, 1, 1, 3, 1, 0);
		Drawing nether = drawing(DrawingKind.RECT, DimKey.NETHER, 16, -10, -10, 10, 10, 0);
		List<Drawing> list = List.of(older, newer);
		assertSame(newer, DrawingGeometry.hitTest(list, OVERWORLD, cam, W, H, 106, 56));
		assertSame(older, DrawingGeometry.hitTest(list, OVERWORLD, cam, W, H, 118, 51), "solo il rettangolo lì");
		assertNull(DrawingGeometry.hitTest(list, OVERWORLD, cam, W, H, 10, 10));
		assertNull(DrawingGeometry.hitTest(List.of(nether), OVERWORLD, cam, W, H, 100, 50),
				"una forma del Nether non è nella vista OW");
		assertSame(nether, DrawingGeometry.hitTest(List.of(nether), OVERLAY, cam, W, H, 100, 50), "nell'overlay sì");
	}

	@Test
	void isqrtIsExact() {
		for (long v : new long[] {0, 1, 2, 3, 4, 15, 16, 17, 999_999, 1_000_000, 28_125_000_000_000L,
				Long.MAX_VALUE / 4}) {
			long r = DrawingGeometry.isqrt(v);
			assertTrue(r * r <= v && (r + 1) * (r + 1) > v, String.valueOf(v));
		}
	}

	@Test
	void rectBorderIsFourSidesOfOnePixelInsideTheShape() {
		Camera cam = camera(4);
		DrawingGeometry.Area a = DrawingGeometry.rectArea(1, 0, 0, 1, 2, cam, W, H); // 100..108 × 50..62
		assertNotNull(a);
		assertEquals(List.of(List.of(100, 50, 108, 62)), asLists(a.fill()), "lo stesso riempimento di rect");
		assertEquals(List.of(List.of(100, 50, 108, 51), List.of(100, 61, 108, 62), List.of(100, 51, 101, 61),
				List.of(107, 51, 108, 61)), asLists(a.border()), "cima, fondo, sinistra, destra");
		assertEquals(contour(pixels(a.fill()), W, H), pixels(a.border()), "i pixel più esterni, ognuno una volta");
		assertNull(DrawingGeometry.rectArea(1, 100, 0, 101, 0, cam, W, H), "fuori dallo schermo");
	}

	@Test
	void rectBorderHasNoSideWhereTheScreenCutsTheShape() {
		Camera cam = camera(4);
		// celle -30..0: x da -20 a 104, il lato sinistro è fuori dallo schermo
		DrawingGeometry.Area a = DrawingGeometry.rectArea(1, -30, 0, 0, 0, cam, W, H);
		assertNotNull(a);
		assertEquals(List.of(List.of(0, 50, 104, 51), List.of(0, 53, 104, 54), List.of(103, 51, 104, 53)),
				asLists(a.border()));
		for (int y = 51; y < 53; y++) {
			assertFalse(pixels(a.border()).contains(key(0, y)), "niente bordo sul bordo dello schermo");
		}
		assertEquals(contour(pixels(a.fill()), W, H), pixels(a.border()));
		// enorme: nessun lato sullo schermo
		DrawingGeometry.Area huge = DrawingGeometry.rectArea(1, -Drawing.MAX_INDEX, -Drawing.MAX_INDEX,
				Drawing.MAX_INDEX, Drawing.MAX_INDEX, cam, W, H);
		assertNotNull(huge);
		assertTrue(huge.border().isEmpty());
	}

	@Test
	void rectOfOneOrTwoPixelsIsAllBorder() {
		DrawingGeometry.Area one = DrawingGeometry.rectArea(1, 3, 3, 3, 3, camera(0.01), W, H);
		assertNotNull(one);
		assertEquals(pixels(one.fill()), pixels(one.border()));
		assertEquals(1, pixels(one.border()).size());
		DrawingGeometry.Area two = DrawingGeometry.rectArea(1, 0, 0, 0, 0, camera(2), W, H); // 100..102 × 50..52
		assertNotNull(two);
		assertEquals(List.of(List.of(100, 50, 102, 51), List.of(100, 51, 102, 52)), asLists(two.border()));
		assertEquals(pixels(two.fill()), pixels(two.border()));
		DrawingGeometry.Area thin = DrawingGeometry.rectArea(1, 0, 0, 0, 3, camera(1), W, H); // 1 × 4 px
		assertNotNull(thin);
		assertEquals(pixels(thin.fill()), pixels(thin.border()));
	}

	@Test
	void circleBorderIsTheExactContourByCellRows() {
		for (double ppc : new double[] {1, 2, 2.5, 3, 4, 5.3}) {
			Camera cam = camera(ppc);
			for (int[] b : new int[][] {{0, 0}, {1, 0}, {2, 1}, {3, 0}, {4, 3}, {6, 2}}) {
				DrawingGeometry.Area a = DrawingGeometry.circleArea(1, 0, 0, b[0], b[1], cam, W, H);
				String what = ppc + " px per cella, B = " + b[0] + "," + b[1];
				Set<Long> fill = pixels(a.fill());
				Set<Long> border = pixels(a.border()); // nessun pixel due volte
				assertEquals(contour(fill, W, H), border, what);
				assertTrue(a.border().size() <= 6 * a.fill().size(), what + ": " + a.border().size() + " fill");
			}
		}
	}

	@Test
	void circleBorderIsTheExactContourByPixelRows() {
		for (double ppc : new double[] {0.25, 0.5, 0.7}) {
			Camera cam = camera(ppc);
			for (int r : new int[] {3, 20, 60}) {
				DrawingGeometry.Area a = DrawingGeometry.circleArea(1, 0, 0, r, 0, cam, W, H);
				String what = ppc + " px per cella, raggio " + r;
				for (int[] s : a.fill()) {
					assertEquals(1, s[3] - s[1], what + ": righe di pixel");
				}
				assertEquals(contour(pixels(a.fill()), W, H), pixels(a.border()), what);
				assertTrue(a.border().size() <= 6 * a.fill().size(), what);
			}
		}
	}

	/**
	 * Un cerchio tagliato dallo schermo ha come bordo solo i pixel del contorno del cerchio intero: lo stesso cerchio su
	 * uno schermo più grande di {@code 2 * D} px (stessa camera spostata di D px) dà, ritagliato, lo stesso bordo.
	 */
	@Test
	void circleBorderIsMissingWhereTheScreenCutsTheShape() {
		int d = 400;
		for (double ppc : new double[] {4, 1, 0.25}) {
			for (int[] c : new int[][] {{-26, 0, 5, 0}, {0, -13, 4, 1}, {-400, 0, 420, 0}, {30, 12, 12, 12}}) {
				Camera small = camera(ppc);
				Camera big = camera(ppc, W + 2 * d, H + 2 * d);
				DrawingGeometry.Area cut = DrawingGeometry.circleArea(1, c[0], c[1], c[0] + c[2], c[1] + c[3], small, W, H);
				DrawingGeometry.Area whole = DrawingGeometry.circleArea(1, c[0], c[1], c[0] + c[2], c[1] + c[3], big,
						W + 2 * d, H + 2 * d);
				Set<Long> expected = new HashSet<>();
				for (long p : pixels(whole.border())) {
					int x = (int) (p >> 32) - d;
					int y = (int) p - d;
					if (x >= 0 && x < W && y >= 0 && y < H) {
						expected.add(key(x, y));
					}
				}
				assertEquals(expected, pixels(cut.border()), ppc + " px per cella, cerchio " + List.of(c[0], c[1]));
			}
		}
		// esempio esplicito: celle di 4 px allineate ai pixel, il contorno dall'appartenenza delle celle
		Camera cam = camera(4);
		DrawingGeometry.Area a = DrawingGeometry.circleArea(1, -26, 0, -21, 0, cam, W, H);
		Set<Long> expected = new HashSet<>();
		for (int x = 0; x < W; x++) {
			for (int y = 0; y < H; y++) {
				if (inCell(x, y, -26, 0, -21, 0) && (!inCell(x - 1, y, -26, 0, -21, 0)
						|| !inCell(x + 1, y, -26, 0, -21, 0) || !inCell(x, y - 1, -26, 0, -21, 0)
						|| !inCell(x, y + 1, -26, 0, -21, 0))) {
					expected.add(key(x, y));
				}
			}
		}
		assertFalse(expected.isEmpty());
		assertEquals(expected, pixels(a.border()));
	}

	@Test
	void hugeCircleBorderHasFewFillsPerRow() {
		for (double ppc : new double[] {32, 4, 0.25, 0.01}) {
			Camera cam = camera(ppc);
			// un cerchio enorme col bordo che passa per lo schermo (centro a sinistra, raggio fino a x ≈ 100 px)
			int cells = (int) Math.min(Drawing.MAX_INDEX, Math.max(1, 1_000_000 / ppc));
			DrawingGeometry.Area a = DrawingGeometry.circleArea(1, -cells, 3, 0, 3, cam, W, H);
			assertTrue(a.fill().size() <= H + 2, ppc + ": " + a.fill().size());
			assertTrue(a.border().size() <= 6 * (H + 2), ppc + ": " + a.border().size());
			for (int[] r : a.border()) {
				assertTrue(r[0] >= 0 && r[2] <= W && r[1] >= 0 && r[3] <= H, "nello schermo");
			}
			pixels(a.border()); // nessun pixel due volte
			// lo schermo dentro il cerchio: niente bordo
			assertTrue(DrawingGeometry.circleArea(1, Drawing.MAX_INDEX, 0, -Drawing.MAX_INDEX, Drawing.MAX_INDEX, cam,
					W, H).border().isEmpty(), String.valueOf(ppc));
		}
	}

	@Test
	void segmentOutlineIsOnePixelOutsideTheWidthWithBothEnds() {
		Camera cam = camera(4);
		// centri (102, 52) e (142, 52), spessore 4: lati a 2 + 0,5 px, estremi 0,5 px oltre i centri
		List<DrawingGeometry.Line> o = DrawingGeometry.outline(DrawingKind.SEGMENT, 1, 0, 0, 10, 0, 4, cam, W, H);
		assertEquals(4, o.size());
		assertLine(102, 54.5, 142, 54.5, o.get(0));
		assertLine(102, 49.5, 142, 49.5, o.get(1));
		assertLine(101.5, 55, 101.5, 49, o.get(2));
		assertLine(142.5, 55, 142.5, 49, o.get(3));
		// in diagonale, spessore dispari: lati a width / 2 + 0,5 dalla linea, estremi chiusi sugli angoli
		DrawingGeometry.Line l = DrawingGeometry.line(DrawingKind.SEGMENT, 1, -3, -2, 5, 4, 3, cam, W, H);
		assertNotNull(l);
		List<DrawingGeometry.Line> diag = DrawingGeometry.outline(DrawingKind.SEGMENT, 1, -3, -2, 5, 4, 3, cam, W, H);
		assertEquals(4, diag.size());
		for (DrawingGeometry.Line side : diag.subList(0, 2)) {
			assertEquals(2, DrawingGeometry.distance(l, false, side.x0(), side.y0()), EPS);
			assertEquals(2, DrawingGeometry.distance(l, false, side.x1(), side.y1()), EPS);
		}
		for (DrawingGeometry.Line end : diag.subList(2, 4)) {
			assertEquals(0.5, DrawingGeometry.distance(l, true, (end.x0() + end.x1()) / 2, (end.y0() + end.y1()) / 2),
					EPS, "a metà pixel oltre l'estremo");
			assertEquals(5, Math.hypot(end.x1() - end.x0(), end.y1() - end.y0()), EPS, "spessore + 2");
		}
		assertTrue(DrawingGeometry.outline(DrawingKind.SEGMENT, 1, 2, 2, 2, 2, 4, cam, W, H).isEmpty(), "A = B");
	}

	@Test
	void lineOutlineHasOnlyTheLongSidesAndIsClippedLikeTheLine() {
		Camera cam = camera(4);
		List<DrawingGeometry.Line> o = DrawingGeometry.outline(DrawingKind.LINE, 1, 0, 0, 1, 0, 4, cam, W, H);
		assertEquals(2, o.size(), "la retta non ha estremi");
		for (DrawingGeometry.Line side : o) {
			assertEquals(-3, Math.min(side.x0(), side.x1()), EPS, "ritagliata a 2 + 1 px fuori");
			assertEquals(W + 3, Math.max(side.x0(), side.x1()), EPS);
		}
		assertEquals(Set.of(54.5, 49.5), Set.of(o.get(0).y0(), o.get(1).y0()));
		// un segmento con un estremo fuori dallo schermo: lì niente estremo
		List<DrawingGeometry.Line> cut = DrawingGeometry.outline(DrawingKind.SEGMENT, 1, -100, 0, 0, 0, 2, cam, W, H);
		assertEquals(3, cut.size());
		assertLine(102.5, 54, 102.5, 50, cut.get(2));
		assertEquals(-3, Math.min(cut.get(0).x0(), cut.get(0).x1()), EPS);
		assertTrue(DrawingGeometry.outline(DrawingKind.SEGMENT, 1, 500, 0, 600, 0, 2, cam, W, H).isEmpty(),
				"fuori dallo schermo");
	}

	private static void assertLine(double x0, double y0, double x1, double y1, DrawingGeometry.Line l) {
		assertEquals(x0, l.x0(), EPS);
		assertEquals(y0, l.y0(), EPS);
		assertEquals(x1, l.x1(), EPS);
		assertEquals(y1, l.y1(), EPS);
	}

	/** {@code w × h} px, {@code ppc} px per chunk, centro in (0, 0). */
	private static Camera camera(double ppc, int w, int h) {
		Camera cam = new Camera();
		cam.setViewport(w, h, 1);
		cam.setPixelsPerChunk(ppc);
		cam.centerOn(0, 0);
		return cam;
	}

	/** Con {@link #camera(double)} a 4 px per cella: il pixel sta in una cella del cerchio di centro A fino a B. */
	private static boolean inCell(int x, int y, int ax, int az, int bx, int bz) {
		return DrawingGeometry.inCircle(Math.floorDiv(x - W / 2, 4), Math.floorDiv(y - H / 2, 4), ax, az, bx, bz);
	}

	private static long key(int x, int y) {
		return ((long) x << 32) | (y & 0xFFFFFFFFL);
	}

	/** I pixel dei rettangoli {@code {x0, y0, x1, y1}}; fallisce se un pixel è in due rettangoli. */
	private static Set<Long> pixels(List<int[]> rects) {
		Set<Long> out = new HashSet<>();
		for (int[] r : rects) {
			for (int x = r[0]; x < r[2]; x++) {
				for (int y = r[1]; y < r[3]; y++) {
					assertTrue(out.add(key(x, y)), "pixel due volte: " + x + "," + y);
				}
			}
		}
		return out;
	}

	/** I pixel della forma dentro lo schermo con un vicino (sopra, sotto, a destra, a sinistra) fuori dalla forma. */
	private static Set<Long> contour(Set<Long> shape, int w, int h) {
		Set<Long> out = new HashSet<>();
		for (long p : shape) {
			int x = (int) (p >> 32);
			int y = (int) p;
			if (x >= 0 && x < w && y >= 0 && y < h && (!shape.contains(key(x - 1, y)) || !shape.contains(key(x + 1, y))
					|| !shape.contains(key(x, y - 1)) || !shape.contains(key(x, y + 1)))) {
				out.add(p);
			}
		}
		return out;
	}

	private static List<List<Integer>> asLists(List<int[]> strips) {
		return strips.stream().map(a -> List.of(a[0], a[1], a[2], a[3])).toList();
	}
}
