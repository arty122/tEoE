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

import java.util.Objects;

/**
 * Una sessione di gioco di tEoE Map: dall'ingresso in un server o mondo all'uscita.
 *
 * @param worldId il nome del server o del mondo come lo usa tEoE Map per la cartella dei dati
 *                ({@code .minecraft/teoe_map/<worldId>}): minuscolo, solo {@code [a-z0-9._-]}. Server: indirizzo con la
 *                porta, es. {@code play.example.org_25565}; singleplayer: {@code sp_} e la cartella del mondo, es.
 *                {@code sp_new_world}. Stabile tra le sessioni dello stesso server.
 */
public record SessionInfo(String worldId) {
	public SessionInfo {
		Objects.requireNonNull(worldId, "worldId");
	}
}
