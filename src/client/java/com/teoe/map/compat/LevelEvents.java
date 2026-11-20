package com.teoe.map.compat;

//? if >=26.1 {
/*import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
*///?} else
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientWorldEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

/**
 * Cambio del level del client (WP-55): {@code ClientWorldEvents.AFTER_CLIENT_WORLD_CHANGE} di Fabric API, dalla 26.1
 * {@code ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE}.
 */
public final class LevelEvents {
	private LevelEvents() {
	}

	/** Chiamato sul main thread dopo che il client è passato a un nuovo level (cambio di dimensione o di mondo). */
	@FunctionalInterface
	public interface AfterLevelChange {
		void afterLevelChange(Minecraft client, ClientLevel level);
	}

	public static void registerAfterLevelChange(AfterLevelChange listener) {
		//? if >=26.1 {
		/*ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register(listener::afterLevelChange);
		*///?} else
		ClientWorldEvents.AFTER_CLIENT_WORLD_CHANGE.register(listener::afterLevelChange);
	}
}
