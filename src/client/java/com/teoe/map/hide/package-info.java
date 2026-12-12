/**
 * Aree nascoste della mappa (WP-108): zone scelte dal giocatore (per esempio la propria base) che non si vedono sulla
 * mappa, nella minimappa e negli screenshot della mod. Solo il disegno cambia: i chunk dentro continuano a essere
 * classificati e salvati. Il modello in Java puro ({@link com.teoe.map.hide.HiddenArea},
 * {@link com.teoe.map.hide.HiddenMask}), lo store per mondo ({@link com.teoe.map.hide.HiddenAreaStore},
 * {@code <worldId>/hidden-areas.json}) con il suo ciclo di vita ({@link com.teoe.map.hide.HiddenAreas}), l'azione
 * d'area con la sua schermata e i comandi {@code /teoemap hide|show|delete}.
 */
package com.teoe.map.hide;
