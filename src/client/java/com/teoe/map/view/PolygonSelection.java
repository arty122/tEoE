package com.teoe.map.view;

import com.teoe.map.core.ChunkShape;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/**
 * La costruzione di una selezione a poligono (WP-84), in Java puro: i vertici (angoli di chunk nello spazio della
 * vista), la chiusura sul primo vertice o col doppio click, l'ultimo vertice tolto e l'annullamento. I click e il
 * cursore arrivano da {@link MapInputController}, che converte con la camera; qui le posizioni a schermo servono solo
 * per la chiusura (distanza dal primo vertice) e per il doppio click.
 * <ul>
 * <li>Il primo click inizia il poligono; ogni click aggiunge un vertice, tranne uno uguale al precedente (ignorato).</li>
 * <li>Chiusura: click entro {@link #CLOSE_PX} pixel dal primo vertice con almeno 3 vertici, oppure doppio click (due click
 * entro {@link #DOUBLE_CLICK_NANOS} nello stesso punto, ±{@link #DOUBLE_CLICK_PX} pixel) con almeno 3 vertici; al
 * {@link ChunkShape#MAX_VERTICES}-esimo vertice si chiude da solo.</li>
 * <li>{@link #removeLast} toglie l'ultimo vertice (senza vertici il poligono è annullato); {@link #cancel} annulla.</li>
 * </ul>
 * Solo render thread.
 */
final class PolygonSelection {
	/** Distanza massima dal primo vertice, in pixel della GUI, per chiudere il poligono con un click. */
	static final double CLOSE_PX = 6;
	/** Tempo massimo tra i due click di un doppio click. */
	static final long DOUBLE_CLICK_NANOS = 400_000_000L;
	/** Distanza massima tra i due click di un doppio click, per asse, in pixel della GUI. */
	static final double DOUBLE_CLICK_PX = 3;

	/** L'esito di un click. */
	enum Click {
		/** Vertice aggiunto (il primo inizia il poligono). */
		ADDED,
		/** Vertice uguale al precedente, o secondo click di un doppio click con meno di 3 vertici: nulla. */
		IGNORED,
		/** Poligono chiuso: la forma è in {@link #closed()}, la costruzione è finita. */
		CLOSED
	}

	private final int[] xs = new int[ChunkShape.MAX_VERTICES];
	private final int[] zs = new int[ChunkShape.MAX_VERTICES];
	private int size;
	private boolean hasLastClick;
	private long lastClickNanos;
	private double lastClickX;
	private double lastClickY;
	private ChunkShape.@Nullable Polygon closed;

	/** {@code true} mentre si costruisce un poligono (almeno un vertice). */
	boolean active() {
		return size > 0;
	}

	/** Il numero dei vertici messi. */
	int size() {
		return size;
	}

	int x(int i) {
		return xs[checkIndex(i)];
	}

	int z(int i) {
		return zs[checkIndex(i)];
	}

	/**
	 * {@code true} se un click in {@code (sx, sy)} (pixel della GUI) chiuderebbe il poligono sul primo vertice, che a
	 * schermo sta in {@code (firstX, firstY)}: almeno 3 vertici ed entro {@link #CLOSE_PX}.
	 */
	boolean closesAt(double sx, double sy, double firstX, double firstY) {
		return size >= 3 && Math.hypot(sx - firstX, sy - firstY) <= CLOSE_PX;
	}

	/**
	 * Un click: il vertice {@code (vx, vz)} (angolo di chunk sotto il cursore), cliccato in {@code (sx, sy)} all'istante
	 * {@code now} (nanosecondi); il primo vertice sta a schermo in {@code (firstX, firstY)} (ignorato senza vertici).
	 */
	Click click(int vx, int vz, double sx, double sy, double firstX, double firstY, long now) {
		boolean doubleClick = hasLastClick && now - lastClickNanos <= DOUBLE_CLICK_NANOS
				&& Math.abs(sx - lastClickX) <= DOUBLE_CLICK_PX && Math.abs(sy - lastClickY) <= DOUBLE_CLICK_PX;
		hasLastClick = true;
		lastClickNanos = now;
		lastClickX = sx;
		lastClickY = sy;
		if (closesAt(sx, sy, firstX, firstY) || doubleClick && size >= 3) {
			return close();
		}
		if (doubleClick || size > 0 && xs[size - 1] == vx && zs[size - 1] == vz) {
			return Click.IGNORED;
		}
		xs[size] = vx;
		zs[size] = vz;
		size++;
		return size == ChunkShape.MAX_VERTICES ? close() : Click.ADDED;
	}

	/**
	 * Il poligono dell'ultima chiusura, da leggere subito dopo un click con esito {@link Click#CLOSED}; {@code null} se i
	 * vertici non racchiudono un'area (tutti su una riga o una colonna).
	 */
	ChunkShape.@Nullable Polygon closed() {
		return closed;
	}

	/** Toglie l'ultimo vertice; senza vertici il poligono è annullato. @return {@code true} se ne restano */
	boolean removeLast() {
		if (size > 0) {
			size--;
		}
		if (size == 0) {
			cancel();
		}
		return size > 0;
	}

	/** Annulla il poligono in costruzione (ESC, {@code Shift} + trascinamento, cambio vista, chiusura della mappa). */
	void cancel() {
		size = 0;
		hasLastClick = false;
	}

	private Click close() {
		int[] x = Arrays.copyOf(xs, size);
		int[] z = Arrays.copyOf(zs, size);
		ChunkShape.Polygon p;
		try {
			p = ChunkShape.polygon(x, z);
		} catch (IllegalArgumentException e) {
			p = null; // vertici allineati: nessuna area
		}
		closed = p;
		cancel();
		return Click.CLOSED;
	}

	private int checkIndex(int i) {
		if (i < 0 || i >= size) {
			throw new IndexOutOfBoundsException(i);
		}
		return i;
	}
}
