package com.teoe.map.style;

/**
 * Lo spostamento dello sfondo (WP-153): segue i movimenti della camera a {@link #PARALLAX} della loro velocità, così la
 * mappa sembra stare sopra lo sfondo. Conta solo gli spostamenti, non la posizione: zoom, salti e cambi di spazio non lo
 * fanno scattare. Java puro.
 */
final class BackdropDrift {
	static final double PARALLAX = 0.3;

	private double x;
	private double y;
	private double lastX = Double.NaN;
	private double lastZ;

	/**
	 * Un frame con la camera centrata su {@code (centerX, centerZ)} chunk.
	 *
	 * @param ppc     pixel della GUI per chunk
	 * @param maxStep lo spostamento a schermo, in pixel, oltre il quale è un salto e non si conta
	 */
	void update(double centerX, double centerZ, double ppc, double maxStep) {
		double dx = (centerX - lastX) * ppc;
		double dy = (centerZ - lastZ) * ppc;
		lastX = centerX;
		lastZ = centerZ;
		if (Math.abs(dx) <= maxStep && Math.abs(dy) <= maxStep) { // falso anche al primo frame (NaN)
			x = wrap(x - dx * PARALLAX);
			y = wrap(y - dy * PARALLAX);
		}
	}

	/** Dove comincia l'immagine dello sfondo, in pixel: {@code 0 <= x < SIZE}. */
	double x() {
		return x;
	}

	double y() {
		return y;
	}

	private static double wrap(double v) {
		double m = v % BackdropPixels.SIZE;
		return m < 0 ? m + BackdropPixels.SIZE : m;
	}
}
