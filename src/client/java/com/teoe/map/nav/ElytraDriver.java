package com.teoe.map.nav;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.elytra.ElytraPilot;

import org.jetbrains.annotations.Nullable;

/**
 * Modalità {@link NavTask.Mode#ELYTRA} con il pilota elytra della mod (WP-33): {@link ElytraPilot} vola verso il
 * goal. Come il driver di Baritone che c'era fino al WP-34 (tolto nel WP-35):
 * <ul>
 * <li>a ogni goal il pilota riparte dalla posizione attuale ({@code pathTo});</li>
 * <li>percorso non trovato (o pilota fermo con un goal da raggiungere) per {@value #RETRY_TICKS} tick → nuovo
 * {@code pathTo}, al massimo {@value #MAX_RETRIES} volte, poi {@link Status#FAILED};</li>
 * <li>pilota fermo per un motivo già scritto in chat (atterraggio d'emergenza, partenza impossibile) →
 * {@link Status#FAILED} subito;</li>
 * <li>{@link #finish()} (ultimo goal della coda): il pilota continua fino al goal e atterra.</li>
 * </ul>
 * Solo main thread.
 */
final class ElytraDriver implements NavDriver {
	static final int RETRY_TICKS = 40;
	static final int MAX_RETRIES = 3;

	/** Il pilota visto dal driver (nei test uno finto). */
	interface Pilot {
		void pathTo(int x, int z);

		void stop();

		ElytraPilot.Status status();

		/** Il pilota della mod. */
		static Pilot of(ElytraPilot pilot) {
			return new Pilot() {
				@Override
				public void pathTo(int x, int z) {
					pilot.pathTo(x, z);
				}

				@Override
				public void stop() {
					pilot.stop();
				}

				@Override
				public ElytraPilot.Status status() {
					return pilot.status();
				}
			};
		}
	}

	private final Pilot pilot;
	private @Nullable BlockXZ goal;
	private int waitTicks;
	private int retries;

	ElytraDriver(Pilot pilot) {
		this.pilot = pilot;
	}

	@Override
	public void start(BlockXZ goal) {
		this.goal = goal;
		waitTicks = 0;
		retries = 0;
		pilot.pathTo(goal.x(), goal.z());
	}

	@Override
	public Status tick() {
		BlockXZ g = goal;
		if (g == null) {
			return Status.OK;
		}
		switch (pilot.status()) {
			case WORKING -> {
				waitTicks = 0;
				return Status.OK;
			}
			case FAILED -> {
				goal = null;
				return Status.FAILED;
			}
			default -> {
				// PATH_FAILED, oppure IDLE con un goal ancora da raggiungere (atterrato prima del raggio di arrivo)
				if (++waitTicks < RETRY_TICKS) {
					return Status.OK;
				}
				waitTicks = 0;
				if (retries >= MAX_RETRIES) {
					TeoeMapClient.LOGGER.warn("Pilota elytra fermo verso {} {} dopo {} tentativi", g.x(), g.z(),
							MAX_RETRIES);
					goal = null;
					return Status.FAILED;
				}
				retries++;
				TeoeMapClient.LOGGER.info("Pilota elytra fermo ({}): nuovo tentativo {}/{} verso {} {}",
						pilot.status(), retries, MAX_RETRIES, g.x(), g.z());
				pilot.pathTo(g.x(), g.z());
				return Status.OK;
			}
		}
	}

	@Override
	public void cancel() {
		goal = null;
		pilot.stop();
	}

	@Override
	public void finish() {
		goal = null; // il pilota resta attivo e atterra alla destinazione
	}
}
