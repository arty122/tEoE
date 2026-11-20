package com.teoe.map.classify;

import com.teoe.map.core.CellState;

/**
 * Segnale "old chunk caricato da poco" (WP-26, WP-29, GUIDE §6) e filtri contro i falsi positivi, in Java puro. Una
 * posizione di un block update o section update conta ({@link #signals}) se il nuovo stato ha un fluido che scorre
 * (non vuoto e non sorgente, ovunque nel chunk) e:
 * <ul>
 *   <li>non è vicina al giocatore ({@link #nearPlayer}): il flusso può averlo causato lui;</li>
 *   <li>non sta sul bordo del chunk verso un chunk NEW ({@link #edgeTowardNew}): lava o acqua che arrivano da un chunk
 *   appena generato.</li>
 * </ul>
 */
public final class RecentOldFilter {
	/**
	 * Raggio attorno al giocatore in cui i fluidi che scorrono non contano, in blocchi: costante 8 (fino al WP-45
	 * opzione della config, WP-26).
	 */
	public static final int PLAYER_RADIUS = 8;

	private RecentOldFilter() {
	}

	/** Stato registrato di un chunk (solo dati in RAM). */
	@FunctionalInterface
	public interface ChunkStates {
		CellState at(int cx, int cz);
	}

	/**
	 * La posizione {@code (bx, by, bz)} conta per il segnale: fluido che scorre ({@code !fluidEmpty && !fluidSource}),
	 * non entro {@code radius} blocchi dal giocatore (se c'è, {@code hasPlayer}) e non sul bordo verso un chunk NEW.
	 */
	public static boolean signals(boolean fluidEmpty, boolean fluidSource, int bx, int by, int bz, boolean hasPlayer,
			double px, double py, double pz, int radius, ChunkStates states) {
		if (fluidEmpty || fluidSource) {
			return false;
		}
		if (hasPlayer && nearPlayer(bx, by, bz, px, py, pz, radius)) {
			return false;
		}
		return !edgeTowardNew(bx, bz, states);
	}

	/**
	 * Il centro del blocco {@code (bx, by, bz)} è entro {@code radius} blocchi (distanza euclidea) dalla posizione del
	 * giocatore {@code (px, py, pz)}.
	 */
	public static boolean nearPlayer(int bx, int by, int bz, double px, double py, double pz, int radius) {
		double dx = bx + 0.5 - px;
		double dy = by + 0.5 - py;
		double dz = bz + 0.5 - pz;
		return dx * dx + dy * dy + dz * dz <= (double) radius * radius;
	}

	/**
	 * Il blocco sta sul bordo del suo chunk (x o z locale 0 o 15) e il chunk confinante da quel lato è NEW. Negli
	 * angoli contano entrambi i lati.
	 */
	public static boolean edgeTowardNew(int bx, int bz, ChunkStates states) {
		int cx = bx >> 4;
		int cz = bz >> 4;
		int lx = bx & 15;
		int lz = bz & 15;
		return lx == 0 && states.at(cx - 1, cz) == CellState.NEW
				|| lx == 15 && states.at(cx + 1, cz) == CellState.NEW
				|| lz == 0 && states.at(cx, cz - 1) == CellState.NEW
				|| lz == 15 && states.at(cx, cz + 1) == CellState.NEW;
	}
}
