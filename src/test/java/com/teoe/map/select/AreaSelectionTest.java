package com.teoe.map.select;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** L'etichetta delle dimensioni della selezione resta dentro lo schermo anche con un'area più grande (WP-78). */
class AreaSelectionTest {
	private static final int LINE = 9;
	private static final int H = 600;

	@Test
	void labelGoesAboveWhenThereIsRoom() {
		assertEquals(100 - LINE - 3, AreaSelection.labelY(100, 200, LINE, H));
	}

	@Test
	void labelGoesBelowWhenTheTopIsOffScreen() {
		assertEquals(203, AreaSelection.labelY(-2, 200, LINE, H));
		assertEquals(203, AreaSelection.labelY(5, 200, LINE, H));
	}

	@Test
	void labelGoesInsideWhenTheAreaCoversTheScreen() {
		assertEquals(4, AreaSelection.labelY(-2, H + 2, LINE, H));
		assertEquals(14, AreaSelection.labelY(10, H + 2, LINE, H));
	}

	@Test
	void labelStaysOnAVeryShortScreen() {
		assertEquals(2, AreaSelection.labelY(-2, 14, LINE, 12));
	}
}
