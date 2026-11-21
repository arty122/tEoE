/**
 * Integrazione facoltativa con Baritone (WP-83, come nel WP-15/WP-34): il motore {@code BARITONE} dell'elytra del
 * Nether ({@code navElytraEngine}). È l'<b>unico</b> package che compila contro Baritone, e importa solo
 * {@code baritone.api.*} (in {@code BaritoneDriver}); è codice nostro che usa l'API, quindi CC0 come il resto della mod
 * (il codice derivato da Baritone, LGPL, sta solo in {@code com.teoe.map.elytra} e nei mixin del pilota).
 * {@link com.teoe.map.nav.baritone.BaritoneSupport} rileva Baritone a runtime senza importarlo e solo allora crea il
 * driver. Il Baritone di riferimento è quello di Meteor ({@code meteordevelopment:baritone}, dipendenza di sola
 * compilazione; nel jar della mod non c'è).
 */
package com.teoe.map.nav.baritone;
