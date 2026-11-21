package com.teoe.map.compat;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

import java.util.function.IntPredicate;

/** Widget delle schermate della mod che cambiano tra le versioni (WP-55). */
public final class Widgets {
	private Widgets() {
	}

	/** Un campo di testo che accetta solo cifre ({@link #filteredBox} con {@link Character#isDigit}). */
	public static EditBox digitBox(Font font, int x, int y, int width, int height, Component message) {
		return filteredBox(font, x, y, width, height, message, Character::isDigit);
	}

	/**
	 * Un campo di testo che accetta solo i caratteri di {@code allowed} (WP-76: cifre, segno, separatore decimale,
	 * {@code #} ed esadecimali dei campi della config). Fino alla 1.21.11 con {@code setFilter}; dalla 26.1 il filtro
	 * non c'è più e si scartano in {@code insertText} (digitazione e incolla) i testi con altri caratteri.
	 */
	public static EditBox filteredBox(Font font, int x, int y, int width, int height, Component message,
			IntPredicate allowed) {
		//? if >=26.1 {
		/*return new EditBox(font, x, y, width, height, message) {
			@Override
			public void insertText(String text) {
				if (text.chars().allMatch(allowed)) {
					super.insertText(text);
				}
			}
		};
		*///?} else {
		EditBox box = new EditBox(font, x, y, width, height, message);
		box.setFilter(s -> s.chars().allMatch(allowed));
		return box;
		//?}
	}
}
