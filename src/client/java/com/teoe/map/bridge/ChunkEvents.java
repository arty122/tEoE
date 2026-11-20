package com.teoe.map.bridge;

import com.teoe.map.api.ChunkClassified;
import com.teoe.map.api.ChunkClassifiedListener;
import com.teoe.map.api.ChunkReclassified;
import com.teoe.map.api.ChunkReclassifiedListener;
import com.teoe.map.api.Subscription;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;

/**
 * Il registro statico degli eventi della classificazione dell'API pubblica (WP-49), chiamato da
 * {@code session.MapSession} sul main thread: ogni classificazione iniziale ({@link #classified}) e ogni upgrade
 * tardivo riuscito ({@link #reclassified}).
 * <p>
 * <b>Costo:</b> migliaia di chiamate al secondo al login. Senza listener una chiamata è un controllo e basta (nessuna
 * allocazione); con i listener un oggetto evento per chiamata.
 */
public final class ChunkEvents {
	private static final ListenerList<ChunkClassifiedListener> CLASSIFIED = new ListenerList<>("onClassified");
	private static final ListenerList<ChunkReclassifiedListener> RECLASSIFIED = new ListenerList<>("onReclassified");

	private ChunkEvents() {
	}

	static Subscription onClassified(String owner, ChunkClassifiedListener listener) {
		return CLASSIFIED.add(owner, listener);
	}

	static Subscription onReclassified(String owner, ChunkReclassifiedListener listener) {
		return RECLASSIFIED.add(owner, listener);
	}

	/** {@code true} se qualcuno ascolta le riconsiderazioni (per non leggere lo stato precedente senza motivo). */
	public static boolean hasReclassifiedListeners() {
		return !RECLASSIFIED.isEmpty();
	}

	/**
	 * Una classificazione iniziale. Main thread.
	 *
	 * @param verdict    l'esito del classificatore (non {@link CellState#EMPTY})
	 * @param firstOnMap {@code true} se {@code reportInitial} ha scritto la cella
	 */
	public static void classified(DimKey dim, int cx, int cz, CellState verdict, boolean firstOnMap) {
		if (CLASSIFIED.isEmpty()) {
			return;
		}
		ChunkClassified e = new ChunkClassified(Conversions.toApi(dim), cx, cz, Conversions.toApi(verdict),
				firstOnMap);
		CLASSIFIED.dispatch(l -> l.onClassified(e));
	}

	/**
	 * Un upgrade tardivo riuscito, da {@code from} ({@link CellState#EMPTY} se non era in RAM) a {@code to}. Main
	 * thread.
	 */
	public static void reclassified(DimKey dim, int cx, int cz, CellState from, CellState to) {
		if (RECLASSIFIED.isEmpty()) {
			return;
		}
		ChunkReclassified e = new ChunkReclassified(Conversions.toApi(dim), cx, cz, Conversions.toApi(from),
				Conversions.toApi(to));
		RECLASSIFIED.dispatch(l -> l.onReclassified(e));
	}
}
