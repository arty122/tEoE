/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706).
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
 * L'elytra nel Nether senza Baritone (WP-32): il pathfinder del volo ({@link com.teoe.map.elytra.pathfinder}, il
 * {@code nether-pathfinder} di babbaj portato in Java dentro Baritone), il contesto che lo alimenta con i chunk ricevuti
 * ({@link com.teoe.map.elytra.NetherPathfinderContext}, {@link com.teoe.map.elytra.ElytraWorld}) e l'anteprima di un
 * percorso sulla mappa ({@link com.teoe.map.elytra.ElytraPathPreview}).
 * <p>
 * <b>Licenza:</b> tutto questo package e i suoi sotto-package sono sotto LGPL-3.0-or-later (testo in
 * {@code LICENSE-LGPL} e {@code COPYING} nella root e nel jar), anche le classi scritte per la mod: la regola si
 * verifica guardando solo il package. Il resto della mod è CC0. I file portati da Baritone tengono la sua intestazione
 * con una riga "Modificato per tEoE Map"; i commenti originali restano in inglese, quelli nuovi sono in italiano.
 * <p>
 * <b>Thread:</b> il contesto ha due executor propri ({@code teoe-map-elytra-write} e {@code teoe-map-elytra-read}) e un
 * {@code ReentrantReadWriteLock} che separa chi scrive i chunk da chi cerca; il resto gira sul main thread.
 */
package com.teoe.map.elytra;
