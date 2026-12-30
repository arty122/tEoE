package com.teoe.map.view;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.MapControlsLayout.Rect;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

/**
 * Il bottone delle viste sulla mappa aperta (WP-68): a destra del lucchetto, stesso lato e stessi sfondi
 * ({@link MapCameraLock#drawBackground}), con la lettera della vista attuale
 * ({@link MapControlsLayout#viewLetter}) e il tooltip della vista successiva. Il click è in {@link MapInputController}
 * e fa lo stesso del tasto vista ({@link MapController#cycleView()}).
 * <p>
 * Come il lucchetto non è un {@code MapLayer}: non compare nella minimappa né negli screenshot. Coordinate in pixel
 * della GUI. Solo render thread.
 */
final class MapViewButton {
	/** Chiave del tooltip, con il nome della vista successiva. */
	static final String TOOLTIP_KEY = "teoe_map.map.next_view";

	private static final int TEXT = MapTheme.TEXT;
	/** Altezza delle maiuscole del font del gioco, per centrare la lettera in verticale. */
	private static final int CAP_HEIGHT = 7;

	private MapViewButton() {
	}

	/**
	 * Disegna il bottone in {@code rect} con la lettera di {@code current}, senza il tooltip ({@link #renderTooltip}).
	 *
	 * @param hovered cursore sopra il bottone: sfondo più chiaro, bordo e lettera d'accento (WP-70)
	 */
	static void render(GuiCanvas g, Font font, Rect rect, MapView current, boolean hovered) {
		MapCameraLock.drawBackground(g, rect, hovered);
		String letter = MapControlsLayout.viewLetter(current.id(), current.spaceDim());
		// font.width conta anche la colonna vuota dopo il glifo
		int x = rect.x() + (rect.w() - font.width(letter) + 1) / 2;
		int y = rect.y() + (rect.h() - CAP_HEIGHT) / 2;
		g.drawString(font, letter, x, y, hovered ? MapTheme.accent() : TEXT, false);
	}

	/** Il tooltip del bottone, vicino al cursore: "Vista successiva: End". */
	static void renderTooltip(GuiCanvas g, Font font, MapView next, double mx, double my, int w, int h) {
		String text = Component.translatable(TOOLTIP_KEY, next.name()).getString();
		MapCameraLock.drawTooltip(g, font, text, mx, my, w, h);
	}
}
