package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

/**
 * L'inerzia del pan nell'input della mappa (WP-70): la mappa scivola dopo un trascinamento veloce; un click, il blocco
 * della camera e {@code reset} la fermano; il pan del trascinamento resta quello di prima. WP-100: attrito di 0,22 s, la
 * scivolata continua durante lo zoom fluido.
 */
class MapInputInertiaTest {
	private static final double EPS = 1e-9;
	private static final int LEFT = GLFW.GLFW_MOUSE_BUTTON_LEFT;
	private static final int RIGHT = GLFW.GLFW_MOUSE_BUTTON_RIGHT;
	private static final int PRESS = GLFW.GLFW_PRESS;
	private static final int RELEASE = GLFW.GLFW_RELEASE;
	private static final long FRAME = 16_000_000L;

	private final Camera camera = new Camera();
	private boolean locked;
	private long now;
	private MapInputController input;

	@BeforeEach
	void setUp() {
		camera.setViewport(800, 600, 1);
		camera.setPixelsPerChunk(4);
		camera.centerOn(100, 200);
		input = new MapInputController(() -> camera, () -> null, () -> locked, () -> locked = !locked, () -> {
		}, () -> {
		}, () -> null, () -> now);
	}

	/** Trascina verso destra di 20 px a frame per 10 frame (1250 px/s) e rilascia. */
	private void fastDrag() {
		double x = 100;
		input.onMouseButton(LEFT, PRESS, 0, x, 300);
		for (int i = 0; i < 10; i++) {
			now += FRAME;
			x += 20;
			input.onFrame(x, 300);
		}
		input.onMouseButton(LEFT, RELEASE, 0, x, 300);
	}

	private void frame() {
		now += FRAME;
		input.onFrame(400, 300);
	}

	@Test
	void dragPanIsUnchangedAndGlideFollows() {
		fastDrag();
		assertEquals(100 - 200 / 4.0, camera.centerX(), EPS); // 200 px di trascinamento, come senza inerzia
		assertEquals(200, camera.centerZ(), EPS);
		frame();
		assertTrue(camera.centerX() < 50); // continua verso ovest
		assertEquals(200, camera.centerZ(), EPS);
	}

	@Test
	void anyClickStopsTheGlide() {
		fastDrag();
		frame();
		input.onMouseButton(RIGHT, PRESS, 0, 400, 300);
		double x = camera.centerX();
		frame();
		assertEquals(x, camera.centerX(), EPS);
	}

	@Test
	void lockStopsTheGlide() {
		fastDrag();
		locked = true;
		double x = camera.centerX();
		frame();
		locked = false;
		frame();
		assertEquals(x, camera.centerX(), EPS);
	}

	@Test
	void resetStopsTheGlide() {
		fastDrag();
		input.reset();
		double x = camera.centerX();
		frame();
		assertEquals(x, camera.centerX(), EPS);
	}

	@Test
	void scrollKeepsTheGlide() {
		fastDrag();
		input.onScroll(1, 400, 300);
		double x = camera.centerX();
		frame();
		assertTrue(camera.centerX() < x);
		assertTrue(camera.pixelsPerChunk() > 4); // WP-100: lo zoom fluido va avanti insieme alla scivolata
		for (int i = 0; i < 100; i++) {
			frame();
		}
		assertEquals(4 * MapInputController.ZOOM_STEP, camera.pixelsPerChunk(), 0);
	}

	@Test
	void glideWithTheShorterFriction() {
		assertEquals(0.22, PanInertia.FRICTION_SEC, 0); // WP-100: da 0,3
		fastDrag();
		double start = camera.centerX();
		long t0 = now;
		double prev = start;
		while (true) {
			frame();
			if (camera.centerX() == prev) {
				break;
			}
			prev = camera.centerX();
			assertTrue(now - t0 < 2_000_000_000L);
		}
		double travelPx = (start - camera.centerX()) * 4;
		// Strada al massimo v₀ · attrito (1250 px/s · 0,22 s = 275 px, con la 0,3 sarebbero 375 px); la velocità
		// stimata è poco sotto i 1250 px/s e la scivolata finisce sotto i 10 px/s.
		assertTrue(travelPx < 1250 * 0.22, "strada " + travelPx);
		assertTrue(travelPx > 0.9 * 1250 * 0.22, "strada " + travelPx);
		// Durata attrito · ln(v₀ / 10): circa 1,06 s (con la 0,3 erano 1,45 s).
		assertTrue(now - t0 < 1_200_000_000L, "durata " + (now - t0));
	}
}
