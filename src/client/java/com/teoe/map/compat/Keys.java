package com.teoe.map.compat;

//? if >=26.1 {
/*import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
*///?} else
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;

/** Registrazione dei tasti con Fabric API (WP-55): {@code KeyBindingHelper}, dalla 26.1 {@code KeyMappingHelper}. */
public final class Keys {
	private Keys() {
	}

	public static KeyMapping register(KeyMapping key) {
		//? if >=26.1 {
		/*return KeyMappingHelper.registerKeyMapping(key);
		*///?} else
		return KeyBindingHelper.registerKeyBinding(key);
	}
}
