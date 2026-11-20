/**
 * L'implementazione dell'API pubblica {@code com.teoe.map.api} (WP-49), interna. La logica è Java puro con le
 * dipendenze iniettate ({@link com.teoe.map.bridge.ApiRuntime.Host}: store della sessione, controllo del thread,
 * giocatore), testata con JUnit; {@link com.teoe.map.bridge.GameHost} è il collante sottile con {@code Checkpoints},
 * {@code Navigation}, {@code MapSession} e Minecraft, e chiama i plugin dell'entrypoint {@code "teoe_map"}.
 * <p>
 * Gli eventi della classificazione passano da un registro statico ({@link com.teoe.map.bridge.ChunkEvents}) chiamato da
 * {@code MapSession}: il package {@code session} dipende da {@code bridge}, non dall'API.
 */
package com.teoe.map.bridge;
