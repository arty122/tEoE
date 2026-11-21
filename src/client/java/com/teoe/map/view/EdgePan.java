package com.teoe.map.view;

import org.jetbrains.annotations.Nullable;

/**
 * Scorrimento della mappa al bordo durante una selezione d'area (WP-78): con il cursore entro {@link #EDGE_PX} pixel
 * della GUI da un bordo del viewport la camera scorre verso quel bordo, tanto più veloce quanto più il cursore è vicino
 * al bordo (da 0 al limite interno della fascia fino a {@link #EDGE_SPEED} a filo del bordo e oltre); negli angoli i due
 * assi si sommano, quindi scorre in diagonale. La velocità è in pixel dello schermo al secondo, quindi uguale a ogni
 * zoom.
 * <p>
 * Lo spostamento di ogni frame ({@link #step}) è velocità × tempo del frame, quindi uguale a ogni frame rate; un frame
 * più lungo di {@link #MAX_STEP_NANOS} conta come quel massimo (dopo un blocco del gioco la mappa non salta). Parte con
 * {@link #start} e si ferma con {@link #stop}; fuori dalla fascia non sposta nulla.
 * <p>
 * Java puro: il tempo ({@code System.nanoTime()} o finto nei test) arriva da chi chiama, come in {@link PanInertia}.
 * Solo render thread.
 */
final class EdgePan {
	/** Larghezza della fascia lungo i bordi del viewport, in pixel della GUI. */
	static final double EDGE_PX = 24;
	/** Velocità a filo del bordo, in pixel della GUI al secondo. */
	static final double EDGE_SPEED = 1200;
	/** Il tempo massimo che un frame conta. */
	static final long MAX_STEP_NANOS = 100_000_000L;

	private long lastNanos;
	private boolean running;

	/** Inizia (all'istante {@code now}, in nanosecondi) a scorrere quando il cursore è nella fascia. */
	void start(long now) {
		running = true;
		lastNanos = now;
	}

	/** Smette di scorrere (rilascio della selezione, chiusura della mappa, {@code reset}). */
	void stop() {
		running = false;
	}

	boolean running() {
		return running;
	}

	/**
	 * Lo spostamento della camera di questo frame, in pixel della GUI ({@code {dx, dy}}, positivo verso destra e verso
	 * il basso: la camera va verso il bordo e la mappa scorre al contrario), con il cursore in {@code (x, y)} in un
	 * viewport di {@code width × height}; {@code null} se non si sposta (fermo, fuori dalla fascia, primo frame).
	 */
	double @Nullable [] step(double x, double y, int width, int height, long now) {
		if (!running) {
			return null;
		}
		long dtNanos = Math.min(now - lastNanos, MAX_STEP_NANOS);
		lastNanos = now;
		double vx = axisSpeed(x, width);
		double vy = axisSpeed(y, height);
		if (dtNanos <= 0 || (vx == 0 && vy == 0)) {
			return null;
		}
		double dt = dtNanos / 1e9;
		return new double[] {vx * dt, vy * dt};
	}

	/**
	 * La velocità su un asse con il cursore in {@code pos} in un viewport lungo {@code size}: negativa verso il bordo
	 * basso (sinistra o alto), positiva verso quello alto, zero fuori dalla fascia.
	 */
	static double axisSpeed(double pos, double size) {
		if (!(size > 0) || !Double.isFinite(pos)) {
			return 0;
		}
		double toMin = pos;
		double toMax = size - pos;
		if (toMin < EDGE_PX && toMin <= toMax) {
			return -EDGE_SPEED * depth(toMin);
		}
		if (toMax < EDGE_PX) {
			return EDGE_SPEED * depth(toMax);
		}
		return 0;
	}

	/** Quanto il cursore è dentro la fascia: 0 al limite interno, 1 a filo del bordo e oltre. */
	private static double depth(double distance) {
		return Math.clamp(1 - distance / EDGE_PX, 0, 1);
	}
}
