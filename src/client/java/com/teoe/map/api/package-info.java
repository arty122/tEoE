/**
 * <b>API pubblica e stabile</b> di tEoE Map (dal WP-49): checkpoint, pin (WP-80), code di navigazione e
 * classificazione dei chunk per le altre mod client. Si ottiene con {@link com.teoe.map.api.TeoeMapApi#forMod} o
 * dall'entrypoint {@code "teoe_map"} ({@link com.teoe.map.api.TeoeMapPlugin}). Guida ed esempio completo in
 * {@code API.md} (nella radice del repository).
 * <p>
 * Il package non usa classi di Minecraft né altre classi della mod: ha tipi suoi
 * ({@link com.teoe.map.api.MapDimension}, {@link com.teoe.map.api.BlockPos2}, {@link com.teoe.map.api.ChunkArea}, …).
 * L'implementazione è in {@code com.teoe.map.bridge}. Tutto il resto della mod ({@code com.teoe.map.*} fuori da questo
 * package) è interno e può cambiare senza preavviso.
 * <p>
 * Fino al WP-48 l'API serviva ad aggiungere voci al menu contestuale della mappa; dal WP-49 le azioni del menu sono
 * interne.
 */
package com.teoe.map.api;
