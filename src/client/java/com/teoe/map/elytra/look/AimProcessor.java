/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Modificato per tEoE Map (2026): AbstractAimProcessor e AimProcessor di LookBehavior in una classe; la rotazione
 * precedente e la sensibilità del mouse arrivano da due Supplier (così si testa senza Minecraft) e randomLooking /
 * randomLooking113 sono costanti con i default di Baritone.
 */

package com.teoe.map.elytra.look;

import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * Port di {@code LookBehavior.AbstractAimProcessor} (WP-33): dalla rotazione voluta a quella che il giocatore assume
 * davvero nel prossimo tick, con piccoli offset casuali ({@link #RANDOM_LOOKING}, {@link #RANDOM_LOOKING_113}) e
 * arrotondata a un movimento intero del mouse. La simulazione del volo usa un {@link #fork()} per predire le rotazioni
 * dei tick futuri: predizione e rotazione applicata devono restare identiche, per questo il codice è quello di Baritone.
 */
public class AimProcessor implements ITickableAimProcessor {

    /** {@code randomLooking} di Baritone: offset casuale di yaw e pitch, in gradi, a ogni tick. */
    public static final double RANDOM_LOOKING = 0.01;
    /** {@code randomLooking113} di Baritone: offset casuale di yaw in più, in gradi, a ogni tick. */
    public static final double RANDOM_LOOKING_113 = 2.0;

    private final Supplier<Rotation> prevRotation;
    private final DoubleSupplier mouseSensitivity;
    private final ForkableRandom rand;
    private double randomYawOffset;
    private double randomPitchOffset;

    /**
     * @param prevRotation     la rotazione da cui parte il prossimo tick (in gioco quella inviata al server)
     * @param mouseSensitivity la sensibilità del mouse delle opzioni (0..1)
     */
    public AimProcessor(Supplier<Rotation> prevRotation, DoubleSupplier mouseSensitivity) {
        this(prevRotation, mouseSensitivity, new ForkableRandom());
    }

    /** Con un generatore dato: per i test, che vogliono una sequenza ripetibile. */
    AimProcessor(Supplier<Rotation> prevRotation, DoubleSupplier mouseSensitivity, ForkableRandom rand) {
        this.prevRotation = prevRotation;
        this.mouseSensitivity = mouseSensitivity;
        this.rand = rand;
    }

    private AimProcessor(final AimProcessor source) {
        this.prevRotation = source.prevRotation;
        this.mouseSensitivity = source.mouseSensitivity;
        this.rand = source.rand.fork();
        this.randomYawOffset = source.randomYawOffset;
        this.randomPitchOffset = source.randomPitchOffset;
    }

    @Override
    public final Rotation peekRotation(final Rotation rotation) {
        final Rotation prev = this.getPrevRotation();

        float desiredYaw = rotation.getYaw();
        float desiredPitch = rotation.getPitch();

        // In other words, the target doesn't care about the pitch, so it used playerRotations().getPitch()
        // and it's safe to adjust it to a normal level
        if (desiredPitch == prev.getPitch()) {
            desiredPitch = nudgeToLevel(desiredPitch);
        }

        desiredYaw += this.randomYawOffset;
        desiredPitch += this.randomPitchOffset;

        return new Rotation(
                this.calculateMouseMove(prev.getYaw(), desiredYaw),
                this.calculateMouseMove(prev.getPitch(), desiredPitch)
        ).clamp();
    }

    @Override
    public final void tick() {
        // randomLooking
        this.randomYawOffset = (this.rand.nextDouble() - 0.5) * RANDOM_LOOKING;
        this.randomPitchOffset = (this.rand.nextDouble() - 0.5) * RANDOM_LOOKING;

        // randomLooking113
        double random = this.rand.nextDouble() - 0.5;
        if (Math.abs(random) < 0.1) {
            random *= 4;
        }
        this.randomYawOffset += random * RANDOM_LOOKING_113;
    }

    @Override
    public final void advance(int ticks) {
        for (int i = 0; i < ticks; i++) {
            this.tick();
        }
    }

    @Override
    public Rotation nextRotation(final Rotation rotation) {
        final Rotation actual = this.peekRotation(rotation);
        this.tick();
        return actual;
    }

    @Override
    public final ITickableAimProcessor fork() {
        return new AimProcessor(this) {

            private Rotation prev = AimProcessor.this.getPrevRotation();

            @Override
            public Rotation nextRotation(final Rotation rotation) {
                return (this.prev = super.nextRotation(rotation));
            }

            @Override
            protected Rotation getPrevRotation() {
                return this.prev;
            }
        };
    }

    protected Rotation getPrevRotation() {
        // Implementation will use LookBehavior.serverRotation
        return this.prevRotation.get();
    }

    /**
     * Nudges the player's pitch to a regular level. (Between {@code -20} and {@code 10}, increments are by {@code 1})
     */
    private float nudgeToLevel(float pitch) {
        if (pitch < -20) {
            return pitch + 1;
        } else if (pitch > 10) {
            return pitch - 1;
        }
        return pitch;
    }

    private float calculateMouseMove(float current, float target) {
        final float delta = target - current;
        final double deltaPx = angleToMouse(delta); // yes, even the mouse movements use double
        return current + mouseToAngle(deltaPx);
    }

    private double angleToMouse(float angleDelta) {
        final float minAngleChange = mouseToAngle(1);
        return Math.round(angleDelta / minAngleChange);
    }

    private float mouseToAngle(double mouseDelta) {
        // casting float literals to double gets us the precise values used by mc
        final double f = this.mouseSensitivity.getAsDouble() * (double) 0.6f + (double) 0.2f;
        return (float) (mouseDelta * f * f * f * 8.0d) * 0.15f; // yes, one double and one float scaling factor
    }
}
