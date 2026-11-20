package com.teoe.map.config;

import com.mojang.blaze3d.platform.InputConstants;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.Keys;

import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

import org.lwjgl.glfw.GLFW;

/**
 * Keybind della mappa (SPEC §7.4, §11), registrati con {@link Keys} (Fabric API) nella categoria "tEoE Map". Sono
 * {@link KeyMapping} normali: si rimappano da Opzioni → Controlli e Minecraft li salva in {@code options.txt} con il loro
 * nome ({@code key.teoe_map.*}, lo stesso del WP05). {@code ESC} non è un keybind: lo intercetta il mixin su
 * {@code KeyboardHandler}.
 */
public final class Keybinds {
	public static final KeyMapping.Category CATEGORY =
			KeyMapping.Category.register(Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "main"));

	/** Apre e chiude la mappa (default {@code M}). */
	public static final KeyMapping TOGGLE_MAP = key("toggle", GLFW.GLFW_KEY_M);
	/** Cicla tra le viste (default {@code V}). */
	public static final KeyMapping CYCLE_VIEW = key("view", GLFW.GLFW_KEY_V);
	/**
	 * Navigazione (SPEC §15): mette in pausa o riprende la coda (default {@code C}, WP-60). È anche il tasto vanilla
	 * <i>Salva hotbar</i>: scattano entrambi, e quello vanilla agisce solo in creativa con un numero.
	 */
	public static final KeyMapping NAV_PAUSE = key("nav_pause", GLFW.GLFW_KEY_C);

	private Keybinds() {
	}

	/** Registra i keybind; chiamato una volta da {@code onInitializeClient}, prima che si leggano le opzioni. */
	public static void register() {
		Keys.register(TOGGLE_MAP);
		Keys.register(CYCLE_VIEW);
		Keys.register(NAV_PAUSE);
	}

	private static KeyMapping key(String name, int glfwKey) {
		return new KeyMapping("key." + TeoeMapClient.MOD_ID + "." + name, InputConstants.Type.KEYSYM, glfwKey, CATEGORY);
	}
}
