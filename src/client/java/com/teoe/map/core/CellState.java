package com.teoe.map.core;

import com.google.gson.annotations.SerializedName;
import java.util.List;

/**
 * Stato di una cella (SPEC §4.1).
 * <p>
 * Al livello 0 lo stato occupa 4 bit ({@link #id()}); ai livelli ≥ 1 una cella è un bitmask di presenza
 * in cui il bit {@code id - 1} vale 1 se almeno un chunk sotto la cella ha quello stato ({@link #bit()}).
 * Gli id 5..15 sono riservati a stati di versioni successive: nei file vanno conservati così come sono e, se non noti,
 * trattati come {@link #EMPTY} ({@link #fromIdOrEmpty}). Uno stato nuovo prende un id ≤ 8, così ha un bit nel byte
 * dei livelli ≥ 1 (GUIDE §4.2).
 */
public enum CellState {
	EMPTY(0),
	NEW(1),
	OLD(2),
	OLD_GEN(3),
	/**
	 * Old chunk "caricato da poco" (WP-26, solo Nether): classificato OLD in questa sessione e, nei primi secondi,
	 * con fluidi che scorrono. Si raggiunge solo da {@link #OLD} (GUIDE §5.2).
	 * <p>
	 * Fino al WP-75 si chiamava {@code OLD_RECENT}: l'id su disco è lo stesso, e il nome vecchio resta un alias per Gson,
	 * così una {@code teoe_map.json} scritta prima (chiavi di {@code colors}, voci di {@code navTrailStates}) si legge
	 * senza perdere nulla e al primo salvataggio scrive {@code SOFT_OLD}.
	 */
	@SerializedName(value = "SOFT_OLD", alternate = "OLD_RECENT")
	SOFT_OLD(4);

	private static final CellState[] BY_ID = {EMPTY, NEW, OLD, OLD_GEN, SOFT_OLD};

	private final int id;
	private final int bit;

	CellState(int id) {
		this.id = id;
		this.bit = id == 0 ? 0 : 1 << (id - 1);
	}

	/** Id su disco (4 bit al livello 0). */
	public int id() {
		return id;
	}

	/** Bit di presenza per i livelli ≥ 1; {@code 0} per {@link #EMPTY}. */
	public int bit() {
		return bit;
	}

	/** @throws IllegalArgumentException se l'id non corrisponde a uno stato noto (anche gli id riservati 5..15) */
	public static CellState fromId(int id) {
		if (id < 0 || id >= BY_ID.length) {
			throw new IllegalArgumentException("Id di CellState sconosciuto: " + id);
		}
		return BY_ID[id];
	}

	/**
	 * Come {@link #fromId}, ma un id riservato (5..15, scritto da una versione successiva) vale {@link #EMPTY}: lo
	 * stato non viene mostrato né usato, ma il valore nel file resta (SPEC §4.1).
	 *
	 * @throws IllegalArgumentException se l'id non sta in 4 bit
	 */
	public static CellState fromIdOrEmpty(int id) {
		if (id < 0 || id > 15) {
			throw new IllegalArgumentException("Id di CellState fuori da 4 bit: " + id);
		}
		return id < BY_ID.length ? BY_ID[id] : EMPTY;
	}

	/**
	 * Sceglie lo stato da mostrare per una cella di livello ≥ 1: il primo stato di {@code priority}
	 * il cui bit è presente in {@code mask}. Restituisce {@link #EMPTY} se nessuno è presente.
	 * Non alloca se {@code priority} è una lista ad accesso casuale (es. {@code List.of}).
	 */
	public static CellState pick(byte mask, List<CellState> priority) {
		int m = mask & 0xFF;
		if (m == 0) {
			return EMPTY;
		}
		for (int i = 0, n = priority.size(); i < n; i++) {
			CellState state = priority.get(i);
			if ((m & state.bit) != 0) {
				return state;
			}
		}
		return EMPTY;
	}
}
