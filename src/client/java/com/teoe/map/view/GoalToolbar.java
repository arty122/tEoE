package com.teoe.map.view;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.minimap.MinimapPosition;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.GoalMode.Tool;
import com.teoe.map.view.MapControlsLayout.Rect;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * La colonna dei bottoni del Goal Manager (WP-144): gli strumenti a punto, quelli d'area, la cancellazione e, in fondo,
 * <i>Esci</i>; {@link MapDrawToolbar#EXIT_GAP} px tra un gruppo e l'altro. Stessa posizione, stesse misure e stesse regole
 * di {@link MapDrawToolbar} (dentro un solo riquadro, dal lato della minimappa). Layout in Java puro.
 *
 * @param panel il riquadro attorno alla colonna
 * @param tools i bottoni degli strumenti, nell'ordine di {@link Tool}
 * @param exit  il bottone per uscire dalla modalità
 */
record GoalToolbar(Rect panel, List<Rect> tools, Rect exit) {
	private static final int GAP = MapDrawToolbar.GAP;
	private static final int GROUP_GAP = MapDrawToolbar.EXIT_GAP;
	static final int PANEL_WIDTH = MapDrawToolbar.PANEL_WIDTH;
	/** Altezza del riquadro: 7 strumenti in tre gruppi, <i>Esci</i> e il margine interno (142 px). */
	static final int PANEL_HEIGHT = height() + 2 * MapControlsLayout.PAD;
	/** Il tooltip del bottone della riga dei controlli che accende la modalità. */
	static final String ENTER_KEY = "teoe_map.goals.enter";
	static final String EXIT_KEY = "teoe_map.goals.exit";

	/** Il Goal Manager: una bandiera con la base. */
	static final String[] FLAG = {
			"..#.......",
			"..######..",
			"..#######.",
			"..######..",
			"..####....",
			"..#.......",
			"..#.......",
			"..#.......",
			"..#.......",
			".###......"};
	static final String[] GOTO = {
			"..........",
			"..........",
			"..######..",
			"..######..",
			"..######..",
			"..######..",
			"..######..",
			"..######..",
			"..........",
			".........."};
	static final String[] FINISH = {
			"..........",
			".##....##.",
			".###..###.",
			"..######..",
			"...####...",
			"...####...",
			"..######..",
			".###..###.",
			".##....##.",
			".........."};
	static final String[] SPIRAL = {
			"##########",
			".........#",
			"#######..#",
			"#.....#..#",
			"#..##.#..#",
			"#..#..#..#",
			"#..####..#",
			"#........#",
			"##########",
			".........."};
	static final String[] FOLLOW = {
			"....##....",
			"....##....",
			"...####...",
			"...####...",
			"..######..",
			"..######..",
			".########.",
			".###..###.",
			".#......#.",
			".........."};
	static final String[] SCAN_AREA = {
			"##########",
			".........#",
			".........#",
			"##########",
			"#.........",
			"#.........",
			"##########",
			".........#",
			".........#",
			"##########"};
	static final String[] SCAN_TRAILS = {
			"##......#.",
			"###....#..",
			".###..#...",
			"..####....",
			"...###....",
			"...####...",
			"..#..###..",
			".#....###.",
			"#......###",
			"........##"};
	static final String[] DELETE = {
			"...####...",
			".########.",
			"..........",
			".########.",
			".#.#..#.#.",
			".#.#..#.#.",
			".#.#..#.#.",
			".#.#..#.#.",
			".#.#..#.#.",
			".########."};

	GoalToolbar {
		Objects.requireNonNull(panel);
		tools = List.copyOf(tools);
		Objects.requireNonNull(exit);
	}

	/** {@code true} se prima di {@code t} c'è lo stacco tra due gruppi. */
	private static boolean startsGroup(Tool t) {
		return t == Tool.SCAN_AREA || t == Tool.DELETE;
	}

	private static int height() {
		int h = 0;
		for (Tool t : Tool.values()) {
			h += (startsGroup(t) ? GROUP_GAP - GAP : 0) + MapControlsLayout.BUTTON + GAP;
		}
		return h + GROUP_GAP - GAP + MapControlsLayout.BUTTON;
	}

	/** La colonna nella posizione {@code position} della minimappa, come {@link MapDrawToolbar#layout}. */
	static GoalToolbar layout(MinimapPosition position, int screenW, int screenH, int bottomReserved) {
		int b = MapControlsLayout.BUTTON;
		Rect panel = new Rect(MapControlsLayout.horizontalPosition(position, PANEL_WIDTH, screenW),
				MapControlsLayout.verticalPosition(position.vertical(), PANEL_HEIGHT, PANEL_HEIGHT, screenH,
						bottomReserved),
				PANEL_WIDTH, PANEL_HEIGHT);
		int x = panel.x() + MapControlsLayout.PAD;
		int y = panel.y() + MapControlsLayout.PAD;
		List<Rect> tools = new ArrayList<>();
		for (Tool t : Tool.values()) {
			y += startsGroup(t) ? GROUP_GAP - GAP : 0;
			tools.add(new Rect(x, y, b, b));
			y += b + GAP;
		}
		return new GoalToolbar(panel, tools, new Rect(x, y + GROUP_GAP - GAP, b, b));
	}

	/** Lo strumento sotto il punto {@code (x, y)}, anche se è spento; {@code null} se nessuno. */
	@Nullable Tool toolAt(double x, double y) {
		for (int i = 0; i < tools.size(); i++) {
			if (tools.get(i).contains(x, y)) {
				return Tool.values()[i];
			}
		}
		return null;
	}

	/** {@code true} se il punto è nel riquadro della colonna, anche fuori dai bottoni. */
	boolean contains(double x, double y) {
		return panel.contains(x, y);
	}

	static String[] icon(Tool t) {
		return switch (t) {
			case GOTO -> GOTO;
			case FINISH -> FINISH;
			case SPIRAL -> SPIRAL;
			case FOLLOW -> FOLLOW;
			case SCAN_AREA -> SCAN_AREA;
			case SCAN_TRAILS -> SCAN_TRAILS;
			case DELETE -> DELETE;
		};
	}

	/**
	 * Disegna la colonna, senza tooltip.
	 *
	 * @param selected    lo strumento scelto, o {@code null}
	 * @param unavailable la chiave del motivo per cui uno strumento è spento, {@code null} se è disponibile
	 */
	void render(GuiCanvas g, @Nullable Tool selected, Function<Tool, @Nullable String> unavailable, double mx,
			double my) {
		MapTheme.panel(g, panel.x(), panel.y(), panel.right(), panel.bottom());
		for (Tool t : Tool.values()) {
			Rect r = tools.get(t.ordinal());
			if (unavailable.apply(t) == null) {
				MapDrawToolbar.renderTool(g, r, icon(t), t == selected, mx, my);
			} else {
				MapCameraLock.drawBackground(g, r, false);
				MapCameraLock.drawIcon(g, r, icon(t), MapTheme.TEXT_DISABLED);
			}
		}
		MapCameraLock.drawBackground(g, exit, exit.contains(mx, my));
		MapCameraLock.drawIcon(g, exit, FLAG, MapTheme.accent());
	}

	/**
	 * Il tooltip del bottone sotto il cursore: il nome dello strumento, col motivo se è spento e col gesto se non è un
	 * click; {@code null} se il cursore non è su un bottone.
	 */
	@Nullable Component tooltipAt(Function<Tool, @Nullable String> unavailable, double x, double y) {
		Tool t = toolAt(x, y);
		if (t == null) {
			return exit.contains(x, y) ? Component.translatable(EXIT_KEY) : null;
		}
		String reason = unavailable.apply(t);
		String detail = reason != null ? reason
				: t.isArea() ? "teoe_map.goals.tool.area" : t == Tool.SPIRAL ? "teoe_map.goals.tool.turns" : null;
		Component name = Component.translatable(t.translationKey());
		return detail == null ? name
				: Component.translatable("teoe_map.goals.tool.tooltip", name, Component.translatable(detail));
	}

	void renderTooltip(GuiCanvas g, Font font, Function<Tool, @Nullable String> unavailable, double mx, double my, int w,
			int h) {
		Component text = tooltipAt(unavailable, mx, my);
		if (text != null) {
			MapCameraLock.drawTooltip(g, font, text.getString(), mx, my, w, h);
		}
	}

	/** Il bottone <i>Goal Manager</i> della riga dei controlli. */
	static void renderEnterButton(GuiCanvas g, Rect rect, boolean hovered) {
		MapCameraLock.drawBackground(g, rect, hovered);
		MapCameraLock.drawIcon(g, rect, FLAG, hovered ? MapTheme.accent() : MapTheme.TEXT);
	}

	static void renderEnterTooltip(GuiCanvas g, Font font, double mx, double my, int w, int h) {
		MapCameraLock.drawTooltip(g, font, Component.translatable(ENTER_KEY).getString(), mx, my, w, h);
	}
}
