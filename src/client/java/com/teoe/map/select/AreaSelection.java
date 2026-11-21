package com.teoe.map.select;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

/**
 * La selezione di un'area sulla mappa (SPEC §7.4): {@code Shift} + trascinamento sinistro. Il trascinamento lo segue
 * {@code MapInputController}; qui c'è la selezione <b>tenuta</b> dopo il rilascio e il disegno del rettangolo
 * (riempimento leggero, bordo, dimensioni in chunk e in blocchi), allineato ai chunk.
 * <p>
 * Dopo il rilascio la selezione resta visibile finché è aperto il menu dell'area: si nasconde quando il menu si chiude
 * (scelta di una voce, click fuori, {@code ESC}, rotellina, chiusura della mappa o cambio vista) e quando si apre il
 * menu di un punto. Solo render thread.
 * <p>
 * WP-70: riempimento e bordo del colore d'accento del tema ({@link MapTheme}), quadratini agli angoli, etichetta su un
 * pannello del tema.
 * <p>
 * WP-78: la selezione può essere più grande dello schermo. Il rettangolo si ritaglia al viewport (i lati e gli angoli
 * fuori dallo schermo non si vedono), l'etichetta resta dentro lo schermo ({@link #labelY}) e un rettangolo tutto fuori
 * (la selezione tenuta mentre la camera segue il giocatore) non si disegna.
 */
public final class AreaSelection {
	private static final int FILL = MapTheme.alpha(MapTheme.ACCENT, 0x28);
	private static final int BORDER = MapTheme.alpha(MapTheme.ACCENT, 0xE0);
	private static final int CORNER = MapTheme.ACCENT;
	private static final int LABEL_TEXT = MapTheme.TEXT;

	private static @Nullable ChunkRect held;
	private static @Nullable String heldViewId;

	private AreaSelection() {
	}

	/** Tiene visibile {@code rect} della vista {@code view} mentre si apre il menu dell'area. */
	public static void hold(MapView view, ChunkRect rect) {
		held = rect;
		heldViewId = view.id();
	}

	/** Nasconde la selezione tenuta. */
	public static void clear() {
		held = null;
		heldViewId = null;
	}

	/**
	 * La selezione tenuta da disegnare nella vista {@code view}: c'è solo se il menu dell'area è ancora aperto; quando
	 * non lo è più la selezione si scarta.
	 */
	public static @Nullable ChunkRect visible(MapView view, boolean menuOpen) {
		if (held == null) {
			return null;
		}
		if (!menuOpen || !view.id().equals(heldViewId)) {
			clear();
			return null;
		}
		return held;
	}

	/** Disegna il rettangolo di chunk {@code rect} con le sue dimensioni, in uno schermo di {@code w × h} pixel della GUI. */
	public static void render(GuiCanvas g, Font font, Camera cam, ChunkRect rect, int w, int h) {
		int x0 = clamp(Math.floor(cam.chunkToScreenX(rect.minX())), w);
		int y0 = clamp(Math.floor(cam.chunkToScreenZ(rect.minZ())), h);
		int x1 = clamp(Math.ceil(cam.chunkToScreenX(rect.maxX() + 1.0)), w);
		int y1 = clamp(Math.ceil(cam.chunkToScreenZ(rect.maxZ() + 1.0)), h);
		if (x1 <= 0 || y1 <= 0 || x0 >= w || y0 >= h) {
			return; // tutta fuori dallo schermo: niente rettangolo né etichetta
		}
		x1 = Math.max(x1, x0 + 1);
		y1 = Math.max(y1, y0 + 1);
		g.fill(x0, y0, x1, y1, FILL);
		g.renderOutline(x0, y0, x1 - x0, y1 - y0, BORDER);
		corner(g, x0, y0);
		corner(g, x1 - 1, y0);
		corner(g, x0, y1 - 1);
		corner(g, x1 - 1, y1 - 1);

		Component label = sizeLabel(rect);
		int tw = font.width(label);
		int lx = Math.clamp((x0 + x1) / 2 - tw / 2, 2, Math.max(2, w - tw - 2));
		int ly = labelY(y0, y1, font.lineHeight, h);
		MapTheme.panel(g, lx - 3, ly - 3, lx + tw + 2, ly + font.lineHeight + 1);
		g.drawString(font, label, lx, ly, LABEL_TEXT, false);
	}

	/**
	 * La riga dell'etichetta delle dimensioni per un rettangolo da {@code y0} a {@code y1} (già limitati a poco fuori
	 * dallo schermo) in uno schermo alto {@code h}: sopra il rettangolo se c'è spazio, altrimenti sotto, altrimenti
	 * (rettangolo alto quanto lo schermo, WP-78) dentro, in alto. Sempre dentro lo schermo.
	 */
	static int labelY(int y0, int y1, int lineHeight, int h) {
		int above = y0 - lineHeight - 3;
		if (above >= 2) {
			return above;
		}
		int below = y1 + 3;
		if (below + lineHeight + 2 <= h) {
			return below;
		}
		return Math.clamp(Math.max(y0, 0) + 4L, 2, Math.max(2, h - lineHeight - 2));
	}

	/** Un quadratino di 3 × 3 px centrato sul pixel d'angolo {@code (x, y)} del bordo. */
	private static void corner(GuiCanvas g, int x, int y) {
		g.fill(x - 1, y - 1, x + 2, y + 2, CORNER);
	}

	/** "W × H chunk (W·16 × H·16 blocchi)". */
	public static Component sizeLabel(ChunkRect rect) {
		return Component.translatable("teoe_map.select.size", rect.width(), rect.height(), rect.width() * 16L,
				rect.height() * 16L);
	}

	/** Coordinate dello schermo limitate a poco fuori dai bordi (i rettangoli enormi non devono traboccare negli int). */
	private static int clamp(double v, int size) {
		return (int) Math.max(-2, Math.min(size + 2, v));
	}
}
