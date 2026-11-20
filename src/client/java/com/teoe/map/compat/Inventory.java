package com.teoe.map.compat;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
//? if >=26.1 {
/*import net.minecraft.world.inventory.ContainerInput;
*///?} else
import net.minecraft.world.inventory.ClickType;

/**
 * Click nell'inventario (WP-55): {@code handleInventoryMouseClick} con {@code ClickType}, dalla 26.1
 * {@code handleContainerInput} con {@code ContainerInput}.
 */
public final class Inventory {
	private Inventory() {
	}

	/** Un click di tipo {@code PICKUP} sullo slot dato della finestra {@code windowId}. */
	public static void pickup(int windowId, int slotId, int button, Player player) {
		//? if >=26.1 {
		/*Minecraft.getInstance().gameMode.handleContainerInput(windowId, slotId, button, ContainerInput.PICKUP, player);
		*///?} else
		Minecraft.getInstance().gameMode.handleInventoryMouseClick(windowId, slotId, button, ClickType.PICKUP, player);
	}
}
