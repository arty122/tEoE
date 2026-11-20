package com.teoe.map.render;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MapThemeTest {
	@Test
	void alphaReplacesOnlyTheAlpha() {
		assertEquals(0x305EC8F0, MapTheme.alpha(0xFF5EC8F0, 0x30));
		assertEquals(0xFF123456, MapTheme.alpha(0x00123456, 0xFF));
		assertEquals(0x00123456, MapTheme.alpha(0xFF123456, 0));
	}

	@Test
	void alphaIsClamped() {
		assertEquals(0xFF123456, MapTheme.alpha(0x00123456, 300));
		assertEquals(0x00123456, MapTheme.alpha(0xFF123456, -5));
	}

	@Test
	void mixEnds() {
		assertEquals(0xFF102030, MapTheme.mix(0xFF102030, 0x00F0E0D0, 0f));
		assertEquals(0x00F0E0D0, MapTheme.mix(0xFF102030, 0x00F0E0D0, 1f));
	}

	@Test
	void mixMiddleRoundsEachComponent() {
		// (0 + 255) / 2 = 127,5 → 128 per ogni componente, alpha compreso
		assertEquals(0x80808080, MapTheme.mix(0x00000000, 0xFFFFFFFF, 0.5f));
		assertEquals(0xFF808080, MapTheme.mix(0xFF000000, 0xFFFFFFFF, 0.5f));
	}

	@Test
	void mixIsClamped() {
		assertEquals(0xFF000000, MapTheme.mix(0xFF000000, 0xFFFFFFFF, -1f));
		assertEquals(0xFFFFFFFF, MapTheme.mix(0xFF000000, 0xFFFFFFFF, 2f));
	}
}
