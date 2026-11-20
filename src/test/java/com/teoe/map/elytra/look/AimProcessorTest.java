package com.teoe.map.elytra.look;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/** {@link AimProcessor} (WP-33): movimento del mouse, livellamento del pitch, offset casuali, fork. */
class AimProcessorTest {
	/** Il passo minimo di un movimento del mouse, come {@code mouseToAngle(1)} di Baritone. */
	private static float step(double sensitivity) {
		double f = sensitivity * (double) 0.6f + (double) 0.2f;
		return (float) (f * f * f * 8.0d) * 0.15f;
	}

	private static AimProcessor processor(Rotation prev, double sensitivity, long seed) {
		return new AimProcessor(() -> prev, () -> sensitivity, new ForkableRandom(seed));
	}

	@Test
	void withoutOffsetsTheRotationIsAWholeNumberOfMouseSteps() {
		for (double sensitivity : new double[] {0.0, 0.25, 0.5, 1.0}) {
			Rotation prev = new Rotation(10, 5);
			AimProcessor aim = processor(prev, sensitivity, 1); // senza tick gli offset casuali sono zero
			Rotation desired = new Rotation(57.3f, -12.7f);
			Rotation actual = aim.peekRotation(desired);
			float s = step(sensitivity);
			double yawSteps = (actual.getYaw() - prev.getYaw()) / s;
			double pitchSteps = (actual.getPitch() - prev.getPitch()) / s;
			assertEquals(Math.round(yawSteps), yawSteps, 1e-3, "sensibilità " + sensitivity);
			assertEquals(Math.round(pitchSteps), pitchSteps, 1e-3, "sensibilità " + sensitivity);
			assertTrue(Math.abs(actual.getYaw() - desired.getYaw()) <= s / 2 + 1e-4);
			assertTrue(Math.abs(actual.getPitch() - desired.getPitch()) <= s / 2 + 1e-4);
		}
	}

	@Test
	void aPitchLeftUnchangedIsNudgedTowardsLevel() {
		double sensitivity = 0.5;
		float s = step(sensitivity);
		// pitch voluto = pitch precedente: sopra 10 scende di 1, sotto -20 sale di 1, in mezzo resta
		assertEquals(29, processor(new Rotation(0, 30), sensitivity, 1).peekRotation(new Rotation(0, 30)).getPitch(),
				s);
		assertEquals(-29, processor(new Rotation(0, -30), sensitivity, 1).peekRotation(new Rotation(0, -30)).getPitch(),
				s);
		assertEquals(0, processor(new Rotation(0, 0), sensitivity, 1).peekRotation(new Rotation(0, 0)).getPitch(), s);
	}

	@Test
	void theResultIsClampedToTheVerticalRange() {
		Rotation r = processor(new Rotation(0, 80), 0.5, 1).peekRotation(new Rotation(0, 120));
		assertEquals(90, r.getPitch(), 1e-6);
	}

	@Test
	void randomOffsetsStayWithinTheirLimits() {
		double sensitivity = 0.0; // passo più piccolo
		float s = step(sensitivity);
		Rotation prev = new Rotation(0, 0);
		AimProcessor aim = processor(prev, sensitivity, 42);
		double maxYaw = AimProcessor.RANDOM_LOOKING / 2 + AimProcessor.RANDOM_LOOKING_113 / 2;
		double maxPitch = AimProcessor.RANDOM_LOOKING / 2;
		Rotation desired = new Rotation(30, -5);
		boolean moved = false;
		for (int i = 0; i < 1000; i++) {
			aim.tick();
			Rotation r = aim.peekRotation(desired);
			assertTrue(Math.abs(r.getYaw() - desired.getYaw()) <= maxYaw + s, "yaw " + r);
			assertTrue(Math.abs(r.getPitch() - desired.getPitch()) <= maxPitch + s, "pitch " + r);
			moved |= Math.abs(r.getYaw() - desired.getYaw()) > s;
		}
		assertTrue(moved, "gli offset casuali spostano lo yaw");
	}

	@Test
	void nextRotationIsPeekThenTick() {
		AimProcessor a = processor(new Rotation(0, 0), 0.5, 7);
		AimProcessor b = processor(new Rotation(0, 0), 0.5, 7);
		Rotation desired = new Rotation(45, 10);
		for (int i = 0; i < 20; i++) {
			Rotation peeked = a.peekRotation(desired);
			a.tick();
			assertEquals(peeked.toString(), b.nextRotation(desired).toString(), "tick " + i);
		}
	}

	@Test
	void forksRepeatTheSameSequenceAndStartFromTheSource() {
		AimProcessor source = processor(new Rotation(3, 4), 0.5, 99);
		source.advance(5);
		Rotation first = source.peekRotation(new Rotation(90, -20));
		ITickableAimProcessor f1 = source.fork();
		ITickableAimProcessor f2 = source.fork();
		List<String> s1 = new ArrayList<>();
		List<String> s2 = new ArrayList<>();
		for (int i = 0; i < 30; i++) {
			Rotation desired = new Rotation(90 + i * 7, -20 + i);
			s1.add(f1.nextRotation(desired).toString());
			s2.add(f2.nextRotation(desired).toString());
		}
		assertEquals(s1, s2);
		assertEquals(first.toString(), s1.getFirst(), "il primo passo di un fork è la peek del sorgente");
		// il sorgente non si muove per colpa dei fork
		assertEquals(first.toString(), source.peekRotation(new Rotation(90, -20)).toString());
	}

	@Test
	void aForkStartsEachStepFromItsOwnPreviousRotation() {
		AimProcessor source = processor(new Rotation(0, 0), 0.5, 5);
		ITickableAimProcessor fork = source.fork();
		Rotation a = fork.nextRotation(new Rotation(20, 0));
		ITickableAimProcessor manual = processor(a, 0.5, 5);
		// la seconda rotazione del fork parte da a: stessa quantizzazione di un processor con prev = a
		// (gli offset casuali li toglie il confronto con un margine di randomLooking)
		Rotation b = fork.nextRotation(new Rotation(40, 0));
		Rotation c = manual.peekRotation(new Rotation(40, 0));
		assertTrue(Math.abs(b.getYaw() - c.getYaw()) <= AimProcessor.RANDOM_LOOKING / 2
				+ AimProcessor.RANDOM_LOOKING_113 / 2 + step(0.5));
	}
}
