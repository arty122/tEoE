package com.teoe.map.nav;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.render.MapTheme;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Supplier;

/**
 * Il bottone <i>Pausa / Riprendi</i> del Goal Manager (WP-147), sopra {@link GoalListPanel}: la navigazione delle code
 * mostrate, le proprie (come il tasto <i>pausa/riprendi</i>) o quelle dell'altro giocatore scelto. C'è sempre; senza code è
 * spento. Tutto tranne il disegno è Java puro. Solo render thread.
 */
final class GoalPauseButton {
	static final int HEIGHT = GoalListLayout.ROW + 2;

	private final Supplier<GoalTarget> target;
	private int x;
	private int y;
	/** 0 finché non c'è stato un frame. */
	private int w;
	/** Il bottone dice <i>Pausa</i>. */
	private boolean pause;
	/** Lo stato mostrato nell'ultimo frame: il click fa quello che il bottone diceva. {@code null} = spento. */
	private @Nullable Boolean running;

	GoalPauseButton(Supplier<GoalTarget> target) {
		this.target = target;
	}

	void clear() {
		w = 0;
		running = null;
	}

	/**
	 * Prepara il frame, alla y {@code top}.
	 *
	 * @param queues le code mostrate; {@code null} se non ci sono o non sono caricate
	 * @return la y a cui comincia l'elenco delle azioni
	 */
	int update(@Nullable NavQueues queues, boolean left, int screenW, int top) {
		w = GoalListLayout.width(screenW);
		x = left ? GoalListLayout.MARGIN : screenW - GoalListLayout.MARGIN - w;
		y = top;
		pause = queues != null && queues.isRunning();
		running = queues == null || target.get().pauseBusy() ? null : (Boolean) pause;
		return y + HEIGHT + GoalListLayout.MARGIN;
	}

	boolean contains(double px, double py) {
		return px >= x && px < x + w && py >= y && py < y + HEIGHT;
	}

	/** Lo stato mostrato; {@code null} con il bottone spento. */
	@Nullable Boolean running() {
		return running;
	}

	void press() {
		if (running != null) {
			target.get().setRunning(!running);
			running = null; // fino al prossimo frame
		}
	}

	/**
	 * @param reason   la chiave del motivo per cui le code non ci sono, per il tooltip; {@code null} se ci sono
	 * @param tooltips {@code false} con un popup aperto o una selezione in corso
	 */
	void render(GuiCanvas g, Font font, @Nullable String reason, boolean tooltips, double mx, double my, int screenW,
			int screenH) {
		if (w == 0) {
			return;
		}
		boolean hover = tooltips && contains(mx, my);
		int color = running == null ? MapTheme.TEXT_DISABLED : hover ? MapTheme.TEXT : MapTheme.TEXT_DIM;
		MapTheme.panel(g, x, y, x + w, y + HEIGHT);
		String text = GoalListPanel.fit(font,
				Component.translatable(pause ? "teoe_map.goals.pause" : "teoe_map.goals.resume").getString(), w - 18);
		int left = x + (w - font.width(text) - 9) / 2;
		if (pause) {
			g.fill(left, y + 4, left + 2, y + 10, color);
			g.fill(left + 3, y + 4, left + 5, y + 10, color);
		} else {
			for (int i = 0; i < 4; i++) {
				g.fill(left + i, y + 3 + i, left + i + 1, y + 10 - i, color);
			}
		}
		g.drawString(font, text, left + 9, y + 3, color, false);
		if (hover && reason != null) {
			NavLayer.drawTooltip(g, font, List.of(Component.translatable(reason).getString()), mx, my, screenW, screenH);
		}
	}
}
