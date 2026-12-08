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
