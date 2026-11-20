package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** {@link ElytraInventory#chooseSlot} (WP-33): lo slot da selezionare per usare un fuoco, come Baritone. */
class ElytraInventoryTest {
	private static boolean[] slots(int... on) {
		boolean[] b = new boolean[ElytraInventory.HOTBAR];
		for (int i : on) {
			b[i] = true;
		}
		return b;
	}

	@Test
	void theFirstHotbarSlotWithTheItemWins() {
		assertEquals(3, ElytraInventory.chooseSlot(slots(3, 7), true, slots(0)));
	}

	@Test
	void withTheItemInTheOffHandAFreeSlotIsSelected() {
		// la mano principale ha la precedenza: deve tenere qualcosa che col click destro non fa nulla
		assertEquals(5, ElytraInventory.chooseSlot(slots(), true, slots(5, 6)));
	}

	@Test
	void withTheItemInTheOffHandButNoFreeSlotNothingIsSelected() {
		assertEquals(-1, ElytraInventory.chooseSlot(slots(), true, slots()));
	}

	@Test
	void withoutTheItemNothingIsSelected() {
		// i fuochi nell'inventario principale non si spostano (allowInventory spento, default di Baritone)
		assertEquals(-1, ElytraInventory.chooseSlot(slots(), false, slots(0, 1, 2)));
	}
}
