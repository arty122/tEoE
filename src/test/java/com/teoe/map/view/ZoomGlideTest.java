package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

/**
 * Lo zoom fluido (WP-100): N scatti arrivano esattamente a {@code 1,25^N}, percorso uguale a ogni frame rate, punto fermo,
 * arrivo esatto, limiti senza accumulo, {@code dt} zero o negativo, centro, interruzioni.
 */
class ZoomGlideTest {
	private static final double STEP = MapInputController.ZOOM_STEP;
	private static final long MS = 1_000_000L;
	private static final double PX = 123;
	private static final double PY = 456;

	private static Camera camera(double ppc) {
		Camera c = new Camera();
		c.setViewport(1000, 600, 1);
		c.centerOn(100, -50);
		c.setPixelsPerChunk(ppc);
		return c;
	}

	/** Fa avanzare {@code z} su {@code c} a frame di {@code frame} ns da {@code t} finché non finisce; l'ultimo istante. */
	private static long run(ZoomGlide z, Camera c, long t, long frame) {
		for (int i = 0; i < 10_000 && z.active(); i++) {
			t += frame;
			z.step(c, false, t);
		}
		assertFalse(z.active());
		return t;
	}

	@Test
	void stepsArriveExactlyAtThePowerOfTheStep() {
		int[][] cases = {{1, 1, 1}, {-1, -1, -1, -1}, {2, -1, 1, -3, 1}, {1, 1, -1, 1}};
		for (int[] amounts : cases) {
			Camera c = camera(2);
			ZoomGlide z = new ZoomGlide();
			long t = 0;
			int n = 0;
			for (int a : amounts) {
				z.scroll(c, Math.pow(STEP, a), PX, PY, false, t);
				t += 16 * MS; // scatti veloci: uno per frame, durante l'animazione
				z.step(c, false, t);
				n += a;
			}
			run(z, c, t, 16 * MS);
			assertEquals(2 * Math.pow(STEP, n), c.pixelsPerChunk(), 1e-12, "scatti " + Arrays.toString(amounts));
		}
	}

	@Test
	void arrivesExactlyOnTheTargetAndStops() {
		Camera c = camera(2);
		ZoomGlide z = new ZoomGlide();
		z.scroll(c, STEP, PX, PY, false, 0);
		assertTrue(z.active());
		assertEquals(2, c.pixelsPerChunk(), 0, "lo scatto non tocca la camera");
		assertEquals(2 * STEP, z.target(), 0);
		assertTrue(z.step(c, false, 16 * MS));
		assertTrue(c.pixelsPerChunk() > 2 && c.pixelsPerChunk() < 2 * STEP);
		long end = run(z, c, 16 * MS, 16 * MS);
		assertEquals(2 * STEP, c.pixelsPerChunk(), 0); // proprio il bersaglio
		assertTrue(end <= 400 * MS, "arrivo in " + end / MS + " ms");
		assertTrue(end >= 200 * MS, "arrivo in " + end / MS + " ms");
		assertFalse(z.step(c, false, end + 16 * MS));
		assertEquals(2 * STEP, c.pixelsPerChunk(), 0);
	}

	@Test
	void sameZoomAt8And33MsPerFrame() {
		long[] frames = {8 * MS, 33 * MS};
		double[] ppc = new double[2];
		double[] centerX = new double[2];
		for (int k = 0; k < 2; k++) {
			Camera c = camera(2);
			ZoomGlide z = new ZoomGlide();
			z.scroll(c, Math.pow(STEP, -4), PX, PY, false, 0);
			long t = 0;
			while (t < 264 * MS) { // 264 ms = 8 · 33: tutti e due i frame rate passano di lì
				t += frames[k];
				z.step(c, false, t);
			}
			assertTrue(z.active(), "a 264 ms non è ancora arrivato");
			ppc[k] = c.pixelsPerChunk();
			centerX[k] = c.centerX();
		}
		assertEquals(ppc[0], ppc[1], 1e-12);
		assertEquals(centerX[0], centerX[1], 1e-9);
		assertTrue(ppc[0] < 2 && ppc[0] > 2 * Math.pow(STEP, -4));
	}

	@Test
	void thePointUnderThePivotStaysStill() {
		Camera c = camera(2);
		double x = c.screenToChunkX(PX);
		double y = c.screenToChunkZ(PY);
		ZoomGlide z = new ZoomGlide();
		z.scroll(c, Math.pow(STEP, 3), PX, PY, false, 0);
		long t = 0;
		while (z.active()) {
			t += 16 * MS;
			z.step(c, false, t);
			assertEquals(x, c.screenToChunkX(PX), 1e-9);
			assertEquals(y, c.screenToChunkZ(PY), 1e-9);
		}
	}

	@Test
	void centerKeepsTheViewportCenter() {
		Camera c = camera(2);
		ZoomGlide z = new ZoomGlide();
		z.scroll(c, STEP, PX, PY, true, 0); // lo scatto col lucchetto: punto fermo al centro
		run(z, c, 0, 16 * MS);
		assertEquals(100, c.centerX(), 1e-9);
		assertEquals(-50, c.centerZ(), 1e-9);
		// Scatto sul cursore, poi la camera segue il giocatore durante l'animazione: da lì il centro resta fermo.
		z.scroll(c, STEP, PX, PY, false, 1000 * MS);
		z.step(c, false, 1016 * MS);
		double cx = c.centerX();
		assertTrue(cx != 100);
		for (long t = 1032 * MS; z.active(); t += 16 * MS) {
			z.step(c, true, t);
			assertEquals(cx, c.centerX(), 1e-9);
		}
		assertEquals(2 * STEP * STEP, c.pixelsPerChunk(), 1e-12);
	}

	@Test
	void noAccumulationBeyondTheLimits() {
		Camera c = camera(30);
		ZoomGlide z = new ZoomGlide();
		z.scroll(c, STEP, PX, PY, false, 0);
		z.scroll(c, STEP, PX, PY, false, 0);
		z.scroll(c, STEP, PX, PY, false, 0);
		assertEquals(Camera.MAX_PIXELS_PER_CHUNK, z.target(), 0);
		z.scroll(c, 1 / STEP, PX, PY, false, 0); // al contrario riparte subito dal limite
		assertEquals(Camera.MAX_PIXELS_PER_CHUNK / STEP, z.target(), 1e-12);
		run(z, c, 0, 16 * MS);
		assertEquals(Camera.MAX_PIXELS_PER_CHUNK / STEP, c.pixelsPerChunk(), 1e-12);

		c.setPixelsPerChunk(Camera.MAX_PIXELS_PER_CHUNK);
		z.scroll(c, STEP, PX, PY, false, 0); // già al limite: niente da animare
		assertFalse(z.active());
		assertEquals(Camera.MAX_PIXELS_PER_CHUNK, c.pixelsPerChunk(), 0);

		double min = c.minPixelsPerChunk();
		c.setPixelsPerChunk(min * 1.5);
		for (int i = 0; i < 5; i++) {
			z.scroll(c, 1 / STEP, PX, PY, false, 0);
		}
		assertEquals(min, z.target(), 0);
		z.scroll(c, STEP, PX, PY, false, 0);
		assertEquals(min * STEP, z.target(), 1e-15);
		run(z, c, 0, 16 * MS);
		assertEquals(min * STEP, c.pixelsPerChunk(), 1e-15);
	}

	@Test
	void zeroOrNegativeDtDoesNothing() {
		Camera c = camera(2);
		ZoomGlide z = new ZoomGlide();
		z.scroll(c, STEP, PX, PY, false, 100 * MS);
		assertFalse(z.step(c, false, 100 * MS));
		assertFalse(z.step(c, false, 50 * MS));
		assertEquals(2, c.pixelsPerChunk(), 0);
		assertTrue(z.active());
		assertTrue(z.step(c, false, 116 * MS));
		assertTrue(c.pixelsPerChunk() > 2);
	}

	@Test
	void finishCompletesOnTheAnimatedCamera() {
		Camera c = camera(2);
		double x = c.screenToChunkX(PX);
		ZoomGlide z = new ZoomGlide();
		z.scroll(c, Math.pow(STEP, 2), PX, PY, false, 0);
		z.step(c, false, 16 * MS);
		z.finish(false);
		assertFalse(z.active());
		assertEquals(2 * STEP * STEP, c.pixelsPerChunk(), 1e-12);
		assertEquals(x, c.screenToChunkX(PX), 1e-9);
	}

	@Test
	void anotherCameraFinishesTheOldOne() {
		Camera a = camera(2);
		Camera b = camera(4);
		ZoomGlide z = new ZoomGlide();
		z.scroll(a, STEP, PX, PY, false, 0);
		assertFalse(z.step(b, false, 16 * MS));
		assertFalse(z.active());
		assertEquals(2 * STEP, a.pixelsPerChunk(), 0);
		assertEquals(4, b.pixelsPerChunk(), 0);
		// Uno scatto su un'altra camera: la vecchia arriva al bersaglio, la nuova parte dal suo zoom.
		z.scroll(a, STEP, PX, PY, false, 0);
		z.scroll(b, STEP, PX, PY, false, 0);
		assertEquals(2 * STEP * STEP, a.pixelsPerChunk(), 1e-12);
		assertEquals(4 * STEP, z.target(), 0);
	}

	@Test
	void zoomChangedFromOutsideCancels() {
		Camera c = camera(2);
		ZoomGlide z = new ZoomGlide();
		z.scroll(c, Math.pow(STEP, 3), PX, PY, false, 0);
		z.step(c, false, 16 * MS);
		c.setPixelsPerChunk(c.minPixelsPerChunk());
		assertFalse(z.step(c, false, 32 * MS));
		assertFalse(z.active());
		assertEquals(c.minPixelsPerChunk(), c.pixelsPerChunk(), 0);
		// Anche finish non tocca più la camera.
		z.scroll(c, STEP, PX, PY, false, 48 * MS);
		c.setPixelsPerChunk(3);
		z.finish(false);
		assertEquals(3, c.pixelsPerChunk(), 0);
		// Uno scatto dopo una modifica da fuori parte dallo zoom di adesso.
		z.scroll(c, STEP, PX, PY, false, 64 * MS);
		c.setPixelsPerChunk(5);
		z.scroll(c, STEP, PX, PY, false, 64 * MS);
		assertEquals(5 * STEP, z.target(), 0);
	}

	@Test
	void newCameraLimitsClampTheTarget() {
		Camera c = new Camera();
		c.setViewport(1000, 600, 2); // minimo 1/512 px per chunk
		c.setPixelsPerChunk(1 / 200.0);
		ZoomGlide z = new ZoomGlide();
		z.scroll(c, Math.pow(STEP, -3), PX, PY, false, 0); // verso 1/390,6
		z.step(c, false, 16 * MS);
		c.setViewport(1000, 600, 1); // minimo 1/256: lo zoom di adesso resta, il bersaglio no
		run(z, c, 16 * MS, 16 * MS);
		assertEquals(1 / 256.0, c.pixelsPerChunk(), 0);

		// Limiti che spostano anche lo zoom attuale: l'animazione continua verso il bersaglio limitato.
		c.setViewport(1000, 600, 2);
		c.setPixelsPerChunk(1 / 300.0);
		z.scroll(c, Math.pow(STEP, -3), PX, PY, false, 0);
		c.setViewport(1000, 600, 1); // 1/300 → 1/256
		z.step(c, false, 16 * MS);
		assertFalse(z.active());
		assertEquals(1 / 256.0, c.pixelsPerChunk(), 0);
	}
}
