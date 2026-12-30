package com.teoe.map.config;

import com.teoe.map.compat.Client;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.compat.Widgets;
import com.teoe.map.config.ConfigEntries.Action;
import com.teoe.map.config.ConfigEntries.BoolEntry;
import com.teoe.map.config.ConfigEntries.Category;
import com.teoe.map.config.ConfigEntries.ColorEntry;
import com.teoe.map.config.ConfigEntries.Draft;
import com.teoe.map.config.ConfigEntries.Entry;
import com.teoe.map.config.ConfigEntries.EnumEntry;
import com.teoe.map.config.ConfigEntries.Group;
import com.teoe.map.config.ConfigEntries.Joined;
import com.teoe.map.config.ConfigEntries.Key;
import com.teoe.map.config.ConfigEntries.Label;
import com.teoe.map.config.ConfigEntries.Node;
import com.teoe.map.config.ConfigEntries.Note;
import com.teoe.map.config.ConfigEntries.SliderEntry;
import com.teoe.map.config.ConfigEntries.StatusLine;
import com.teoe.map.config.ConfigEntries.TextEntry;
import com.teoe.map.config.ConfigEntries.TextFieldEntry;
import com.teoe.map.importer.XaeroImportScreen;
import com.teoe.map.link.LinkStatus;
import com.teoe.map.render.MapTheme;
import com.teoe.map.session.ConsoleBinding;
import com.teoe.map.session.LinkBinding;
import com.teoe.map.view.MapController;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

import org.jetbrains.annotations.Nullable;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * La schermata di config della mod (WP-76), senza Cloth Config: in alto il titolo e una riga di schede (una per
 * categoria di {@link ConfigEntries}, a capo se non stanno), sotto una lista che scorre con una riga per voce (nome a
 * sinistra, controllo a destra, bottone del ripristino del default attivo solo se il valore non è il default), i
 * gruppi come righe d'intestazione chiudibili (▸/▾), in basso <i>Fatto</i> e <i>Annulla</i>.
 * <p>
 * I controlli lavorano su una {@link Draft bozza} (copia della config): <i>Fatto</i> copia i valori in
 * {@link TeoeMapConfig#get()} e chiama {@link TeoeMapConfig#save()}, che applica tutto subito; <i>Annulla</i> e
 * {@code ESC} chiudono senza cambiare nulla. Un campo con un testo non valido ha il bordo e il testo rossi e blocca
 * <i>Fatto</i>.
 * <p>
 * Si apre dal bottone della mappa ({@link #forMap()}: chiude la mappa, alla chiusura la riapre com'era con
 * {@link MapController#resume()}) o da Mod Menu ({@link #create(Screen)}: alla chiusura si torna alla schermata di Mod
 * Menu). Il gioco non va in pausa.
 * <p>
 * Grafica: fondo della lista e accento dal tema della mappa ({@link MapTheme}), widget di Minecraft. Lo scorrimento è
 * a righe intere: una riga che non sta tutta nella lista non si mostra. Solo render thread.
 * <p>
 * WP-90: una voce con una condizione di visibilità ({@link Entry#isShown}) ha una riga solo se la condizione è vera
 * sulla bozza; un gruppo senza voci visibili non ha riga. Quando un cambio della bozza cambia le voci visibili della
 * scheda, le righe si ricostruiscono all'inizio del frame dopo (non dentro il click: il contenitore di Minecraft mette
 * il fuoco sul widget cliccato dopo la sua azione), con i gruppi aperti e lo scorrimento di prima e il fuoco sul
 * controllo nuovo della stessa voce.
 * <p>
 * WP-117: la scheda <i>Condivisione</i> ha in cima una riga di stato ({@link StatusLine}) ricalcolata a ogni frame
 * dallo stato della condivisione ({@link LinkBinding#statusLine()}, config salvata, non la bozza), un campo di testo
 * mascherato per il token (asterischi tranne mentre lo si modifica) e il bottone che genera un token nella bozza e lo
 * copia negli appunti. WP-134: il suo gruppo <i>Console web</i> ha una riga di stato
 * ({@link ConsoleBinding#statusLine()}) e il bottone che chiude gli accessi.
 */
public final class ConfigScreen extends Screen {
	/** Larghezza massima della lista. */
	static final int LIST_MAX_WIDTH = 440;
	private static final int SIDE = 8;
	private static final int PAD = 6;
	private static final int ROW = 22;
	private static final int WIDGET = 20;
	private static final int CONTROL_WIDTH = 120;
	private static final int RESET_WIDTH = 20;
	private static final int GAP = 4;
	private static final int INDENT = 8;
	private static final int SWATCH = 14;
	private static final int TAB_GAP = 2;
	private static final int FOOTER = 32;
	private static final int TEXT_ERROR = 0xFFFF5555;
	private static final int CHECKER_LIGHT = 0xFFFFFFFF;
	private static final int CHECKER_DARK = 0xFFA0A0A0;

	private final @Nullable Screen parent;
	private final boolean fromMap;
	private final Draft draft = new Draft(TeoeMapConfig.get());
	private final Map<Group, Boolean> expanded = new IdentityHashMap<>();
	private final List<Row> rows = new ArrayList<>();
	private final List<Button> tabs = new ArrayList<>();
	private int tab;
	private int scroll;
	private int listX;
	private int listW;
	private int listTop;
	private int listBottom;
	private int contentHeight;
	private Button doneButton;
	/** Le voci visibili della scheda all'ultima costruzione delle righe (WP-90). */
	private List<Entry<?>> visibleEntries = List.of();
	/** Un cambio della bozza ha cambiato le voci visibili: righe da ricostruire al prossimo frame (WP-90). */
	private boolean rebuildPending;

	/** Una riga della lista: i suoi widget con la distanza dall'alto della riga. */
	private static final class Row {
		final int y;
		final int height;
		final List<AbstractWidget> widgets = new ArrayList<>();
		final List<Integer> offsets = new ArrayList<>();
		@Nullable Entry<?> entry;
		@Nullable AbstractWidget control;
		@Nullable Button reset;
		@Nullable EditBox field;
		@Nullable ColorEntry color;
		@Nullable List<FormattedCharSequence> lines;
		/** WP-117: la riga di stato e il suo ultimo testo (si aggiorna solo quando cambia). */
		@Nullable StringWidget status;
		@Nullable String statusId;
		LinkStatus.@Nullable Line statusLine;
		/** WP-134: il bottone di un {@link Action}, da accendere e spegnere mentre la schermata è aperta. */
		@Nullable Action action;
		@Nullable Button actionButton;
		int lineX;
		int top;
		boolean shown;

		Row(int y, int height) {
			this.y = y;
			this.height = height;
		}

		<W extends AbstractWidget> W add(W w, int offset) {
			widgets.add(w);
			offsets.add(offset);
			return w;
		}
	}

	private ConfigScreen(@Nullable Screen parent, boolean fromMap) {
		super(Component.translatable(ConfigEntries.KEY + "title"));
		this.parent = parent;
		this.fromMap = fromMap;
		for (Category c : ConfigEntries.categories()) {
			for (Node n : c.nodes()) {
				if (n instanceof Group g) {
					expanded.put(g, g.expanded());
				}
			}
		}
	}

	/** La schermata aperta dal bottone della mappa: alla chiusura la mappa si riapre com'era. */
	public static ConfigScreen forMap() {
		return new ConfigScreen(null, true);
	}

	/** La schermata aperta da Mod Menu: alla chiusura si torna a {@code parent}. */
	public static ConfigScreen create(@Nullable Screen parent) {
		return new ConfigScreen(parent, false);
	}

	/** Un {@link Label} del modello come testo di Minecraft. */
	static Component text(Label label) {
		return switch (label) {
			case Key k -> Component.translatable(k.key(), k.args().toArray());
			case Joined j -> {
				MutableComponent out = Component.empty();
				for (int i = 0; i < j.parts().size(); i++) {
					if (i > 0) {
						out.append(j.separator());
					}
					out.append(text(j.parts().get(i)));
				}
				yield out;
			}
		};
	}

	@Override
	protected void init() {
		rows.clear();
		tabs.clear();
		listW = Math.min(LIST_MAX_WIDTH, width - 2 * SIDE);
		listX = (width - listW) / 2;
		int y = initTabs(20);
		listTop = y + 4;
		listBottom = Math.max(listTop, height - FOOTER - 2);

		Category cat = ConfigEntries.categories().get(tab);
		visibleEntries = visibleEntries(cat);
		rebuildPending = false;
		int cy = 2;
		for (Node n : cat.nodes()) {
			cy = addNode(n, cy, 0);
		}
		contentHeight = cy + 2;

		int bw = 100;
		doneButton = addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> applyAndClose())
				.bounds(width / 2 - bw - 2, height - FOOTER + 6, bw, WIDGET).build());
		addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
				.bounds(width / 2 + 2, height - FOOTER + 6, bw, WIDGET).build());
		scroll = Math.clamp(scroll, 0, maxScroll());
		layoutRows();
		updateDone();
	}

	/** Le schede, centrate, a capo quando non stanno; restituisce la {@code y} sotto l'ultima riga. */
	private int initTabs(int top) {
		List<Category> cats = ConfigEntries.categories();
		int avail = width - 2 * SIDE;
		List<List<Integer>> lines = new ArrayList<>();
		List<Integer> widths = new ArrayList<>();
		List<Integer> line = new ArrayList<>();
		int lineW = 0;
		for (int i = 0; i < cats.size(); i++) {
			int w = font.width(text(cats.get(i).title())) + 16;
			widths.add(w);
			int next = line.isEmpty() ? w : lineW + TAB_GAP + w;
			if (!line.isEmpty() && next > avail) {
				lines.add(line);
				line = new ArrayList<>();
				next = w;
			}
			line.add(i);
			lineW = next;
		}
		lines.add(line);
		int y = top;
		for (List<Integer> l : lines) {
			int total = -TAB_GAP;
			for (int i : l) {
				total += widths.get(i) + TAB_GAP;
			}
			int x = (width - total) / 2;
			for (int i : l) {
				int index = i;
				Button b = addRenderableWidget(Button.builder(text(cats.get(i).title()), btn -> selectTab(index))
						.bounds(x, y, widths.get(i), WIDGET).build());
				b.active = i != tab;
				tabs.add(b);
				x += widths.get(i) + TAB_GAP;
			}
			y += WIDGET + TAB_GAP;
		}
		return y;
	}

	private void selectTab(int index) {
		tab = index;
		scroll = 0;
		rebuildWidgets();
	}

	/** Aggiunge le righe di {@code n} a partire da {@code y} (nella lista); restituisce la {@code y} dopo. */
	private int addNode(Node n, int y, int indent) {
		return switch (n) {
			case Note note -> {
				int w = listW - 2 * PAD - indent;
				List<FormattedCharSequence> lines = font.split(text(note.text()), w);
				Row row = new Row(y, lines.size() * (font.lineHeight + 1) + 4);
				row.lines = lines;
				row.lineX = listX + PAD + indent;
				rows.add(row);
				yield y + row.height;
			}
			case Group g -> {
				List<Entry<?>> shown = g.shownEntries(draft.work());
				if (shown.isEmpty()) {
					yield y; // WP-90: un gruppo senza voci visibili non c'è
				}
				boolean open = expanded.getOrDefault(g, g.expanded());
				Row row = new Row(y, ROW);
				Component title = Component.literal(open ? "▾ " : "▸ ").append(text(g.title()));
				Button.Builder b = Button.builder(title, btn -> toggleGroup(g))
						.bounds(listX + PAD + indent, 0, listW - 2 * PAD - indent, WIDGET);
				if (g.tooltip() != null) {
					b.tooltip(Tooltip.create(text(g.tooltip())));
				}
				row.add(addRenderableWidget(b.build()), 1);
				rows.add(row);
				int next = y + ROW;
				if (open) {
					for (Node child : g.nodes()) { // le voci nascoste non danno righe
						next = addNode(child, next, indent + INDENT);
					}
				}
				yield next;
			}
			case Entry<?> e -> {
				if (!draft.isShown(e)) {
					yield y; // WP-90: voce nascosta, nessuna riga
				}
				addEntry(e, y, indent);
				yield y + ROW;
			}
			case Action a -> {
				if (!a.shown().test(draft.work())) {
					yield y; // WP-155
				}
				addAction(a, y, indent);
				yield y + ROW;
			}
			case StatusLine st -> {
				addStatus(st, y, indent);
				yield y + ROW;
			}
		};
	}

	/** WP-117: la riga di stato, un testo largo quanto la lista aggiornato a ogni frame ({@link #updateStatus}). */
	private void addStatus(StatusLine st, int y, int indent) {
		Row row = new Row(y, ROW);
		int w = listW - 2 * PAD - indent;
		StringWidget label = new StringWidget(listX + PAD + indent, 0, w, WIDGET, Component.empty(), font);
		label.setMaxWidth(w);
		row.status = row.add(addRenderableWidget(label), 1);
		row.statusId = st.id();
		rows.add(row);
		updateStatus(row);
	}

	/** Il testo della riga di stato adesso; cambia il widget solo se è cambiato. */
	private void updateStatus(Row row) {
		if (row.status == null || row.statusId == null) {
			return;
		}
		LinkStatus.Line line = switch (row.statusId) {
			case ConfigEntries.LINK_STATUS -> LinkBinding.statusLine();
			case ConfigEntries.CONSOLE_STATUS -> ConsoleBinding.statusLine();
			default -> null;
		};
		if (line == null || line.equals(row.statusLine)) {
			return;
		}
		row.statusLine = line;
		MutableComponent msg = statusText(line.text()).copy();
		switch (line.tone()) {
			case OK -> msg.withStyle(ChatFormatting.GREEN);
			case ERROR -> msg.withStyle(ChatFormatting.RED);
			case NEUTRAL -> {
			}
		}
		row.status.setMessage(msg);
		// il tooltip: i giocatori della stanza, altrimenti il testo intero (se la riga è tagliata)
		row.status.setTooltip(Tooltip.create(line.tooltip().isEmpty() ? msg
				: Component.literal(String.join("\n", line.tooltip()))));
	}

	/** Un {@link LinkStatus.Text} come testo di Minecraft (gli argomenti {@code Text} tradotti anche loro). */
	static Component statusText(LinkStatus.Text t) {
		Object[] args = new Object[t.args().size()];
		for (int i = 0; i < args.length; i++) {
			Object a = t.args().get(i);
			args[i] = a instanceof LinkStatus.Text inner ? statusText(inner) : a;
		}
		return Component.translatable(t.key(), args);
	}

	/**
	 * WP-98: la riga di un {@link Action}, un bottone largo quanto la lista. Spento quando l'azione non si può fare
	 * (l'import di XaeroPlus fuori da un mondo), con il tooltip che dice perché. La schermata aperta torna qui alla
	 * chiusura: bozza, scheda e scorrimento restano (questa istanza).
	 */
	private void addAction(Action a, int y, int indent) {
		Row row = new Row(y, ROW);
		Button b = Button.builder(text(a.title()), btn -> openAction(a))
				.bounds(listX + PAD + indent, 0, listW - 2 * PAD - indent, WIDGET).build();
		row.action = a;
		row.actionButton = row.add(addRenderableWidget(b), 1);
		setActionAvailable(b, a, actionAvailable(a));
		rows.add(row);
	}

	private static void setActionAvailable(Button b, Action a, boolean available) {
		b.active = available;
		b.setTooltip(Tooltip.create(text(available ? a.tooltip() : a.unavailableTooltip())));
	}

	/** WP-134: un'azione può diventare possibile o impossibile a schermata aperta (es. gli accessi alla console). */
	private static void updateAction(Row row) {
		if (row.action != null && row.actionButton != null) {
			boolean available = actionAvailable(row.action);
			if (available != row.actionButton.active) {
				setActionAvailable(row.actionButton, row.action, available);
			}
		}
	}

	private static boolean actionAvailable(Action a) {
		return switch (a.id()) {
			case ConfigEntries.IMPORT_XAEROPLUS -> XaeroImportScreen.available();
			case ConfigEntries.LINK_GENERATE_TOKEN -> true;
			case ConfigEntries.CONSOLE_CLOSE_SESSIONS -> ConsoleBinding.sessions() > 0;
			default -> false;
		};
	}

	private void openAction(Action a) {
		if (ConfigEntries.IMPORT_XAEROPLUS.equals(a.id()) && XaeroImportScreen.available()) {
			Client.setScreen(XaeroImportScreen.create(this));
		} else if (ConfigEntries.LINK_GENERATE_TOKEN.equals(a.id())) {
			// WP-117: il token nuovo va nella bozza (si salva con Fatto) e negli appunti, per le altre istanze
			String token = ConfigEntries.generateToken(draft, new SecureRandom());
			Minecraft.getInstance().keyboardHandler.setClipboard(token);
			rebuildWidgets();
			updateDone();
		} else if (ConfigEntries.CONSOLE_CLOSE_SESSIONS.equals(a.id())) {
			ConsoleBinding.closeSessions();
		}
	}

	private void toggleGroup(Group g) {
		expanded.put(g, !expanded.getOrDefault(g, g.expanded()));
		rebuildWidgets();
	}

	/** La riga di una voce: nome, controllo, ripristino. */
	private void addEntry(Entry<?> e, int y, int indent) {
		Row row = new Row(y, ROW);
		row.entry = e;
		int resetX = listX + listW - PAD - RESET_WIDTH;
		int controlX = resetX - GAP - CONTROL_WIDTH;
		int nameX = listX + PAD + indent;
		int nameW = Math.max(10, controlX - GAP - nameX);

		Component name = text(e.name());
		// WP-83: una voce che adesso non si può cambiare ha il controllo spento e il tooltip che dice perché
		boolean available = e.isAvailable();
		@Nullable Tooltip tip = tooltip(available ? e.tooltip() : e.unavailableTooltip(), name, nameW);
		StringWidget label = new StringWidget(nameX, 0, nameW, WIDGET, name, font);
		label.setMaxWidth(nameW);
		if (tip != null) {
			label.setTooltip(tip);
		}
		row.add(addRenderableWidget(label), 1);

		AbstractWidget control = switch (e) {
			case BoolEntry b -> CycleButton.onOffBuilder(draft.get(b))
					.displayOnlyValue()
					.withTooltip(v -> tip)
					.create(controlX, 0, CONTROL_WIDTH, WIDGET, name, (btn, v) -> {
						draft.set(b, v);
						changed(row);
					});
			case EnumEntry<?> en -> enumButton(en, controlX, name, tip, row);
			case ConfigEntries.IntEntry i when i.kind() == ConfigEntries.Kind.INT_SLIDER ->
					slider(i, controlX, CONTROL_WIDTH, row);
			case ConfigEntries.PercentEntry p -> slider(p, controlX, CONTROL_WIDTH, row);
			case ColorEntry c -> {
				row.color = c;
				yield textField(c, c, controlX + SWATCH + GAP, CONTROL_WIDTH - SWATCH - GAP, name, row);
			}
			case ConfigEntries.IntEntry i -> textField(i, i, controlX, CONTROL_WIDTH, name, row);
			case ConfigEntries.DoubleEntry d -> textField(d, d, controlX, CONTROL_WIDTH, name, row);
			case ConfigEntries.LongEntry l -> textField(l, l, controlX, CONTROL_WIDTH, name, row);
			case TextFieldEntry t -> textField(t, t, controlX, CONTROL_WIDTH, name, row);
		};
		if (tip != null && !(control instanceof CycleButton<?>)) {
			control.setTooltip(tip);
		}
		control.active = available;
		row.control = row.add(addRenderableWidget(control), 1);

		Button reset = Button.builder(Component.literal("↺"), b -> {
					draft.reset(e);
					rebuildWidgets();
				})
				.tooltip(Tooltip.create(Component.translatable(ConfigEntries.KEY + "reset")))
				.bounds(resetX, 0, RESET_WIDTH, WIDGET).build();
		row.reset = row.add(addRenderableWidget(reset), 1);
		reset.active = !draft.isDefault(e);
		rows.add(row);
	}

	/** Il tooltip della voce: la descrizione {@code label} e, se il nome non sta nella riga, il nome intero sopra. */
	private @Nullable Tooltip tooltip(@Nullable Label label, Component name, int nameW) {
		boolean clipped = font.width(name) > nameW;
		Component desc = label == null ? null : text(label);
		if (desc == null && !clipped) {
			return null;
		}
		if (desc == null) {
			return Tooltip.create(name);
		}
		return Tooltip.create(clipped ? Component.empty().append(name).append("\n").append(desc) : desc);
	}

	private <E extends Enum<E>> CycleButton<E> enumButton(EnumEntry<E> e, int x, Component name, @Nullable Tooltip tip,
			Row row) {
		return CycleButton.<E>builder(v -> text(e.valueName(v)), draft.get(e))
				.withValues(e.values())
				.displayOnlyValue()
				.withTooltip(v -> tip)
				.create(x, 0, CONTROL_WIDTH, WIDGET, name, (btn, v) -> {
					draft.set(e, v);
					changed(row);
				});
	}

	private ConfigSlider slider(SliderEntry e, int x, int w, Row row) {
		return new ConfigSlider(x, 0, w, WIDGET, e, draft, () -> changed(row));
	}

	private EditBox textField(Entry<?> e, TextEntry t, int x, int w, Component name, Row row) {
		EditBox box = Widgets.filteredBox(font, x, 0, w, WIDGET, name, ch -> t.allowed((char) ch));
		box.setMaxLength(t.maxLength());
		if (t.masked()) {
			// WP-117: asterischi (non più larghi delle lettere) tranne mentre si modifica il campo
			box.addFormatter((text, offset) -> box.isFocused() ? null
					: FormattedCharSequence.forward("*".repeat(text.length()), Style.EMPTY));
		}
		box.setValue(draft.text(t));
		box.setTextColor(draft.isValid(e) ? EditBox.DEFAULT_TEXT_COLOR : TEXT_ERROR);
		box.setResponder(s -> {
			boolean ok = draft.setText(t, s);
			box.setTextColor(ok ? EditBox.DEFAULT_TEXT_COLOR : TEXT_ERROR);
			changed(row);
		});
		row.field = box;
		return box;
	}

	/**
	 * Un valore della riga è cambiato: ripristino e <i>Fatto</i>; se cambiano le voci visibili della scheda (WP-90) le
	 * righe si ricostruiscono al prossimo frame ({@link #applyPendingRebuild}).
	 */
	private void changed(Row row) {
		if (row.reset != null && row.entry != null) {
			row.reset.active = !draft.isDefault(row.entry);
		}
		if (!visibleEntries(ConfigEntries.categories().get(tab)).equals(visibleEntries)) {
			rebuildPending = true;
		}
		updateDone();
	}

	/** Le voci della categoria visibili con la bozza, anche quelle dei gruppi chiusi, in ordine (WP-90). */
	private List<Entry<?>> visibleEntries(Category cat) {
		List<Entry<?>> out = new ArrayList<>();
		for (Entry<?> e : cat.entries()) {
			if (draft.isShown(e)) {
				out.add(e);
			}
		}
		return out;
	}

	/**
	 * WP-90: ricostruisce le righe se le voci visibili sono cambiate, prima di disegnare (dal fondo o dai widget, chi
	 * viene prima nel frame). Gruppi aperti e scorrimento
	 * restano (lo scorrimento riportato nel nuovo massimo); il fuoco, se era sul controllo o sul ripristino di una voce,
	 * passa al widget nuovo della stessa voce.
	 */
	private void applyPendingRebuild() {
		if (!rebuildPending) {
			return;
		}
		GuiEventListener focused = getFocused();
		@Nullable Entry<?> focusEntry = null;
		boolean focusReset = false;
		for (Row row : rows) {
			if (row.entry != null && focused != null && (row.control == focused || row.reset == focused)) {
				focusEntry = row.entry;
				focusReset = row.reset == focused;
			}
		}
		rebuildWidgets();
		if (focusEntry == null) {
			return;
		}
		for (Row row : rows) {
			if (row.entry == focusEntry) {
				AbstractWidget w = focusReset ? row.reset : row.control;
				if (w != null && row.shown) {
					setFocused(w);
				}
			}
		}
	}

	private void updateDone() {
		if (doneButton != null) {
			doneButton.active = draft.canApply();
		}
	}

	private int maxScroll() {
		return Math.max(0, contentHeight - (listBottom - listTop));
	}

	/** Mette i widget delle righe alla loro altezza, nascondendo le righe che non stanno tutte nella lista. */
	private void layoutRows() {
		for (Row row : rows) {
			row.top = listTop + row.y - scroll;
			row.shown = row.top >= listTop && row.top + row.height <= listBottom;
			for (int i = 0; i < row.widgets.size(); i++) {
				AbstractWidget w = row.widgets.get(i);
				w.setY(row.top + row.offsets.get(i));
				w.visible = row.shown;
			}
		}
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (mouseX >= listX && mouseX < listX + listW && mouseY >= listTop && mouseY < listBottom) {
			int next = Math.clamp(scroll - (int) Math.round(scrollY * ROW), 0, maxScroll());
			if (next != scroll) {
				scroll = next;
				layoutRows();
			}
			return true; // la rotellina non cambia i bottoni a ciclo sotto il cursore
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	private void applyAndClose() {
		if (!draft.canApply()) {
			return;
		}
		draft.applyTo(TeoeMapConfig.get());
		TeoeMapConfig.save();
		close();
	}

	/** <i>Annulla</i> e {@code ESC}: chiude senza cambiare la config. */
	@Override
	public void onClose() {
		close();
	}

	private void close() {
		if (fromMap) {
			Client.setScreen(null);
			MapController.get().resume();
		} else {
			Client.setScreen(parent);
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	//? if >=26.1 {
	/*@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		applyPendingRebuild();
		super.extractBackground(graphics, mouseX, mouseY, delta);
		drawBackground(new GuiCanvas(graphics));
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		applyPendingRebuild();
		updateStatusRows();
		super.extractRenderState(graphics, mouseX, mouseY, delta);
		draw(new GuiCanvas(graphics));
	}
	*///?} else {
	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		applyPendingRebuild();
		super.renderBackground(graphics, mouseX, mouseY, delta);
		drawBackground(new GuiCanvas(graphics));
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		applyPendingRebuild();
		updateStatusRows();
		super.render(graphics, mouseX, mouseY, delta);
		draw(new GuiCanvas(graphics));
	}
	//?}

	/** WP-117: le righe di stato (e dal WP-134 i bottoni) si ricalcolano a ogni frame (cambiano solo i widget il cui testo è cambiato). */
	private void updateStatusRows() {
		for (Row row : rows) {
			updateStatus(row);
			updateAction(row);
		}
	}

	/** Sotto i widget: il pannello del tema dietro la lista, la barra di scorrimento, l'accento sotto la scheda attiva. */
	private void drawBackground(GuiCanvas g) {
		MapTheme.panel(g, listX, listTop - 2, listX + listW, listBottom + 2);
		int view = listBottom - listTop;
		if (contentHeight > view && view > 0) {
			int x0 = listX + listW - 4;
			int thumb = Math.max(8, view * view / contentHeight);
			int y0 = listTop + (int) ((long) scroll * (view - thumb) / maxScroll());
			g.fill(x0, listTop, x0 + 2, listBottom, MapTheme.BORDER);
			g.fill(x0, y0, x0 + 2, y0 + thumb, MapTheme.ACCENT);
		}
		if (tab < tabs.size()) {
			Button t = tabs.get(tab);
			g.fill(t.getX() + 2, t.getY() + WIDGET, t.getX() + t.getWidth() - 2, t.getY() + WIDGET + 1, MapTheme.ACCENT);
		}
	}

	/** Sopra i widget: titolo, note, quadratini dei colori, bordo rosso dei campi non validi. */
	private void draw(GuiCanvas g) {
		g.drawCenteredString(font, title, width / 2, 6, MapTheme.TEXT);
		for (Row row : rows) {
			if (!row.shown) {
				continue;
			}
			if (row.lines != null) {
				int y = row.top + 2;
				for (FormattedCharSequence line : row.lines) {
					g.drawString(font, line, row.lineX, y, MapTheme.TEXT_DIM);
					y += font.lineHeight + 1;
				}
			}
			if (row.color != null && row.field != null) {
				int x = row.field.getX() - GAP - SWATCH;
				int y = row.field.getY() + (WIDGET - SWATCH) / 2;
				drawSwatch(g, x, y, draft.get(row.color));
			}
			if (row.field != null && row.entry != null && !draft.isValid(row.entry)) {
				EditBox f = row.field;
				g.renderOutline(f.getX() - 1, f.getY() - 1, f.getWidth() + 2, f.getHeight() + 2, TEXT_ERROR);
			}
		}
	}

	/** Il quadratino di un colore ARGB sopra una scacchiera (così si vede l'alpha), col bordo del tema. */
	private static void drawSwatch(GuiCanvas g, int x, int y, int argb) {
		int half = SWATCH / 2;
		g.fill(x, y, x + SWATCH, y + SWATCH, CHECKER_LIGHT);
		g.fill(x + half, y, x + SWATCH, y + half, CHECKER_DARK);
		g.fill(x, y + half, x + half, y + SWATCH, CHECKER_DARK);
		g.fill(x, y, x + SWATCH, y + SWATCH, argb);
		g.renderOutline(x - 1, y - 1, SWATCH + 2, SWATCH + 2, MapTheme.BORDER);
	}
}
