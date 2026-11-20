package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Lo spostamento animato della camera (WP-70): corsa, bersaglio che si muove, distanza massima, arresto. */
class CenterGlideTest {
	private static final double EPS = 1e-9;
	private static final long D = CenterGlide.DURATION_NANOS;

	private final Camera cam = new Camera();
	private final CenterGlide glide = new CenterGlide();

	@BeforeEach
	void setUp() {
		cam.setViewport(800, 600, 1);
		cam.setPixelsPerChunk(4);
		cam.centerOn(0, 0);
	}

	@Test
	void easeEnds() {
		assertEquals(0, CenterGlide.ease(0), EPS);
		assertEquals(1, CenterGlide.ease(1), EPS);
		assertTrue(CenterGlide.ease(0.5) > 0.5); // rallenta alla fine
	}

	@Test
	void startDoesNotMoveTheCamera() {
		assertTrue(glide.start(cam, 100, 50, 0));
		assertEquals(0, cam.centerX(), EPS);
		assertEquals(0, cam.centerZ(), EPS);
	}

	@Test
	void glidesAndEndsOnTheTarget() {
		glide.start(cam, 100, 50, 0);
		glide.step(cam, 100, 50, D / 2);
		assertEquals(100 * CenterGlide.ease(0.5), cam.centerX(), EPS);
		assertEquals(50 * CenterGlide.ease(0.5), cam.centerZ(), EPS);
		assertTrue(glide.active());
		assertTrue(glide.step(cam, 100, 50, D));
		assertEquals(100, cam.centerX(), EPS);
		assertEquals(50, cam.centerZ(), EPS);
		assertFalse(glide.active());
		assertFalse(glide.step(cam, 0, 0, 2 * D));
		assertEquals(100, cam.centerX(), EPS);
	}

	@Test
	void movingTargetIsFollowed() {
		glide.start(cam, 100, 0, 0);
		glide.step(cam, 120, 10, D / 2);
		assertEquals(120 * CenterGlide.ease(0.5), cam.centerX(), EPS);
		glide.step(cam, 130, 20, D + 1);
		assertEquals(130, cam.centerX(), EPS);
		assertEquals(20, cam.centerZ(), EPS);
	}

	@Test
	void farTargetIsNotAnimated() {
		// 2 schermi = 1600 px = 400 chunk a 4 px per chunk
		assertTrue(glide.start(cam, 400, 0, 0));
		assertFalse(glide.start(cam, 401, 0, 0));
		assertFalse(glide.active());
	}

	@Test
	void targetAlreadyReachedIsNotAnimated() {
		assertFalse(glide.start(cam, 0.1, 0, 0)); // 0,4 px
	}

	@Test
	void cancelLeavesTheCameraWhereItIs() {
		glide.start(cam, 100, 0, 0);
		glide.step(cam, 100, 0, D / 3);
		double x = cam.centerX();
		glide.cancel();
		assertFalse(glide.step(cam, 100, 0, D));
		assertEquals(x, cam.centerX(), EPS);
	}
}
