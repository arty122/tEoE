package com.teoe.map.compat;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/** Widget delle schermate della mod che cambiano tra le versioni (WP-55). */
public final class Widgets {
	private Widgets() {
	}

	/**
	 * Un campo di testo che accetta solo cifre. Fino alla 1.21.11 con {@code setFilter}; dalla 26.1 il filtro non c'è
	 * più e si scartano in {@code insertText} (digitazione e incolla) i testi con caratteri che non sono cifre.
	 */
	public static EditBox digitBox(Font font, int x, int y, int width, int height, Component message) {
		//? if >=26.1 {
		/*return new EditBox(font, x, y, width, height, message) {
			@Override
			public void insertText(String text) {
				if (text.chars().allMatch(Character::isDigit)) {
					super.insertText(text);
				}
			}
		};
		*///?} else {
		EditBox box = new EditBox(font, x, y, width, height, message);
		box.setFilter(s -> s.chars().allMatch(Character::isDigit));
		return box;
		//?}
	}
}
