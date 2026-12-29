package com.teoe.map.nav;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.CoordText;
import com.teoe.map.link.PlayerActivity;
import com.teoe.map.nav.GoalPlayers.Row;
import com.teoe.map.render.MapTheme;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Il riquadro dei giocatori del Goal Manager (WP-146), sopra {@link GoalListPanel}: una riga per giocatore e, con un altro
 * scelto, il suo nome in evidenza e la casella <i>Avvia la navigazione</i>. Senza altre istanze non c'è. Solo render
 * thread.
 */
final class GoalPlayersPanel {
	/** Righe di giocatori visibili insieme al massimo: le altre scorrono. */
	static final int MAX_VISIBLE = 6;
	private static final int ROW = GoalListLayout.ROW;
	private static final int PAD = GoalListLayout.PAD;
	private static final int HOVER = 0x30FFFFFF;
	private static final int CHOSEN = MapTheme.alpha(MapTheme.ACCENT, 0x40);

	/**
	 * La geometria, in pixel della GUI. Java puro.
	 *
	 * @param players quanti giocatori ci sono, compreso <i>Tu</i>
	 * @param visible quante righe di giocatori si vedono
	 * @param first   la prima visibile
	 * @param title   c'è la riga col nome del giocatore scelto
	 * @param start   c'è la casella
	 */
	record Layout(int x, int y, int w, int players, int visible, int first, boolean title, boolean start) {
		static Layout compute(boolean left, int screenW, int screenH, int bottomReserved, int players, boolean title,
				boolean start, int first) {
			int w = GoalListLayout.width(screenW);
			int lines = (screenH - bottomReserved - 2 * GoalListLayout.MARGIN) / ROW;
			int visible = Math.min(players, Math.clamp(lines / 3, 2, MAX_VISIBLE)); // il resto è dell'elenco
			return new Layout(left ? GoalListLayout.MARGIN : screenW - GoalListLayout.MARGIN - w, GoalListLayout.MARGIN, w,
					players, visible, Math.clamp(first, 0, players - visible), title, start);
		}

		int right() {
			return x + w;
		}

		int bottom() {
			return y + 2 * PAD + ROW * (visible + (title ? 1 : 0) + (start ? 1 : 0));
		}

		boolean contains(double px, double py) {
			return px >= x && px < right() && py >= y && py < bottom();
		}

		private int line(double px, double py) {
			return contains(px, py) ? (int) Math.floor((py - y - PAD) / ROW) : -1;
		}

		/** Il giocatore della riga in {@code (px, py)}; -1 se non è una riga di giocatore. */
		int playerAt(double px, double py) {
			int line = line(px, py);
			return line >= 0 && line < visible ? first + line : -1;
		}

		int lineY(int line) {
			return y + PAD + line * ROW;
		}

		int startLine() {
			return visible + (title ? 1 : 0);
		}

		boolean onStart(double px, double py) {
			return start && line(px, py) == startLine();
		}
	}

	private final GoalPlayers players;
	private final Consumer<Row> choose;
	private final Consumer<Row> show;
	private final LongSupplier clock;
	private @Nullable Layout layout;
	private double first;
	private @Nullable Row clicked;
	private long clickedAt;

	/**
	 * @param choose un click su una riga
	 * @param show   un doppio click: la camera sul giocatore
	 */
	GoalPlayersPanel(GoalPlayers players, Consumer<Row> choose, Consumer<Row> show, LongSupplier clock) {
		this.players = players;
		this.choose = choose;
		this.show = show;
		this.clock = clock;
	}

	void clear() {
		layout = null;
		first = 0;
		clicked = null;
	}

	/** Prepara il frame. @return la y a cui comincia l'elenco delle azioni */
	int update(boolean left, int screenW, int screenH, int bottomReserved) {
		int n = players.rows().size();
		if (n == 0) {
			clear();
			return GoalListLayout.MARGIN;
		}
		layout = Layout.compute(left, screenW, screenH, bottomReserved, n, players.chosen() != null,
				players.hasStartBox(), (int) Math.round(first));
		first = Math.clamp(first, 0.0, (double) (n - layout.visible()));
		return layout.bottom() + GoalListLayout.MARGIN;
	}

	boolean contains(double x, double y) {
		return layout != null && layout.contains(x, y);
	}

	void scroll(double amount) {
		first -= amount; // i limiti in update
	}

	void press(double x, double y) {
		if (layout == null) {
			return;
		}
		if (layout.onStart(x, y)) {
			players.toggleStart();
			return;
		}
		Row row = rowAt(x, y);
		if (row == null) {
			return;
		}
		long now = clock.getAsLong();
		if (clicked != null && Objects.equals(clicked.id(), row.id())
				&& now - clickedAt <= GoalListPanel.DOUBLE_CLICK_NANOS) {
			clicked = null;
			show.accept(row);
			return;
		}
		clicked = row;
		clickedAt = now;
		choose.accept(row);
	}

	private @Nullable Row rowAt(double x, double y) {
		int i = layout == null ? -1 : layout.playerAt(x, y);
		List<Row> rows = players.rows();
		return i < 0 || i >= rows.size() ? null : rows.get(i);
	}

	/** @param tooltips {@code false} con un popup aperto o una selezione in corso */
	void render(GuiCanvas g, Font font, boolean tooltips, double mx, double my, int screenW, int screenH) {
		Layout l = layout;
		if (l == null) {
			return;
		}
		List<Row> rows = players.rows();
		GoalPlayers.Other chosen = players.chosen();
		Row hovered = tooltips ? rowAt(mx, my) : null;
		MapTheme.panel(g, l.x(), l.y(), l.right(), l.bottom());
		int x = l.x() + PAD + 1;
		int width = l.w() - 2 * PAD - 2;
		for (int i = 0; i < l.visible() && l.first() + i < rows.size(); i++) {
			Row r = rows.get(l.first() + i);
			int y = l.lineY(i);
			boolean isChosen = chosen == null ? r.id() == null : r.id() != null && r.id() == chosen.id();
			if (isChosen || r == hovered) {
				g.fill(l.x() + 1, y, l.right() - 1, y + ROW, isChosen ? CHOSEN : HOVER);
			}
			state(g, x, y, r.state());
			int right = x + width;
			if (r.goalsLeft() > 0) {
				String goals = CoordText.of(r.goalsLeft(), false);
				right -= font.width(goals);
				g.drawString(font, goals, right, y + 2, MapTheme.TEXT_DIM, false);
				right -= 3;
			}
			g.drawString(font, GoalListPanel.fit(font, r.name(), right - x - 9), x + 9, y + 2, MapTheme.TEXT, false);
		}
		if (l.players() > l.visible()) {
			int track = l.visible() * ROW;
			int size = Math.max(6, track * l.visible() / l.players());
			int y = l.lineY(0) + (track - size) * l.first() / (l.players() - l.visible());
			g.fill(l.right() - 2, y, l.right() - 1, y + size, MapTheme.TEXT_DIM);
		}
		if (l.title() && chosen != null) {
			g.drawString(font, GoalListPanel.fit(font,
					Component.translatable("teoe_map.goals.other.title", chosen.name()).getString(), width), x,
					l.lineY(l.visible()) + 2, MapTheme.OTHER_PLAYER, false);
		}
		boolean onStart = tooltips && l.onStart(mx, my);
		if (l.start()) {
			checkBox(g, font, x, l.lineY(l.startLine()), width, players.startChecked(), onStart);
		}
		if (hovered != null) {
			NavLayer.drawTooltip(g, font, List.of(tooltip(hovered).getString()), mx, my, screenW, screenH);
		} else if (onStart && chosen != null) {
			NavLayer.drawTooltip(g, font, List.of(Component.translatable("teoe_map.goals.other.start.tooltip",
					chosen.name()).getString()), mx, my, screenW, screenH);
		}
	}

	private static void checkBox(GuiCanvas g, Font font, int x, int y, int width, boolean checked, boolean hover) {
		g.fill(x, y + 2, x + 7, y + 9, hover ? MapTheme.TEXT : MapTheme.TEXT_DIM);
		g.fill(x + 1, y + 3, x + 6, y + 8, MapTheme.TOOLTIP);
		if (checked) {
			g.fill(x + 2, y + 4, x + 5, y + 7, MapTheme.ACCENT);
		}
		g.drawString(font, GoalListPanel.fit(font, Component.translatable("teoe_map.goals.other.start").getString(),
				width - 10), x + 10, y + 2, MapTheme.TEXT, false);
	}

	/** Il segno dello stato: play in esecuzione, play spento in attesa, due barre in pausa, un punto senza azioni. */
	private static void state(GuiCanvas g, int x, int y, PlayerActivity.@Nullable State state) {
		switch (state) {
			case RUNNING, WAITING -> {
				int color = state == PlayerActivity.State.RUNNING ? MapTheme.ACCENT : MapTheme.TEXT_DISABLED;
				for (int i = 0; i < 4; i++) {
					g.fill(x + 1 + i, y + 2 + i, x + 2 + i, y + 9 - i, color);
				}
			}
			case PAUSED -> {
				g.fill(x + 1, y + 3, x + 3, y + 9, MapTheme.TEXT_DIM);
				g.fill(x + 4, y + 3, x + 6, y + 9, MapTheme.TEXT_DIM);
			}
			case IDLE -> g.fill(x + 2, y + 5, x + 4, y + 7, MapTheme.TEXT_DISABLED);
			case OTHER -> {
			}
			case null -> {
			}
		}
	}

	/** Nome, stato e goal rimasti. */
	static Component tooltip(Row r) {
		Component state = Component.translatable(switch (r.state()) {
			case RUNNING -> "teoe_map.nav.state.running";
			case PAUSED -> "teoe_map.nav.state.paused";
			case WAITING -> "teoe_map.nav.state.waiting";
			case IDLE -> "teoe_map.goals.players.idle";
			case OTHER -> "teoe_map.goals.players.unknown";
			case null -> "teoe_map.goals.players.unknown";
		});
		return r.goalsLeft() == 0 ? Component.translatable("teoe_map.goals.players.tooltip", r.name(), state)
				: Component.translatable("teoe_map.goals.players.tooltip.goals", r.name(), state,
						CoordText.of(r.goalsLeft(), false));
	}
}
