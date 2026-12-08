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

import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * I pin del mondo della sessione corrente ({@link TeoeMapApi#pins()}, WP-80): posizioni segnate sulla mappa, con
 * l'icona che vuole la mod.
 * <p>
 * <b>Proprietà:</b> ogni pin messo con {@link #add} o {@link #addAll} ricorda il mod id della mod
 * ({@link MapPin#source()}, salvato nel file dei pin). Una mod legge tutti i pin, ma modifica e toglie solo i suoi. Il
 * giocatore, dalla mappa, può togliere tutti i pin, anche quelli delle mod: la mod lo sa da {@link #onChange}.
 * <p>
 * <b>Icone:</b> {@code icon} è l'id di una texture nel formato {@code namespace:percorso}, che la mod mette nel suo jar
 * (per esempio {@code "miamod:textures/pin/portal.png"} → {@code assets/miamod/textures/pin/portal.png}). La texture
 * deve essere quadrata, da 8 × 8 a 64 × 64 px; si disegna fino a 12 × 12 px della GUI, senza sfumature (pixel art),
 * centrata sul blocco. Una texture mancante o non adatta si disegna come la bandierina di tEoE Map (con un warning
 * nel log, una volta per icona). {@code null} = la bandierina, con la punta dell'asta sul blocco.
 * <p>
 * <b>Grandezza</b> (dalla 4.0.0, WP-86): ogni pin ha un lato massimo nel mondo, {@code worldSize} in blocchi della
 * sua dimensione ({@link MapPin#worldSize()}). Sullo schermo l'icona è grande quanto {@code worldSize} blocchi, al più
 * 12 px della GUI: allontanando lo zoom, un pin con un limite rimpicciolisce con la mappa e sotto mezzo pixel non si
 * vede né si colpisce (per i pin "locali", che da lontano non devono coprire la mappa). Con {@link #UNLIMITED_SIZE}
 * (il default, anche dei pin del giocatore) il pin resta grande 12 px a ogni zoom (per le posizioni da vedere
 * sempre). Per esempio con {@code worldSize} = 48 il pin è grande 12 px fino allo zoom di default della mappa
 * (4 px per chunk), 6 px a 2 px per chunk, sparisce sotto 1/6 di px per chunk.
 * <p>
 * <b>Persistenza:</b> i pin si salvano su disco con quelli del giocatore e restano nelle sessioni successive, finché
 * qualcuno non li toglie. Le scritture si raggruppano: migliaia di modifiche di fila costano una scrittura.
 * <p>
 * <b>Thread:</b> le letture da qualsiasi thread (istantanee immutabili); le modifiche solo dal main thread del client,
 * altrimenti {@link IllegalStateException}.
 * <p>
 * <b>Sessione:</b> senza sessione le letture restituiscono liste e {@code Optional} vuoti e le modifiche lanciano
 * {@link IllegalStateException}. All'ingresso in un mondo i pin si leggono dal disco in modo asincrono: finché
 * {@link #loaded()} non è completato le liste possono essere incomplete; le modifiche fatte nel frattempo si uniscono
 * ai dati letti.
 */
public interface PinApi {
	/** Pin al massimo per mod: oltre, {@link #add} e {@link #addAll} lanciano {@link IllegalStateException}. */
	int MAX_PINS_PER_MOD = 20_000;
	/** Il valore assoluto massimo delle coordinate di un pin, in blocchi (il bordo del mondo). */
	int MAX_COORDINATE = 30_000_000;
	/** Lunghezza massima della {@code label}: una più lunga si tronca. */
	int MAX_LABEL_LENGTH = 64;
	/** {@code worldSize} senza limite: il pin è grande uguale a ogni zoom (il default, WP-86). */
	int UNLIMITED_SIZE = Integer.MAX_VALUE;

	/** Tutti i pin (del giocatore e di tutte le mod), in ordine di inserimento (l'ultimo è il più recente). */
	List<MapPin> all();

	/** I pin della dimensione {@code dim}. */
	List<MapPin> in(MapDimension dim);

	/**
	 * I pin della dimensione {@code dim} nei chunk dell'area {@code area} (estremi compresi), in ordine di inserimento.
	 * Usa l'indice spaziale della mappa: costa in base ai pin vicini all'area, non al totale.
	 */
	List<MapPin> in(MapDimension dim, ChunkArea area);

	/** I pin messi da questa mod. */
	List<MapPin> own();

	/** Il pin con questo id. */
	Optional<MapPin> get(UUID id);

	/** {@code true} se il pin è di questa mod (lo può modificare e togliere). */
	boolean isMine(MapPin pin);

	/**
	 * Si completa sul main thread quando i pin della sessione corrente sono stati letti dal disco (subito se lo sono
	 * già). Senza sessione è completato con {@link IllegalStateException}.
	 */
	CompletableFuture<Void> loaded();

	/**
	 * Mette un pin di questa mod, con la grandezza senza limite ({@link #UNLIMITED_SIZE}): come
	 * {@link #add(MapDimension, int, int, String, String, int)}. Main thread.
	 */
	default MapPin add(MapDimension dim, int x, int z, @Nullable String icon, @Nullable String label) {
		return add(dim, x, z, icon, label, UNLIMITED_SIZE);
	}

	/**
	 * Mette un pin di questa mod. Main thread.
	 *
	 * @param x     X del blocco, in {@code dim}, entro ±{@value #MAX_COORDINATE}
	 * @param z     Z del blocco, in {@code dim}, entro ±{@value #MAX_COORDINATE}
	 * @param icon  l'id della texture dell'icona ({@code namespace:percorso}, regole degli id di risorsa di Minecraft:
	 *              minuscole, cifre e {@code _ - .}, più {@code /} nel percorso); {@code null} = la bandierina
	 * @param label il testo del tooltip, senza spazi ai lati e al massimo {@value #MAX_LABEL_LENGTH} caratteri (più
	 *              lungo si tronca); {@code null} o vuoto = nessuno
	 * @param worldSize il lato massimo dell'icona nel mondo, in blocchi di {@code dim}, almeno 1 (vedi
	 *                  <i>Grandezza</i>); {@link #UNLIMITED_SIZE} = grande uguale a ogni zoom
	 * @throws IllegalArgumentException con coordinate fuori dal mondo, un id dell'icona non valido o
	 *                                  {@code worldSize} &lt; 1
	 * @throws IllegalStateException    senza sessione, fuori dal main thread o con già {@value #MAX_PINS_PER_MOD} pin
	 *                                  di questa mod
	 */
	MapPin add(MapDimension dim, int x, int z, @Nullable String icon, @Nullable String label, int worldSize);

	/**
	 * Mette più pin di questa mod in una volta: una sola notifica ai listener di {@link #onChange} e una sola
	 * scrittura, per chi ne mette tanti. Tutto o niente: con un argomento non valido o oltre
	 * {@value #MAX_PINS_PER_MOD} pin della mod non mette nessun pin. Main thread.
	 *
	 * @return i pin messi, nell'ordine delle richieste
	 * @throws IllegalArgumentException come {@link #add}, per una qualsiasi delle richieste
	 * @throws IllegalStateException    come {@link #add}, anche se i pin della mod supererebbero
	 *                                  {@value #MAX_PINS_PER_MOD}
	 */
	List<MapPin> addAll(Collection<PinRequest> requests);

	/**
	 * Cambia posizione, icona e testo di un pin di questa mod; la grandezza resta quella che aveva. Come
	 * {@link #update(UUID, int, int, String, String, int)}. Main thread.
	 */
	MapPin update(UUID id, int x, int z, @Nullable String icon, @Nullable String label);

	/**
	 * Cambia posizione, icona, testo e grandezza di un pin di questa mod (la dimensione non si cambia: si toglie e si
	 * rimette). Main thread.
	 *
	 * @throws IllegalArgumentException se il pin non c'è, non è di questa mod (anche se è del giocatore), o con
	 *                                  argomenti non validi come in {@link #add}
	 * @throws IllegalStateException    senza sessione o fuori dal main thread
	 */
	MapPin update(UUID id, int x, int z, @Nullable String icon, @Nullable String label, int worldSize);

	/**
	 * Toglie un pin di questa mod. Main thread.
	 *
	 * @return {@code false} se non c'è
	 * @throws IllegalArgumentException se il pin non è di questa mod (anche se è del giocatore)
	 * @throws IllegalStateException    senza sessione o fuori dal main thread
	 */
	boolean remove(UUID id);

	/**
	 * Toglie più pin di questa mod in una volta (una notifica, una scrittura); gli id che non ci sono si ignorano.
	 * Tutto o niente: se uno dei pin non è di questa mod non toglie nulla. Main thread.
	 *
	 * @return quanti ne ha tolti
	 * @throws IllegalArgumentException se uno dei pin non è di questa mod (anche se è del giocatore)
	 * @throws IllegalStateException    senza sessione o fuori dal main thread
	 */
	int removeAll(Collection<UUID> ids);

	/**
	 * Toglie tutti i pin di questa mod (una notifica, una scrittura). Main thread.
	 *
	 * @return quanti ne ha tolti
	 * @throws IllegalStateException senza sessione o fuori dal main thread
	 */
	int removeAllOwn();

	/**
	 * {@code listener} si chiama sul main thread dopo ogni modifica con effetto ai pin (anche del giocatore e delle
	 * altre mod: per esempio quando il giocatore toglie un pin di questa mod) e alla fine del caricamento dal disco;
	 * {@link #addAll}, {@link #removeAll} e {@link #removeAllOwn} lo chiamano una volta sola. Resta registrato anche
	 * nelle sessioni successive.
	 */
	Subscription onChange(Runnable listener);
}
