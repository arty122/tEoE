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

/**
 * La classificazione di un chunk appena arrivato dal server ({@link ChunkApi#onClassified}).
 *
 * @param dim        la dimensione del chunk
 * @param cx         X del chunk
 * @param cz         Z del chunk
 * @param verdict    l'esito del classificatore per questo arrivo (mai {@link ChunkState#UNKNOWN}), anche quando sulla
 *                   mappa resta lo stato di una classificazione precedente
 * @param firstOnMap {@code true} se questa classificazione ha scritto la cella sulla mappa (prima volta che il chunk è
 *                   classificato). <b>Limite:</b> se i dati salvati di quella zona non erano ancora in memoria può
 *                   valere {@code true} e la scrittura essere annullata poco dopo, quando arrivano dal disco (vince
 *                   la classificazione più vecchia). Lo stato salvato si legge con {@link ChunkApi#stateAt} o
 *                   {@link ChunkApi#query}.
 */
public record ChunkClassified(MapDimension dim, int cx, int cz, ChunkState verdict, boolean firstOnMap) {
}
