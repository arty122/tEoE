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
