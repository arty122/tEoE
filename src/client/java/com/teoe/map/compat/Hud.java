package com.teoe.map.compat;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.resources.Identifier;

/**
 * Elementi dell'HUD di Fabric API (WP-55): l'elemento riceve un {@link GuiCanvas} invece dell'oggetto di Minecraft
 * della versione. Le costanti sono quelle di {@code VanillaHudElements} usate dalla mod.
 */
public final class Hud {
	public static final Identifier OVERLAY_MESSAGE = VanillaHudElements.OVERLAY_MESSAGE;
	public static final Identifier CHAT = VanillaHudElements.CHAT;
	//? if >=26.1 {
	/*public static final Identifier STATUS_EFFECTS = VanillaHudElements.MOB_EFFECTS;
	*///?} else
	public static final Identifier STATUS_EFFECTS = VanillaHudElements.STATUS_EFFECTS;

	private Hud() {
	}

	/** Un elemento dell'HUD, disegnato a ogni frame. */
	@FunctionalInterface
	public interface Element {
		void render(GuiCanvas g, DeltaTracker delta);
	}

	public static void attachElementBefore(Identifier beforeThis, Identifier id, Element element) {
		HudElementRegistry.attachElementBefore(beforeThis, id, (g, delta) -> element.render(new GuiCanvas(g), delta));
	}

	public static void attachElementAfter(Identifier afterThis, Identifier id, Element element) {
		HudElementRegistry.attachElementAfter(afterThis, id, (g, delta) -> element.render(new GuiCanvas(g), delta));
	}
}
