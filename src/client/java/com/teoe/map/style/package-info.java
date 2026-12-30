/**
 * Lo stile della mappa (WP-153): tavolozze per vista, dissolvenza tra una vista e l'altra, sfondo disegnato, cartello
 * della vista, chunk appena scoperti, scala. Le parti senza Minecraft (tavolozze, tempi, pixel dello sfondo, registro
 * delle scoperte, lunghezza della scala) sono Java puro; il disegno è solo del render thread.
 * <p>
 * Niente di quello che sta qui porta informazioni sui chunk: colori degli stati, dei goal, dei checkpoint e dei giocatori
 * restano dove sono. Con {@link com.teoe.map.style.MapStyle#CLASSIC} la mappa è quella di prima del WP-153.
 */
package com.teoe.map.style;
