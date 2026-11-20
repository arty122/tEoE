package com.teoe.map.elytra.look;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;

/** {@link Rotation} e {@link RotationUtils} (WP-33). */
class RotationTest {
	@Test
	void yawIsNormalizedBetweenMinusAndPlus180() {
		assertEquals(0, Rotation.normalizeYaw(360), 1e-6);
		assertEquals(-90, Rotation.normalizeYaw(270), 1e-6);
		assertEquals(90, Rotation.normalizeYaw(-270), 1e-6);
		assertEquals(170, Rotation.normalizeYaw(530), 1e-6);
		assertEquals(-170, Rotation.normalizeYaw(-530), 1e-6);
	}

	@Test
	void pitchIsClamped() {
		assertEquals(90, Rotation.clampPitch(120), 1e-6);
		assertEquals(-90, Rotation.clampPitch(-91), 1e-6);
		assertEquals(12, new Rotation(5, 12).clamp().getPitch(), 1e-6);
	}

	@Test
	void invalidAnglesAreRejected() {
		assertThrows(IllegalStateException.class, () -> new Rotation(Float.NaN, 0));
		assertThrows(IllegalStateException.class, () -> new Rotation(0, Float.POSITIVE_INFINITY));
	}

	@Test
	void reallyCloseIgnoresFullTurns() {
		assertTrue(new Rotation(10, 5).isReallyCloseTo(new Rotation(370, 5)));
		assertFalse(new Rotation(10, 5).isReallyCloseTo(new Rotation(10.5f, 5)));
	}

	@Test
	void rotationTowardsAPointFollowsMinecraftConventions() {
		Rotation cur = new Rotation(0, 0);
		// verso +Z: yaw 0; verso -X: yaw 90; verso l'alto: pitch negativo
		assertEquals(0, RotationUtils.calcRotationFromVec3d(Vec3.ZERO, new Vec3(0, 0, 10), cur).getYaw(), 1e-4);
		assertEquals(90, RotationUtils.calcRotationFromVec3d(Vec3.ZERO, new Vec3(-10, 0, 0), cur).getYaw(), 1e-4);
		assertEquals(-45, RotationUtils.calcRotationFromVec3d(Vec3.ZERO, new Vec3(0, 10, 10), cur).getPitch(), 1e-4);
	}

	@Test
	void theRotationIsWrappedRelativeToTheCurrentOne() {
		// il giocatore ha già fatto due giri: la rotazione verso +Z resta vicina a 720, non torna a 0
		Rotation r = RotationUtils.calcRotationFromVec3d(Vec3.ZERO, new Vec3(1, 0, 10), new Rotation(725, 0));
		assertTrue(Math.abs(r.getYaw() - 720) < 10, "yaw " + r.getYaw());
		Rotation same = RotationUtils.wrapAnglesToRelative(new Rotation(370, 3), new Rotation(10, 8));
		assertEquals(370, same.getYaw(), 1e-6, "stesso yaw a meno di un giro: resta quello attuale");
		assertEquals(8, same.getPitch(), 1e-6);
	}

	@Test
	void theLookDirectionIsAUnitVectorPointingWhereTheRotationLooks() {
		for (float yaw = -150; yaw < 180; yaw += 30) {
			for (float pitch = -90; pitch <= 90; pitch += 15) {
				Vec3 v = RotationUtils.calcLookDirectionFromRotation(new Rotation(yaw, pitch));
				assertEquals(1, v.length(), 1e-4); // Mth.sin/cos usano una tabella: errore ~1e-5
				Rotation back = RotationUtils.calcRotationFromVec3d(Vec3.ZERO, v, new Rotation(yaw, pitch));
				assertEquals(pitch, back.getPitch(), 1e-2);
				if (Math.abs(pitch) < 89) {
					assertEquals(Rotation.normalizeYaw(yaw), Rotation.normalizeYaw(back.getYaw()), 1e-2);
				}
			}
		}
	}
}
