/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.teoe.map.elytra;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.NonNullList;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;

import java.util.function.Predicate;

/**
 * La parte di {@code InventoryBehavior.throwaway} di Baritone che serve ai fuochi (WP-33), con {@code allowInventory}
 * spento (default di Baritone): l'oggetto si usa solo dalla hotbar o dalla mano secondaria, senza spostarlo
 * dall'inventario principale. La scelta dello slot è pura ({@link #chooseSlot}).
 */
public final class ElytraInventory {
	/** Slot della hotbar. */
	static final int HOTBAR = 9;

	private ElytraInventory() {
	}

	/**
	 * Seleziona lo slot da cui il click destro userà un oggetto che soddisfa {@code desired}; {@code false} se non
	 * c'è. Main thread.
	 */
	public static boolean throwaway(LocalPlayer player, Predicate<? super ItemStack> desired) {
		NonNullList<ItemStack> inv = player.getInventory().getNonEquipmentItems();
		boolean[] matches = new boolean[HOTBAR];
		boolean[] free = new boolean[HOTBAR];
		for (int i = 0; i < HOTBAR; i++) {
			ItemStack item = inv.get(i);
			matches[i] = desired.test(item);
			// Baritone: vuoto o un piccone, cioè qualcosa che col click destro non fa nulla (PickaxeItem → tag)
			free[i] = item.isEmpty() || item.is(ItemTags.PICKAXES);
		}
		int slot = chooseSlot(matches, desired.test(player.getOffhandItem()), free);
		if (slot < 0) {
			return false;
		}
		player.getInventory().setSelectedSlot(slot);
		return true;
	}

	/** {@code true} se {@link #throwaway} troverebbe l'oggetto, senza cambiare lo slot (WP-34, controlli del decollo). */
	public static boolean hasUsable(LocalPlayer player, Predicate<? super ItemStack> desired) {
		NonNullList<ItemStack> inv = player.getInventory().getNonEquipmentItems();
		boolean[] matches = new boolean[HOTBAR];
		boolean[] free = new boolean[HOTBAR];
		for (int i = 0; i < HOTBAR; i++) {
			ItemStack item = inv.get(i);
			matches[i] = desired.test(item);
			free[i] = item.isEmpty() || item.is(ItemTags.PICKAXES);
		}
		return chooseSlot(matches, desired.test(player.getOffhandItem()), free) >= 0;
	}

	/**
	 * Lo slot della hotbar da selezionare, o -1. Come Baritone: il primo slot della hotbar con l'oggetto; altrimenti,
	 * se l'oggetto è nella mano secondaria, il primo slot vuoto o con un piccone (la mano principale ha la precedenza,
	 * quindi deve tenere qualcosa che col click destro non fa nulla); altrimenti nessuno.
	 *
	 * @param hotbarMatches  per ogni slot della hotbar, se contiene l'oggetto
	 * @param offhandMatches se la mano secondaria contiene l'oggetto
	 * @param hotbarFree     per ogni slot della hotbar, se è vuoto o ha un piccone
	 */
	static int chooseSlot(boolean[] hotbarMatches, boolean offhandMatches, boolean[] hotbarFree) {
		for (int i = 0; i < hotbarMatches.length; i++) {
			if (hotbarMatches[i]) {
				return i;
			}
		}
		if (offhandMatches) {
			for (int i = 0; i < hotbarFree.length; i++) {
				if (hotbarFree[i]) {
					return i;
				}
			}
		}
		return -1;
	}
}
