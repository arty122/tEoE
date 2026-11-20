/**
 * I pattern della navigazione (SPEC §15.5), in Java puro: dal WP-17 la spirale (Nether e Overworld)
 * ({@link com.teoe.map.nav.plan.SpiralPlanner}), dal WP-18 la scansione a righe di un'area
 * ({@link com.teoe.map.nav.plan.RowSweepPlanner}), dal WP-19 il percorso lungo le trail del Nether
 * ({@link com.teoe.map.nav.plan.TrailLinePlanner} sulla {@link com.teoe.map.nav.plan.TrailGrid}). Restituiscono i
 * waypoint di una {@link com.teoe.map.nav.NavTask}.
 */
package com.teoe.map.nav.plan;
