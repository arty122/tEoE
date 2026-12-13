package com.teoe.map.draw;

import com.teoe.map.core.DimKey;

import java.util.Objects;
import java.util.UUID;

/**
 * Una forma disegnata sulla mappa (WP-95), su una griglia di celle della sua dimensione: la cella {@code i} è il chunk
 * {@code i} di {@code dim}. La forma appartiene a una vista (WP-110) e si vede solo lì: con {@code overlay} all'overlay
 * OW+Nether ({@code dim} è allora l'Overworld: le celle sono i chunk dell'Overworld), altrimenti alla vista di
 * {@code dim}. {@code (x1, z1)} e {@code (x2, z2)} sono le celle del primo e del secondo click. {@code argb} è il colore
 * della linea per segmento e retta, del riempimento per rettangolo e cerchio; {@code width} (pixel della GUI) conta solo
 * per le linee (per le aree è sempre 0). Java puro e immutabile.
 *
 * @param createdAt millisecondi epoch
 */
public record Drawing(UUID id, DrawingKind kind, DimKey dim, boolean overlay, int x1, int z1, int x2, int z2, int argb,
		int width, long createdAt) {
	/** Indice massimo (in valore assoluto) di una cella: 30 milioni di blocchi. */
	public static final int MAX_INDEX = 1_875_000;
	public static final int MIN_WIDTH = 1;
	public static final int MAX_WIDTH = 16;
	/** Lo spessore delle linee nuove di default ({@code drawingLineWidth}). */
	public static final int DEFAULT_WIDTH = 2;

	/**
	 * @throws IllegalArgumentException con {@code overlay} fuori dall'Overworld, celle oltre ±{@value #MAX_INDEX} o uno
	 *                                  spessore fuori da {@value #MIN_WIDTH}..{@value #MAX_WIDTH} per una linea
	 */
	public Drawing {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(kind, "kind");
		Objects.requireNonNull(dim, "dim");
		if (overlay && !DimKey.OVERWORLD.equals(dim)) {
			throw new IllegalArgumentException("una forma dell'overlay è nell'Overworld, non in " + dim.id());
		}
		if (!inRange(x1) || !inRange(z1) || !inRange(x2) || !inRange(z2)) {
			throw new IllegalArgumentException("cella oltre ±" + MAX_INDEX);
		}
		if (!kind.isLine()) {
			width = 0; // le aree non hanno spessore
		} else if (width < MIN_WIDTH || width > MAX_WIDTH) {
			throw new IllegalArgumentException("spessore " + width + " fuori da " + MIN_WIDTH + ".." + MAX_WIDTH);
		}
	}

	/** {@code true} se l'indice di una cella sta entro ±{@value #MAX_INDEX}. */
	public static boolean inRange(long index) {
		return Math.abs(index) <= MAX_INDEX;
	}

	/** {@code true} per un segmento o una retta con le due celle uguali: non è una forma (il file la scarta). */
	public boolean degenerate() {
		return kind.isLine() && x1 == x2 && z1 == z2;
	}

	/** La stessa forma con un altro colore e un altro spessore (id, vista, posizione e creazione restano). */
	public Drawing with(int newArgb, int newWidth) {
		return new Drawing(id, kind, dim, overlay, x1, z1, x2, z2, newArgb, newWidth, createdAt);
	}
}
