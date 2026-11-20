package com.teoe.map.config;

import com.terraformersmc.modmenu.api.ModMenuApi;

/** Entrypoint {@code modmenu}: Mod Menu → tEoE Map apre la schermata di Cloth Config ({@link ConfigScreenFactory}). */
public final class ModMenuIntegration implements ModMenuApi {
	@Override
	public com.terraformersmc.modmenu.api.ConfigScreenFactory<?> getModConfigScreenFactory() {
		return ConfigScreenFactory::create;
	}
}
