package com.teoe.map.config;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/**
 * Entrypoint {@code modmenu}: <i>Mod Menu → tEoE Map → Configura</i> apre la schermata della mod ({@link ConfigScreen},
 * WP-76) con la schermata di Mod Menu come genitore, così alla chiusura si torna lì. Mod Menu è facoltativo (dipendenza
 * di sola compilazione): senza Mod Menu l'entrypoint non si usa e questa classe non si carica.
 */
public final class ModMenuIntegration implements ModMenuApi {
	@Override
	public ConfigScreenFactory<?> getModConfigScreenFactory() {
		return ConfigScreen::create;
	}
}
