package com.teoe.map.nav;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.GoalListLayout.Kind;
import com.teoe.map.nav.GoalListLayout.Line;
import com.teoe.map.nav.GoalListLayout.Section;
import com.teoe.map.render.MapTheme;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * L'elenco del Goal Manager (WP-144): lo stato (scorrimento, trascinamento, punto d'inserimento di ogni coda, riga sotto
 * il cursore), l'input e il disegno. La geometria è in {@link GoalListLayout}.
 * <p>
 * <b>Per id, mai per posizione.</b> La coda avanza anche mentre si usa l'elenco. I click e il trascinamento guardano la
 * lista dell'<i>ultimo frame disegnato</i> (quella che il giocatore vede), ne prendono l'id dell'azione e lavorano con
 * quello sulla coda di adesso. {@link #sync} confronta le liste, immutabili, con quelle viste l'ultima volta: se l'azione
 * del punto d'inserimento non c'è più il punto passa a quella prima, se sparisce l'azione trascinata il trascinamento si
 * annulla. Senza modifiche costa un confronto di riferimenti per coda.
 * <p>
 * Le code si ricevono da chi chiama ({@link #update}), non si prendono da {@link Navigation}. Tutto tranne il disegno è
 * Java puro. Solo render thread (= main thread).
 */
final class GoalListPanel {
	/** Oltre questo spostamento (pixel della GUI, per asse) una pressione su una riga è un trascinamento. */
	static final double DRAG_SLOP_PX = 3;
	/** Due click sulla stessa azione entro questo tempo sono un doppio click. */
	static final long DOUBLE_CLICK_NANOS = 400_000_000L;
	/** Righe per scatto della rotellina. */
	static final int SCROLL_ROWS = 3;
	/** Velocità massima dello scorrimento ai bordi, in righe al secondo. */
	static final double EDGE_ROWS_PER_SECOND = 20;
	private static final int HOVER = 0x30FFFFFF;
	private static final int DRAGGED = MapTheme.alpha(MapTheme.ACCENT, 0x40);
	private static final int REMOVE_HOVER = 0xFFFF6A6A;

	private final Supplier<GoalTarget> target;
	private final Consumer<NavTask> show;
	private final LongSupplier clock;
	private @Nullable NavQueues queues;
	private int omitted;
	private List<DimKey> dims = List.of();
	/** Le liste dell'ultimo {@link #sync}. */
	private final Map<DimKey, List<NavTask>> seen = new HashMap<>();
	/** Le liste dell'ultimo frame disegnato, quelle di {@link #layout}. */
	private final Map<DimKey, List<NavTask>> drawn = new HashMap<>();
	private @Nullable GoalListLayout layout;
	/** I punti d'inserimento diversi da <i>in fondo</i>. */
	private final Map<DimKey, InsertPoint> points = new HashMap<>();
	/**
	 * L'azione messa nella coda di un'altra istanza nel punto d'inserimento e non ancora nell'elenco (WP-146): il punto ci
	 * avanza sopra quando arriva, e intanto i comandi le vanno dietro.
	 *
	 * @param until quando si smette di aspettarla ({@link #clock})
	 */
	private record Expected(UUID task, long until) {
	}

	private final Map<DimKey, Expected> expected = new HashMap<>();
	/** Le code condivise arrivano al più ogni 2 s: oltre, l'azione è già finita o è tra le omesse. */
	static final long EXPECTED_NANOS = 10_000_000_000L;
	private double scroll;

	/** La riga premuta: la coda e l'azione, {@code null} per <i>all'inizio</i>. */
	private record Press(DimKey dim, @Nullable UUID task, double x, double y) {
	}

	private @Nullable Press press;
	private boolean dragging;
	private long lastFrame;
	private @Nullable UUID clicked;
	private long clickedAt;
	/** Il punto d'inserimento prima dell'ultimo click: lo rimette il doppio click. */
	private InsertPoint beforeClick = InsertPoint.END;

	/**
	 * @param target chi esegue le modifiche fatte dall'elenco (WP-147): le code di {@link #update} sono le sue, e qui si
	 *               leggono soltanto
	 * @param show   porta la camera sul goal corrente dell'azione (doppio click), ancora in coda
	 */
	GoalListPanel(Supplier<GoalTarget> target, Consumer<NavTask> show, LongSupplier clock) {
		this.target = target;
		this.show = show;
		this.clock = clock;
	}

	/** Dimentica tutto (modalità spenta): punti d'inserimento in fondo, nessun gesto. */
	void clear() {
		points.clear();
		expected.clear();
		omitted = 0;
		seen.clear();
		drawn.clear();
		queues = null;
		dims = List.of();
		layout = null;
		scroll = 0;
		press = null;
		dragging = false;
		clicked = null;
	}

	// ------------------------------------------------------------------ frame

	/**
	 * Prepara il frame: le code da mostrare, la geometria e lo scorrimento ai bordi del trascinamento.
	 *
	 * @param queues le code; {@code null} se non ce ne sono (l'elenco non c'è)
	 * @param dims   le dimensioni della vista, dall'alto
	 * @param left   {@code true} se l'elenco sta a sinistra
	 */
	void update(@Nullable NavQueues queues, List<DimKey> dims, boolean left, int screenW, int screenH,
			int bottomReserved, double mx, double my) {
		update(queues, 0, dims, left, screenW, screenH, GoalListLayout.MARGIN, bottomReserved, mx, my);
	}

	/**
	 * Come l'altro {@code update}, anche per le code di un'altra istanza (WP-146).
	 *
	 * @param omitted quante azioni mancano in {@code queues}
	 * @param top     la y del riquadro
	 */
	void update(@Nullable NavQueues queues, int omitted, List<DimKey> dims, boolean left, int screenW, int screenH,
			int top, int bottomReserved, double mx, double my) {
		long now = clock.getAsLong();
		move(mx, my);
		if (queues != this.queues) {
			clear(); // un altro mondo, o un altro giocatore
			this.queues = queues;
		}
		this.omitted = omitted;
		this.dims = dims;
		drawn.clear();
		if (queues == null || dims.isEmpty()) {
			layout = null;
			return;
		}
		sync();
		if (dragging && layout != null) {
			double seconds = Math.clamp((now - lastFrame) / 1e9, 0, 0.1);
			scroll += layout.edgeSpeed(my) * EDGE_ROWS_PER_SECOND * GoalListLayout.ROW * seconds;
		}
		lastFrame = now;
		List<Integer> counts = new ArrayList<>(dims.size());
		for (DimKey d : dims) {
			List<NavTask> tasks = tasksOf(d);
			drawn.put(d, tasks);
			counts.add(tasks.size());
		}
		layout = GoalListLayout.compute(left, screenW, screenH, top, bottomReserved, dims, counts, omitted > 0,
				scroll);
		scroll = Math.clamp(scroll, 0.0, (double) layout.maxScroll());
	}

	private List<NavTask> tasksOf(DimKey dim) {
		NavQueue q = queues == null ? null : queues.get(dim);
		return q == null ? List.of() : q.tasks();
	}

	/** Allinea punti d'inserimento e trascinamento alle code di adesso. */
	private void sync() {
		for (DimKey d : NavQueues.DIMS) {
			List<NavTask> now = tasksOf(d);
			List<NavTask> before = seen.put(d, now);
			if (before == null || before == now) {
				continue;
			}
			Expected e = expected.get(d);
			InsertPoint p = points.get(d);
			if (e != null && has(now, e.task())) {
				setPoint(d, InsertPoint.after(e.task()));
			} else if (p != null) {
				setPoint(d, now.isEmpty() ? InsertPoint.END
						: p.kind() == InsertPoint.Kind.AFTER ? survivor(before, now, p.after()) : p);
				if (e != null) {
					expected.put(d, e);
				}
			}
			if (press != null && press.task() != null && press.dim().equals(d) && !has(now, press.task())) {
				cancelDrag();
			}
		}
	}

	private static boolean has(List<NavTask> tasks, UUID id) {
		for (NavTask t : tasks) {
			if (t.id().equals(id)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Il punto dopo l'azione {@code id} di {@code before} in {@code now}: lei se c'è ancora, altrimenti la più vicina di
	 * quelle che aveva prima, altrimenti l'inizio.
	 */
	private static InsertPoint survivor(List<NavTask> before, List<NavTask> now, UUID id) {
		if (has(now, id)) {
			return InsertPoint.after(id);
		}
		Set<UUID> alive = new HashSet<>();
		for (NavTask t : now) {
			alive.add(t.id());
		}
		int i = before.size() - 1;
		while (i >= 0 && !before.get(i).id().equals(id)) {
			i--;
		}
		for (i--; i >= 0; i--) {
			UUID prev = before.get(i).id();
			if (alive.contains(prev)) {
				return InsertPoint.after(prev);
			}
		}
		return InsertPoint.START;
	}

	// ------------------------------------------------------------------ punto d'inserimento

	/** Dove entra adesso un'azione nuova nella coda di {@code dim}. */
	InsertPoint point(DimKey dim) {
		sync();
		return points.getOrDefault(dim, InsertPoint.END);
	}

	/**
	 * Come {@link #point}, per un comando a un'altra istanza: dopo l'azione appena messa in quel punto, anche se
	 * nell'elenco non c'è ancora.
	 */
	InsertPoint commandPoint(DimKey dim) {
		InsertPoint p = point(dim);
		Expected e = expected.get(dim);
		return e == null || clock.getAsLong() - e.until() >= 0 ? p : InsertPoint.after(e.task());
	}

	/** Un'altra istanza ha messo l'azione {@code task} nella coda di {@code dim} nel punto {@code at}: come {@link #inserted}. */
	void commanded(DimKey dim, InsertPoint at, UUID task) {
		if (at.kind() == InsertPoint.Kind.END || !at.equals(commandPoint(dim))) {
			return;
		}
		if (has(tasksOf(dim), task)) {
			setPoint(dim, InsertPoint.after(task));
		} else {
			expected.put(dim, new Expected(task, clock.getAsLong() + EXPECTED_NANOS));
		}
	}

	private void setPoint(DimKey dim, InsertPoint p) {
		expected.remove(dim);
		if (p.kind() == InsertPoint.Kind.END) {
			points.remove(dim);
		} else {
			points.put(dim, p);
		}
	}

	/**
	 * Un'azione è entrata nella coda di {@code dim} nel punto {@code at}: se il punto è ancora quello avanza su di lei,
	 * così la prossima le va dietro. <i>In fondo</i> resta in fondo.
	 */
	void inserted(DimKey dim, InsertPoint at, NavTask task) {
		if (at.kind() != InsertPoint.Kind.END && at.equals(point(dim))) {
			setPoint(dim, InsertPoint.after(task.id()));
		}
	}

	// ------------------------------------------------------------------ input

	boolean contains(double x, double y) {
		return layout != null && layout.contains(x, y);
	}

	@Nullable GoalListLayout layout() {
		return layout;
	}

	boolean dragging() {
		return dragging;
	}

	/** L'azione della riga in {@code (x, y)} dell'ultimo frame; {@code null} se non è la riga di un'azione. */
	@Nullable NavTask taskAt(double x, double y) {
		Line line = layout == null ? null : layout.lineAt(x, y);
		return line == null || line.kind() != Kind.TASK ? null
				: drawn.get(line.section().dim()).get(line.index());
	}

	/** L'azione da evidenziare sulla mappa: quella trascinata o quella della riga in {@code (x, y)}. */
	@Nullable UUID activeTask(double x, double y) {
		if (dragging && press != null) {
			return press.task();
		}
		NavTask t = taskAt(x, y);
		return t == null ? null : t.id();
	}

	void scroll(double amount) {
		scroll -= amount * SCROLL_ROWS * GoalListLayout.ROW; // i limiti in update
	}

	void press(double x, double y) {
		cancelDrag();
		Line line = layout == null ? null : layout.lineAt(x, y);
		if (line == null) {
			return;
		}
		DimKey dim = line.section().dim();
		if (line.kind() == Kind.START) {
			press = new Press(dim, null, x, y);
		} else if (line.kind() == Kind.TASK) {
			UUID id = drawn.get(dim).get(line.index()).id();
			if (layout.onRemove(x)) {
				cancelTask(dim, id);
			} else {
				press = new Press(dim, id, x, y);
			}
		}
	}

	/** Il cursore si è spostato: decide se la pressione è diventata un trascinamento. */
	private void move(double x, double y) {
		if (!dragging && press != null && press.task() != null
				&& (Math.abs(x - press.x()) > DRAG_SLOP_PX || Math.abs(y - press.y()) > DRAG_SLOP_PX)) {
			NavQueue q = queues == null ? null : queues.get(press.dim());
			NavTask t = q == null ? null : q.get(press.task());
			dragging = t != null && !target.get().busy(t);
		}
	}

	void release(double x, double y) {
		sync(); // la coda può essere avanzata dopo l'ultimo frame
		move(x, y);
		Press p = press;
		boolean drag = dragging;
		press = null;
		dragging = false;
		if (p == null || queues == null) {
			return;
		}
		if (drag) {
			drop(p, y);
		} else if (Math.abs(x - p.x()) <= DRAG_SLOP_PX && Math.abs(y - p.y()) <= DRAG_SLOP_PX) {
			click(p);
		}
	}

	private void click(Press p) {
		InsertPoint now = point(p.dim());
		if (p.task() == null) {
			clicked = null;
			setPoint(p.dim(), now.kind() == InsertPoint.Kind.START ? InsertPoint.END : InsertPoint.START);
			return;
		}
		long t = clock.getAsLong();
		if (p.task().equals(clicked) && t - clickedAt <= DOUBLE_CLICK_NANOS) {
			clicked = null;
			setPoint(p.dim(), beforeClick);
			NavTask task = queues.get(p.dim()).get(p.task());
			if (task != null) {
				show.accept(task);
			}
			return;
		}
		clicked = p.task();
		clickedAt = t;
		beforeClick = now;
		setPoint(p.dim(), now.isAfter(p.task()) ? InsertPoint.END : InsertPoint.after(p.task()));
	}

	/** Lascia l'azione trascinata dopo quella che nell'ultimo frame stava sopra la linea. */
	private void drop(Press p, double y) {
		NavQueue q = queues.get(p.dim());
		Section s = layout == null ? null : layout.section(p.dim());
		List<NavTask> shown = drawn.get(p.dim());
		if (q == null || s == null || shown == null) {
			return;
		}
		int index = layout.dropIndex(s, y);
		InsertPoint at = index == 0 ? InsertPoint.START
				: survivor(shown, q.tasks(), shown.get(index - 1).id());
		NavTask task = q.get(p.task());
		if (task != null) {
			target.get().move(task, at); // la testa può essere finita dopo l'ultimo frame: at è un'azione ancora in coda
		}
	}

	/** Annulla la pressione o il trascinamento. @return {@code true} se si stava trascinando */
	boolean cancelDrag() {
		boolean was = dragging;
		press = null;
		dragging = false;
		return was;
	}

	/** {@code Canc} sulla riga in {@code (x, y)}. @return {@code true} se era la riga di un'azione */
	boolean delete(double x, double y) {
		NavTask t = taskAt(x, y);
		if (t == null) {
			return false;
		}
		cancelTask(t.dim(), t.id());
		return true;
	}

	private void cancelTask(DimKey dim, UUID id) {
		NavQueue q = queues == null ? null : queues.get(dim);
		NavTask t = q == null ? null : q.get(id);
		if (t != null) { // può essere finita dopo l'ultimo frame
			target.get().cancel(t);
		}
	}

	// ------------------------------------------------------------------ disegno

	/**
	 * Disegna l'elenco: solo le righe visibili.
	 *
	 * @param playerDim la dimensione del giocatore, per il segno dell'azione in esecuzione
	 * @param mapTask   l'azione del goal sotto il cursore sulla mappa, da evidenziare; {@code null} se nessuna
	 * @param tooltips  {@code false} con un popup aperto o una selezione in corso
	 */
	void render(GuiCanvas g, Font font, @Nullable DimKey playerDim, @Nullable UUID mapTask, boolean tooltips,
			boolean hidden, double mx, double my, int screenW, int screenH) {
		GoalListLayout l = layout;
		if (l == null || queues == null) {
			return;
		}
		GoalTarget actions = target.get();
		MapTheme.panel(g, l.x(), l.y(), l.right(), l.bottom());
		Line hovered = tooltips && !dragging ? l.lineAt(mx, my) : null;
		g.enableScissor(l.x() + 1, l.y() + GoalListLayout.PAD, l.right() - 1, l.bottom() - GoalListLayout.PAD);
		for (int i = l.firstVisible(); i <= l.lastVisible(); i++) {
			Line line = l.line(i);
			int y = l.lineY(i);
			boolean over = line.equals(hovered);
			switch (line.kind()) {
				case HEADER -> g.drawString(font, fit(font, header(line.section()).getString(), textWidth(l)), left(l),
						y + 2, MapTheme.ACCENT, false);
				case EMPTY -> g.drawString(font, fit(font, text("teoe_map.goals.list.empty"), textWidth(l)), left(l),
						y + 2, MapTheme.TEXT_DISABLED, false);
				case START -> {
					if (over) {
						g.fill(l.x() + 1, y, l.right() - 1, y + GoalListLayout.ROW, HOVER);
					}
					g.drawString(font, fit(font, text("teoe_map.goals.list.start"), textWidth(l)), left(l), y + 2,
							MapTheme.TEXT_DISABLED, false);
				}
				case OMITTED -> g.drawString(font, fit(font, Component.translatable("teoe_map.goals.list.omitted",
						CoordText.of(omitted, false)).getString(), textWidth(l)), left(l), y + 2, MapTheme.TEXT_DISABLED,
						false);
				case TASK -> {
					NavTask t = drawn.get(line.section().dim()).get(line.index());
					boolean dragged = dragging && press != null && t.id().equals(press.task());
					if (dragged) {
						g.fill(l.x() + 1, y, l.right() - 1, y + GoalListLayout.ROW, DRAGGED);
					} else if (over || t.id().equals(mapTask)) {
						g.fill(l.x() + 1, y, l.right() - 1, y + GoalListLayout.ROW, HOVER);
					}
					task(g, font, l, t, line.index() + 1, running(line, playerDim), hidden, y,
							over && l.onRemove(mx), actions.busy(t));
				}
			}
		}
		for (Section s : l.sections()) {
			insertLine(g, l, s);
		}
		if (dragging && press != null) {
			Section s = l.section(press.dim());
			if (s != null) {
				int y = l.gapY(s, l.dropIndex(s, my));
				g.fill(l.x() + 1, y - 1, l.right() - 1, y + 1, MapTheme.TEXT);
			}
		}
		g.disableScissor();
		if (l.maxScroll() > 0) {
			scrollBar(g, l);
		}
		if (hovered != null) {
			tooltip(g, font, hovered, hidden, l.onRemove(mx), mx, my, screenW, screenH);
		}
	}

	/** Al posto dell'elenco, il motivo per cui non c'è. */
	static void renderReason(GuiCanvas g, Font font, String text, boolean left, int screenW, int top) {
		int w = font.width(text) + 8;
		int x = left ? GoalListLayout.MARGIN : screenW - GoalListLayout.MARGIN - w;
		MapTheme.panel(g, x, top, x + w, top + font.lineHeight + 6);
		g.drawString(font, text, x + 4, top + 4, MapTheme.TEXT_DIM, false);
	}

	private static int left(GoalListLayout l) {
		return l.x() + GoalListLayout.PAD + 1;
	}

	private static int textWidth(GoalListLayout l) {
		return l.w() - 2 * GoalListLayout.PAD - 2;
	}

	private static String text(String key) {
		return Component.translatable(key).getString();
	}

	private static Component header(Section s) {
		return Component.translatable("teoe_map.goals.list.header", Navigation.queueName(s.dim()), s.tasks());
	}

	private boolean running(Line line, @Nullable DimKey playerDim) {
		return line.index() == 0 && queues != null && queues.isRunning() && line.section().dim().equals(playerDim);
	}

	/**
	 * La riga di un'azione: colore, numero, segno dell'esecuzione, etichetta, goal rimasti e {@code ×}.
	 *
	 * @param busy c'è un comando in corso: riga attenuata, senza {@code ×}
	 */
	private static void task(GuiCanvas g, Font font, GoalListLayout l, NavTask t, int number, boolean running,
			boolean hidden, int y, boolean onRemove, boolean busy) {
		int x = left(l);
		g.fill(x, y + 3, x + 6, y + 9, NavLayer.borderOf(t));
		g.fill(x + 1, y + 4, x + 5, y + 8, NavLayer.colorOf(t));
		x += 9;
		String n = CoordText.of(number, false);
		g.drawString(font, n, x, y + 2, MapTheme.TEXT_DIM, false);
		x += font.width(n) + 4;
		if (running) {
			for (int i = 0; i < 4; i++) { // triangolo del play
				g.fill(x + i, y + 2 + i, x + i + 1, y + 9 - i, MapTheme.ACCENT);
			}
			x += 6;
		}
		int right = l.right() - GoalListLayout.PAD - GoalListLayout.REMOVE_WIDTH;
		if (!busy) {
			int rx = right + (GoalListLayout.REMOVE_WIDTH - 5) / 2;
			int color = onRemove ? REMOVE_HOVER : MapTheme.TEXT_DISABLED;
			for (int i = 0; i < 5; i++) {
				g.fill(rx + i, y + 4 + i, rx + i + 1, y + 5 + i, color);
				g.fill(rx + i, y + 8 - i, rx + i + 1, y + 9 - i, color);
			}
		}
		if (t.waypoints().size() > 1) {
			String goals = CoordText.of(t.remainingGoals(), false);
			right -= font.width(goals) + 2;
			g.drawString(font, goals, right, y + 2, busy ? MapTheme.TEXT_DISABLED : MapTheme.TEXT_DIM, false);
		}
		g.drawString(font, fit(font, Navigation.shownLabel(t, hidden), right - 3 - x), x, y + 2,
				busy ? MapTheme.TEXT_DISABLED : MapTheme.TEXT, false);
	}

	/** Il punto d'inserimento della sezione: una linea d'accento, solo se non è in fondo. */
	private void insertLine(GuiCanvas g, GoalListLayout l, Section s) {
		InsertPoint p = points.get(s.dim());
		if (p == null || s.tasks() == 0) {
			return;
		}
		int index = 0;
		if (p.kind() == InsertPoint.Kind.AFTER) {
			List<NavTask> tasks = drawn.get(s.dim());
			int first = l.firstVisible() - s.lineOf(0); // solo le righe visibili: la coda può avere migliaia di azioni
			int last = Math.min(tasks.size() - 1, l.lastVisible() - s.lineOf(0));
			int i = Math.max(0, first);
			while (i <= last && !p.isAfter(tasks.get(i).id())) {
				i++;
			}
			if (i > last) {
				return;
			}
			index = i + 1;
		}
		int y = l.gapY(s, index);
		g.fill(l.x() + 1, y - 1, l.right() - 1, y, MapTheme.ACCENT);
		g.fill(l.x() + 1, y - 2, l.x() + 3, y + 1, MapTheme.ACCENT);
	}

	private static void scrollBar(GuiCanvas g, GoalListLayout l) {
		int track = l.h() - 2 * GoalListLayout.PAD;
		int size = Math.max(6, (int) ((long) track * track / (track + l.maxScroll())));
		int y = l.y() + GoalListLayout.PAD + (int) ((long) (track - size) * l.scroll() / l.maxScroll());
		g.fill(l.right() - 2, y, l.right() - 1, y + size, MapTheme.TEXT_DIM);
	}

	private void tooltip(GuiCanvas g, Font font, Line line, boolean hidden, boolean onRemove, double mx, double my,
			int w, int h) {
		List<String> lines = new ArrayList<>(2);
		if (line.kind() == Kind.START) {
			lines.add(text("teoe_map.goals.list.start.tooltip"));
		} else if (line.kind() == Kind.TASK) {
			NavTask t = drawn.get(line.section().dim()).get(line.index());
			if (onRemove) {
				lines.add(text("teoe_map.action.nav_cancel_task"));
			} else {
				lines.add(Navigation.shownLabel(t, hidden));
				if (t.waypoints().size() > 1) {
					lines.add(Component.translatable("teoe_map.goals.list.remaining",
							CoordText.of(t.remainingGoals(), false), CoordText.of(t.waypoints().size(), false)).getString());
				}
			}
		}
		if (!lines.isEmpty()) {
			NavLayer.drawTooltip(g, font, lines, mx, my, w, h);
		}
	}

	/** {@code text} tagliato con "…" se è più largo di {@code width} px. */
	static String fit(Font font, String text, int width) {
		if (font.width(text) <= width) {
			return text;
		}
		String dots = "…";
		return font.plainSubstrByWidth(text, Math.max(0, width - font.width(dots))) + dots;
	}
}
