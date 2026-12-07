package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.Lod;

import org.junit.jupiter.api.Test;

class CameraTest {
	private static final double EPS = 1e-9;

	private static Camera camera(int w, int h, double scale) {
		Camera c = new Camera();
		c.setViewport(w, h, scale);
		return c;
	}

	@Test
	void screenAndChunkAreInverse() {
		Camera c = camera(800, 600, 2);
		c.centerOn(-1234.5, 987.25);
		c.setPixelsPerChunk(3);
		assertEquals(-1234.5, c.screenToChunkX(400), EPS);
		assertEquals(987.25, c.screenToChunkZ(300), EPS);
		for (double sx : new double[] {0, 17.5, 799}) {
			assertEquals(sx, c.chunkToScreenX(c.screenToChunkX(sx)), EPS);
			assertEquals(sx, c.chunkToScreenZ(c.screenToChunkZ(sx)), EPS);
		}
		assertEquals(403, c.chunkToScreenX(-1233.5), EPS);
	}

	@Test
	void zoomKeepsThePointUnderTheCursor() {
		Camera c = camera(1000, 500, 1);
		c.centerOn(100, -50);
		c.setPixelsPerChunk(2);
		double cx = c.screenToChunkX(123);
		double cz = c.screenToChunkZ(456);
		c.zoomAt(1.25, 123, 456);
		assertEquals(2.5, c.pixelsPerChunk(), EPS);
		assertEquals(cx, c.screenToChunkX(123), 1e-6);
		assertEquals(cz, c.screenToChunkZ(456), 1e-6);
		c.zoomAt(1 / 1.25, 123, 456);
		assertEquals(cx, c.screenToChunkX(123), 1e-6);
	}

	@Test
	void zoomToSetsTheExactZoomOnThePoint() {
		Camera c = camera(1000, 500, 1);
		c.centerOn(100, -50);
		c.setPixelsPerChunk(2);
		double cx = c.screenToChunkX(123);
		double cz = c.screenToChunkZ(456);
		c.zoomTo(2.7, 123, 456); // WP-100: lo zoom finale esatto dello zoom fluido
		assertEquals(2.7, c.pixelsPerChunk(), 0);
		assertEquals(cx, c.screenToChunkX(123), 1e-9);
		assertEquals(cz, c.screenToChunkZ(456), 1e-9);
		c.zoomTo(1e9, 123, 456);
		assertEquals(Camera.MAX_PIXELS_PER_CHUNK, c.pixelsPerChunk(), 0);
		assertEquals(cx, c.screenToChunkX(123), 1e-9);
	}

	@Test
	void zoomIsClampedAtBothEnds() {
		Camera c = camera(854, 480, 2);
		c.zoomAt(1e9, 0, 0);
		assertEquals(Camera.MAX_PIXELS_PER_CHUNK, c.pixelsPerChunk(), EPS);
		assertEquals(0, c.level());
		c.zoomAt(1e-12, 0, 0);
		assertEquals(1 / (256.0 * 2), c.pixelsPerChunk(), EPS);
		assertEquals(Lod.MAX_LEVEL, c.level());
		// Al massimo zoom-out: 256 chunk per pixel fisico, cioè circa 200k chunk su 854 px fisici di larghezza.
		ChunkRect r = c.visibleRect();
		assertTrue(r.width() >= 854 / 2 * 512, "larghezza visibile " + r.width());
	}

	@Test
	void zoomLimitFollowsGuiScale() {
		Camera c = camera(100, 100, 1);
		c.setPixelsPerChunk(1e-9);
		assertEquals(1 / 256.0, c.pixelsPerChunk(), EPS);
		c.setViewport(100, 100, 4); // limite più basso: il valore attuale resta valido
		assertEquals(1 / 256.0, c.pixelsPerChunk(), EPS);
		c.setPixelsPerChunk(1e-9);
		assertEquals(1 / 1024.0, c.pixelsPerChunk(), EPS);
		c.setViewport(100, 100, 1); // limite più alto: il valore si adegua
		assertEquals(1 / 256.0, c.pixelsPerChunk(), EPS);
	}

	@Test
	void panMovesOppositeToTheDrag() {
		Camera c = camera(200, 200, 1);
		c.setPixelsPerChunk(4);
		c.panPixels(40, -20);
		assertEquals(-10, c.centerX(), EPS);
		assertEquals(5, c.centerZ(), EPS);
	}

	@Test
	void levelUsesPhysicalPixels() {
		Camera c = camera(100, 100, 1);
		c.setPixelsPerChunk(1);
		assertEquals(0, c.level());
		c.setPixelsPerChunk(0.5);
		assertEquals(1, c.level());
		c.setViewport(100, 100, 2); // 0,5 px della GUI = 1 px fisico per chunk
		assertEquals(0, c.level());
		c.setPixelsPerChunk(1 / 300.0);
		assertEquals(7, c.level()); // 150 chunk per pixel fisico
	}

	@Test
	void visibleRectCoversPartialChunksOnly() {
		Camera c = camera(100, 60, 1);
		c.setPixelsPerChunk(10);
		c.centerOn(0, 0); // x in [-5, 5), z in [-3, 3)
		assertEquals(new ChunkRect(-5, -3, 4, 2), c.visibleRect());
		c.centerOn(0.5, 0.5); // x in [-4.5, 5.5)
		assertEquals(new ChunkRect(-5, -3, 5, 3), c.visibleRect());
	}

	@Test
	void centerIsClampedAndNaNSafe() {
		Camera c = camera(100, 100, 1);
		c.centerOn(1e12, -1e12);
		assertEquals(Camera.MAX_CENTER, c.centerX(), EPS);
		assertEquals(-Camera.MAX_CENTER, c.centerZ(), EPS);
		c.centerOn(Double.NaN, 3);
		assertEquals(0, c.centerX(), EPS);
		// Massimo zoom-out sul bordo: il rettangolo visibile resta costruibile e dentro gli int.
		c.setViewport(7680, 4320, 1);
		c.setPixelsPerChunk(1e-12);
		c.centerOn(1e12, 1e12);
		ChunkRect r = c.visibleRect();
		assertTrue(r.maxX() > r.minX());
	}

	@Test
	void levelWithinRaisesTheLevelOnHugeScreens() {
		Camera c = camera(3840, 2160, 1);
		c.setPixelsPerChunk(1 / 1.99); // livello 0, circa 7600 × 4300 chunk: oltre 500 tile L0
		assertEquals(0, c.level());
		assertTrue(Camera.tileCount(c.visibleRect(), 0) > 192);
		int level = c.levelWithin(192);
		assertEquals(1, level);
		assertTrue(Camera.tileCount(c.visibleRect(), level) <= 192);
		// Su uno schermo normale il livello non cambia.
		Camera small = camera(1920, 1080, 1);
		small.setPixelsPerChunk(1 / 1.99);
		assertEquals(0, small.levelWithin(192));
	}

	@Test
	void copyIsIndependent() {
		Camera c = camera(100, 100, 1);
		c.centerOn(5, 6);
		Camera d = c.copy();
		d.panPixels(10, 10);
		assertEquals(5, c.centerX(), EPS);
		assertEquals(6, c.centerZ(), EPS);
	}
}
