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
