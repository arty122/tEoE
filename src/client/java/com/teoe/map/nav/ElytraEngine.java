package com.teoe.map.nav;

/**
 * Chi vola le azioni {@link NavTask.Mode#ELYTRA} del Nether ({@code navElytraEngine}, WP-83). Il campo ha il nome che
 * aveva fino al WP-34 (tolto nel WP-35): una config di allora con {@code "BARITONE"} lo riprende. Un valore sconosciuto
 * nel JSON torna al default ({@link #TEOE}).
 */
public enum ElytraEngine {
	/** Il pilota della mod ({@link ElytraDriver}, {@code com.teoe.map.elytra}). */
	TEOE,
	/** Il processo elytra di Baritone, se è installato ({@code com.teoe.map.nav.baritone}); senza, vola la mod. */
	BARITONE;

	/** Il motore che vola davvero: {@link #BARITONE} solo se è scelto e Baritone c'è. */
	public ElytraEngine effective(boolean baritoneAvailable) {
		return this == BARITONE && baritoneAvailable ? BARITONE : TEOE;
	}
}
