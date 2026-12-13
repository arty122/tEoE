package com.teoe.map.view;

/**
 * Spostamento animato della camera verso un bersaglio (WP-70): quando la mappa si centra sul giocatore (apertura,
 * lucchetto attivato; fino al WP-111 anche il cambio vista) la camera scorre fin lì in {@link #DURATION_NANOS} ns,
 * rallentando alla fine ({@link #ease}), invece di saltare. Lo zoom non cambia.
 * <p>
 * Il bersaglio si passa a ogni passo ({@link #step}), così un giocatore che si muove durante lo spostamento resta il
 * punto d'arrivo. Un bersaglio a più di {@link #MAX_SCREENS} schermi di distanza (al zoom attuale) non si anima: chi
 * chiama salta, come prima del WP-70 (una corsa lunga sarebbe solo una scia di tile non caricati).
 * <p>
 * Java puro: il tempo arriva da chi chiama. Solo render thread.
 */
final class CenterGlide {
	/** Durata dello spostamento. */
	static final long DURATION_NANOS = 300_000_000L;
	/** Distanza massima animata, in lati dello schermo (il maggiore tra larghezza e altezza). */
	static final double MAX_SCREENS = 2;
	/** Sotto mezzo pixel della GUI non c'è niente da animare. */
	private static final double MIN_PX = 0.5;

	private boolean active;
	private double fromX;
	private double fromZ;
	private long startNanos;

	/**
	 * Inizia lo spostamento di {@code cam} verso {@code (tx, tz)} (chunk dello spazio della vista) all'istante
	 * {@code now}, senza muovere la camera.
	 *
	 * @return {@code false} se il bersaglio è troppo lontano o già raggiunto: nessuno spostamento, chi chiama centra
	 *         subito
	 */
	boolean start(Camera cam, double tx, double tz, long now) {
		double px = Math.hypot(tx - cam.centerX(), tz - cam.centerZ()) * cam.pixelsPerChunk();
		active = px >= MIN_PX && px <= MAX_SCREENS * Math.max(cam.width(), cam.height());
		fromX = cam.centerX();
		fromZ = cam.centerZ();
		startNanos = now;
		return active;
	}

	/**
	 * Un passo dello spostamento all'istante {@code now}: centra {@code cam} sul punto della corsa verso
	 * {@code (tx, tz)}; alla fine proprio sul bersaglio, e lo spostamento finisce.
	 *
	 * @return {@code true} se ha mosso la camera (anche nell'ultimo passo)
	 */
	boolean step(Camera cam, double tx, double tz, long now) {
		if (!active) {
			return false;
		}
		double t = (now - startNanos) / (double) DURATION_NANOS;
		if (t >= 1) {
			active = false;
			cam.centerOn(tx, tz);
			return true;
		}
		double e = ease(Math.max(0, t));
		cam.centerOn(fromX + (tx - fromX) * e, fromZ + (tz - fromZ) * e);
		return true;
	}

	/** Ferma lo spostamento dove si trova. */
	void cancel() {
		active = false;
	}

	boolean active() {
		return active;
	}

	/** Uscita cubica: parte veloce e rallenta alla fine; {@code ease(0) = 0}, {@code ease(1) = 1}. */
	static double ease(double t) {
		double u = 1 - t;
		return 1 - u * u * u;
	}
}
