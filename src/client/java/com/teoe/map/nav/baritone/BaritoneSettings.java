package com.teoe.map.nav.baritone;

import com.teoe.map.config.TeoeMapConfig;

/**
 * Le impostazioni elytra di Baritone che la mod imposta a ogni partenza di un goal (WP-83), prese dalla config: solo
 * quelle che esistono con lo stesso significato in Baritone (verificate sull'API di {@code meteordevelopment:baritone}
 * 1.21.11, 26.1 e 26.2, dove nome e tipo sono uguali). Le altre impostazioni di Baritone restano le sue ({@code #set}).
 * Nessun import di Baritone: {@link BaritoneDriver} le copia in {@code baritone.api.Settings}.
 *
 * @param termsAccepted              {@code elytraTermsAccepted}: sempre vero (senza, Baritone rifiuta di volare)
 * @param autoJump                   {@code elytraAutoJump} ← {@code elytraAutoTakeoff}
 * @param predictTerrain             {@code elytraPredictTerrain} ← {@code elytraPredictTerrain}
 * @param netherSeed                 {@code elytraNetherSeed} ← {@code elytraNetherSeed}
 * @param autoSwap                   {@code elytraAutoSwap} ← {@code elytraAutoSwap}
 * @param minimumDurability          {@code elytraMinimumDurability} ← {@code elytraMinimumDurability}
 * @param minFireworksBeforeLanding  {@code elytraMinFireworksBeforeLanding} ← {@code elytraMinFireworksBeforeLanding}
 * @param allowEmergencyLand         {@code elytraAllowEmergencyLand} ← {@code elytraAllowEmergencyLand}
 * @param conserveFireworks          {@code elytraConserveFireworks} ← {@code elytraConserveFireworks}
 */
record BaritoneSettings(boolean termsAccepted, boolean autoJump, boolean predictTerrain, long netherSeed,
		boolean autoSwap, int minimumDurability, int minFireworksBeforeLanding, boolean allowEmergencyLand,
		boolean conserveFireworks) {

	/** Le impostazioni per la config {@code c}. */
	static BaritoneSettings of(TeoeMapConfig c) {
		return new BaritoneSettings(true, c.elytraAutoTakeoff, c.elytraPredictTerrain, c.elytraNetherSeed,
				c.elytraAutoSwap, c.elytraMinimumDurability, c.elytraMinFireworksBeforeLanding,
				c.elytraAllowEmergencyLand, c.elytraConserveFireworks);
	}
}
