package com.teoe.map.view;

import org.jetbrains.annotations.Nullable;

/**
 * Zoom fluido della rotellina (WP-100): uno scatto non cambia subito lo zoom della camera ma il suo <b>bersaglio</b>, e a
 * ogni frame ({@link #step}) lo zoom si avvicina al bersaglio tenendo fermo un punto dello schermo, invece di saltare.
 * <p>
 * <b>Scatti</b> ({@link #scroll}): il bersaglio si moltiplica per il fattore dello scatto partendo dal bersaglio se
 * l'animazione è in corso (non dallo zoom attuale), così scatti veloci si sommano e N scatti danno lo stesso zoom
 * finale di prima del WP-100. Il bersaglio sta nei limiti della camera ({@link Camera#minPixelsPerChunk()},
 * {@link Camera#maxPixelsPerChunk()}): oltre il limite gli scatti non si accumulano e uno scatto al contrario riparte
 * subito. Il punto fermo è quello dell'ultimo scatto.
 * <p>
 * <b>Frame</b>: {@code log(pixelsPerChunk)} si muove della frazione {@code 1 − exp(−dt / TAU_SEC)} della distanza
 * rimasta dal bersaglio ({@link #TAU_SEC}), quindi lo zoom non dipende dal frame rate; lo zoom si applica con
 * {@link Camera#zoomTo} sul punto fermo, che resta dov'è. Sotto lo {@link #ARRIVE_RATIO} di distanza lo zoom va
 * esattamente al bersaglio e l'animazione finisce. Col punto fermo al centro ({@code center}: la camera segue il
 * giocatore) lo zoom si fa sul centro del viewport, anche se il blocco arriva durante l'animazione.
 * <p>
 * <b>Interruzioni:</b> {@link #finish} porta subito lo zoom al bersaglio sulla camera su cui stava andando (chiusura
 * della mappa, cambio vista); un cambio della camera passata a {@link #step} o {@link #scroll} fa lo stesso sulla
 * camera di prima. Uno zoom cambiato da fuori ({@link Camera#setPixelsPerChunk}, es. il bench di {@link MapController})
 * annulla l'animazione: lo zoom della camera diverso dall'ultimo scritto qui (a meno dei nuovi limiti della camera, che
 * limitano di nuovo anche il bersaglio) vuol dire che qualcun altro l'ha cambiato.
 * <p>
 * Java puro: il tempo ({@code System.nanoTime()} o finto nei test) arriva da chi chiama. Solo render thread.
 */
final class ZoomGlide {
	/** Costante di tempo dell'avvicinamento: la distanza in scala logaritmica si riduce di {@code e} volte ogni {@value} s. */
	static final double TAU_SEC = 0.06;
	/** Sotto questa distanza relativa dal bersaglio (0,1 %) lo zoom va esattamente al bersaglio. */
	static final double ARRIVE_RATIO = 0.001;

	/** La camera dell'animazione in corso; {@code null} se non ce n'è una. */
	private @Nullable Camera cam;
	private double target;
	private double pivotX;
	private double pivotY;
	/** L'ultimo zoom scritto (o letto all'inizio) sulla camera: un altro valore è una modifica da fuori. */
	private double lastPpc;
	private long lastNanos;

	/**
	 * Uno scatto della rotellina su {@code c} all'istante {@code now}: il bersaglio diventa quello di adesso (lo zoom
	 * della camera se non c'è un'animazione) per {@code factor}, nei limiti della camera, senza toccare la camera.
	 *
	 * @param x      il cursore, in pixel della GUI: il punto fermo se {@code center} è falso
	 * @param center lo zoom va sul centro del viewport (la camera segue il giocatore)
	 */
	void scroll(Camera c, double factor, double x, double y, boolean center, long now) {
		if (!(factor > 0)) {
			return;
		}
		sync(c, center);
		double base = cam != null ? target : c.pixelsPerChunk();
		if (cam == null) {
			lastNanos = now;
		}
		cam = c;
		lastPpc = c.pixelsPerChunk();
		target = clamp(c, base * factor);
		pivotX = center ? c.width() / 2.0 : x;
		pivotY = center ? c.height() / 2.0 : y;
		if (target == lastPpc) {
			cam = null; // già al bersaglio (al limite): niente da animare
		}
	}

	/**
	 * Un passo dell'animazione su {@code c} all'istante {@code now}: avvicina lo zoom al bersaglio tenendo fermo il punto
	 * dell'ultimo scatto (il centro del viewport se {@code center}); all'arrivo lo zoom è esattamente il bersaglio e
	 * l'animazione finisce. Con {@code dt} zero o negativo non fa nulla.
	 *
	 * @return {@code true} se ha cambiato lo zoom della camera
	 */
	boolean step(Camera c, boolean center, long now) {
		if (!sync(c, center)) {
			return false;
		}
		Camera k = cam;
		double dt = (now - lastNanos) / 1e9;
		if (dt <= 0) {
			return false;
		}
		lastNanos = now;
		target = clamp(k, target); // i limiti possono cambiare con la scala della GUI
		double ppc = k.pixelsPerChunk();
		double next = target * Math.pow(ppc / target, Math.exp(-dt / TAU_SEC));
		boolean arrived = Math.abs(next / target - 1) < ARRIVE_RATIO;
		apply(arrived ? target : next, center);
		if (arrived) {
			cam = null;
		}
		return true;
	}

	/**
	 * Porta subito lo zoom al bersaglio sulla camera dell'animazione (non per forza quella di adesso: WP-100, cambio
	 * vista), sul punto fermo dell'ultimo scatto o sul centro del viewport se {@code center}. Senza animazione o con lo
	 * zoom cambiato da fuori non fa nulla.
	 */
	void finish(boolean center) {
		Camera k = cam;
		if (k == null) {
			return;
		}
		if (!changedOutside(k)) {
			apply(clamp(k, target), center);
		}
		cam = null;
	}

	/** Ferma l'animazione dove si trova. */
	void cancel() {
		cam = null;
	}

	boolean active() {
		return cam != null;
	}

	/** Lo zoom a cui va l'animazione ({@code pixelsPerChunk}); senza animazione non ha significato. */
	double target() {
		return target;
	}

	/**
	 * Prima di uno scatto o di un passo su {@code c}: con un'altra camera completa l'animazione su quella di prima, con lo
	 * zoom cambiato da fuori la annulla.
	 *
	 * @return {@code true} se l'animazione continua su {@code c}
	 */
	private boolean sync(Camera c, boolean center) {
		Camera k = cam;
		if (k == null) {
			return false;
		}
		if (k != c) {
			finish(center);
			return false;
		}
		if (changedOutside(k)) {
			cam = null;
			return false;
		}
		return true;
	}

	/** Lo zoom di {@code k} non è l'ultimo scritto qui, nemmeno limitato dai limiti di adesso della camera. */
	private boolean changedOutside(Camera k) {
		return k.pixelsPerChunk() != clamp(k, lastPpc);
	}

	private void apply(double ppc, boolean center) {
		Camera k = cam;
		if (k == null) {
			return;
		}
		k.zoomTo(ppc, center ? k.width() / 2.0 : pivotX, center ? k.height() / 2.0 : pivotY);
		lastPpc = k.pixelsPerChunk();
	}

	/** {@code ppc} nei limiti di zoom di {@code c}, come li applica la camera. */
	private static double clamp(Camera c, double ppc) {
		return Math.max(c.minPixelsPerChunk(), Math.min(c.maxPixelsPerChunk(), ppc));
	}
}
