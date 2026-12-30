package com.teoe.map.view;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.MapControlsLayout.Rect;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

/**
 * Il bottone di pausa e ripresa della navigazione sulla mappa aperta (WP-72): a destra del bottone delle viste, stesso
 * lato e stessi sfondi ({@link MapCameraLock#drawBackground}). L'icona mostra cosa fa un click: con la navigazione
 * attiva le barre della pausa, del colore d'accento (stato acceso, come il lucchetto chiuso); in pausa il triangolo
 * del play. Il click è in {@link MapInputController} e fa lo stesso del tasto <i>pausa/riprendi</i>
 * ({@code Navigation.togglePause}).
 * <p>
 * Come il lucchetto non è un {@code MapLayer}: non compare nella minimappa né negli screenshot. Coordinate in pixel
 * della GUI. Solo render thread.
 */
final class MapNavButton {
	static final String[] PAUSE = {
			".###..###.",
			".###..###.",
			".###..###.",
			".###..###.",
			".###..###.",
			".###..###.",
			".###..###.",
			".###..###.",
			".###..###.",
			".###..###."};
	static final String[] PLAY = {
			"...#......",
			"...##.....",
			"...###....",
			"...####...",
			"...#####..",
			"...#####..",
			"...####...",
			"...###....",
			"...##.....",
			"...#......"};

	private MapNavButton() {
	}

	/** La chiave del testo dell'azione che farebbe un click: mettere in pausa o riprendere. */
	static String tooltipKey(boolean running) {
		return running ? "teoe_map.map.nav_pause" : "teoe_map.map.nav_resume";
	}

	/**
	 * Disegna il bottone in {@code rect}, senza il tooltip ({@link #renderTooltip}).
	 *
	 * @param running navigazione attiva
	 * @param hovered cursore sopra il bottone: sfondo più chiaro e bordo d'accento
	 */
	static void render(GuiCanvas g, Rect rect, boolean running, boolean hovered) {
		MapCameraLock.drawBackground(g, rect, hovered);
		MapCameraLock.drawIcon(g, rect, running ? PAUSE : PLAY, running ? MapTheme.accent() : MapTheme.TEXT);
	}

	/** Il tooltip del bottone, vicino al cursore: l'azione che farebbe un click. */
	static void renderTooltip(GuiCanvas g, Font font, boolean running, double mx, double my, int w, int h) {
		MapCameraLock.drawTooltip(g, font, Component.translatable(tooltipKey(running)).getString(), mx, my, w, h);
	}
}
