package com.teoe.map.nav.plan;

import org.jetbrains.annotations.Nullable;

/**
 * La stima dell'angolo delle trail, "continuità per direzione" (WP-27, dal WP-47 in comune con il trail follower): per
 * ogni angolo θ = 0, 5, …, 175 gradi e ogni distanza {@code d} di {@link #DISTANCES}, da ogni cella sorgente si guardano
 * le celle a {@code ±d} lungo θ (offset arrotondati con {@link Math#round}, {@link #offsetX}/{@link #offsetZ}); contano
 * solo quelle <b>note</b>. Vince l'angolo con la frazione più alta di coppie trail–trail sulle coppie note; a parità
 * l'angolo più piccolo; nessuna coppia nota → nessun angolo.
 * <p>
 * {@link TrailGapFiller#estimateAngle} fa lo stesso conto sui bit di una griglia (sorgenti = tutte le celle OLD), per
 * le aree grandi; {@link #estimate} lo fa cella per cella con una funzione "stato della cella" e sorgenti scelte da chi
 * chiama (il follower: gli ultimi chunk della trail, sull'indice del suo registro). Le costanti e gli offset sono questi
 * per entrambi; {@code TrailAngleTest} confronta le due stime sugli stessi dati.
 * <p>
 * Java puro, senza stato.
 */
public final class TrailAngle {
	/** Il passo degli angoli provati, in gradi (0, 5, …, 175). */
	public static final int STEP = 5;
	/** Le distanze in chunk a cui si guarda la continuità di una trail. */
	static final int[] DISTANCES = {6, 12, 20};
	/** Gli angoli provati. */
	public static final int ANGLES = 180 / STEP;
	/** La distanza massima di {@link #DISTANCES}: le celle lette stanno entro questa distanza dalle sorgenti. */
	public static final int MAX_DISTANCE = 20;
	/** Le celle lette per sorgente: {@code ANGLES × DISTANCES × 2}. */
	public static final int READS_PER_SOURCE = ANGLES * 3 * 2;

	/** La classe di una cella non nota. */
	public static final int UNKNOWN = 0;
	/** La classe di una cella della trail. */
	public static final int TRAIL = 1;
	/** La classe di una cella nota che non è della trail. */
	public static final int OTHER = 2;

	private static final int[][] OFFSET_X = new int[ANGLES][DISTANCES.length];
	private static final int[][] OFFSET_Z = new int[ANGLES][DISTANCES.length];

	static {
		for (int a = 0; a < ANGLES; a++) {
			double rad = Math.toRadians(a * STEP);
			double ux = Math.cos(rad);
			double uy = -Math.sin(rad);
			for (int k = 0; k < DISTANCES.length; k++) {
				OFFSET_X[a][k] = (int) Math.round(ux * DISTANCES[k]);
				OFFSET_Z[a][k] = (int) Math.round(uy * DISTANCES[k]);
			}
		}
	}

	private TrailAngle() {
	}

	/** Lo stato di una cella per la stima: {@link #UNKNOWN}, {@link #TRAIL} o {@link #OTHER}. */
	@FunctionalInterface
	public interface Cells {
		int classAt(int x, int z);
	}

	/** L'offset in X della distanza {@code k} ({@link #DISTANCES}) all'angolo {@code a} ({@code a × STEP} gradi). */
	static int offsetX(int a, int k) {
		return OFFSET_X[a][k];
	}

	/**
	 * L'offset in Z della distanza {@code k} all'angolo {@code a}: Z verso il basso sulla mappa, quindi 45° = "/" e
	 * 135° = "\".
	 */
	static int offsetZ(int a, int k) {
		return OFFSET_Z[a][k];
	}

	/**
	 * La stima con le sorgenti {@code (xs[i], zs[i])}, {@code i < count}, e lo stato delle celle da {@code cells}.
	 *
	 * @return l'angolo con i conteggi; {@code null} se a nessun angolo c'è una coppia nota
	 */
	public static TrailGapFiller.@Nullable Angle estimate(int[] xs, int[] zs, int count, Cells cells) {
		TrailGapFiller.Angle best = null;
		for (int a = 0; a < ANGLES; a++) {
			long hits = 0;
			long pairs = 0;
			for (int k = 0; k < DISTANCES.length; k++) {
				int ox = OFFSET_X[a][k];
				int oz = OFFSET_Z[a][k];
				// I due versi in due giri: sorgenti vicine leggono celle vicine (cache di chi risponde).
				for (int i = 0; i < count; i++) {
					int c = cells.classAt(xs[i] + ox, zs[i] + oz);
					if (c != UNKNOWN) {
						pairs++;
						if (c == TRAIL) {
							hits++;
						}
					}
				}
				for (int i = 0; i < count; i++) {
					int c = cells.classAt(xs[i] - ox, zs[i] - oz);
					if (c != UNKNOWN) {
						pairs++;
						if (c == TRAIL) {
							hits++;
						}
					}
				}
			}
			if (pairs > 0 && (best == null || hits * best.pairs() > best.hits() * pairs)) {
				best = new TrailGapFiller.Angle(a * STEP, hits, pairs);
			}
		}
		return best;
	}
}
