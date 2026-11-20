package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SetbackWatchTest {
	/**
	 * Setback ogni {@code every} tick da {@code from} a {@code to} compresi, giocatore fermo in (x, 0); il primo tick in
	 * cui scatta, o -1.
	 */
	private static long run(SetbackWatch watch, long from, long to, int every, double x) {
		for (long t = from; t <= to; t++) {
			if ((t - from) % every == 0) {
				watch.onSetback(t);
			}
			if (watch.onTick(t, x, 0, true)) {
				return t;
			}
		}
		return -1;
	}

	@Test
	void continuousSetbacksWithoutProgressTriggerAfterFiveSeconds() {
		SetbackWatch watch = new SetbackWatch();
		for (long t = 0; t < SetbackWatch.STUCK_TICKS; t++) {
			if (t % 10 == 0) {
				watch.onSetback(t);
			}
			assertFalse(watch.onTick(t, 0, 0, true), "tick " + t);
		}
		assertTrue(watch.onTick(SetbackWatch.STUCK_TICKS, 0, 0, true));
		// dopo lo scatto serve una serie nuova
		assertFalse(watch.onTick(SetbackWatch.STUCK_TICKS + 1, 0, 0, true));
	}

	@Test
	void aGapLongerThanOneSecondRestartsTheSeries() {
		SetbackWatch watch = new SetbackWatch();
		assertTrue(run(watch, 0, 60, 10, 0) < 0);
		// buco di 21 tick: la serie si chiude
		for (long t = 61; t <= 80; t++) {
			assertFalse(watch.onTick(t, 0, 0, true));
		}
		assertFalse(watch.onTick(81, 0, 0, true));
		// la serie nuova parte da 81: nessuno scatto prima di 181
		assertTrue(run(watch, 81, 180, 10, 0) < 0);
		assertTrue(watch.onTick(181, 0, 0, true));
	}

	@Test
	void setbacksWithProgressDoNotTriggerAndTheWindowRestarts() {
		SetbackWatch watch = new SetbackWatch();
		for (long t = 0; t <= SetbackWatch.STUCK_TICKS; t++) {
			if (t % 10 == 0) {
				watch.onSetback(t);
			}
			// 16 blocchi in 100 tick: il server accetta parte del volo
			assertFalse(watch.onTick(t, t * SetbackWatch.MIN_PROGRESS_BLOCKS / SetbackWatch.STUCK_TICKS, 0, true));
		}
		// poi fermo: la finestra è ripartita al tick 100
		double x = SetbackWatch.MIN_PROGRESS_BLOCKS;
		for (long t = SetbackWatch.STUCK_TICKS + 1; t < 2 * SetbackWatch.STUCK_TICKS; t++) {
			if (t % 10 == 0) {
				watch.onSetback(t);
			}
			assertFalse(watch.onTick(t, x, 0, true), "tick " + t);
		}
		watch.onSetback(2 * SetbackWatch.STUCK_TICKS);
		assertTrue(watch.onTick(2 * SetbackWatch.STUCK_TICKS, x, 0, true));
	}

	@Test
	void notCountingResetsTheSeries() {
		SetbackWatch watch = new SetbackWatch();
		assertTrue(run(watch, 0, 90, 5, 0) < 0);
		// a terra, nel decollo o durante il protocollo
		watch.onSetback(91);
		assertFalse(watch.onTick(91, 0, 0, false));
		// da qui serve una serie nuova di 100 tick
		assertTrue(run(watch, 92, 191, 5, 0) < 0);
		watch.onSetback(192);
		assertTrue(watch.onTick(192, 0, 0, true));
	}

	@Test
	void resetNeedsANewFullSeries() {
		SetbackWatch watch = new SetbackWatch();
		assertTrue(run(watch, 0, 99, 5, 0) < 0);
		watch.reset();
		assertTrue(run(watch, 100, 199, 5, 0) < 0);
		watch.onSetback(200);
		assertTrue(watch.onTick(200, 0, 0, true));
	}

	@Test
	void noSetbacksNeverTrigger() {
		SetbackWatch watch = new SetbackWatch();
		for (long t = 0; t < 1000; t++) {
			assertFalse(watch.onTick(t, 0, 0, true));
		}
	}
}
