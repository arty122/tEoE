/**
 * Navigazione (SPEC §15, fase H). Dal WP-15: il modello ({@link com.teoe.map.nav.NavTask},
 * {@link com.teoe.map.nav.NavQueue}), la persistenza per mondo ({@link com.teoe.map.nav.NavQueueStore},
 * {@code <worldId>/nav-queue.json}), l'esecuzione ({@link com.teoe.map.nav.NavRunner} con i driver
 * {@link com.teoe.map.nav.LookDriver} e {@link com.teoe.map.nav.ElytraDriver}), il ciclo di vita con keybind
 * e messaggi ({@link com.teoe.map.nav.Navigation}) e le azioni del menu ({@link com.teoe.map.nav.NavActions}).
 * Dal WP-20 una coda per dimensione ({@link com.teoe.map.nav.NavQueues}: Overworld, Nether, End). Dal WP-28 la
 * navigazione è attiva o in pausa con uno stato solo per mondo, acceso e spento dal giocatore, che sopravvive al cambio
 * di dimensione e al rientro; il driver parte dopo l'attesa a mondo pronto ({@link com.teoe.map.nav.NavReadyGate}).
 * Dal WP-19 la scansione delle trail del Nether in Overworld
 * ({@link com.teoe.map.nav.TrailGridReader}, {@link com.teoe.map.nav.TrailScanJob}).
 * <p>
 * Package interno: le azioni del menu sono interne e le registra {@link com.teoe.map.nav.NavActions} (WP-49); le mod
 * esterne usano l'API pubblica ({@code com.teoe.map.api}, implementata in {@code com.teoe.map.bridge}). Dal WP-35
 * l'elytra del Nether è il pilota di {@code com.teoe.map.elytra}; dal WP-83, se Baritone è installato, può volare il suo
 * processo elytra ({@link com.teoe.map.nav.ElytraEngine}, {@code com.teoe.map.nav.baritone}).
 */
package com.teoe.map.nav;
