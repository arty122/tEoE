/**
 * Disegni sulla mappa (WP-95): le forme della modalità disegno (segmenti, rette, rettangoli e cerchi per cella,
 * {@link com.teoe.map.draw.Drawing}), lo store per mondo ({@link com.teoe.map.draw.DrawingStore},
 * {@code <worldId>/drawings.json}) con il suo ciclo di vita ({@link com.teoe.map.draw.Drawings}), la geometria in
 * Java puro ({@link com.teoe.map.draw.DrawingGeometry}), il layer ({@link com.teoe.map.draw.DrawingLayer}), il menu
 * del tasto destro e la finestra di modifica. La modalità e la costruzione a due click sono in {@code view}
 * ({@code DrawMode}, {@code MapDrawToolbar}, {@code MapInputController}).
 */
package com.teoe.map.draw;
