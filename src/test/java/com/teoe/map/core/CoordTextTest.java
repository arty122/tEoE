package com.teoe.map.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.teoe.map.nav.NavTask;

import org.junit.jupiter.api.Test;

/** {@link CoordText} (WP-50): il segnaposto delle coordinate e la maschera delle etichette delle azioni in coda. */
class CoordTextTest {
	@Test
	void ofShowsTheNumberOrThePlaceholder() {
		assertEquals("123", CoordText.of(123, false));
		assertEquals("-456", CoordText.of(-456, false));
		assertEquals("0", CoordText.of(0, false));
		assertEquals(String.valueOf(Integer.MIN_VALUE), CoordText.of(Integer.MIN_VALUE, false));
		assertEquals("???", CoordText.of(123, true));
		assertEquals("???", CoordText.of(-456, true));
		assertEquals("???", CoordText.of(0, true));
		assertEquals(CoordText.PLACEHOLDER, CoordText.of(Integer.MAX_VALUE, true));
	}

	@Test
	void labelsWithCoordinatesHideTheFirstTwoIntegers() {
		// Modelli it ed en di nav.goto.label, nav.finish.label, nav.spiral.label.
		assertEquals("Vai a ??? ???", CoordText.maskLabel(NavTask.Kind.GOTO, "Vai a 1200 -340", true));
		assertEquals("Go to ??? ???", CoordText.maskLabel(NavTask.Kind.GOTO, "Go to 1200 -340", true));
		assertEquals("Finisci qui ??? ???", CoordText.maskLabel(NavTask.Kind.FINISH, "Finisci qui 0 -7", true));
		assertEquals("Finish here ??? ???", CoordText.maskLabel(NavTask.Kind.FINISH, "Finish here -1 2", true));
		assertEquals("Spirale da ??? ??? (5 giri)",
				CoordText.maskLabel(NavTask.Kind.SPIRAL, "Spirale da -8 16 (5 giri)", true));
		assertEquals("Spiral from ??? ??? (100 turns)",
				CoordText.maskLabel(NavTask.Kind.SPIRAL, "Spiral from 30000000 -30000000 (100 turns)", true));
	}

	@Test
	void labelsOfOtherModsHideAtMostTheFirstTwoIntegers() {
		// Un GOTO accodato da una mod con un'etichetta sua (NavigationApi.addGoal).
		assertEquals("Base ??? ??? livello 3",
				CoordText.maskLabel(NavTask.Kind.GOTO, "Base 100 200 livello 3", true));
		assertEquals("Portale ???", CoordText.maskLabel(NavTask.Kind.GOTO, "Portale 42", true));
		assertEquals("Portale del Nether", CoordText.maskLabel(NavTask.Kind.GOTO, "Portale del Nether", true));
		assertEquals("", CoordText.maskLabel(NavTask.Kind.GOTO, "", true));
		assertEquals("X=??? Z=???", CoordText.maskLabel(NavTask.Kind.GOTO, "X=10 Z=-20", true));
		// Caratteri speciali della sostituzione (\ e $) nel resto dell'etichetta restano com'erano.
		assertEquals("a$b\\c ???", CoordText.maskLabel(NavTask.Kind.GOTO, "a$b\\c 5", true));
	}

	@Test
	void labelsWithoutCoordinatesAndTheOptionOffAreUnchanged() {
		String area = "Area 120×80 chunk (5 righe, ~9.6 km)";
		assertEquals(area, CoordText.maskLabel(NavTask.Kind.AREA_SCAN, area, true));
		String trails = "Trail del Nether 300×200 chunk (2 trail, ~45.2 km)";
		assertEquals(trails, CoordText.maskLabel(NavTask.Kind.TRAIL_SCAN, trails, true));
		String follow = "Trail follower (Predictive)";
		assertEquals(follow, CoordText.maskLabel(NavTask.Kind.TRAIL_FOLLOW, follow, true));
		for (NavTask.Kind kind : NavTask.Kind.values()) {
			assertEquals("Vai a 1200 -340", CoordText.maskLabel(kind, "Vai a 1200 -340", false), kind.name());
		}
	}
}
