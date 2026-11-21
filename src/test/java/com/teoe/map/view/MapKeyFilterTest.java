package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.entity.player.Input;

import org.junit.jupiter.api.Test;

/**
 * Accovacciarsi e scattare con la mappa aperta (WP-78): {@code shift} e {@code sprint} falsi, gli altri campi uguali;
 * mappa chiusa invariato; accovacciarsi forzato dal pilota vince; le pressioni degli interruttori ignorate.
 */
class MapKeyFilterTest {
	private static final Input ALL = new Input(true, true, true, true, true, true, true);

	@Test
	void mapOpenDropsShiftAndSprint() {
		Input out = MapKeyFilter.apply(ALL, true);
		assertEquals(new Input(true, true, true, true, true, false, false), out);
		Input some = new Input(true, false, false, true, false, true, true);
		assertEquals(new Input(true, false, false, true, false, false, false), MapKeyFilter.apply(some, true));
	}

	@Test
	void mapOpenKeepsMovementAndJump() {
		Input walk = new Input(true, false, true, false, true, false, false);
		assertSame(walk, MapKeyFilter.apply(walk, true));
	}

	@Test
	void mapClosedIsUnchanged() {
		assertSame(ALL, MapKeyFilter.apply(ALL, false));
		assertSame(ALL, MapKeyFilter.apply(ALL, false, true));
	}

	@Test
	void forcedSneakWins() {
		Input forced = new Input(false, false, false, false, false, true, false); // ElytraInput.apply con SNEAK
		assertSame(forced, MapKeyFilter.apply(forced, true, true));
		assertEquals(new Input(true, true, true, true, true, true, false), MapKeyFilter.apply(ALL, true, true));
		// Il filtro prima dei tasti forzati: shift falso, poi ElytraInput.apply lo rimette (stesso risultato).
		Input none = new Input(false, false, false, false, false, false, false);
		assertSame(none, MapKeyFilter.apply(none, true, true));
	}

	@Test
	void togglePressesAreIgnoredOnlyWithTheMapOpen() {
		assertTrue(MapKeyFilter.ignoresTogglePress(true, true, true));
		assertFalse(MapKeyFilter.ignoresTogglePress(false, true, true));
		assertFalse(MapKeyFilter.ignoresTogglePress(true, false, true));
		assertFalse(MapKeyFilter.ignoresTogglePress(true, true, false));
	}
}
