package com.teoe.map.stats;

import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

/**
 * Distanze, tempo di volo e volo più lungo (WP-157), dalle posizioni del giocatore a ogni tick. Le somme vanno in un
 * {@link WorldStats}; qui c'è solo lo stato tra un tick e l'altro.
 * <p>
 * <b>Distanza:</b> lo spostamento orizzontale tra due tick di fila nella stessa dimensione, se in tutti e due la
 * navigazione è attiva con un goal in corso. Uno spostamento oltre {@link #MAX_STEP} (setback, teletrasporto, morte) non
 * conta. <b>Volo più lungo:</b> la strada fatta in volo con la modalità {@code ELYTRA}; finisce quando il giocatore resta
 * fuori dal volo più di {@link #MAX_GAP_MILLIS}, con la pausa, con un'altra modalità, con un cambio di dimensione o con
 * {@link #interrupt()}. Cambiare goal non lo interrompe.
 * <p>
 * Java puro, solo main thread.
 */
public final class FlightStats {
	/**
	 * Lo spostamento massimo in un tick, in blocchi. La velocità più alta della config ({@code elytraFlightSpeed}, 200
	 * blocchi/s) fa esattamente 10 blocchi a tick: {@link #STEP_TOLERANCE} la tiene dentro nonostante gli arrotondamenti.
	 */
	static final double MAX_STEP = 10;
	static final double STEP_TOLERANCE = 1e-3;
	/** Quanto può durare un'uscita dal volo (per esempio un recupero dai setback) senza chiudere il volo. */
	static final long MAX_GAP_MILLIS = 5_000;
	/** Il tempo massimo tra due tick che conta come volo: oltre, il gioco era fermo. */
	static final long MAX_TICK_MILLIS = 1_000;

	/**
	 * L'azione in corso a questo tick.
	 *
	 * @param elytra {@code true} con la modalità {@code ELYTRA}, {@code false} con {@code LOOK}
	 * @param trail  {@code true} se è del trail follower
	 */
	public record Leg(boolean elytra, boolean trail) {
	}

	// il tick prima; lastDim nullo = nessuno
	private @Nullable DimKey lastDim;
	private double lastX;
	private double lastZ;
	private long lastMillis;
	private boolean lastActive;
	private boolean lastFlying;
	/** Un volo col pilota è aperto. */
	private boolean inFlight;
	private double flightBlocks;
	private long lastFlyingMillis;

	/**
	 * Un tick, prima che il runner avanzi la coda.
	 *
	 * @param leg    l'azione in corso; {@code null} con la navigazione in pausa o senza goal
	 * @param flying il giocatore è in volo con l'elytra
	 * @param millis un orologio che non torna indietro
	 */
	public void tick(WorldStats stats, DimKey dim, double x, double z, @Nullable Leg leg, boolean flying, long millis) {
		if (!dim.equals(lastDim)) {
			interrupt();
		}
		boolean pilotFlying = leg != null && leg.elytra() && flying;
		if (leg == null || !leg.elytra() || inFlight && !flying && millis - lastFlyingMillis > MAX_GAP_MILLIS) {
			endFlight();
		}
		if (lastDim != null && lastActive && leg != null) {
			double step = Math.hypot(x - lastX, z - lastZ);
			if (step > 0 && step <= MAX_STEP + STEP_TOLERANCE) {
				stats.travelled(step, leg.elytra(), leg.trail());
				if (pilotFlying && inFlight) {
					flightBlocks += step;
					stats.flight(flightBlocks);
				}
			}
			if (pilotFlying && lastFlying && millis > lastMillis) {
				stats.flown(Math.min(millis - lastMillis, MAX_TICK_MILLIS));
			}
		}
		if (pilotFlying) {
			inFlight = true;
			lastFlyingMillis = millis;
		}
		lastDim = dim;
		lastX = x;
		lastZ = z;
		lastMillis = millis;
		lastActive = leg != null;
		lastFlying = pilotFlying;
	}

	/** Uscita dal mondo, level nuovo o code non pronte: il volo finisce e il prossimo tick non ha un tick prima. */
	public void interrupt() {
		endFlight();
		lastDim = null;
		lastActive = false;
		lastFlying = false;
	}

	/** {@code true} se all'ultimo tick il giocatore era in volo con la modalità {@code ELYTRA}. */
	public boolean pilotFlying() {
		return lastFlying;
	}

	private void endFlight() {
		inFlight = false;
		flightBlocks = 0;
	}
}
