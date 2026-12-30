package com.teoe.map.view;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.MapControlsLayout.Rect;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

/**
 * Il bottone delle opzioni sulla mappa aperta (WP-76): l'ultimo della riga del blocco dei controlli, a destra del
 * bottone della navigazione, stesso lato e stessi sfondi ({@link MapCameraLock#drawBackground}). L'icona è un
 * ingranaggio col colore del testo, d'accento col cursore sopra. Il click è in {@link MapInputController}: chiude la
 * mappa e apre la schermata di config ({@code config.ConfigScreen}), che alla chiusura la riapre com'era.
 * <p>
 * Come il lucchetto non è un {@code MapLayer}: non compare nella minimappa né negli screenshot. Coordinate in pixel
 * della GUI. Solo render thread.
 */
final class MapConfigButton {
	/** La chiave del tooltip. */
	static final String TOOLTIP_KEY = "teoe_map.map.config";
	static final String[] GEAR = {
			"....##....",
			".##.##.##.",
			".########.",
			"..##..##..",
			"###....###",
			"###....###",
			"..##..##..",
			".########.",
			".##.##.##.",
			"....##...."};

	private MapConfigButton() {
	}

	/**
	 * Disegna il bottone in {@code rect}, senza il tooltip ({@link #renderTooltip}).
	 *
	 * @param hovered cursore sopra il bottone: sfondo più chiaro, bordo e icona d'accento
	 */
	static void render(GuiCanvas g, Rect rect, boolean hovered) {
		MapCameraLock.drawBackground(g, rect, hovered);
		MapCameraLock.drawIcon(g, rect, GEAR, hovered ? MapTheme.accent() : MapTheme.TEXT);
	}

	/** Il tooltip del bottone, vicino al cursore. */
	static void renderTooltip(GuiCanvas g, Font font, double mx, double my, int w, int h) {
		MapCameraLock.drawTooltip(g, font, Component.translatable(TOOLTIP_KEY).getString(), mx, my, w, h);
	}
}
