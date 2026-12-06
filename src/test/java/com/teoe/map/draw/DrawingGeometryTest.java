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

import java.util.List;
import java.util.UUID;

/**
 * La geometria delle forme (WP-95) senza Minecraft: segmento, retta allungata e ritagliata, rettangolo e cerchio a
 * celle, strisce per riga di celle e per riga di pixel, minimo 1 px, coordinate enormi, overlay ×8, celle di 2 blocchi
 * nella vista Nether e sui chunk OW nell'overlay, hit-test e la più recente vince.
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

	private static List<List<Integer>> asLists(List<int[]> strips) {
		return strips.stream().map(a -> List.of(a[0], a[1], a[2], a[3])).toList();
	}
}
