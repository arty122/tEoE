package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.elytra.look.Rotation;
import com.teoe.map.elytra.look.RotationUtils;

import it.unimi.dsi.fastutil.floats.FloatArrayList;

import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;

/** La matematica del volo di {@link ElytraBehavior} (WP-33): passo di planata, spinta dei fuochi, pitch da provare. */
class ElytraFlightMathTest {
	private static Vec3 look(float yaw, float pitch) {
		return RotationUtils.calcLookDirectionFromRotation(new Rotation(yaw, pitch));
	}

	@Test
	void aLevelGlideLosesALittleSpeedAndHeight() {
		// calcolato a mano dalle formule di step (come updateFallFlyingMovement del gioco)
		Vec3 m = ElytraBehavior.step(new Vec3(1, 0, 0), new Vec3(1, 0, 0), 0);
		assertEquals(1.0018 * 0.99f, m.x, 1e-6);
		assertEquals(-0.018 * 0.98f, m.y, 1e-6);
		assertEquals(0, m.z, 1e-9);
	}

	@Test
	void lookingUpTurnsSpeedIntoClimbAndLookingDownTheOpposite() {
		Vec3 start = new Vec3(0, 0, 1); // verso sud, yaw 0
		Vec3 up = ElytraBehavior.step(start, look(0, -30), -30);
		Vec3 level = ElytraBehavior.step(start, look(0, 0), 0);
		assertTrue(up.y > 0, "sale: " + up);
		assertTrue(up.z < level.z, "perde velocità orizzontale salendo");

		Vec3 down = start;
		Vec3 flat = start;
		for (int i = 0; i < 20; i++) {
			down = ElytraBehavior.step(down, look(0, 30), 30);
			flat = ElytraBehavior.step(flat, look(0, 0), 0);
		}
		assertTrue(down.y < flat.y, "scende più in fretta in picchiata");
		assertTrue(down.z > flat.z, "e va più veloce in orizzontale");
	}

	@Test
	void fireworkBoostCountsTheRemainingTicks() {
		ElytraBehavior.FireworkBoost none = new ElytraBehavior.FireworkBoost(null, 20);
		assertFalse(none.isBoosted());
		assertEquals(0, none.getGuaranteedBoostTicks());
		assertEquals(0, none.getMaximumBoostTicks());

		ElytraBehavior.FireworkBoost boosted = new ElytraBehavior.FireworkBoost(3, 20);
		assertTrue(boosted.isBoosted());
		assertEquals(17, boosted.getGuaranteedBoostTicks());
		assertEquals(28, boosted.getMaximumBoostTicks(), "durata massima = minima + 11 (rumore della vita del razzo)");
		assertEquals(0, new ElytraBehavior.FireworkBoost(40, 20).getGuaranteedBoostTicks());
		assertEquals(new ElytraBehavior.FireworkBoost(null, 10), none, "senza spinta due stati sono uguali");
	}

	@Test
	void pitchesStartFromTheGoodOneAndStayInTheRange() {
		FloatArrayList p = ElytraBehavior.pitchesToSolveFor(10, false);
		assertEquals(10f, p.getFloat(0));
		assertEquals(11f, p.getFloat(1));
		assertEquals(2 * FlightSettings.PITCH_RANGE + 1, p.size());
		assertEquals(10f + FlightSettings.PITCH_RANGE, p.getFloat(FlightSettings.PITCH_RANGE));
		assertEquals(9f, p.getFloat(FlightSettings.PITCH_RANGE + 1), "poi scende dal pitch buono");
		assertEquals(10f - FlightSettings.PITCH_RANGE, p.getFloat(p.size() - 1));

		FloatArrayList capped = ElytraBehavior.pitchesToSolveFor(80, false);
		assertTrue(capped.getFloat(capped.size() - 1) >= 80 - FlightSettings.PITCH_RANGE);
		for (int i = 0; i < capped.size(); i++) {
			assertTrue(capped.getFloat(i) <= 89 && capped.getFloat(i) >= -89);
		}

		FloatArrayList desperate = ElytraBehavior.pitchesToSolveFor(0, true);
		assertEquals(181, desperate.size(), "da -90 a 90");
	}
}
