package com.teoe.map.view;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.MapControlsLayout.Rect;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

/**
 * Il bottone delle statistiche del mondo sulla mappa aperta (WP-157), l'ultimo della riga: stessi sfondi e stesse regole
 * di {@link MapConfigButton}, con un'icona a barre. Il click è in {@link MapInputController} e apre
 * {@code stats.StatsScreen}. Coordinate in pixel della GUI. Solo render thread.
 */
final class MapStatsButton {
	/** La chiave del tooltip. */
	static final String TOOLTIP_KEY = "teoe_map.stats.button";
	static final String[] BARS = {
			".......##.",
			".......##.",
			".......##.",
			"....##.##.",
			"....##.##.",
			"....##.##.",
			".##.##.##.",
			".##.##.##.",
			".##.##.##.",
			"##########"};

	private MapStatsButton() {
	}

	/** Disegna il bottone in {@code rect}, senza il tooltip; {@code hovered} = cursore sopra. */
	static void render(GuiCanvas g, Rect rect, boolean hovered) {
		MapCameraLock.drawBackground(g, rect, hovered);
		MapCameraLock.drawIcon(g, rect, BARS, hovered ? MapTheme.accent() : MapTheme.TEXT);
	}

	/** Il tooltip del bottone, vicino al cursore. */
	static void renderTooltip(GuiCanvas g, Font font, double mx, double my, int w, int h) {
		MapCameraLock.drawTooltip(g, font, Component.translatable(TOOLTIP_KEY).getString(), mx, my, w, h);
	}
}
