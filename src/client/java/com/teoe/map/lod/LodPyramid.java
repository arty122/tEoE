package com.teoe.map.lod;

import com.teoe.map.core.Lod;

/**
 * Layout in memoria delle celle di un tile e aggregazione della piramide LOD (SPEC §4.1, §5.3).
 * <ul>
 *   <li>L0: 4 bit per cella; la cella {@code i} sta nel byte {@code i >> 1}, nel nibble basso se {@code i} è pari.</li>
 *   <li>L≥1: 1 byte per cella, bitmask di presenza ({@code CellState.bit()}).</li>
 * </ul>
 * Gli indici di cella sono quelli di {@link Lod#cellIndex}: per righe, {@code cellZ * 256 + cellX}.
 */
public final class LodPyramid {
	/** Celle in un tile. */
	public static final int CELLS = Lod.TILE_SIZE * Lod.TILE_SIZE;
	/** Byte di un tile L0 (4 bit per cella). */
	public static final int STATE_BYTES = CELLS / 2;
	/** Byte di un tile L≥1 (1 byte per cella). */
	public static final int MASK_BYTES = CELLS;

	private static final int CELL_MASK = Lod.TILE_SIZE - 1;
	private static final int HALF = Lod.TILE_SIZE / 2;

	private LodPyramid() {
	}

	/** Dimensione dei dati grezzi di un tile al livello {@code level}. */
	public static int bytesFor(int level) {
		return level == 0 ? STATE_BYTES : MASK_BYTES;
	}

	/** Id dello stato (0..15) della cella {@code cell} di un tile L0. */
	public static int stateId(byte[] states, int cell) {
		int b = states[cell >> 1];
		return ((cell & 1) == 0 ? b : b >> 4) & 0xF;
	}

	/** Scrive l'id dello stato (0..15) nella cella {@code cell} di un tile L0. */
	public static void setStateId(byte[] states, int cell, int id) {
		int i = cell >> 1;
		int b = states[i];
		states[i] = (byte) ((cell & 1) == 0 ? (b & 0xF0) | id : (b & 0x0F) | (id << 4));
	}

	/** Bit di presenza dello stato con id {@code id}; 0 per EMPTY. Coerente con {@code CellState.bit()}. */
	public static int bitOf(int id) {
		return id == 0 ? 0 : 1 << (id - 1);
	}

	/** La cella {@code cell} di un tile di livello {@code level} vista come bitmask. */
	public static int maskAt(byte[] data, int level, int cell) {
		return level == 0 ? bitOf(stateId(data, cell)) : data[cell] & 0xFF;
	}

	/**
	 * Valore della cella {@code (parentCellX, parentCellZ)} di un tile di livello {@code childLevel + 1}: l'OR dei suoi
	 * 2×2 figli, che stanno tutti nel tile figlio {@code child} (quello del quadrante {@link #childQuadrant}).
	 * {@code child == null} vale come tile vuoto.
	 */
	public static int aggregateCell(byte[] child, int childLevel, int parentCellX, int parentCellZ) {
		if (child == null) {
			return 0;
		}
		int x = (parentCellX << 1) & CELL_MASK;
		int z = (parentCellZ << 1) & CELL_MASK;
		int i = (z << Lod.TILE_SHIFT) | x;
		return maskAt(child, childLevel, i)
				| maskAt(child, childLevel, i + 1)
				| maskAt(child, childLevel, i + Lod.TILE_SIZE)
				| maskAt(child, childLevel, i + Lod.TILE_SIZE + 1);
	}

	/**
	 * Indice, nell'ordine di {@code TileKey.children()} — (x,z), (x+1,z), (x,z+1), (x+1,z+1) — del tile figlio che
	 * contiene i figli della cella {@code (parentCellX, parentCellZ)}.
	 */
	public static int childQuadrant(int parentCellX, int parentCellZ) {
		return (parentCellX >= HALF ? 1 : 0) | (parentCellZ >= HALF ? 2 : 0);
	}

	/**
	 * Calcola un intero tile di livello {@code childLevel + 1} dai 4 figli, nell'ordine di {@code TileKey.children()}
	 * (un figlio {@code null} vale come vuoto). Scrive in {@code out} ({@link #MASK_BYTES} byte) e lo restituisce.
	 */
	public static byte[] aggregateTile(byte[][] children, int childLevel, byte[] out) {
		if (children.length != 4) {
			throw new IllegalArgumentException("Servono 4 figli, non " + children.length);
		}
		for (int pz = 0; pz < Lod.TILE_SIZE; pz++) {
			for (int px = 0; px < Lod.TILE_SIZE; px++) {
				out[(pz << Lod.TILE_SHIFT) | px] = (byte) aggregateCell(children[childQuadrant(px, pz)], childLevel, px, pz);
			}
		}
		return out;
	}
}
