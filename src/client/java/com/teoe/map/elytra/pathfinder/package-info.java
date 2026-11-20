/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Modificato per tEoE Map (2026): package rinominato (era baritone.process.elytra.pathfinder); Javadoc riscritto per la mod.
 */

/**
 * Pathfinder e raytracer per il volo con l'elytra nel Nether (WP-32): il {@code nether-pathfinder} di babbaj
 * (https://github.com/babbaj/nether-pathfinder), che Baritone caricava come libreria nativa via JNI, nel port in Java
 * puro di Baritone ({@code cabaletta/baritone}, branch {@code 1.21.4}, commit {@code 62297706}, package
 * {@code baritone.process.elytra.pathfinder}). Ogni classe è il file C++ con lo stesso nome, portato uno a uno; i test
 * confrontano generatore del terreno e raytracer con le risposte registrate della libreria nativa.
 * <p>
 * Differenze dall'originale: package rinominato e tolta la lettura della cache delle regioni di Baritone
 * ({@code BaritoneRegion} e il parametro della cartella nel costruttore di {@link NetherPathfinder}), che senza Baritone
 * non esiste. Commenti e Javadoc delle classi restano quelli originali, in inglese, per confrontarle con l'upstream.
 * <p>
 * Di Minecraft usa solo {@code BlockPos}, {@code Direction}, {@code Vec3} e {@code Mth}. Il punto di contatto con il
 * gioco è {@code com.teoe.map.elytra.NetherPathfinderContext}, che impacchetta i chunk del gioco in {@link Chunk} e
 * chiede a {@link NetherPathfinder} percorsi e linee di vista.
 * <p>
 * <b>Licenza:</b> come tutto {@code com.teoe.map.elytra}, LGPL-3.0-or-later (il resto della mod è CC0).
 */
package com.teoe.map.elytra.pathfinder;
