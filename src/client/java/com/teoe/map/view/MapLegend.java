package com.teoe.map.view;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.CellState;
import com.teoe.map.nav.TrailFillLayer;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.ChunkLayerStyle;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;

import net.minecraft.client.gui.Font;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

/**
 * Legenda della vista (WP06): riquadro con il nome della vista e, per ogni layer di chunk (dall'alto
 * verso il basso), i colori degli stati come appaiono sulla mappa: pieni con l'alpha del layer, oppure ridotti a un
 * quadratino centrale per le tracce sottili. Con più layer di chunk (overlay) ogni gruppo ha il nome della sua
 * dimensione. {@code SOFT_OLD} compare solo nei layer del Nether, l'unica dimensione in cui esiste (WP-26). In fondo,
 * solo mentre ci sono scansioni delle trail in coda con celle presunte, il gruppo del riempimento dei buchi (WP-27).
 * <p>
 * WP-68: misura ({@link #measure}) e disegno ({@link #render}) sono separati; la posizione la sceglie
 * {@link MapControlsLayout} (quella della minimappa, con il lucchetto e il bottone delle viste sopra). Prima del WP-68
 * stava sempre in alto a destra.
 * <p>
 * WP-70: pannello del tema ({@link MapTheme}), titolo d'accento con una riga separatrice sotto.
 */
final class MapLegend {
	private static final CellState[] STATES = {CellState.NEW, CellState.OLD, CellState.OLD_GEN};
	private static final CellState[] NETHER_STATES = {CellState.NEW, CellState.OLD, CellState.SOFT_OLD, CellState.OLD_GEN};
	private static final int TEXT = MapTheme.TEXT;
	private static final int HEADER = MapTheme.TEXT_DIM;
	private static final int SWATCH_FRAME = 0xFF4A5568;
	private static final int PADDING = 4;
	private static final int ROW = 10;
	/** Spazio in più sotto il titolo, per la riga separatrice (WP-70). */
	private static final int TITLE_GAP = 3;
	private static final int SWATCH = 7;
	private static final Component FILL_HEADER = Component.translatable("teoe_map.legend.trail_fill");
	private static final Component FILL_OLD = Component.translatable("teoe_map.legend.trail_fill.old");
	private static final Component FILL_OLD_GEN = Component.translatable("teoe_map.legend.trail_fill.old_gen");
	private static final Component FILL_NEW = Component.translatable("teoe_map.legend.trail_fill.new");

	private MapLegend() {
	}

	/**
	 * La legenda misurata: contenuto e dimensioni, per il blocco dei controlli ({@link MapControlsLayout}, WP-68) e poi
	 * per {@link #render}.
	 *
	 * @param view    la vista della legenda
	 * @param layers  i layer di chunk attivi, dall'alto verso il basso
	 * @param fill    il layer delle celle presunte delle trail, se ha dati; {@code null} altrimenti
	 * @param headers con più layer di chunk ogni gruppo ha il nome della sua dimensione
	 * @param baseWidth larghezza del riquadro senza il gruppo delle celle presunte (WP-125)
	 * @param width   larghezza del riquadro
	 * @param height  altezza del riquadro
	 */
	record Measure(MapView view, List<ChunkLayer> layers, @Nullable TrailFillLayer fill, boolean headers,
			int baseWidth, int width, int height) {
	}

	/**
	 * La larghezza della legenda più stretta tra le viste del ciclo, senza le celle presunte (WP-125): è la larghezza
	 * disponibile per i bottoni ({@link MapControlsLayout}), la stessa in tutte le viste, così i bottoni restano fermi
	 * passando dall'una all'altra. Si ricalcola solo quando cambiano le viste, la lingua (Minecraft crea una
	 * {@link Language} nuova a ogni ricarica delle risorse) o la larghezza misurata della vista attuale, che cambia
	 * con il font (es. il font Unicode delle opzioni). Solo render thread.
	 */
	static final class NarrowestWidth {
		private List<MapView> views = List.of();
		private int[] widths = {};
		private @Nullable Object language;
		private int narrowest;

		/**
		 * @param cycle   le viste del ciclo
		 * @param current la legenda della vista attuale, già misurata; la vista conta anche se è uscita dal ciclo
		 *                (quella di una dimensione custom appena lasciata)
		 */
		int get(Font font, List<MapView> cycle, Measure current) {
			return get(cycle, current.view(), current.baseWidth(), Language.getInstance(),
					v -> measure(font, v).baseWidth());
		}

		/** La parte senza Minecraft: {@code baseWidth} misura una vista e si chiama solo quando si ricalcola. */
		int get(List<MapView> cycle, MapView current, int currentWidth, Object language,
				ToIntFunction<MapView> baseWidth) {
			List<MapView> all = cycle;
			if (!cycle.contains(current)) {
				all = new ArrayList<>(cycle);
				all.add(current);
			}
			if (this.language != language || !views.equals(all) || widths[views.indexOf(current)] != currentWidth) {
				this.language = language;
				views = List.copyOf(all);
				widths = views.stream().mapToInt(baseWidth).toArray();
				narrowest = Arrays.stream(widths).min().orElseThrow();
			}
			return narrowest;
		}
	}

	/** Misura la legenda di {@code view}: cambia altezza quando compaiono o spariscono le celle presunte. */
	static Measure measure(Font font, MapView view) {
		List<ChunkLayer> layers = new ArrayList<>();
		List<MapLayer> all = view.layers();
		for (int i = all.size() - 1; i >= 0; i--) {
			if (all.get(i) instanceof ChunkLayer c && c.isEnabled()) {
				layers.add(c);
			}
		}
		TrailFillLayer fill = null;
		for (MapLayer l : all) {
			if (l instanceof TrailFillLayer f && f.isEnabled() && f.hasData()) {
				fill = f;
			}
		}
		boolean headers = layers.size() > 1;
		int stateRows = 0;
		for (ChunkLayer l : layers) {
			stateRows += statesOf(l).length;
		}

		int textW = font.width(view.name());
		for (ChunkLayer l : layers) {
			if (headers) {
				textW = Math.max(textW, font.width(ViewManager.dimName(l.dataDim())));
			}
			for (CellState s : statesOf(l)) {
				textW = Math.max(textW, SWATCH + 4 + font.width(stateName(s)));
			}
		}
		int baseWidth = textW + 2 * PADDING;
		if (fill != null) {
			textW = Math.max(textW, font.width(FILL_HEADER));
			textW = Math.max(textW, SWATCH + 4 + Math.max(Math.max(font.width(FILL_OLD),
					font.width(FILL_OLD_GEN)), font.width(FILL_NEW)));
		}
		int rows = 1 + stateRows + (headers ? layers.size() : 0) + (fill != null ? 4 : 0);
		return new Measure(view, List.copyOf(layers), fill, headers, baseWidth, textW + 2 * PADDING,
				rows * ROW + 2 * PADDING - 2 + TITLE_GAP);
	}

	/** Disegna la legenda misurata con l'angolo in alto a sinistra in {@code (x0, y0)}. */
	static void render(GuiCanvas g, Font font, Measure m, ColorPalette palette, int x0, int y0) {
		MapTheme.panel(g, x0, y0, x0 + m.width(), y0 + m.height());

		int x = x0 + PADDING;
		int y = y0 + PADDING;
		g.drawString(font, m.view().name(), x, y, MapTheme.accent(), false);
		g.fill(x0 + 3, y + ROW, x0 + m.width() - 3, y + ROW + 1, MapTheme.border());
		y += ROW + TITLE_GAP;
		for (ChunkLayer l : m.layers()) {
			if (m.headers()) {
				g.drawString(font, ViewManager.dimName(l.dataDim()), x, y, HEADER, false);
				y += ROW;
			}
			for (CellState s : statesOf(l)) {
				swatch(g, x, y, palette.colorOf(l.dataDim(), s), l.style());
				g.drawString(font, stateName(s), x + SWATCH + 4, y, TEXT, false);
				y += ROW;
			}
		}
		TrailFillLayer fill = m.fill();
		if (fill != null) {
			// le celle presunte delle trail in coda (WP-27), solo mentre ce ne sono
			ChunkLayerStyle style = new ChunkLayerStyle(fill.alpha(), 1f, 1);
			g.drawString(font, FILL_HEADER, x, y, HEADER, false);
			y += ROW;
			swatch(g, x, y, TrailFillLayer.OLD_COLOR, style);
			g.drawString(font, FILL_OLD, x + SWATCH + 4, y, TEXT, false);
			y += ROW;
			swatch(g, x, y, TrailFillLayer.OLD_GEN_COLOR, style);
			g.drawString(font, FILL_OLD_GEN, x + SWATCH + 4, y, TEXT, false);
			y += ROW;
			swatch(g, x, y, TrailFillLayer.NEW_COLOR, style);
			g.drawString(font, FILL_NEW, x + SWATCH + 4, y, TEXT, false);
		}
	}

	private static CellState[] statesOf(ChunkLayer l) {
		return l.dataDim().isNether() ? NETHER_STATES : STATES;
	}

	private static void swatch(GuiCanvas g, int x, int y, int argb, ChunkLayerStyle style) {
		int a = Math.round((argb >>> 24) * style.alpha());
		int color = (a << 24) | (argb & 0xFFFFFF);
		g.renderOutline(x - 1, y - 1, SWATCH + 2, SWATCH + 2, SWATCH_FRAME);
		if (style.inset() >= 1) {
			g.fill(x, y, x + SWATCH, y + SWATCH, color);
			if (!MapTheme.palette().plain()) { // WP-153: un filo di luce sopra e d'ombra sotto, il centro resta il colore
				g.fill(x, y, x + SWATCH, y + 1, 0x40FFFFFF);
				g.fill(x, y + SWATCH - 1, x + SWATCH, y + SWATCH, 0x40000000);
			}
			return;
		}
		int side = Math.max(1, Math.round(SWATCH * style.inset()));
		int off = (SWATCH - side) / 2;
		g.fill(x + off, y + off, x + off + side, y + off + side, color);
	}

	private static Component stateName(CellState s) {
		return Component.translatable("teoe_map.state." + s.name().toLowerCase(Locale.ROOT));
	}
}
