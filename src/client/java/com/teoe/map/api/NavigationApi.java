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
 * Le code di navigazione del mondo della sessione corrente ({@link TeoeMapApi#navigation()}): una coda per Overworld,
 * Nether ed End (le dimensioni custom non ne hanno), con uno stato solo, <b>attiva</b> o <b>in pausa</b>. Con la
 * navigazione attiva si esegue la coda della dimensione del giocatore; le altre aspettano che il giocatore entri nella
 * loro dimensione. Nel Nether i goal si raggiungono con il pilota elytra di tEoE Map; in Overworld e nell'End girando
 * lo sguardo verso il goal (il giocatore vola da sé).
 * <p>
 * <b>Libertà:</b> una mod vede e modifica tutte le azioni, anche quelle del giocatore e delle altre mod; ogni azione si
 * identifica con il suo UUID. Le chiamate sono silenziose: niente toast né messaggi in chat dall'API (i messaggi della
 * navigazione stessa, come "coda finita", restano).
 * <p>
 * <b>Thread:</b> le letture da qualsiasi thread; le modifiche solo dal main thread del client, altrimenti
 * {@link IllegalStateException}.
 * <p>
 * <b>Sessione:</b> senza sessione le letture restituiscono liste vuote, {@code Optional} vuoti e {@code false}; le
 * modifiche lanciano {@link IllegalStateException}, tranne {@link #resume()} e {@link #followTrail()}, che
 * restituiscono {@code NO_SESSION}. All'ingresso in un mondo le code si leggono dal disco in modo asincrono: gli
 * accodamenti fatti nel frattempo funzionano (si aggiungono dopo le azioni lette), mentre {@link #cancel},
 * {@link #skipGoal}, {@link #removeGoal}, {@link #clear} e {@link #pause()} lanciano {@link IllegalStateException}
 * finché le code non sono caricate ({@link #resume()} restituisce {@link ResumeResult#NO_SESSION}).
 * <p>
 * <b>Partenza:</b> le azioni accodate seguono le regole normali: con la navigazione attiva e nella coda della
 * dimensione del giocatore partono subito (quando arrivano in testa); in pausa non parte nulla finché qualcuno non
 * chiama {@link #resume()} (o il giocatore preme il tasto).
 * <p>
 * <b>Argomenti:</b> coordinate in blocchi della dimensione della coda. Una dimensione senza coda, giri o distanze
 * fuori intervallo lanciano {@link IllegalArgumentException}.
 */
public interface NavigationApi {
	/** Giri di una spirale: minimo. */
	int MIN_SPIRAL_TURNS = 1;
	/** Giri di una spirale: massimo. */
	int MAX_SPIRAL_TURNS = 100;
	/** Distanza in chunk tra i giri di una spirale o tra le righe di una scansione: minimo. */
	int MIN_GAP_CHUNKS = 1;
	/** Distanza in chunk tra i giri di una spirale o tra le righe di una scansione: massimo. */
	int MAX_GAP_CHUNKS = 64;
	/** Lunghezza massima di un'etichetta: più lunga si tronca. */
	int MAX_LABEL_LENGTH = 128;

	// ------------------------------------------------------------------ lettura

	/** Le azioni della coda di {@code dim}, dalla testa; vuota per una dimensione senza coda o senza sessione. */
	List<NavAction> tasks(MapDimension dim);

	/** L'azione con questo id, in qualsiasi coda. */
	Optional<NavAction> task(UUID taskId);

	/** {@code true} se la navigazione è attiva. */
	boolean isRunning();

	/** {@code true} se {@code dim} ha una coda (Overworld, Nether, End). */
	boolean hasQueue(MapDimension dim);

	// ------------------------------------------------------------------ accodare (main thread)

	/** Un goal in fondo alla coda di {@code dim} (come <i>Vai qui</i>), con l'etichetta di <i>Vai qui</i>. */
	UUID addGoal(MapDimension dim, int x, int z);

	/** Un goal in fondo alla coda di {@code dim}, con l'etichetta {@code label}. */
	UUID addGoal(MapDimension dim, int x, int z, String label);

	/**
	 * <i>Finisci qui</i>: un goal che, raggiunto, mette in pausa la navigazione e <b>DISCONNETTE IL GIOCATORE DAL
	 * SERVER</b> (come il pulsante <i>Disconnect</i>). Le azioni dopo restano in coda.
	 */
	UUID finishAt(MapDimension dim, int x, int z);

	/**
	 * Una spirale centrata nel blocco {@code (centerX, centerZ)}, come <i>Spirale da qui</i>, in ogni dimensione con una coda
	 * (fino alla 2.0.0 l'End lanciava {@link IllegalArgumentException}).
	 *
	 * @param turns     giri, {@value #MIN_SPIRAL_TURNS}..{@value #MAX_SPIRAL_TURNS}
	 * @param gapChunks distanza tra i giri in chunk di {@code dim}, {@value #MIN_GAP_CHUNKS}..{@value #MAX_GAP_CHUNKS}
	 */
	UUID spiral(MapDimension dim, int centerX, int centerZ, int turns, int gapChunks);

	/**
	 * La scansione a righe dell'area {@code area} (chunk di {@code dim}), come <i>Carica l'area</i>: solo Overworld ed
	 * End. Parte dall'angolo più vicino al giocatore (o al centro dell'area se il giocatore è altrove).
	 *
	 * @param gapChunks distanza tra le righe, {@value #MIN_GAP_CHUNKS}..{@value #MAX_GAP_CHUNKS}
	 */
	UUID scanArea(MapDimension dim, ChunkArea area, int gapChunks);

	/**
	 * Come <i>Carica in OW le trail del Nether</i>: legge le trail di old chunk dell'area del Nether {@code netherArea}
	 * (chunk del Nether) e accoda nella coda dell'Overworld un'azione che le percorre ×8, con le opzioni della config
	 * di tEoE Map. Lettura e calcolo girano in sottofondo (anche alcuni secondi); una sola scansione alla volta.
	 *
	 * @return si completa sul main thread con l'id dell'azione accodata; eccezionalmente se non ci sono trail, se il
	 *         percorso è troppo lungo, se c'è già una scansione in corso o se la sessione finisce prima
	 * @throws IllegalArgumentException se l'area è troppo grande per le opzioni della config
	 */
	CompletableFuture<UUID> scanNetherTrails(ChunkArea netherArea);

	/**
	 * Avvia il trail follower nella coda della dimensione del giocatore, solo se è vuota: il primo goal lo calcola il
	 * navigatore dalla posizione del giocatore (la voce <i>Segui la trail</i> del menu parte invece dal punto cliccato).
	 */
	FollowResult followTrail();

	// ------------------------------------------------------------------ togliere (main thread)

	/**
	 * Toglie l'azione {@code taskId}, ovunque sia. Se toglie l'ultima azione della coda del giocatore con la navigazione
	 * attiva, la navigazione va in pausa.
	 *
	 * @return {@code false} se l'azione non c'è
	 */
	boolean cancel(UUID taskId);

	/**
	 * Salta il goal corrente dell'azione {@code taskId} (un'azione con un goal solo si toglie).
	 *
	 * @return {@code false} se l'azione non c'è
	 */
	boolean skipGoal(UUID taskId);

	/**
	 * Toglie il goal {@code goalIndex} (indice in {@link NavAction#goals()}) dall'azione {@code taskId}; se era il
	 * corrente si passa al successivo, se non restano goal l'azione si toglie.
	 *
	 * @return {@code false} se l'azione non c'è o l'indice non è valido
	 */
	boolean removeGoal(UUID taskId, int goalIndex);

	/**
	 * Svuota la coda di {@code dim}.
	 *
	 * @return quante azioni ha tolto
	 */
	int clear(MapDimension dim);

	// ------------------------------------------------------------------ stato (main thread)

	/**
	 * Mette in pausa la navigazione.
	 *
	 * @return {@code true} se era attiva
	 */
	boolean pause();

	/**
	 * Accende la navigazione, come il tasto <i>pausa/riprendi</i>: solo se la coda della dimensione del giocatore non è
	 * vuota.
	 */
	ResumeResult resume();

	/**
	 * {@code listener} si chiama sul main thread dopo ogni modifica di una coda (anche l'avanzamento ai goal successivi)
	 * e a ogni pausa o ripresa; resta registrato anche nelle sessioni successive.
	 */
	Subscription onChange(Runnable listener);
}
