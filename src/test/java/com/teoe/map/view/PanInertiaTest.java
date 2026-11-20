package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** L'inerzia del pan (WP-70): partenza, attrito indipendente dal frame rate, arresto. */
class PanInertiaTest {
	private static final long FRAME = 16_000_000L;

	/** Un trascinamento a velocità costante {@code (vx, vy)} px/s per {@code frames} frame; restituisce l'ultimo istante. */
	private static long dragAt(PanInertia in, double vx, double vy, int frames) {
		long t = 0;
		in.startDrag(t);
		for (int i = 0; i < frames; i++) {
			t += FRAME;
			in.drag(vx * FRAME / 1e9, vy * FRAME / 1e9, t);
		}
		return t;
	}

	@Test
	void fastReleaseGlidesInTheDragDirection() {
		PanInertia in = new PanInertia();
		long t = dragAt(in, 1000, -500, 20);
		in.release(t);
		assertTrue(in.gliding());
		double[] d = in.step(t + FRAME);
		assertNotNull(d);
		assertTrue(d[0] > 0);
		assertTrue(d[1] < 0);
		assertEquals(-0.5, d[1] / d[0], 1e-9);
	}

	@Test
	void slowDragDoesNotGlide() {
		PanInertia in = new PanInertia();
		long t = dragAt(in, 50, 0, 20);
		in.release(t);
		assertFalse(in.gliding());
		assertNull(in.step(t + FRAME));
	}

	@Test
	void stoppingBeforeReleaseDoesNotGlide() {
		PanInertia in = new PanInertia();
		long t = dragAt(in, 2000, 0, 20);
		for (int i = 0; i < 6; i++) { // cursore fermo per 96 ms
			t += FRAME;
			in.drag(0, 0, t);
		}
		in.release(t);
		assertFalse(in.gliding());
	}

	@Test
	void totalTravelDoesNotDependOnFrameRate() {
		double[] totals = new double[2];
		long[] frames = {8_000_000L, 33_000_000L};
		for (int k = 0; k < 2; k++) {
			PanInertia in = new PanInertia();
			long t = dragAt(in, 1500, 0, 30);
			in.release(t);
			long end = t + 500_000_000L;
			while (t < end) {
				t = Math.min(end, t + frames[k]);
				double[] d = in.step(t);
				if (d == null) {
					break;
				}
				totals[k] += d[0];
			}
		}
		assertEquals(totals[0], totals[1], 1e-6);
	}

	@Test
	void glideStopsByItself() {
		PanInertia in = new PanInertia();
		long t = dragAt(in, 3000, 0, 20);
		in.release(t);
		for (int i = 0; i < 1000 && in.gliding(); i++) {
			t += FRAME;
			in.step(t);
		}
		assertFalse(in.gliding());
		// v0 · attrito è il massimo percorribile: la scivolata finisce prima
	}

	@Test
	void startSpeedIsCapped() {
		PanInertia in = new PanInertia();
		long t = dragAt(in, 100_000, 0, 20);
		in.release(t);
		double[] d = in.step(t + 1_000_000_000_000L); // tutta la scivolata in un passo
		assertNotNull(d);
		assertEquals(PanInertia.MAX_PX_PER_SEC * PanInertia.FRICTION_SEC, d[0], 1e-6);
	}

	@Test
	void cancelStops() {
		PanInertia in = new PanInertia();
		long t = dragAt(in, 1000, 0, 20);
		in.release(t);
		in.cancel();
		assertFalse(in.gliding());
		assertNull(in.step(t + FRAME));
	}

	@Test
	void releaseWithoutDragDoesNothing() {
		PanInertia in = new PanInertia();
		in.release(0);
		assertFalse(in.gliding());
	}
}
