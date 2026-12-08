/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.api: l'API pubblica per le altre mod (il resto della mod è
 * GPL-3.0-or-later).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.teoe.map.api;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * La classificazione dei chunk fatta da tEoE Map ({@link TeoeMapApi#chunks()}), da leggere senza rifarla: eventi per i
 * chunk che arrivano e letture dello stato salvato. L'API legge soltanto: non scrive né corregge la classificazione.
 * <p>
 * Sulla mappa <b>vince la prima classificazione</b> di un chunk, per sempre; l'unico cambio successivo è la
 * riconsiderazione {@link ChunkState#OLD} → {@link ChunkState#SOFT_OLD} nel Nether ({@link #onReclassified}).
 */
public interface ChunkApi {
	/** Il lato massimo, in chunk, dell'area di {@link #query}. */
	int MAX_QUERY_SIDE = 1024;

	/**
	 * {@code listener} riceve ogni classificazione di un chunk arrivato dal server, in tutte le dimensioni, sul main
	 * thread; resta registrato anche nelle sessioni successive. Nessun evento per i chunk che il server sta ancora
	 * aggiornando né per quelli già presenti nel client.
	 * <p>
	 * <b>Costo:</b> all'ingresso in un mondo arrivano migliaia di eventi al secondo. Il listener deve essere veloce e
	 * spostare il lavoro pesante su un thread suo.
	 */
	Subscription onClassified(ChunkClassifiedListener listener);

	/** {@code listener} riceve le riconsiderazioni dello stato salvato, sul main thread. */
	Subscription onReclassified(ChunkReclassifiedListener listener);

	/**
	 * Lo stato salvato del chunk {@code (cx, cz)}, dai soli dati in memoria (nessuna lettura dal disco). Qualsiasi thread.
	 *
	 * @return vuoto se i dati di quella zona non sono in memoria (o senza sessione); {@link ChunkState#UNKNOWN} se sono
	 *         in memoria e il chunk non è classificato
	 */
	Optional<ChunkState> stateAt(MapDimension dim, int cx, int cz);

	/**
	 * Gli stati salvati dei chunk di {@code area}, letti dal disco in sottofondo. Qualsiasi thread.
	 *
	 * @return si completa sul main thread; eccezionalmente con {@link IllegalStateException} senza sessione o se la
	 *         sessione finisce prima del risultato
	 * @throws IllegalArgumentException se l'area supera {@value #MAX_QUERY_SIDE} chunk di lato
	 */
	CompletableFuture<ChunkGrid> query(MapDimension dim, ChunkArea area);
}
