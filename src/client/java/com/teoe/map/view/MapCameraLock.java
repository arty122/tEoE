package com.teoe.map.view;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.MapControlsLayout.Rect;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

/**
 * Il lucchetto della camera sulla mappa aperta (WP-62): disegno del bottone e del tooltip. La posizione viene dal blocco
 * dei controlli ({@link MapControlsLayout}, WP-68: sopra la legenda, nella posizione della minimappa; prima in
 * alto a sinistra), lo stato da {@link MapController#isCameraLocked()}, il click da {@link MapInputController}. Sfondo e
 * tooltip valgono anche per il bottone delle viste ({@link MapViewButton}), con l'icona anche per quello della
 * navigazione ({@link MapNavButton}, WP-72).
 * <p>
 * Lo disegna {@link MapHud} sopra i layer e non è un {@code MapLayer}: così non compare nella minimappa né negli
 * screenshot. Pixel art con {@link GuiCanvas#fill}, senza texture: è uguale in tutte le versioni di Minecraft.
 * Coordinate in pixel della GUI. Solo render thread.
 * <p>
 * WP-70: pannelli e tooltip del tema ({@link MapTheme}); col cursore sopra bordo d'accento, da bloccata l'icona è del
 * colore d'accento.
 */
final class MapCameraLock {
	/** Lato del bottone. */
	static final int SIZE = MapControlsLayout.BUTTON;
	/** Lato dell'icona, centrata nel bottone. */
	static final int ICON_SIZE = 10;

	private static final int ICON = MapTheme.TEXT;
	private static final int ICON_LOCKED = MapTheme.ACCENT;
	private static final int TOOLTIP_OFFSET = 10;

	static final String[] CLOSED = {
			"...####...",
			"..#....#..",
			"..#....#..",
			"..#....#..",
			".########.",
			".########.",
			".###..###.",
			".###..###.",
			".########.",
			".########."};
	static final String[] OPEN = {
			".....####.",
			"....#....#",
			"....#....#",
			"....#.....",
			"########..",
			"########..",
			"###..###..",
			"###..###..",
			"########..",
			"########.."};

	private MapCameraLock() {
	}

	/** La chiave del testo dell'azione che farebbe un click: bloccare o sbloccare. */
	static String tooltipKey(boolean locked) {
		return locked ? "teoe_map.map.unlock" : "teoe_map.map.lock";
	}

	/**
	 * Disegna il bottone in {@code rect}, senza il tooltip ({@link #renderTooltip}): {@link MapHud} lo disegna dopo
	 * tutti i bottoni, così nessun bottone lo copre.
	 *
	 * @param hovered cursore sopra il bottone: sfondo più chiaro e bordo d'accento
	 */
	static void render(GuiCanvas g, Rect rect, boolean locked, boolean hovered) {
		drawBackground(g, rect, hovered);
		drawIcon(g, rect, locked ? CLOSED : OPEN, locked ? ICON_LOCKED : ICON);
	}

	/** Il tooltip del bottone, vicino al cursore: l'azione che farebbe un click. */
	static void renderTooltip(GuiCanvas g, Font font, boolean locked, double mx, double my, int w, int h) {
		drawTooltip(g, font, Component.translatable(tooltipKey(locked)).getString(), mx, my, w, h);
	}

	/**
	 * Lo sfondo di un bottone della mappa, più chiaro e col bordo d'accento con il cursore sopra (anche per
	 * {@link MapViewButton}).
	 */
	static void drawBackground(GuiCanvas g, Rect rect, boolean hovered) {
		MapTheme.panel(g, rect.x(), rect.y(), rect.right(), rect.bottom(),
				hovered ? MapTheme.PANEL_HOVER : MapTheme.PANEL, hovered ? MapTheme.ACCENT : MapTheme.BORDER);
	}

	/** Un'icona {@value #ICON_SIZE} × {@value #ICON_SIZE} ({@code #} pieno) centrata in {@code rect}. */
	static void drawIcon(GuiCanvas g, Rect rect, String[] rows, int color) {
		int x0 = rect.x() + (rect.w() - ICON_SIZE) / 2;
		int y0 = rect.y() + (rect.h() - ICON_SIZE) / 2;
		for (int row = 0; row < rows.length; row++) {
			String pixels = rows[row];
			int col = 0;
			while (col < pixels.length()) {
				if (pixels.charAt(col) != '#') {
					col++;
					continue;
				}
				int start = col;
				while (col < pixels.length() && pixels.charAt(col) == '#') {
					col++;
				}
				g.fill(x0 + start, y0 + row, x0 + col, y0 + row + 1, color);
			}
		}
	}

	/** Un tooltip di un bottone della mappa (anche per {@link MapViewButton}), dentro lo schermo. */
	static void drawTooltip(GuiCanvas g, Font font, String text, double mx, double my, int w, int h) {
		int bw = font.width(text) + 8;
		int bh = font.lineHeight + 7;
		int x = Math.max(0, Math.min((int) mx + TOOLTIP_OFFSET, w - bw));
		int y = Math.max(0, Math.min((int) my + TOOLTIP_OFFSET, h - bh));
		MapTheme.tooltip(g, x, y, bw, bh);
		g.drawString(font, text, x + 4, y + 4, MapTheme.TEXT, false);
	}
}
