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
import java.util.function.Consumer;

/**
 * L'API di tEoE Map per le altre mod client: checkpoint ({@link #checkpoints()}), pin ({@link #pins()}), code di
 * navigazione ({@link #navigation()}) e classificazione dei chunk ({@link #chunks()}). Guida ed esempio in
 * {@code API.md} (nella radice del repository).
 * <p>
 * <b>Come si ottiene:</b> dall'entrypoint {@code "teoe_map"} ({@link TeoeMapPlugin#onInitialize}) oppure con
 * {@link #forMod(String)}. Ogni istanza è legata al mod id di una mod: i checkpoint e i pin creati con lei sono di
 * quella mod.
 * <p>
 * La implementa tEoE Map, non le mod: nuove versioni possono aggiungere metodi a questa interfaccia e alle altre
 * dell'API.
 * <p>
 * <b>Thread:</b> le letture da qualsiasi thread; le modifiche solo dal main thread del client (altrimenti
 * {@link IllegalStateException}); i listener si chiamano sul main thread. Un'eccezione in un listener si logga e non
 * ferma gli altri listener né tEoE Map.
 */
public interface TeoeMapApi {
	/**
	 * L'istanza dell'API per la mod {@code modId}, per chi non usa l'entrypoint (per esempio con tEoE Map facoltativo).
	 * Stessa istanza per lo stesso mod id.
	 *
	 * @param modId il mod id Fabric della tua mod ({@code [a-z][a-z0-9_-]{1,63}}); {@code "teoe_map"} è riservato
	 * @throws IllegalArgumentException con un mod id non valido o riservato
	 * @throws IllegalStateException    prima della fine dell'inizializzazione di tEoE Map (all'avvio del client)
	 */
	static TeoeMapApi forMod(String modId) {
		return com.teoe.map.bridge.TeoeMapApiImpl.forMod(modId); // l'unico riferimento dell'API all'implementazione
	}

	/** Il mod id a cui è legata questa istanza. */
	String modId();

	/** La sessione corrente: vuota fuori da un mondo. Qualsiasi thread. */
	Optional<SessionInfo> session();

	/**
	 * {@code listener} si chiama sul main thread all'ingresso in un server o mondo, quando la sessione è aperta (le code
	 * e i checkpoint possono essere ancora in caricamento).
	 */
	Subscription onSessionStart(Consumer<SessionInfo> listener);

	/** {@code listener} si chiama sul main thread all'uscita dal server o mondo. */
	Subscription onSessionEnd(Consumer<SessionInfo> listener);

	/** I checkpoint. */
	CheckpointApi checkpoints();

	/** I pin (WP-80). */
	PinApi pins();

	/** Le code di navigazione. */
	NavigationApi navigation();

	/** La classificazione dei chunk. */
	ChunkApi chunks();
}
