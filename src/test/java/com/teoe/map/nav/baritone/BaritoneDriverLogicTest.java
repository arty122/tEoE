package com.teoe.map.nav.baritone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.nav.NavDriver;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * WP-83: la logica del driver di Baritone ({@link BaritoneDriverLogic}) con un processo elytra finto, il mapping delle
 * impostazioni ({@link BaritoneSettings}) e il rilevamento ({@link BaritoneSupport}) senza Baritone sul classpath.
 */
class BaritoneDriverLogicTest {
	/** Il processo elytra di Baritone finto. */
	private static final class FakeBaritone extends BaritoneDriverLogic {
		final List<String> calls = new ArrayList<>();
		boolean loaded = true;
		boolean active;

		@Override
		void applySettings() {
			calls.add("settings");
		}

		@Override
		boolean isLoaded() {
			return loaded;
		}

		@Override
		boolean isActive() {
			return active;
		}

		@Override
		void pathTo(int x, int z) {
			calls.add("pathTo " + x + " " + z);
			active = true;
		}

		@Override
		void cancelEverything() {
			calls.add("cancel");
			active = false;
		}

		@Override
		void notLoaded() {
			calls.add("not_loaded");
		}

		long count(String prefix) {
			return calls.stream().filter(c -> c.startsWith(prefix)).count();
		}
	}

	private static NavDriver.Status ticks(NavDriver d, int n) {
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
	void startAppliesTheSettingsThenFlies() {
		FakeBaritone b = new FakeBaritone();
		b.start(new BlockXZ(1000, -200));
		assertEquals(List.of("settings", "pathTo 1000 -200"), b.calls);
		assertEquals(NavDriver.Status.OK, ticks(b, 500), "processo attivo");
		assertEquals(1, b.count("pathTo"));
		// goal dopo goal: impostazioni di nuovo (possono essere cambiate) e pathTo verso il nuovo goal
		b.start(new BlockXZ(2000, -200));
		assertEquals(List.of("settings", "pathTo 1000 -200", "settings", "pathTo 2000 -200"), b.calls);
	}

	@Test
	void anInactiveProcessIsRetriedThenFails() {
		FakeBaritone b = new FakeBaritone();
		b.start(new BlockXZ(0, 5000));
		for (int retry = 1; retry <= BaritoneDriverLogic.MAX_RETRIES; retry++) {
			b.active = false;
			assertEquals(NavDriver.Status.OK, ticks(b, BaritoneDriverLogic.INACTIVE_TICKS - 1));
			assertEquals(retry, b.count("pathTo"), "ancora in attesa");
			assertEquals(NavDriver.Status.OK, b.tick());
			assertEquals(retry + 1, b.count("pathTo"), "nuovo tentativo");
		}
		b.active = false;
		assertEquals(NavDriver.Status.FAILED, ticks(b, BaritoneDriverLogic.INACTIVE_TICKS));
		assertEquals(1 + BaritoneDriverLogic.MAX_RETRIES, b.count("pathTo"));
		assertEquals(NavDriver.Status.OK, b.tick(), "dopo FAILED senza goal");
	}

	@Test
	void anActiveTickResetsTheWait() {
		FakeBaritone b = new FakeBaritone();
		b.start(new BlockXZ(0, 5000));
		b.active = false;
		ticks(b, BaritoneDriverLogic.INACTIVE_TICKS - 1);
		b.active = true;
		b.tick();
		b.active = false;
		ticks(b, BaritoneDriverLogic.INACTIVE_TICKS - 1);
		assertEquals(1, b.count("pathTo"), "l'attesa è ricominciata");
	}

	@Test
	void aProcessNotLoadedFailsWithTheMessage() {
		FakeBaritone b = new FakeBaritone();
		b.loaded = false;
		b.start(new BlockXZ(0, 5000));
		assertEquals(List.of("settings", "not_loaded"), b.calls);
		assertEquals(NavDriver.Status.FAILED, b.tick());
		assertEquals(0, b.count("pathTo"));
		assertEquals(NavDriver.Status.OK, b.tick());
	}

	@Test
	void cancelStopsBaritoneButFinishLetsItLand() {
		FakeBaritone b = new FakeBaritone();
		b.start(new BlockXZ(0, 5000));
		b.finish();
		assertEquals(0, b.count("cancel"), "finish: il processo atterra da solo");
		b.active = false;
		assertEquals(NavDriver.Status.OK, ticks(b, 10 * BaritoneDriverLogic.INACTIVE_TICKS), "senza goal niente tentativi");
		assertEquals(1, b.count("pathTo"));

		b.start(new BlockXZ(0, 6000));
		b.cancel();
		assertEquals(1, b.count("cancel"));
		assertFalse(b.active);
		assertEquals(NavDriver.Status.OK, ticks(b, 10 * BaritoneDriverLogic.INACTIVE_TICKS));
		assertEquals(2, b.count("pathTo"));
	}

	@Test
	void settingsComeFromTheConfig() {
		TeoeMapConfig c = new TeoeMapConfig();
		assertEquals(new BaritoneSettings(true, c.elytraAutoTakeoff, c.elytraPredictTerrain, c.elytraNetherSeed,
				c.elytraAutoSwap, c.elytraMinimumDurability, c.elytraMinFireworksBeforeLanding,
				c.elytraAllowEmergencyLand, c.elytraConserveFireworks), BaritoneSettings.of(c));
		c.elytraAutoTakeoff = false;
		c.elytraPredictTerrain = false;
		c.elytraNetherSeed = -42;
		c.elytraAutoSwap = false;
		c.elytraMinimumDurability = 33;
		c.elytraMinFireworksBeforeLanding = 7;
		c.elytraAllowEmergencyLand = false;
		c.elytraConserveFireworks = true;
		assertEquals(new BaritoneSettings(true, false, false, -42, false, 33, 7, false, true), BaritoneSettings.of(c),
				"elytraAutoJump ← elytraAutoTakeoff, i termini sempre accettati");
	}

	@Test
	void withoutBaritoneOnTheClasspathNothingIsAvailable() {
		assertFalse(BaritoneSupport.isAvailable(), "i test girano senza Baritone (sola compilazione)");
		assertNull(BaritoneSupport.createDriver());
		ClassLoader loader = BaritoneDriverLogicTest.class.getClassLoader();
		assertFalse(BaritoneSupport.detect(null, loader));
		assertFalse(BaritoneSupport.detect("false", loader));
		assertFalse(BaritoneSupport.detect("true", loader));
	}
}
