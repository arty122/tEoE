package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.entity.player.Input;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** {@link ElytraInput} (WP-33): tasti forzati sopra l'input della tastiera. */
class ElytraInputTest {
	private static final Input KEYS = new Input(true, false, true, false, false, false, true);

	@AfterEach
	void release() {
		ElytraInput.clearAll();
	}

	@Test
	void withoutForcedKeysTheKeyboardInputIsUnchanged() {
		assertSame(KEYS, ElytraInput.apply(KEYS));
	}

	@Test
	void forcedKeysReplaceThePlayersKeys() {
		ElytraInput.force(ElytraInput.Key.JUMP, true);
		assertTrue(ElytraInput.isForced(ElytraInput.Key.JUMP));
		assertEquals(new Input(false, false, false, false, true, false, false), ElytraInput.apply(KEYS));
		ElytraInput.force(ElytraInput.Key.SNEAK, true);
		assertEquals(new Input(false, false, false, false, true, true, false), ElytraInput.apply(KEYS));
		ElytraInput.force(ElytraInput.Key.JUMP, false);
		assertEquals(new Input(false, false, false, false, false, true, false), ElytraInput.apply(KEYS));
	}

	@Test
	void clearAllReleasesEverything() {
		ElytraInput.force(ElytraInput.Key.JUMP, true);
		ElytraInput.force(ElytraInput.Key.SNEAK, true);
		ElytraInput.clearAll();
		assertFalse(ElytraInput.isForced(ElytraInput.Key.JUMP));
		assertFalse(ElytraInput.isForced(ElytraInput.Key.SNEAK));
		assertSame(KEYS, ElytraInput.apply(KEYS));
	}

	/** WP-34: durante il decollo la tastiera non conta nemmeno con tutti i tasti rilasciati. */
	@Test
	void takeOverIgnoresTheKeyboardUntilClearAll() {
		Input jumpHeld = new Input(false, false, false, false, true, false, false);
		ElytraInput.takeOver(true);
		assertEquals(new Input(false, false, false, false, false, false, false), ElytraInput.apply(jumpHeld));
		ElytraInput.force(ElytraInput.Key.JUMP, true);
		assertEquals(jumpHeld, ElytraInput.apply(KEYS));
		ElytraInput.clearAll();
		assertSame(KEYS, ElytraInput.apply(KEYS));
	}
}
