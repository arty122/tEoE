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

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * I checkpoint del mondo della sessione corrente ({@link TeoeMapApi#checkpoints()}).
 * <p>
 * <b>Proprietà:</b> ogni checkpoint creato con {@link #add} ricorda il mod id della mod
 * ({@link MapCheckpoint#source()}, salvato nel file dei checkpoint). Una mod legge tutti i checkpoint, ma modifica ed
 * elimina solo i suoi. Il giocatore, dalla mappa, può modificare ed eliminare tutti i checkpoint, anche quelli delle
 * mod.
 * <p>
 * <b>Thread:</b> le letture da qualsiasi thread (istantanee immutabili); le modifiche solo dal main thread del client,
 * altrimenti {@link IllegalStateException}.
 * <p>
 * <b>Sessione:</b> senza sessione le letture restituiscono liste e {@code Optional} vuoti e le modifiche lanciano
 * {@link IllegalStateException}. All'ingresso in un mondo i checkpoint si leggono dal disco in modo asincrono: finché
 * {@link #loaded()} non è completato le liste possono essere incomplete; le modifiche fatte nel frattempo si uniscono
 * ai dati letti.
 */
public interface CheckpointApi {
	/** Tutti i checkpoint (del giocatore e di tutte le mod), in ordine di inserimento. */
	List<MapCheckpoint> all();

	/** I checkpoint della dimensione {@code dim}. */
	List<MapCheckpoint> in(MapDimension dim);

	/** I checkpoint creati da questa mod. */
	List<MapCheckpoint> own();

	/** Il checkpoint con questo id. */
	Optional<MapCheckpoint> get(UUID id);

	/** {@code true} se il checkpoint è di questa mod (lo può modificare ed eliminare). */
	boolean isMine(MapCheckpoint checkpoint);

	/**
	 * Si completa sul main thread quando i checkpoint della sessione corrente sono stati letti dal disco (subito se lo
	 * sono già). Senza sessione è completato con {@link IllegalStateException}.
	 */
	CompletableFuture<Void> loaded();

	/**
	 * Crea un checkpoint di questa mod. Main thread.
	 *
	 * @param name il nome, senza spazi ai lati e al massimo 64 caratteri (più lungo si tronca)
	 * @param argb il colore ({@code 0xAARRGGBB})
	 * @throws IllegalArgumentException con un nome vuoto
	 * @throws IllegalStateException    senza sessione o fuori dal main thread
	 */
	MapCheckpoint add(MapDimension dim, int x, int z, String name, int argb);

	/**
	 * Cambia nome, colore e posizione di un checkpoint di questa mod (la dimensione non si cambia: si elimina e si
	 * ricrea). Main thread.
	 *
	 * @throws IllegalArgumentException se il checkpoint non c'è, non è di questa mod (anche se è del giocatore) o il nome
	 *                                  è vuoto
	 * @throws IllegalStateException    senza sessione o fuori dal main thread
	 */
	MapCheckpoint update(UUID id, String name, int argb, int x, int z);

	/**
	 * Elimina un checkpoint di questa mod. Main thread.
	 *
	 * @return {@code false} se non c'è
	 * @throws IllegalArgumentException se il checkpoint non è di questa mod (anche se è del giocatore)
	 * @throws IllegalStateException    senza sessione o fuori dal main thread
	 */
	boolean remove(UUID id);

	/**
	 * Elimina tutti i checkpoint di questa mod. Main thread.
	 *
	 * @return quanti ne ha eliminati
	 * @throws IllegalStateException senza sessione o fuori dal main thread
	 */
	int removeAllOwn();

	/**
	 * {@code listener} si chiama sul main thread dopo ogni modifica con effetto ai checkpoint (anche del giocatore e delle
	 * altre mod) e alla fine del caricamento dal disco; resta registrato anche nelle sessioni successive.
	 */
	Subscription onChange(Runnable listener);
}
