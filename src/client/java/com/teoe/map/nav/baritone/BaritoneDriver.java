package com.teoe.map.nav.baritone;

import com.teoe.map.action.MapMessages;
import com.teoe.map.config.TeoeMapConfig;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.pathing.goals.GoalXZ;

import net.minecraft.network.chat.Component;

/**
 * Il motore {@link com.teoe.map.nav.ElytraEngine#BARITONE} (WP-83, ripreso dal WP-34): il processo elytra di Baritone
 * vola verso il goal, con la logica dei tentativi di {@link BaritoneDriverLogic}. È l'<b>unica</b> classe della mod che
 * importa Baritone, e solo {@code baritone.api.*}: si istanzia solo da {@link BaritoneSupport#createDriver()}, quindi
 * senza Baritone non si carica mai.
 * <p>
 * L'API usata è la stessa in {@code meteordevelopment:baritone} 1.21.11, 26.1 e 26.2 (verificata con {@code javap}):
 * {@code BaritoneAPI.getProvider().getPrimaryBaritone()}, {@code getElytraProcess()} con {@code pathTo(Goal)},
 * {@code isActive()} e {@code isLoaded()}, {@code getPathingBehavior().cancelEverything()},
 * {@code new GoalXZ(int, int)} e i campi {@code Settings.elytra*} di {@link BaritoneSettings}.
 * <p>
 * Solo main thread.
 */
final class BaritoneDriver extends BaritoneDriverLogic {
	BaritoneDriver() {
		baritone(); // Baritone non pronto: l'errore arriva qui, a BaritoneSupport.createDriver
	}

	private static IBaritone baritone() {
		return BaritoneAPI.getProvider().getPrimaryBaritone();
	}

	@Override
	void applySettings() {
		BaritoneSettings b = BaritoneSettings.of(TeoeMapConfig.get());
		Settings s = BaritoneAPI.getSettings();
		s.elytraTermsAccepted.value = b.termsAccepted();
		s.elytraAutoJump.value = b.autoJump();
		s.elytraPredictTerrain.value = b.predictTerrain();
		s.elytraNetherSeed.value = b.netherSeed();
		s.elytraAutoSwap.value = b.autoSwap();
		s.elytraMinimumDurability.value = b.minimumDurability();
		s.elytraMinFireworksBeforeLanding.value = b.minFireworksBeforeLanding();
		s.elytraAllowEmergencyLand.value = b.allowEmergencyLand();
		s.elytraConserveFireworks.value = b.conserveFireworks();
	}

	@Override
	boolean isLoaded() {
		return baritone().getElytraProcess().isLoaded();
	}

	@Override
	boolean isActive() {
		return baritone().getElytraProcess().isActive();
	}

	@Override
	void pathTo(int x, int z) {
		baritone().getElytraProcess().pathTo(new GoalXZ(x, z));
	}

	@Override
	void cancelEverything() {
		baritone().getPathingBehavior().cancelEverything();
	}

	@Override
	void notLoaded() {
		MapMessages.error(Component.translatable("teoe_map.nav.baritone.not_loaded"));
	}
}
