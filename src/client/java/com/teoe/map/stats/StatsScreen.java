package com.teoe.map.stats;

import com.teoe.map.compat.Client;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.CellState;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.DimKey;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.MapController;
import com.teoe.map.view.ViewManager;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;

/**
 * La schermata <i>Statistiche</i> (WP-157), dal bottone della mappa ({@code view.MapStatsButton}): titolo col mondo, la
 * data d'inizio dei contatori e una lista che scorre con i gruppi Chunk, Navigazione e Volo. I chunk di una dimensione si
 * aprono per tipo (▸/▾, chiusi all'apertura). Alla chiusura la mappa si riapre com'era ({@link MapController#resume()}),
 * come per la config, da cui vengono stile e scorrimento a righe intere.
 * <p>
 * I valori si rileggono a ogni frame, quindi i contatori si aggiornano a schermata aperta; quelli dei chunk sono del
 * conteggio avviato all'apertura ({@link Stats#openScreen()}) e fino al primo completo si legge <i>Calcolo…</i>. Il gioco
 * non va in pausa. Solo render thread.
 */
public final class StatsScreen extends Screen {
	private static final String KEY = StatsText.KEY;
	private static final int LIST_MAX_WIDTH = 340;
	private static final int SIDE = 8;
	private static final int PAD = 8;
	private static final int ROW = 16;
	private static final int WIDGET = 14;
	private static final int DIM_WIDTH = 130;
	private static final int INDENT = 10;
	private static final int TOP = 34;
	private static final int FOOTER = 32;
	/** I tipi che hanno sempre una riga; gli altri solo se ci sono chunk. */
	private static final Set<CellState> ALWAYS = Set.of(CellState.NEW, CellState.OLD, CellState.OLD_GEN);

	private final WorldStatsStore store;
	private final ChunkCounter chunks;
	/** Le dimensioni aperte per tipo, per cartella. */
	private final Set<String> expanded = new HashSet<>();
	private final List<Row> rows = new ArrayList<>();
	private List<String> shape = List.of();
	private int scroll;
	private int listX;
	private int listW;
	private int listTop;
	private int listBottom;

	/** Una riga: il nome (un widget, o il titolo di un gruppo) e il valore, allineato a destra. */
	private static final class Row {
		@Nullable AbstractWidget widget;
		@Nullable Component header;
		@Nullable Supplier<Component> value;
		int top;
		boolean shown;
	}

	StatsScreen(WorldStatsStore store, ChunkCounter chunks) {
		super(Component.translatable(KEY + "title", store.worldId().id()));
		this.store = store;
		this.chunks = chunks;
	}

	@Override
	protected void init() {
		rows.clear();
		listW = Math.min(LIST_MAX_WIDTH, width - 2 * SIDE);
		listX = (width - listW) / 2;
		listTop = TOP;
		listBottom = Math.max(listTop, height - FOOTER - 2);
		shape = shape();
		WorldStats s = store.stats();

		header("group.chunks");
		label(name("chunks.loaded"), "chunks.loaded.tooltip", 0, null);
		for (ChunkCounter.Dim dim : chunks.dims()) {
			addDimension(dim);
		}
		label(name("chunks.mapped"), "chunks.mapped.tooltip", 0, null);
		for (DimKey dim : ChunkCounter.MAPPED) {
			ChunkCounts counts = chunks.mapped(dim);
			label(ViewManager.dimName(dim), null, INDENT, () -> chunkText(counts, counts.total()));
		}

		header("group.nav");
		label(name("goals.added"), "goals.added.tooltip", 0, () -> number(s.goalsAdded()));
		label(name("goals.reached"), "goals.reached.tooltip", 0, () -> number(s.goalsReached()));
		label(name("goals.follow"), "goals.follow.tooltip", 0, () -> Component.literal(
				CoordText.group(s.followAdded()) + " / " + CoordText.group(s.followReached())));

		header("group.flight");
		label(name("flight.elytra"), "flight.elytra.tooltip", 0, () -> text(StatsText.distance(s.elytraBlocks())));
		label(name("flight.look"), "flight.look.tooltip", 0, () -> text(StatsText.distance(s.lookBlocks())));
		label(name("flight.trail"), "flight.trail.tooltip", 0, () -> text(StatsText.distance(s.trailBlocks())));
		label(name("flight.time"), "flight.time.tooltip", 0, () -> text(StatsText.time(s.elytraMillis())));
		label(name("flight.longest"), "flight.longest.tooltip", 0,
				() -> text(StatsText.distance(s.longestFlight())));
		label(name("flight.setbacks"), "flight.setbacks.tooltip", 0, () -> number(s.setbacks()));

		addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
				.bounds(width / 2 - 50, height - FOOTER + 6, 100, 20).build());
		scroll = Math.clamp(scroll, 0, maxScroll());
		layoutRows();
	}

	/** Le righe di una dimensione: il bottone col totale e, se è aperta, i tipi. */
	private void addDimension(ChunkCounter.Dim dim) {
		boolean open = expanded.contains(dim.folder());
		Component name = dim.dim() == null ? Component.literal(dim.folder()) : ViewManager.dimName(dim.dim());
		Row row = new Row();
		row.widget = addRenderableWidget(Button.builder(Component.literal(open ? "▾ " : "▸ ").append(name), b -> {
					if (!expanded.remove(dim.folder())) {
						expanded.add(dim.folder());
					}
					rebuildWidgets();
				})
				.tooltip(Tooltip.create(name("chunks.loaded.tooltip")))
				.bounds(listX + PAD + INDENT, 0, DIM_WIDTH, WIDGET).build());
		row.value = () -> chunkText(dim.counts(), dim.counts().total());
		rows.add(row);
		if (open) {
			for (CellState state : states(dim.counts())) {
				label(Component.translatable("teoe_map.state." + state.name().toLowerCase(Locale.ROOT)), null,
						3 * INDENT, () -> chunkText(dim.counts(), dim.counts().count(state)));
			}
		}
	}

	/** Gli stati con una riga, nell'ordine della legenda. */
	private static List<CellState> states(ChunkCounts counts) {
		List<CellState> out = new ArrayList<>();
		for (CellState state : CellState.values()) {
			if (state != CellState.EMPTY && (ALWAYS.contains(state) || counts.count(state) > 0)) {
				out.add(state);
			}
		}
		return out;
	}

	/** Da cosa dipendono le righe della lista: il conteggio può aggiungere dimensioni e tipi a schermata aperta. */
	private List<String> shape() {
		List<String> out = new ArrayList<>();
		for (ChunkCounter.Dim dim : chunks.dims()) {
			out.add(dim.folder() + '@' + System.identityHashCode(dim.counts()));
			if (expanded.contains(dim.folder())) {
				out.add(states(dim.counts()).toString());
			}
		}
		return out;
	}

	private void header(String key) {
		Row row = new Row();
		row.header = name(key);
		rows.add(row);
	}

	private void label(Component name, @Nullable String tooltip, int indent, @Nullable Supplier<Component> value) {
		int w = Math.min(font.width(name), listW - 2 * PAD - indent);
		StringWidget label = new StringWidget(listX + PAD + indent, 0, w, WIDGET, name, font);
		label.setMaxWidth(w);
		if (tooltip != null) {
			label.setTooltip(Tooltip.create(name(tooltip)));
		}
		Row row = new Row();
		row.widget = addRenderableWidget(label);
		row.value = value;
		rows.add(row);
	}

	private static Component name(String key) {
		return Component.translatable(KEY + key);
	}

	private static Component number(long v) {
		return Component.literal(CoordText.group(v));
	}

	private static Component chunkText(ChunkCounts counts, long v) {
		return counts.ready() ? number(v) : name("counting");
	}

	private static Component text(StatsText.Text t) {
		return Component.translatable(t.key(), t.args().toArray());
	}

	private Component since() {
		LocalDate d = LocalDate.ofInstant(Instant.ofEpochMilli(store.stats().since()), ZoneId.systemDefault());
		return Component.translatable(KEY + "since", twoDigits(d.getDayOfMonth()), twoDigits(d.getMonthValue()),
				Integer.toString(d.getYear()));
	}

	private static String twoDigits(int v) {
		return v < 10 ? "0" + v : Integer.toString(v);
	}

	private int maxScroll() {
		int excess = rows.size() * ROW - (listBottom - listTop);
		return excess <= 0 ? 0 : Math.ceilDiv(excess, ROW) * ROW;
	}

	/** Mette le righe alla loro altezza e nasconde quelle che non stanno tutte nella lista. */
	private void layoutRows() {
		for (int i = 0; i < rows.size(); i++) {
			Row row = rows.get(i);
			row.top = listTop + i * ROW - scroll;
			row.shown = row.top >= listTop && row.top + ROW <= listBottom;
			if (row.widget != null) {
				row.widget.setY(row.top + (ROW - WIDGET) / 2);
				row.widget.visible = row.shown;
			}
		}
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		int next = Math.clamp(scroll - (int) Math.round(scrollY) * ROW, 0, maxScroll());
		if (next != scroll) {
			scroll = next;
			layoutRows();
		}
		return true;
	}

	@Override
	public void onClose() {
		Client.setScreen(null);
		MapController.get().resume();
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	//? if >=26.1 {
	/*@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		updateRows();
		super.extractBackground(graphics, mouseX, mouseY, delta);
		drawBackground(new GuiCanvas(graphics));
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		updateRows();
		super.extractRenderState(graphics, mouseX, mouseY, delta);
		draw(new GuiCanvas(graphics));
	}
	*///?} else {
	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		updateRows();
		super.renderBackground(graphics, mouseX, mouseY, delta);
		drawBackground(new GuiCanvas(graphics));
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		updateRows();
		super.render(graphics, mouseX, mouseY, delta);
		draw(new GuiCanvas(graphics));
	}
	//?}

	private void updateRows() {
		if (!shape().equals(shape)) {
			rebuildWidgets();
		}
	}

	private void drawBackground(GuiCanvas g) {
		MapTheme.panel(g, listX, listTop - 2, listX + listW, listBottom + 2);
		int view = listBottom - listTop;
		if (maxScroll() > 0 && view > 0) {
			int x0 = listX + listW - 4;
			int thumb = Math.max(8, view * view / (rows.size() * ROW));
			int y0 = listTop + (int) ((long) scroll * (view - thumb) / maxScroll());
			g.fill(x0, listTop, x0 + 2, listBottom, MapTheme.BORDER);
			g.fill(x0, y0, x0 + 2, y0 + thumb, MapTheme.ACCENT);
		}
	}

	private void draw(GuiCanvas g) {
		g.drawCenteredString(font, title, width / 2, 8, MapTheme.TEXT);
		g.drawCenteredString(font, since(), width / 2, 20, MapTheme.TEXT_DIM);
		int right = listX + listW - PAD;
		for (Row row : rows) {
			if (!row.shown) {
				continue;
			}
			int y = row.top + (ROW - font.lineHeight) / 2 + 1;
			if (row.header != null) {
				g.drawString(font, row.header, listX + PAD, y, MapTheme.ACCENT);
				g.fill(listX + PAD + font.width(row.header) + 6, row.top + ROW / 2, right, row.top + ROW / 2 + 1,
						MapTheme.BORDER);
			}
			if (row.value != null) {
				Component value = row.value.get();
				g.drawString(font, value, right - font.width(value), y, MapTheme.TEXT);
			}
		}
	}
}
