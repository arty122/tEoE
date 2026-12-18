package com.teoe.map.link;

import com.teoe.map.core.CellState;
import com.teoe.map.core.Lod;
import com.teoe.map.storage.DimensionStore;

/**
 * Merge nello store delle celle arrivate da un'altra istanza (WP-114, GUIDE §7.1). Java puro, senza trasporto.
 * <p>
 * Regole per una cella remota {@code (cx, cz, stato)}:
 * <ul>
 *   <li>cella locale vuota → {@link DimensionStore#reportInitial} e, se ha scritto, {@link DimensionStore#onChunkUnload}
 *       (la cella remota non è upgradeable: stessa strada dell'import, GUIDE §5.3);</li>
 *   <li>locale {@code OLD}, remoto {@code SOFT_OLD}, Nether → {@link DimensionStore#reportRemoteSoftOld};</li>
 *   <li>ogni altro caso → nulla: ogni istanza tiene la propria cella (vince la prima classificazione).</li>
 * </ul>
 * Si scartano: {@code EMPTY}, gli id riservati (5..15, non si scrivono id sconosciuti arrivati da remoto) e un
 * {@code SOFT_OLD} fuori dal Nether (lì non esiste, GUIDE §4.2). Le celle remote non passano da
 * {@code MapSession.Sink}: niente registro cronologico, niente {@code SoftOldWindow}, niente {@code ChunkEvents}.
 * <p>
 * <b>Thread:</b> si chiama dal thread di IO (come l'import): lì {@code reportInitial} completa la lettura del tile
 * ({@code ensureReady}), quindi il confronto con la cella locale è sempre contro i dati del disco, e
 * {@code reportRemoteSoftOld} legge subito la catena mancante. Non serve leggere lo stato locale prima: è
 * {@code reportInitial} a dire se la cella era vuota.
 */
public final class RemoteMerge {
	/** Coordinate dei tile L0 ammesse, {@code [−2^23, 2^23 − 1]}: oltre, {@code tileX << 8} non sta in un {@code int}. */
	static final int MIN_TILE_COORD = -(1 << 23);
	static final int MAX_TILE_COORD = (1 << 23) - 1;

	private static final int SOFT_OLD_ID = CellState.SOFT_OLD.id();
	private static final CellState[] STATES = {null, CellState.NEW, CellState.OLD, CellState.OLD_GEN, CellState.SOFT_OLD};

	private RemoteMerge() {
	}

	/**
	 * Merge di una cella remota con id di stato {@code stateId} (4 bit).
	 *
	 * @return true se la cella locale è cambiata (scritta da vuota, o {@code OLD → SOFT_OLD}; per un upgrade accodato
	 *         fuori dal thread di IO, true anche se poi non scrive, come {@link DimensionStore#reportRemoteSoftOld})
	 */
	public static boolean applyCell(DimensionStore store, int cx, int cz, int stateId) {
		return applyCell(store, store.dim().isNether(), cx, cz, stateId);
	}

	private static boolean applyCell(DimensionStore store, boolean nether, int cx, int cz, int stateId) {
		if (stateId <= 0 || stateId >= STATES.length) {
			return false; // EMPTY o id riservato
		}
		boolean soft = stateId == SOFT_OLD_ID;
		if (soft && !nether) {
			return false;
		}
		if (store.reportInitial(cx, cz, STATES[stateId])) {
			store.onChunkUnload(cx, cz);
			return true;
		}
		return soft && store.reportRemoteSoftOld(cx, cz);
	}

	/**
	 * Merge di un blocco di celle remote (classificate in tempo reale da un'altra istanza).
	 *
	 * @return le celle locali cambiate
	 */
	public static int applyCells(DimensionStore store, CellBatch cells) {
		boolean nether = store.dim().isNether();
		long[] pos = cells.positions();
		byte[] states = cells.states();
		int changed = 0;
		for (int i = 0; i < pos.length; i++) {
			if (applyCell(store, nether, CellBatch.unpackX(pos[i]), CellBatch.unpackZ(pos[i]), states[i] & 0xFF)) {
				changed++;
			}
		}
		return changed;
	}

	/**
	 * Merge di un tile L0 remoto intero (sincronizzazione all'ingresso): {@link LinkStore#TILE_CELL_BYTES} byte di
	 * nibble, stesso layout di {@code StateTile} (cella {@code cellZ * 256 + cellX}, nibble basso per l'indice pari),
	 * cella per cella con le regole di {@link #applyCell}. I byte a zero si saltano.
	 *
	 * @return le celle locali cambiate
	 * @throws IllegalArgumentException se {@code cells} non ha la lunghezza giusta o il tile è fuori dal mondo
	 *         rappresentabile (coordinate fuori da {@code [−2^23, 2^23 − 1]})
	 */
	public static int applyTile(DimensionStore store, int tileX, int tileZ, byte[] cells) {
		checkTile(tileX, tileZ, cells);
		boolean nether = store.dim().isNether();
		int baseX = tileX << Lod.TILE_SHIFT;
		int baseZ = tileZ << Lod.TILE_SHIFT;
		int changed = 0;
		for (int b = 0; b < cells.length; b++) {
			int v = cells[b];
			if (v == 0) {
				continue;
			}
			int cell = b << 1;
			int cx = baseX + (cell & (Lod.TILE_SIZE - 1));
			int cz = baseZ + (cell >> Lod.TILE_SHIFT);
			if (applyCell(store, nether, cx, cz, v & 0x0F)) {
				changed++;
			}
			if (applyCell(store, nether, cx + 1, cz, (v >> 4) & 0x0F)) {
				changed++;
			}
		}
		return changed;
	}

	/** Controlla un tile L0 remoto prima di accodarne il merge (stesse condizioni di {@link #applyTile}). */
	static void checkTile(int tileX, int tileZ, byte[] cells) {
		if (cells.length != LinkStore.TILE_CELL_BYTES) {
			throw new IllegalArgumentException("tile di " + cells.length + " byte invece di " + LinkStore.TILE_CELL_BYTES);
		}
		if (tileX < MIN_TILE_COORD || tileX > MAX_TILE_COORD || tileZ < MIN_TILE_COORD || tileZ > MAX_TILE_COORD) {
			throw new IllegalArgumentException("tile fuori dal mondo: " + tileX + ", " + tileZ);
		}
	}
}
