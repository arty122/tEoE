package com.teoe.map.view;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.draw.DrawingKind;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.MapControlsLayout.Rect;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * La colonna dei bottoni della modalità disegno (WP-95), <b>in basso a sinistra</b> della mappa aperta qualunque sia
 * {@code minimapPosition} (decisione dell'operatore): dall'alto <i>Segmento</i>, <i>Retta</i>, <i>Rettangolo</i>,
 * <i>Cerchio</i> ({@link DrawingKind}, nell'ordine dell'enum), {@value #GAP} px tra l'uno e l'altro, e in fondo,
 * staccato di {@value #EXIT_GAP} px, <i>Esci dalla modalità disegno</i> (la matita d'accento). Bottoni di
 * {@value MapControlsLayout#BUTTON} px, {@value MapControlsLayout#MARGIN} px dal bordo sinistro; la colonna finisce
 * {@value MapControlsLayout#MARGIN} px sopra le barre della mappa ({@code bottomReserved}, riservate anche quando la
 * riga di stato delle code non c'è, come il blocco dei controlli in basso) e non sale oltre il margine superiore.
 * <p>
 * Layout in Java puro ({@link #layout}); icone 10 × 10 in pixel art ({@link MapCameraLock#drawIcon}). Come gli altri
 * bottoni non è un {@code MapLayer}. Coordinate in pixel della GUI.
 *
 * @param tools i bottoni degli strumenti, nell'ordine di {@link DrawingKind#values()}
 * @param exit  il bottone per uscire dalla modalità
 */
record MapDrawToolbar(List<Rect> tools, Rect exit) {
	/** Distanza tra due strumenti. */
	static final int GAP = 2;
	/** Distanza tra l'ultimo strumento e il bottone per uscire. */
	static final int EXIT_GAP = 6;
	/** Altezza della colonna. */
	static final int HEIGHT = DrawingKind.values().length * (MapControlsLayout.BUTTON + GAP) - GAP + EXIT_GAP
			+ MapControlsLayout.BUTTON;
	static final String EXIT_KEY = "teoe_map.draw.exit";
	/** Il tooltip del bottone <i>Disegna</i> della riga dei controlli. */
	static final String ENTER_KEY = "teoe_map.draw.enter";

	static final String[] PENCIL = {
			"........#.",
			".......###",
			"......###.",
			".....###..",
			"....###...",
			"...###....",
			"..###.....",
			".###......",
			".##.......",
			"#........."};
	static final String[] SEGMENT = {
			"..........",
			"......###.",
			"......###.",
			".....####.",
			"....##....",
			"...##.....",
			".####.....",
			".###......",
			".###......",
			".........."};
	static final String[] LINE = {
			".........#",
			"........##",
			".......##.",
			"......##..",
			".....##...",
			"...##.....",
			"..##......",
			".##.......",
			"##........",
			"#........."};
	static final String[] RECT = {
			"..........",
			"##########",
			"##########",
			"##########",
			"##########",
			"##########",
			"##########",
			"##########",
			"##########",
			".........."};
	static final String[] CIRCLE = {
			"...####...",
			".########.",
			".########.",
			"##########",
			"##########",
			"##########",
			"##########",
			".########.",
			".########.",
			"...####..."};

	MapDrawToolbar {
		tools = List.copyOf(tools);
		Objects.requireNonNull(exit);
	}

	/**
	 * La colonna per uno schermo alto {@code screenH}, con {@code bottomReserved} pixel occupati in basso dalle barre.
	 */
	static MapDrawToolbar layout(int screenH, int bottomReserved) {
		int b = MapControlsLayout.BUTTON;
		int top = Math.max(MapControlsLayout.MARGIN, screenH - bottomReserved - MapControlsLayout.MARGIN - HEIGHT);
		int x = MapControlsLayout.MARGIN;
		List<Rect> tools = new ArrayList<>();
		int y = top;
		for (int i = 0; i < DrawingKind.values().length; i++) {
			tools.add(new Rect(x, y, b, b));
			y += b + GAP;
		}
		return new MapDrawToolbar(tools, new Rect(x, y - GAP + EXIT_GAP, b, b));
	}

	/** Lo strumento sotto il punto {@code (x, y)}; {@code null} se nessuno. */
	@Nullable DrawingKind toolAt(double x, double y) {
		for (int i = 0; i < tools.size(); i++) {
			if (tools.get(i).contains(x, y)) {
				return DrawingKind.values()[i];
			}
		}
		return null;
	}

	/** {@code true} se il punto è su un bottone della colonna. */
	boolean contains(double x, double y) {
		return toolAt(x, y) != null || exit.contains(x, y);
	}

	/** L'icona dello strumento {@code kind}. */
	static String[] icon(DrawingKind kind) {
		return switch (kind) {
			case SEGMENT -> SEGMENT;
			case LINE -> LINE;
			case RECT -> RECT;
			case CIRCLE -> CIRCLE;
		};
	}

	/**
	 * Disegna la colonna, senza tooltip ({@link #renderTooltip}): lo strumento scelto ha lo sfondo d'accento.
	 *
	 * @param selected lo strumento scelto, o {@code null}
	 */
	void render(GuiCanvas g, @Nullable DrawingKind selected, double mx, double my) {
		DrawingKind[] kinds = DrawingKind.values();
		for (int i = 0; i < kinds.length; i++) {
			Rect r = tools.get(i);
			boolean hovered = r.contains(mx, my);
			if (kinds[i] == selected) {
				MapTheme.panel(g, r.x(), r.y(), r.right(), r.bottom(), MapTheme.alpha(MapTheme.ACCENT, 0x70),
						MapTheme.ACCENT);
				MapCameraLock.drawIcon(g, r, icon(kinds[i]), MapTheme.TEXT);
			} else {
				MapCameraLock.drawBackground(g, r, hovered);
				MapCameraLock.drawIcon(g, r, icon(kinds[i]), hovered ? MapTheme.ACCENT : MapTheme.TEXT);
			}
		}
		MapCameraLock.drawBackground(g, exit, exit.contains(mx, my));
		MapCameraLock.drawIcon(g, exit, PENCIL, MapTheme.ACCENT);
	}

	/**
	 * La chiave del tooltip del bottone sotto il punto ({@link DrawingKind#translationKey()} o {@value #EXIT_KEY});
	 * {@code null} se nessuno.
	 */
	@Nullable String tooltipKeyAt(double x, double y) {
		DrawingKind k = toolAt(x, y);
		if (k != null) {
			return k.translationKey();
		}
		return exit.contains(x, y) ? EXIT_KEY : null;
	}

	/** Il tooltip del bottone sotto il cursore, se c'è. */
	void renderTooltip(GuiCanvas g, Font font, double mx, double my, int w, int h) {
		String key = tooltipKeyAt(mx, my);
		if (key != null) {
			MapCameraLock.drawTooltip(g, font, Component.translatable(key).getString(), mx, my, w, h);
		}
	}

	/** Il bottone <i>Disegna</i> della riga dei controlli: la matita, d'accento col cursore sopra. */
	static void renderEnterButton(GuiCanvas g, Rect rect, boolean hovered) {
		MapCameraLock.drawBackground(g, rect, hovered);
		MapCameraLock.drawIcon(g, rect, PENCIL, hovered ? MapTheme.ACCENT : MapTheme.TEXT);
	}

	/** Il tooltip del bottone <i>Disegna</i>. */
	static void renderEnterTooltip(GuiCanvas g, Font font, double mx, double my, int w, int h) {
		MapCameraLock.drawTooltip(g, font, Component.translatable(ENTER_KEY).getString(), mx, my, w, h);
	}
}
