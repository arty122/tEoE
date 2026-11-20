package com.teoe.map.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RecentOldWindowTest {
	private static final long SEC = 1_000_000_000L;

	@Test
	void windowIsThreeSeconds() {
		assertEquals(3 * SEC, RecentOldWindow.WINDOW_NANOS);
	}

	/** WP-45: la soglia è una costante, 2 pacchetti (il default della vecchia opzione). */
	@Test
	void thresholdIsTwoSignals() {
		assertEquals(2, RecentOldWindow.MIN_SIGNALS);
		RecentOldWindow w = new RecentOldWindow();
		w.classified(0, 0, 0);
		assertFalse(w.signal(0, 0, SEC, RecentOldWindow.MIN_SIGNALS));
		assertTrue(w.signal(0, 0, 2 * SEC, RecentOldWindow.MIN_SIGNALS));
	}

	@Test
	void thresholdOneNeedsASingleSignal() {
		RecentOldWindow w = new RecentOldWindow();
		w.classified(3, -4, 100 * SEC);
		assertTrue(w.signal(3, -4, 100 * SEC, 1));
		assertFalse(w.signal(5, 5, 100 * SEC, 1), "mai classificato");
		assertEquals(1, w.size());
	}

	@Test
	void thresholdTwoNeedsTwoSignalsInsideTheWindow() {
		RecentOldWindow w = new RecentOldWindow();
		w.classified(3, -4, 100 * SEC);
		assertFalse(w.signal(3, -4, 100 * SEC, 2), "un segnale solo non basta");
		assertTrue(w.signal(3, -4, 103 * SEC, 2), "estremo della finestra incluso");
		assertTrue(w.signal(3, -4, 103 * SEC, 2), "oltre la soglia resta vero finché la voce c'è");

		w.classified(1, 1, 0);
		assertFalse(w.signal(1, 1, SEC, 2));
		assertFalse(w.signal(1, 1, 3 * SEC + 1, 2), "il secondo segnale arriva fuori dalla finestra");
		assertFalse(w.signal(1, 1, 2 * SEC, 2), "una voce scaduta non torna valida");
		assertEquals(1, w.size(), "la voce scaduta si toglie");
	}

	@Test
	void expiredEntryIsRemovedEvenWithoutReachingTheThreshold() {
		RecentOldWindow w = new RecentOldWindow();
		w.classified(7, 7, 0);
		assertFalse(w.signal(7, 7, 4 * SEC, 1));
		assertEquals(0, w.size());
	}

	@Test
	void newClassificationRestartsTheCount() {
		RecentOldWindow w = new RecentOldWindow();
		w.classified(2, 2, 0);
		assertFalse(w.signal(2, 2, 0, 2));
		w.classified(2, 2, 10 * SEC);
		assertFalse(w.signal(2, 2, 10 * SEC, 2), "conteggio da zero dopo una nuova classificazione");
		assertTrue(w.signal(2, 2, 11 * SEC, 2));
	}

	@Test
	void unloadRemoveAndLevelChangeCloseTheWindow() {
		RecentOldWindow w = new RecentOldWindow();
		w.classified(1, 1, 0);
		w.classified(-1, 1, 0);
		w.classified(Integer.MIN_VALUE, Integer.MAX_VALUE, 0);
		assertEquals(3, w.size());
		assertFalse(w.signal(1, 1, 0, 2));
		w.remove(1, 1); // unload o upgrade riuscito
		assertFalse(w.signal(1, 1, 0, 1));
		w.classified(1, 1, 0);
		assertFalse(w.signal(1, 1, 0, 2), "il conteggio non sopravvive a remove");
		assertTrue(w.signal(-1, 1, 0, 1), "chiavi distinte anche con coordinate negative");
		assertTrue(w.signal(Integer.MIN_VALUE, Integer.MAX_VALUE, 0, 1));
		w.clear();
		assertEquals(0, w.size());
		assertFalse(w.signal(-1, 1, 0, 1));
	}
}
