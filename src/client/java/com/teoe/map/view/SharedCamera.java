package com.teoe.map.view;

import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;

import java.util.HashMap;
import java.util.Map;

/**
 * La camera logica unica della mappa (WP-112): una posizione e uno zoom per tutte le viste, alla stessa scala del
 * mondo. {@link MapController} ha una sola {@link Camera}; cambiando vista la riporta qui ({@link #capture}) nello spazio
 * della vista vecchia e la riprende ({@link #apply}) in quello della nuova.
 * <p>
 * <b>Spazi:</b> lo stato è nello spazio dell'Overworld (chunk OW, zoom in pixel della GUI per chunk OW). La vista OW e
 * l'overlay lo usano così com'è; la vista del Nether ha il centro ÷{@link DimTransform#SCALE} e lo zoom
 * ×{@link DimTransform#SCALE} (stessa zona del mondo, chunk del Nether 8 volte più grandi). L'End e le dimensioni custom
 * non hanno un corrispondente: hanno lo zoom in comune (un chunk vale un chunk) e ciascuna la propria posizione.
 * <p>
 * <b>Limiti della camera:</b> {@link #capture} riprende solo i valori cambiati rispetto a quelli scritti dall'ultimo
 * {@link #apply}. Lo zoom della vista OW al massimo (32 px per chunk) chiederebbe 256 nel Nether, che si ferma a 32:
 * tornando alla vista OW senza aver zoomato lo zoom è ancora 32, non 4. Lo stesso per il centro
 * ({@link Camera#MAX_CENTER}).
 * <p>
 * Java puro, non thread-safe: si usa dal render thread.
 */
final class SharedCamera {
	/** Tolleranza relativa con cui un valore della camera è ancora quello scritto da {@link #apply}. */
	private static final double SAME = 1e-9;

	/** Zoom in pixel della GUI per chunk OW; {@code NaN} finché non si apre una vista. */
	private double zoom = Double.NaN;
	/** Centro in chunk OW della vista OW, dell'overlay e della vista del Nether; {@code NaN} se non c'è ancora. */
	private double linkedX = Double.NaN;
	private double linkedZ = Double.NaN;
	/** Centro di ogni dimensione senza corrispondente (End e custom), nello spazio della sua vista. */
	private final Map<DimKey, double[]> own = new HashMap<>();

	/** I valori scritti dall'ultimo {@link #apply}, dopo i limiti della camera ({@code NaN}: niente centro scritto). */
	private DimKey appliedSpace;
	private double appliedZoom = Double.NaN;
	private double appliedX = Double.NaN;
	private double appliedZ = Double.NaN;

	/**
	 * Porta lo stato nella camera di una vista con lo spazio {@code spaceDim}: zoom sempre (la prima volta quello di una
	 * camera nuova in questo spazio), centro solo se questo spazio ne ha uno.
	 *
	 * @return {@code false} se lo spazio non ha ancora un centro: la camera resta dov'è e lo decide chi chiama (il
	 *         centro che le dà si riprende al prossimo {@link #capture})
	 */
	boolean apply(DimKey spaceDim, Camera c) {
		if (Double.isNaN(zoom)) {
			zoom = Camera.DEFAULT_PIXELS_PER_CHUNK / zoomFactor(spaceDim);
		}
		c.setPixelsPerChunk(zoom * zoomFactor(spaceDim));
		appliedSpace = spaceDim;
		appliedZoom = c.pixelsPerChunk();
		double[] center = center(spaceDim);
		if (center == null) {
			appliedX = Double.NaN;
			appliedZ = Double.NaN;
			return false;
		}
		c.centerOn(center[0], center[1]);
		appliedX = c.centerX();
		appliedZ = c.centerZ();
		return true;
	}

	/**
	 * Riprende dalla camera di una vista con lo spazio {@code spaceDim} lo zoom e il centro, se sono cambiati rispetto
	 * all'ultimo {@link #apply} (tutti e due se l'ultimo {@code apply} era in un altro spazio).
	 */
	void capture(DimKey spaceDim, Camera c) {
		boolean sameSpace = spaceDim.equals(appliedSpace);
		if (!sameSpace || !same(c.pixelsPerChunk(), appliedZoom)) {
			zoom = c.pixelsPerChunk() / zoomFactor(spaceDim);
		}
		if (!sameSpace || !same(c.centerX(), appliedX) || !same(c.centerZ(), appliedZ)) {
			if (linked(spaceDim)) {
				double f = coordFactor(spaceDim);
				linkedX = c.centerX() * f;
				linkedZ = c.centerZ() * f;
			} else {
				own.put(spaceDim, new double[] {c.centerX(), c.centerZ()});
			}
		}
		appliedSpace = spaceDim;
		appliedZoom = c.pixelsPerChunk();
		appliedX = c.centerX();
		appliedZ = c.centerZ();
	}

	/**
	 * Lo zoom nello spazio {@code spaceDim}, senza i limiti di una camera (li applica la camera che lo riceve: la
	 * minimappa). Prima di aprire una vista, lo zoom di una camera nuova.
	 */
	double pixelsPerChunkFor(DimKey spaceDim) {
		return Double.isNaN(zoom) ? Camera.DEFAULT_PIXELS_PER_CHUNK : zoom * zoomFactor(spaceDim);
	}

	/** Dimentica zoom e posizioni (disconnessione). */
	void clear() {
		zoom = Double.NaN;
		linkedX = Double.NaN;
		linkedZ = Double.NaN;
		own.clear();
		appliedSpace = null;
		appliedZoom = Double.NaN;
		appliedX = Double.NaN;
		appliedZ = Double.NaN;
	}

	/** {@code true} per gli spazi collegati tra loro: Overworld (vista OW e overlay) e Nether. */
	static boolean linked(DimKey spaceDim) {
		return spaceDim.equals(DimKey.OVERWORLD) || spaceDim.isNether();
	}

	/** Pixel per chunk dello spazio per pixel per chunk OW: {@link DimTransform#SCALE} nel Nether, altrimenti 1. */
	static double zoomFactor(DimKey spaceDim) {
		return spaceDim.isNether() ? DimTransform.SCALE : 1;
	}

	/** Chunk OW per chunk dello spazio (solo per gli spazi collegati). */
	private static double coordFactor(DimKey spaceDim) {
		return spaceDim.isNether() ? DimTransform.SCALE : 1;
	}

	private double[] center(DimKey spaceDim) {
		if (!linked(spaceDim)) {
			return own.get(spaceDim);
		}
		if (Double.isNaN(linkedX)) {
			return null;
		}
		double f = coordFactor(spaceDim);
		return new double[] {linkedX / f, linkedZ / f};
	}

	private static boolean same(double a, double b) {
		return Math.abs(a - b) <= SAME * Math.max(1, Math.abs(b));
	}
}
