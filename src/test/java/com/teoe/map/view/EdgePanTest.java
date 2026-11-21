package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Lo scorrimento al bordo (WP-78): velocità nella fascia, zero fuori, diagonale negli angoli, percorso uguale a 8 e
 * 33 ms per frame, arresto.
 */
class EdgePanTest {
	private static final double EPS = 1e-9;
	private static final int W = 800;
	private static final int H = 600;
	private static final long MS = 1_000_000L;

	@Test
	void speedGrowsTowardTheEdge() {
		assertEquals(0, EdgePan.axisSpeed(EdgePan.EDGE_PX, W), EPS);
		assertEquals(-EdgePan.EDGE_SPEED / 2, EdgePan.axisSpeed(EdgePan.EDGE_PX / 2, W), EPS);
		assertEquals(-EdgePan.EDGE_SPEED, EdgePan.axisSpeed(0, W), EPS);
		assertEquals(EdgePan.EDGE_SPEED / 2, EdgePan.axisSpeed(W - EdgePan.EDGE_PX / 2, W), EPS);
		assertEquals(EdgePan.EDGE_SPEED, EdgePan.axisSpeed(W, W), EPS);
		assertTrue(EdgePan.axisSpeed(W - 2, W) > EdgePan.axisSpeed(W - 10, W));
	}

	@Test
	void beyondTheEdgeIsFullSpeed() {
		assertEquals(-EdgePan.EDGE_SPEED, EdgePan.axisSpeed(-30, W), EPS);
		assertEquals(EdgePan.EDGE_SPEED, EdgePan.axisSpeed(W + 30, W), EPS);
	}

	@Test
	void zeroOutsideTheBand() {
		assertEquals(0, EdgePan.axisSpeed(400, W), EPS);
		assertEquals(0, EdgePan.axisSpeed(EdgePan.EDGE_PX + 1, W), EPS);
		assertEquals(0, EdgePan.axisSpeed(W - EdgePan.EDGE_PX - 1, W), EPS);
		assertEquals(0, EdgePan.axisSpeed(10, 0), EPS);
		assertEquals(0, EdgePan.axisSpeed(Double.NaN, W), EPS);

		EdgePan p = new EdgePan();
		p.start(0);
		assertNull(p.step(400, 300, W, H, 16 * MS));
	}

	@Test
	void stepMovesTowardTheEdge() {
		EdgePan p = new EdgePan();
		p.start(0);
		double[] d = p.step(W - 1, 300, W, H, 100 * MS);
		assertNotNull(d);
		assertEquals(EdgePan.axisSpeed(W - 1, W) * 0.1, d[0], EPS);
		assertEquals(0, d[1], EPS);
		d = p.step(5, 300, W, H, 200 * MS);
		assertNotNull(d);
		assertTrue(d[0] < 0);
	}

	@Test
	void cornersMoveDiagonally() {
		EdgePan p = new EdgePan();
		p.start(0);
		double[] d = p.step(0, 0, W, H, 50 * MS);
		assertNotNull(d);
		assertEquals(-EdgePan.EDGE_SPEED * 0.05, d[0], EPS);
		assertEquals(-EdgePan.EDGE_SPEED * 0.05, d[1], EPS);
		d = p.step(W, H, W, H, 100 * MS);
		assertNotNull(d);
		assertEquals(EdgePan.EDGE_SPEED * 0.05, d[0], EPS);
		assertEquals(EdgePan.EDGE_SPEED * 0.05, d[1], EPS);
	}

	/** Gli stessi 264 ms con frame di 8 ms e di 33 ms (circa 125 e 30 FPS) portano allo stesso punto. */
	@Test
	void sameDistanceAtAnyFrameRate() {
		double expected = EdgePan.axisSpeed(W - 6, W) * 0.264;
		assertTrue(expected > 0);
		assertEquals(expected, run(8 * MS, 33), 1e-6);
		assertEquals(expected, run(33 * MS, 8), 1e-6);
	}

	/** Lo spostamento totale in x con il cursore fermo a 6 px dal bordo destro per {@code frames} frame. */
	private static double run(long frame, int frames) {
		EdgePan p = new EdgePan();
		long t = 0;
		p.start(t);
		double total = 0;
		for (int i = 0; i < frames; i++) {
			t += frame;
			double[] d = p.step(W - 6, 300, W, H, t);
			if (d != null) {
				total += d[0];
			}
		}
		return total;
	}

	@Test
	void longFramesCountAsTheMaximum() {
		EdgePan p = new EdgePan();
		p.start(0);
		double[] d = p.step(0, 300, W, H, 2_000 * MS);
		assertNotNull(d);
		assertEquals(-EdgePan.EDGE_SPEED * EdgePan.MAX_STEP_NANOS / 1e9, d[0], EPS);
	}

	@Test
	void stopsAndRestartsWithoutJumping() {
		EdgePan p = new EdgePan();
		assertFalse(p.running());
		assertNull(p.step(0, 0, W, H, 10 * MS)); // non partito
		p.start(0);
		assertTrue(p.running());
		p.stop();
		assertFalse(p.running());
		assertNull(p.step(0, 0, W, H, 50 * MS));
		p.start(1_000 * MS); // il tempo da fermo non conta
		double[] d = p.step(0, 0, W, H, 1_010 * MS);
		assertNotNull(d);
		assertEquals(-EdgePan.EDGE_SPEED * 0.01, d[0], EPS);
	}

	@Test
	void leavingTheBandStopsMovingButNotTheClock() {
		EdgePan p = new EdgePan();
		p.start(0);
		assertNull(p.step(400, 300, W, H, 500 * MS));
		double[] d = p.step(0, 300, W, H, 510 * MS); // rientrato: conta solo questo frame
		assertNotNull(d);
		assertEquals(-EdgePan.EDGE_SPEED * 0.01, d[0], EPS);
	}
}
