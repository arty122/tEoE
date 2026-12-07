package com.teoe.map.view;

import org.jetbrains.annotations.Nullable;

/**
 * Inerzia del pan della mappa (WP-70): lasciato il trascinamento, la mappa continua a scivolare nella stessa direzione
 * e rallenta fino a fermarsi.
 * <p>
 * Durante il trascinamento {@link #drag} stima la velocità del cursore in pixel della GUI al secondo, con una media
 * esponenziale sul tempo ({@link #SMOOTHING_SEC}): i frame senza movimento la fanno scendere, quindi chi si ferma prima
 * di rilasciare non fa scivolare la mappa. Al rilascio ({@link #release}) la scivolata parte solo se il cursore si è
 * mosso negli ultimi {@link #MAX_IDLE_NANOS} ns e la velocità è almeno {@link #MIN_START_PX_PER_SEC}. Poi la velocità
 * cala in modo esponenziale ({@link #FRICTION_SEC}) e lo spostamento di ogni frame ({@link #step}) è l'integrale
 * esatto, quindi la scivolata non dipende dal frame rate. Si ferma sotto {@link #STOP_PX_PER_SEC}.
 * <p>
 * Java puro: il tempo ({@code System.nanoTime()} o finto nei test) arriva da chi chiama. Solo render thread.
 */
final class PanInertia {
	/** Costante di tempo della media della velocità durante il trascinamento. */
	static final double SMOOTHING_SEC = 0.05;
	/** Costante di tempo dell'attrito: la velocità si riduce di {@code e} volte ogni {@value} s (WP-100: prima 0,3). */
	static final double FRICTION_SEC = 0.22;
	/** Velocità minima al rilascio per scivolare, in pixel della GUI al secondo. */
	static final double MIN_START_PX_PER_SEC = 120;
	/** Sotto questa velocità la scivolata finisce. */
	static final double STOP_PX_PER_SEC = 10;
	/** Velocità massima di partenza. */
	static final double MAX_PX_PER_SEC = 8000;
	/** Se il cursore è fermo da più di così al rilascio, niente scivolata. */
	static final long MAX_IDLE_NANOS = 60_000_000L;

	private double vx;
	private double vy;
	private long lastNanos;
	private long lastMoveNanos;
	private boolean tracking;
	private boolean gliding;

	/** Inizia un trascinamento all'istante {@code now}: la stima della velocità riparte da zero. */
	void startDrag(long now) {
		vx = 0;
		vy = 0;
		lastNanos = now;
		lastMoveNanos = now;
		tracking = true;
		gliding = false;
	}

	/** Lo spostamento del cursore {@code (dx, dy)} di un frame del trascinamento (anche zero), all'istante {@code now}. */
	void drag(double dx, double dy, long now) {
		if (!tracking) {
			return;
		}
		if (dx != 0 || dy != 0) {
			lastMoveNanos = now;
		}
		double dt = (now - lastNanos) / 1e9;
		lastNanos = now;
		if (dt <= 0) {
			return;
		}
		double k = 1 - Math.exp(-dt / SMOOTHING_SEC);
		vx += (dx / dt - vx) * k;
		vy += (dy / dt - vy) * k;
	}

	/** Fine del trascinamento all'istante {@code now}: parte la scivolata se il cursore andava abbastanza veloce. */
	void release(long now) {
		if (!tracking) {
			return;
		}
		tracking = false;
		double speed = Math.hypot(vx, vy);
		gliding = now - lastMoveNanos <= MAX_IDLE_NANOS && speed >= MIN_START_PX_PER_SEC;
		if (gliding && speed > MAX_PX_PER_SEC) {
			vx *= MAX_PX_PER_SEC / speed;
			vy *= MAX_PX_PER_SEC / speed;
		}
		lastNanos = now;
	}

	/**
	 * Lo spostamento della scivolata dall'ultima chiamata fino a {@code now}, in pixel della GUI, come quello di un
	 * trascinamento ({@code {dx, dy}}); {@code null} se non sta scivolando.
	 */
	double @Nullable [] step(long now) {
		if (!gliding) {
			return null;
		}
		double dt = (now - lastNanos) / 1e9;
		lastNanos = now;
		if (dt <= 0) {
			return new double[] {0, 0};
		}
		double decay = Math.exp(-dt / FRICTION_SEC);
		double travel = FRICTION_SEC * (1 - decay);
		double[] d = {vx * travel, vy * travel};
		vx *= decay;
		vy *= decay;
		if (Math.hypot(vx, vy) < STOP_PX_PER_SEC) {
			gliding = false;
		}
		return d;
	}

	/** Ferma la scivolata e il trascinamento in corso. */
	void cancel() {
		tracking = false;
		gliding = false;
	}

	boolean gliding() {
		return gliding;
	}
}
