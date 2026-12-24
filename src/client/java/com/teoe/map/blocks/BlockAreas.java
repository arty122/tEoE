package com.teoe.map.blocks;

import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;

/**
 * I chunk da mappare con i blocchi (WP-126, WP-127): le aree scelte dal giocatore nel mondo della sessione. Una sola
 * istanza per tutto il client: senza un mondo, o con le aree non ancora lette dal disco, non contiene nessun chunk.
 */
public interface BlockAreas {
	/** Nessuna area. */
	BlockAreas NONE = new BlockAreas() {
		@Override
		public boolean contains(DimKey dim, int cx, int cz) {
			return false;
		}

		@Override
		public void addListener(Listener listener) {
		}
	};

	/** {@code true} se almeno un'area copre il chunk. Da qualsiasi thread, senza IO. */
	boolean contains(DimKey dim, int cx, int cz);

	/** Aggiunge un listener, che resta per tutta la vita del client. Main thread. */
	void addListener(Listener listener);

	/**
	 * I cambi delle aree nel mondo della sessione. Main thread, dopo che {@link BlockAreas#contains} vede già il
	 * cambio. Aprire o lasciare un mondo non chiama {@link #removed}.
	 */
	interface Listener {
		/** Un'area nuova, oppure letta dal disco dopo il JOIN (una chiamata per area). */
		void added(DimKey dim, ChunkShape shape);

		/** Un'area eliminata dal giocatore; altre aree possono coprire ancora una parte dei suoi chunk. */
		void removed(DimKey dim, ChunkShape shape);
	}
}
