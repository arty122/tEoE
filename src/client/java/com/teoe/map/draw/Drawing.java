package com.teoe.map.draw;

import com.teoe.map.core.DimKey;

import java.util.Objects;
import java.util.UUID;

/**
 * Una forma disegnata sulla mappa (WP-95), su una griglia di celle della sua dimensione: la cella {@code i} copre i
 * blocchi {@code [i * cell, (i + 1) * cell)}. {@code cell} è 16 (i chunk della dimensione) o, per una forma del Nether
 * fatta dall'overlay, 2 (il chunk dell'Overworld portato nel Nether: 2 × 2 blocchi, senza perdere precisione).
 * {@code (x1, z1)} e {@code (x2, z2)} sono le celle del primo e del secondo click. {@code argb} è il colore della
 * linea per segmento e retta, del riempimento per rettangolo e cerchio; {@code width} (pixel della GUI) conta solo per
 * le linee (per le aree è sempre 0). Java puro e immutabile.
 *
 * @param createdAt millisecondi epoch
 */
public record Drawing(UUID id, DrawingKind kind, DimKey dim, int cell, int x1, int z1, int x2, int z2, int argb,
		int width, long createdAt) {
	/** Grandezza della cella di default: un chunk della dimensione. */
	public static final int CHUNK_CELL = 16;
	/** Grandezza della cella di una forma del Nether fatta dall'overlay: il chunk dell'Overworld nel Nether. */
	public static final int OVERWORLD_CHUNK_IN_NETHER = 2;
	/** Indice massimo (in valore assoluto) di una cella: 30 milioni di blocchi con celle di 16, il bordo del Nether con 2. */
	public static final int MAX_INDEX = 1_875_000;
	public static final int MIN_WIDTH = 1;
	public static final int MAX_WIDTH = 16;
	/** Lo spessore delle linee nuove di default ({@code drawingLineWidth}). */
	public static final int DEFAULT_WIDTH = 2;

	/**
	 * @throws IllegalArgumentException con una grandezza della cella diversa da 16 e 2, 2 fuori dal Nether, celle oltre
	 *                                  ±{@value #MAX_INDEX} o uno spessore fuori da {@value #MIN_WIDTH}..{@value #MAX_WIDTH}
	 *                                  per una linea
	 */
	public Drawing {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(kind, "kind");
		Objects.requireNonNull(dim, "dim");
		if (!validCell(dim, cell)) {
			throw new IllegalArgumentException("cella di " + cell + " blocchi non valida in " + dim.id());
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

	/** {@code true} se la grandezza della cella va bene in {@code dim}: 16 ovunque, 2 solo nel Nether. */
	public static boolean validCell(DimKey dim, int cell) {
		return cell == CHUNK_CELL || cell == OVERWORLD_CHUNK_IN_NETHER && dim.isNether();
	}

	/** {@code true} se l'indice di una cella sta entro ±{@value #MAX_INDEX}. */
	public static boolean inRange(long index) {
		return Math.abs(index) <= MAX_INDEX;
	}

	/** {@code true} per un segmento o una retta con le due celle uguali: non è una forma (il file la scarta). */
	public boolean degenerate() {
		return kind.isLine() && x1 == x2 && z1 == z2;
	}

	/** La stessa forma con un altro colore e un altro spessore (id, posizione e creazione restano). */
	public Drawing with(int newArgb, int newWidth) {
		return new Drawing(id, kind, dim, cell, x1, z1, x2, z2, newArgb, newWidth, createdAt);
	}
}
