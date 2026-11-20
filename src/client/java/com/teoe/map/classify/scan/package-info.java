/**
 * Classificatore dei chunk della mod (WP-71, GUIDE §6), selezionato con {@code -Dteoe_map.classifier=scan} (default).
 * <p>
 * Struttura:
 * <ul>
 *   <li>{@link com.teoe.map.classify.scan.ScanClassifier}: collegamento con Minecraft. Sul main thread solo il
 *   controllo "chunk già presente" e la cattura dei dati del pacchetto (senza copia); sul worker la decodifica e
 *   l'analisi; il segnale "caricato da poco" del Nether sui block update e section update; i tempi nel log.</li>
 *   <li>{@link com.teoe.map.classify.scan.PacketChunkReader}: adattatore sottile (worker) che decodifica le sezioni del
 *   pacchetto e ne ricava la descrizione neutra.</li>
 *   <li>Java puro (nessuna classe di Minecraft): la descrizione neutra del chunk ({@link
 *   com.teoe.map.classify.scan.ScanChunk}, {@link com.teoe.map.classify.scan.ScanSection}, costruite da {@link
 *   com.teoe.map.classify.scan.ScanSectionBuilder}), la tabella degli stati dei blocchi ({@link
 *   com.teoe.map.classify.scan.StateTable}), gli insiemi di blocchi ({@link
 *   com.teoe.map.classify.scan.BlockSets}), segnali ed esito ({@link com.teoe.map.classify.scan.ScanRules}) e le
 *   statistiche dei tempi ({@link com.teoe.map.classify.scan.ScanTimings}).</li>
 * </ul>
 */
package com.teoe.map.classify.scan;
