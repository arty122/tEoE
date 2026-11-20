package com.teoe.map.api;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Un'azione in una coda di navigazione (istantanea immutabile): una lista di goal da raggiungere uno alla volta. Le
 * azioni accodate dal giocatore e dalle mod sono uguali; ognuna si identifica con il suo {@link #id()}.
 * <p>
 * Come si raggiungono i goal dipende dalla dimensione: nel Nether con il pilota elytra di tEoE Map, in Overworld e
 * nell'End girando lo sguardo del giocatore verso il goal ("guarda lì": il giocatore vola da sé).
 *
 * @param id       identificativo stabile, anche dopo un riavvio
 * @param kind     il tipo di azione
 * @param dim      la dimensione della coda e dei goal
 * @param label    il testo mostrato al giocatore
 * @param goals    i goal in blocchi di {@code dim}, dal primo all'ultimo (anche quelli già raggiunti)
 * @param index    il goal corrente in {@code goals}
 * @param position la posizione dell'azione nella coda: 0 = in testa (quella che si esegue)
 */
public record NavAction(UUID id, Kind kind, MapDimension dim, String label, List<BlockPos2> goals, int index,
		int position) {
	/**
	 * Il tipo di azione.
	 * <p>
	 * <b>Compatibilità:</b> versioni future possono aggiungere costanti: uno {@code switch} deve avere un ramo
	 * {@code default}.
	 */
	public enum Kind {
		/** Un goal (<i>Vai qui</i>, {@link NavigationApi#addGoal}). */
		GOTO,
		/** Una spirale ({@link NavigationApi#spiral}). */
		SPIRAL,
		/** La scansione a righe di un'area ({@link NavigationApi#scanArea}). */
		AREA_SCAN,
		/** La scansione in Overworld delle trail del Nether ({@link NavigationApi#scanNetherTrails}). */
		TRAIL_SCAN,
		/** <i>Finisci qui</i>: raggiunto, pausa e disconnessione ({@link NavigationApi#finishAt}). */
		FINISH,
		/** Il goal del trail follower ({@link NavigationApi#followTrail}). */
		TRAIL_FOLLOW
	}

	public NavAction {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(kind, "kind");
		Objects.requireNonNull(dim, "dim");
		Objects.requireNonNull(label, "label");
		goals = List.copyOf(goals);
	}

	/** Il goal corrente; {@code null} se l'azione è finita (un'azione finita non resta in coda). */
	public @Nullable BlockPos2 currentGoal() {
		return index < goals.size() ? goals.get(index) : null;
	}
}
