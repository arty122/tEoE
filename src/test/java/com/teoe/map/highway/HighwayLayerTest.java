package com.teoe.map.highway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.ChunkLayerStyle;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;

import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * La geometria delle highway (WP-94) senza Minecraft: ritaglio allo schermo delle linee lunghe 60 milioni di blocchi,
 * vertici al centro del blocco, dimensione scelta nella vista (una volta sola nell'overlay, ×8 per il Nether).
 */
class HighwayLayerTest {
	private static final double EPS = 1e-6;
	private static final MapView OVERWORLD = new MapView("ow", Component.literal("OW"), DimKey.OVERWORLD,
			List.of(new ChunkLayer(DimKey.OVERWORLD, ChunkLayerStyle.DEFAULT)));
	private static final MapView NETHER = new MapView("nether", Component.literal("N"), DimKey.NETHER,
			List.of(new ChunkLayer(DimKey.NETHER, ChunkLayerStyle.DEFAULT)));
	private static final MapView OVERLAY = new MapView("overlay", Component.literal("+"), DimKey.OVERWORLD, List.of(
			new ChunkLayer(DimKey.NETHER, new ChunkLayerStyle(0.5f, 1f, 8)),
			new ChunkLayer(DimKey.OVERWORLD, new ChunkLayerStyle(1f, 0.4f, 1))));

	/** 200 × 100 px, {@code ppc} px per chunk, centro in {@code (cx, cz)}. */
	private static Camera camera(double ppc, double cx, double cz) {
		Camera cam = new Camera();
		cam.setViewport(200, 100, 1);
		cam.setPixelsPerChunk(ppc);
		cam.centerOn(cx, cz);
		return cam;
	}

	/** Il colore della config nei test. */
	private static final int CONFIG_COLOR = 0x80123456;

	private static List<HighwayLayer.Segment> segments(List<Highway> hs, MapView view, Camera cam) {
		return HighwayLayer.segments(hs, view, cam, 200, 100, CONFIG_COLOR);
	}

	private static Highway line(List<DimKey> dims, int x0, int z0, int x1, int z1) {
		return new Highway(null, dims, List.of(new BlockXZ(x0, z0), new BlockXZ(x1, z1)), 0xFF00FF00);
	}

	@Test
	void axesAreClippedToTheScreen() {
		Camera cam = camera(4, 0, 0);
		List<HighwayLayer.Segment> s = segments(HighwayFile.defaults(), OVERWORLD, cam);
		assertEquals(4, s.size());
		HighwayLayer.Segment x = s.get(0);
		// Asse X: z = 0 al centro del blocco, cioè 0,5/16 chunk sotto il centro dello schermo (y = 50).
		double y = 50 + 4 * 0.5 / 16;
		assertEquals(-2, x.x0(), EPS);
		assertEquals(202, x.x1(), EPS);
		assertEquals(y, x.y0(), EPS);
		assertEquals(y, x.y1(), EPS);
		HighwayLayer.Segment z = s.get(1);
		assertEquals(-2, z.y0(), EPS);
		assertEquals(102, z.y1(), EPS);
		for (HighwayLayer.Segment seg : s) {
			for (double v : new double[] {seg.x0(), seg.x1()}) {
				assertTrue(v >= -2 - EPS && v <= 202 + EPS, "x dentro lo schermo: " + v);
			}
			for (double v : new double[] {seg.y0(), seg.y1()}) {
				assertTrue(v >= -2 - EPS && v <= 102 + EPS, "y dentro lo schermo: " + v);
			}
		}
	}

	@Test
	void highwaysWithoutAColorTakeTheConfigOne() {
		Camera cam = camera(4, 0, 0);
		Highway own = line(List.of(), -1000, 0, 1000, 0);
		Highway none = new Highway(null, List.of(), List.of(new BlockXZ(0, -1000), new BlockXZ(0, 1000)), null);
		List<HighwayLayer.Segment> s = segments(List.of(own, none), OVERWORLD, cam);
		assertEquals(0xFF00FF00, s.get(0).argb());
		assertEquals(CONFIG_COLOR, s.get(1).argb());
		for (HighwayLayer.Segment seg : segments(HighwayFile.defaults(), OVERWORLD, cam)) {
			assertEquals(CONFIG_COLOR, seg.argb(), "le highway di default prendono il colore della config");
		}
	}

	@Test
	void offscreenHighwaysAreSkipped() {
		// Lontano dall'origine, fuori dalle diagonali: nessun tratto.
		Camera cam = camera(4, 100_000, 3_000);
		assertTrue(segments(HighwayFile.defaults(), OVERWORLD, cam).isEmpty());
	}

	@Test
	void polylineGivesOneSegmentPerVisibleSide() {
		Highway ring = new Highway("ring", List.of(), List.of(new BlockXZ(-160, -160), new BlockXZ(160, -160),
				new BlockXZ(160, 160), new BlockXZ(-160, 160), new BlockXZ(-160, -160)), 0xFFFF0000);
		assertEquals(4, segments(List.of(ring), OVERWORLD, camera(4, 0, 0)).size(), "tutto il quadrato sullo schermo");
		// Lato destro (x = 160 blocchi, 10 chunk) al centro dello schermo, zoom alto: si vede solo quello.
		List<HighwayLayer.Segment> s = segments(List.of(ring), OVERWORLD, camera(32, 10, 0));
		assertEquals(1, s.size());
		assertEquals(0xFFFF0000, s.get(0).argb());
		assertEquals(100 + 32 * 0.5 / 16, s.get(0).x0(), EPS);
	}

	@Test
	void dimensionsFilterTheViews() {
		Highway nether = line(List.of(DimKey.NETHER), -1000, 0, 1000, 0);
		Camera cam = camera(4, 0, 0);
		assertTrue(segments(List.of(nether), OVERWORLD, cam).isEmpty());
		assertEquals(1, segments(List.of(nether), NETHER, cam).size());
		MapView end = new MapView("end", Component.literal("E"), DimKey.END,
				List.of(new ChunkLayer(DimKey.END, ChunkLayerStyle.DEFAULT)));
		assertTrue(segments(List.of(nether), end, cam).isEmpty());
		assertEquals(4, segments(HighwayFile.defaults(), end, cam).size(), "senza dims: tutte le dimensioni");
	}

	@Test
	void overlayDrawsEachHighwayOnceAndTheNetherOnesTimesEight() {
		Highway all = line(List.of(), 0, 0, 160, 0);
		Highway nether = line(List.of(DimKey.NETHER), 0, 0, 160, 0);
		Highway end = line(List.of(DimKey.END), 0, 0, 160, 0);
		assertEquals(DimKey.OVERWORLD, HighwayLayer.dimFor(all, OVERLAY));
		assertEquals(DimKey.NETHER, HighwayLayer.dimFor(nether, OVERLAY));
		assertNull(HighwayLayer.dimFor(end, OVERLAY));

		Camera cam = camera(1, 50, 0);
		List<HighwayLayer.Segment> s = segments(List.of(all, nether, end), OVERLAY, cam);
		assertEquals(2, s.size());
		// Overworld: da 0,5/16 a 160,5/16 chunk; Nether ×8: da 4/16 a 1284/16 chunk OW (x = 100 + ppc · (c − 50)).
		assertEquals(100 + (0.5 / 16 - 50), s.get(0).x0(), EPS);
		assertEquals(100 + (160.5 / 16 - 50), s.get(0).x1(), EPS);
		assertEquals(100 + (4.0 / 16 - 50), s.get(1).x0(), EPS);
		assertEquals(100 + (1284.0 / 16 - 50), s.get(1).x1(), EPS);
	}
}
