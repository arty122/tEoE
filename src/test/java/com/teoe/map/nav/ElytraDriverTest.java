package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.elytra.ElytraPilot;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/** {@link ElytraDriver} (WP-33) con un pilota finto: tentativi, errori, annullamento e fine coda. */
class ElytraDriverTest {
	private static final class FakePilot implements ElytraDriver.Pilot {
		final List<BlockXZ> paths = new ArrayList<>();
		int stops;
		ElytraPilot.Status status = ElytraPilot.Status.IDLE;

		@Override
		public void pathTo(int x, int z) {
			paths.add(new BlockXZ(x, z));
			status = ElytraPilot.Status.WORKING;
		}

		@Override
		public void stop() {
			stops++;
			status = ElytraPilot.Status.IDLE;
		}

		@Override
		public ElytraPilot.Status status() {
			return status;
		}
	}

	private static NavDriver.Status ticks(ElytraDriver d, int n) {
		NavDriver.Status s = NavDriver.Status.OK;
		for (int i = 0; i < n; i++) {
			s = d.tick();
			if (s != NavDriver.Status.OK) {
				return s;
			}
		}
		return s;
	}

	@Test
	void startFliesToTheGoalAndWorkingIsOk() {
		FakePilot p = new FakePilot();
		ElytraDriver d = new ElytraDriver(p);
		d.start(new BlockXZ(1000, -200));
		assertEquals(List.of(new BlockXZ(1000, -200)), p.paths);
		assertEquals(NavDriver.Status.OK, ticks(d, 500));
		assertEquals(1, p.paths.size());
	}

	@Test
	void aMissingPathIsRetriedThenFails() {
		FakePilot p = new FakePilot();
		ElytraDriver d = new ElytraDriver(p);
		d.start(new BlockXZ(10, 10));
		for (int retry = 1; retry <= ElytraDriver.MAX_RETRIES; retry++) {
			p.status = ElytraPilot.Status.PATH_FAILED;
			assertEquals(NavDriver.Status.OK, ticks(d, ElytraDriver.RETRY_TICKS - 1));
			assertEquals(retry, p.paths.size(), "nessun tentativo prima di " + ElytraDriver.RETRY_TICKS + " tick");
			assertEquals(NavDriver.Status.OK, d.tick());
			assertEquals(retry + 1, p.paths.size());
		}
		p.status = ElytraPilot.Status.PATH_FAILED;
		assertEquals(NavDriver.Status.FAILED, ticks(d, ElytraDriver.RETRY_TICKS));
		assertEquals(NavDriver.Status.OK, d.tick(), "dopo il fallimento il driver non ha più un goal");
	}

	@Test
	void anIdlePilotWithAGoalIsRestartedLikeAMissingPath() {
		FakePilot p = new FakePilot();
		ElytraDriver d = new ElytraDriver(p);
		d.start(new BlockXZ(10, 10));
		p.status = ElytraPilot.Status.IDLE; // atterrato prima del raggio di arrivo
		assertEquals(NavDriver.Status.OK, ticks(d, ElytraDriver.RETRY_TICKS));
		assertEquals(2, p.paths.size());
	}

	@Test
	void aPilotFailureFailsAtOnce() {
		FakePilot p = new FakePilot();
		ElytraDriver d = new ElytraDriver(p);
		d.start(new BlockXZ(10, 10));
		p.status = ElytraPilot.Status.FAILED;
		assertEquals(NavDriver.Status.FAILED, d.tick());
	}

	@Test
	void cancelStopsThePilotAndFinishLetsItLand() {
		FakePilot p = new FakePilot();
		ElytraDriver d = new ElytraDriver(p);
		d.start(new BlockXZ(10, 10));
		d.finish();
		assertEquals(0, p.stops, "a fine coda il pilota continua e atterra");
		p.status = ElytraPilot.Status.PATH_FAILED;
		assertEquals(NavDriver.Status.OK, ticks(d, 200), "senza goal nessun nuovo tentativo");
		assertEquals(1, p.paths.size());

		d.start(new BlockXZ(20, 20));
		d.cancel();
		assertEquals(1, p.stops);
		assertEquals(NavDriver.Status.OK, d.tick());
	}
}
