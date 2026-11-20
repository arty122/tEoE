package com.teoe.map.minimap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.minimap.MinimapLayout.Rect;

import org.junit.jupiter.api.Test;

class MinimapLayoutTest {
	private static final int M = MinimapLayout.MARGIN;

	@Test
	void sixPositionsWithMarginOnDifferentScreens() {
		int[][] screens = {{854, 480}, {427, 240}, {640, 360}, {960, 540}, {1920, 1080}, {320, 1000}};
		for (int[] s : screens) {
			int w = s[0];
			int h = s[1];
			int size = 128;
			assertEquals(new Rect(M, M, size), rect(MinimapPosition.TOP_LEFT, size, w, h));
			assertEquals(new Rect(M, (h - size) / 2, size), rect(MinimapPosition.MIDDLE_LEFT, size, w, h));
			assertEquals(new Rect(M, h - M - size, size), rect(MinimapPosition.BOTTOM_LEFT, size, w, h));
			assertEquals(new Rect(w - M - size, M, size), rect(MinimapPosition.TOP_RIGHT, size, w, h));
			assertEquals(new Rect(w - M - size, (h - size) / 2, size), rect(MinimapPosition.MIDDLE_RIGHT, size, w, h));
			assertEquals(new Rect(w - M - size, h - M - size, size), rect(MinimapPosition.BOTTOM_RIGHT, size, w, h));
			for (MinimapPosition p : MinimapPosition.values()) {
				Rect r = rect(p, size, w, h);
				assertTrue(r.x() >= M && r.y() >= M && r.right() <= w - M && r.bottom() <= h - M, p + " " + r);
			}
		}
	}

	@Test
	void sizeIsClampedToTheConfigRange() {
		assertEquals(TeoeMapConfig.MIN_MINIMAP_SIZE, rect(MinimapPosition.TOP_LEFT, 10, 1920, 1080).size());
		assertEquals(TeoeMapConfig.MIN_MINIMAP_SIZE, rect(MinimapPosition.TOP_LEFT, -5, 1920, 1080).size());
		assertEquals(TeoeMapConfig.MAX_MINIMAP_SIZE, rect(MinimapPosition.TOP_LEFT, 1000, 1920, 1080).size());
		assertEquals(64, rect(MinimapPosition.TOP_LEFT, 64, 1920, 1080).size());
		assertEquals(256, rect(MinimapPosition.TOP_LEFT, 256, 1920, 1080).size());
		assertEquals(200, rect(MinimapPosition.TOP_LEFT, 200, 1920, 1080).size());
	}

	@Test
	void sizeShrinksToFitSmallScreens() {
		// Schermo da 200×150: il lato massimo è 150 − 2·4 = 142.
		Rect r = rect(MinimapPosition.BOTTOM_RIGHT, 256, 200, 150);
		assertEquals(142, r.size());
		assertEquals(new Rect(200 - M - 142, 150 - M - 142, 142), r);
		// Più piccolo del minimo della config: vince lo schermo.
		assertEquals(42, rect(MinimapPosition.TOP_LEFT, 64, 50, 80).size());
		// Schermo minuscolo: almeno 1 px.
		assertEquals(1, rect(MinimapPosition.MIDDLE_RIGHT, 128, 5, 5).size());
	}

	@Test
	void topRightMovesBelowStatusEffectIcons() {
		// Solo effetti positivi: icone da y = 1 a 25.
		Rect r = MinimapLayout.rect(MinimapPosition.TOP_RIGHT, 128, 854, 480, 25);
		assertEquals(new Rect(854 - M - 128, 25 + M, 128), r);
		// Anche negativi: fino a y = 51.
		assertEquals(51 + M, MinimapLayout.rect(MinimapPosition.TOP_RIGHT, 128, 854, 480, 51).y());
		// Le altre posizioni non si spostano.
		for (MinimapPosition p : MinimapPosition.values()) {
			if (p != MinimapPosition.TOP_RIGHT) {
				assertEquals(rect(p, 128, 854, 480), MinimapLayout.rect(p, 128, 854, 480, 51), p.name());
			}
		}
		// Schermo basso: si ferma sul margine in basso invece di uscire.
		Rect low = MinimapLayout.rect(MinimapPosition.TOP_RIGHT, 128, 400, 160, 51);
		assertEquals(160 - M - 128, low.y());
	}

	private static Rect rect(MinimapPosition p, int size, int w, int h) {
		return MinimapLayout.rect(p, size, w, h, 0);
	}
}
