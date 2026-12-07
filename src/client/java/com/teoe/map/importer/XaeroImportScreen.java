package com.teoe.map.importer;

import com.teoe.map.compat.Client;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.CellState;
import com.teoe.map.core.WorldId;
import com.teoe.map.importer.ImportRunner.DimResult;
import com.teoe.map.importer.ImportRunner.Phase;
import com.teoe.map.importer.ImportRunner.Progress;
import com.teoe.map.importer.ImportRunner.Result;
import com.teoe.map.importer.XaeroPlusSource.Database;
import com.teoe.map.importer.XaeroPlusSource.Folder;
import com.teoe.map.render.MapTheme;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;
import com.teoe.map.view.ViewManager;

import net.minecraft.client.Minecraft;
//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;

import org.jetbrains.annotations.Nullable;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * La finestra <i>Importa da XaeroPlus</i> (WP-98), aperta dal bottone della scheda Mappa della config
 * ({@code ConfigScreen}); alla chiusura si torna lì con la bozza intatta.
 * <p>
 * <b>Sorgente:</b> le cartelle di {@code <gameDir>/XaeroWorldMap/} con almeno un database (elencate sul thread di IO
 * all'apertura), preselezionata quella del server attuale ({@link XaeroPlusSource#bestMatch}); sotto, un campo per un
 * percorso qualsiasi (validato sul thread di IO a ogni modifica), che se non è vuoto vale al posto della lista.
 * <b>Destinazione:</b> il mondo della sessione attuale. <b>Opzioni:</b> un interruttore per database (spento e fermo
 * se il database non c'è) e la copia di backup.
 * <p>
 * <i>Importa</i> avvia l'import ({@link ImportController}); la finestra mostra l'avanzamento e, alla fine, il
 * riepilogo per dimensione. Chiusa durante l'import, l'import continua: riaperta lo mostra. Il gioco non va in pausa.
 * Solo main/render thread; l'IO (elenco e validazione delle cartelle) è sul thread di IO.
 */
public final class XaeroImportScreen extends Screen {
	private static final int MAX_WIDTH = 360;
	private static final int ROW = 22;
	private static final int WIDGET = 20;
	private static final int LINE = 10;
	private static final int MAX_LIST_ROWS = 4;
	private static final int FOOTER = 30;
	private static final int TEXT_ERROR = 0xFFFF5555;
	private static final int TEXT_WARNING = 0xFFFFD54F;

	private final Screen parent;
	private final @Nullable WorldId world;
	private final Path gameDir;

	/** Le cartelle di XaeroWorldMap; {@code null} finché il thread di IO non le ha elencate. */
	private @Nullable List<Folder> folders;
	private @Nullable Folder selected;
	private String customText = "";
	/** Il risultato della validazione di {@link #customText}; {@link #customChecked} falso finché è in corso. */
	private @Nullable Folder custom;
	private boolean customChecked;
	private int customGeneration;
	private final Set<Database> chosen = EnumSet.allOf(Database.class);
	private boolean backup = true;
	private int listScroll;

	// layout
	private int left;
	private int w;
	private int listTop;
	private int listRows;
	private int pathTop;
	private int optionsTop;
	private int statusTop;
	private EditBox pathBox;
	private final List<Button> folderButtons = new ArrayList<>();
	private final Map<Database, CycleButton<Boolean>> dbButtons = new EnumMap<>(Database.class);
	private CycleButton<Boolean> backupButton;
	private Button importButton;
	private Button stopButton;

	private XaeroImportScreen(Screen parent, @Nullable WorldId world, @Nullable String serverName) {
		super(Component.translatable("teoe_map.import.title"));
		this.parent = parent;
		this.world = world;
		this.gameDir = Minecraft.getInstance().gameDirectory.toPath();
		Path xaero = gameDir.resolve(XaeroPlusSource.XAERO_FOLDER);
		Minecraft mc = Minecraft.getInstance();
		SessionManager.io().submit(() -> {
			List<Folder> list = XaeroPlusSource.list(xaero);
			String match = world == null ? null
					: XaeroPlusSource.bestMatch(list.stream().map(Folder::name).toList(), world.id(), serverName);
			mc.execute(() -> foldersLoaded(list, match));
			return null;
		});
	}

	/** {@code true} se l'import si può aprire: in un mondo ({@link ImportController#available()}). */
	public static boolean available() {
		return ImportController.available();
	}

	/** La finestra, che alla chiusura torna a {@code parent}. */
	public static XaeroImportScreen create(Screen parent) {
		WorldId world = MapSession.current().map(MapSession::worldId).orElse(null);
		ServerData server = Minecraft.getInstance().getCurrentServer();
		return new XaeroImportScreen(parent, world, server != null ? server.name : null);
	}

	private void foldersLoaded(List<Folder> list, @Nullable String match) {
		folders = list;
		for (Folder f : list) {
			if (f.name().equals(match)) {
				selected = f;
				listScroll = Math.max(0, list.indexOf(f) - MAX_LIST_ROWS + 1);
			}
		}
		if (Client.screen() == this) {
			rebuildWidgets();
		}
	}

	// ------------------------------------------------------------------ widget

	@Override
	protected void init() {
		folderButtons.clear();
		dbButtons.clear();
		w = Math.min(MAX_WIDTH, width - 16);
		left = (width - w) / 2;
		// righe della lista che stanno, sopra al resto (circa 230 px) e a 4 righe di stato
		listRows = Math.clamp((height - 230 - FOOTER - 4 * LINE) / ROW, 1, MAX_LIST_ROWS);
		listTop = 34;
		int listCount = folders == null ? 0 : folders.size();
		listScroll = Math.clamp(listScroll, 0, Math.max(0, listCount - listRows));
		for (int i = 0; i < listRows && folders != null && listScroll + i < folders.size(); i++) {
			Folder f = folders.get(listScroll + i);
			Button b = addRenderableWidget(Button.builder(folderLabel(f), btn -> select(f))
					.tooltip(Tooltip.create(folderTooltip(f)))
					.bounds(left, listTop + i * ROW, w, WIDGET).build());
			folderButtons.add(b);
		}

		pathTop = listTop + listRows * ROW + 14;
		pathBox = new EditBox(font, left, pathTop, w, WIDGET, Component.translatable("teoe_map.import.path"));
		pathBox.setMaxLength(1024);
		pathBox.setValue(customText);
		pathBox.setResponder(this::pathChanged);
		addRenderableWidget(pathBox);

		optionsTop = pathTop + WIDGET + 14 + 14;
		int half = (w - 4) / 2;
		Database[] dbs = Database.values();
		for (int i = 0; i < dbs.length; i++) {
			Database db = dbs[i];
			CycleButton<Boolean> b = CycleButton.onOffBuilder(chosen.contains(db))
					.create(left + (i % 2) * (half + 4), optionsTop + (i / 2) * ROW, half, WIDGET,
							Component.translatable("teoe_map.import.db." + db.name().toLowerCase(Locale.ROOT)),
							(btn, v) -> {
								if (v) {
									chosen.add(db);
								} else {
									chosen.remove(db);
								}
								updateButtons();
							});
			dbButtons.put(db, addRenderableWidget(b));
		}
		backupButton = addRenderableWidget(CycleButton.onOffBuilder(backup)
				.withTooltip(v -> Tooltip.create(Component.translatable("teoe_map.import.backup.tooltip")))
				.create(left, optionsTop + 2 * ROW, w, WIDGET, Component.translatable("teoe_map.import.backup"),
						(btn, v) -> backup = v));
		statusTop = optionsTop + 3 * ROW + LINE + 6;

		int third = (w - 8) / 3;
		int fy = height - FOOTER + 5;
		importButton = addRenderableWidget(Button.builder(Component.translatable("teoe_map.import.start"),
				b -> startImport()).bounds(left, fy, third, WIDGET).build());
		stopButton = addRenderableWidget(Button.builder(Component.translatable("teoe_map.import.stop"), b -> {
			ImportRunner r = runner();
			if (r != null) {
				r.cancel();
			}
		}).bounds(left + third + 4, fy, third, WIDGET).build());
		addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
				.bounds(left + w - third, fy, third, WIDGET).build());
		updateButtons();
	}

	private Component folderLabel(Folder f) {
		long total = f.sizes().values().stream().mapToLong(Long::longValue).sum();
		MutableComponent c = Component.literal((f == selected && customText.isBlank() ? "▶ " : "") + f.name());
		return c.append(Component.literal("  " + size(total)).withColor(MapTheme.TEXT_DIM));
	}

	/** Il percorso della cartella e i database con la loro grandezza. */
	private static Component folderTooltip(Folder f) {
		MutableComponent c = Component.literal(f.path().toString());
		for (Database db : Database.values()) {
			Long s = f.sizes().get(db);
			if (s != null) {
				c.append("\n" + db.fileName() + "  " + size(s));
			}
		}
		return c;
	}

	private void select(Folder f) {
		selected = f;
		if (!customText.isBlank()) {
			customText = "";
			customChecked = false;
			custom = null;
		}
		rebuildWidgets();
	}

	/** Il campo del percorso è cambiato: validazione sul thread di IO; vale l'ultima. */
	private void pathChanged(String text) {
		customText = text;
		custom = null;
		customChecked = false;
		int generation = ++customGeneration;
		for (int i = 0; i < folderButtons.size(); i++) {
			folderButtons.get(i).setMessage(folderLabel(folders.get(listScroll + i)));
		}
		updateButtons();
		if (text.isBlank()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		String path = text.strip();
		SessionManager.io().submit(() -> {
			Folder f;
			try {
				f = XaeroPlusSource.inspect(Path.of(path));
			} catch (InvalidPathException e) {
				f = null;
			}
			Folder result = f;
			mc.execute(() -> {
				if (generation == customGeneration) {
					custom = result;
					customChecked = true;
					updateButtons();
				}
			});
			return null;
		});
	}

	/** La cartella da cui importare: il percorso scritto se c'è (e valido), altrimenti quella scelta nella lista. */
	private @Nullable Folder source() {
		return customText.isBlank() ? selected : custom;
	}

	private @Nullable ImportRunner runner() {
		return world == null ? null : ImportController.runnerFor(world);
	}

	/** Stato dei bottoni dalla sorgente e dall'import in corso. */
	private void updateButtons() {
		if (importButton == null) {
			return;
		}
		Folder src = source();
		ImportRunner r = runner();
		boolean busy = ImportController.running();
		boolean any = false;
		for (Map.Entry<Database, CycleButton<Boolean>> e : dbButtons.entrySet()) {
			boolean present = src != null && src.has(e.getKey());
			CycleButton<Boolean> b = e.getValue();
			b.active = present && !busy;
			b.setValue(present && chosen.contains(e.getKey()));
			Long bytes = src == null ? null : src.sizes().get(e.getKey());
			b.setTooltip(Tooltip.create(Component.translatable("teoe_map.import.db."
					+ e.getKey().name().toLowerCase(Locale.ROOT) + ".tooltip",
					bytes == null ? Component.translatable("teoe_map.import.db.absent") : Component.literal(size(bytes)))));
			any |= present && chosen.contains(e.getKey());
		}
		backupButton.active = !busy;
		for (Button b : folderButtons) {
			b.active = !busy;
		}
		pathBox.setEditable(!busy);
		importButton.active = !busy && src != null && any && available() && world != null
				&& world.equals(MapSession.current().map(MapSession::worldId).orElse(null));
		stopButton.active = r != null && !r.isDone();
	}

	private void startImport() {
		Folder src = source();
		if (src == null) {
			return;
		}
		Set<Database> dbs = EnumSet.noneOf(Database.class);
		for (Database db : chosen) {
			if (src.has(db)) {
				dbs.add(db);
			}
		}
		ImportController.start(new ImportRunner.Options(src.path(), dbs, backup));
		updateButtons();
	}

	@Override
	public void tick() {
		super.tick();
		updateButtons(); // l'import può finire, o la sessione chiudersi, con la finestra aperta
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (folders != null && mouseX >= left && mouseX < left + w && mouseY >= listTop
				&& mouseY < listTop + listRows * ROW) {
			int next = Math.clamp(listScroll - (int) Math.signum(scrollY), 0, Math.max(0, folders.size() - listRows));
			if (next != listScroll) {
				listScroll = next;
				rebuildWidgets();
			}
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public void onClose() {
		Client.setScreen(parent);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	// ------------------------------------------------------------------ disegno

	//? if >=26.1 {
	/*@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractRenderState(graphics, mouseX, mouseY, delta);
		draw(new GuiCanvas(graphics));
	}
	*///?} else {
	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		super.render(graphics, mouseX, mouseY, delta);
		draw(new GuiCanvas(graphics));
	}
	//?}

	private void draw(GuiCanvas g) {
		g.drawCenteredString(font, title, width / 2, 8, MapTheme.TEXT);
		g.drawString(font, Component.translatable("teoe_map.import.source"), left, listTop - 11, MapTheme.TEXT_DIM);
		if (folders == null) {
			g.drawString(font, Component.translatable("teoe_map.import.loading"), left + 4, listTop + 6, MapTheme.TEXT_DIM);
		} else if (folders.isEmpty()) {
			g.drawString(font, Component.translatable("teoe_map.import.no_folders"), left + 4, listTop + 6,
					MapTheme.TEXT_DIM);
		} else {
			for (int i = 0; i < folderButtons.size(); i++) {
				if (customText.isBlank() && folders.get(listScroll + i) == selected) {
					Button b = folderButtons.get(i);
					g.renderOutline(b.getX() - 1, b.getY() - 1, b.getWidth() + 2, b.getHeight() + 2, MapTheme.ACCENT);
				}
			}
			if (folders.size() > listRows) {
				g.drawString(font, (listScroll + 1) + "–" + Math.min(folders.size(), listScroll + listRows) + " / "
						+ folders.size(), left + w - 40, listTop - 11, MapTheme.TEXT_DIM);
			}
		}
		g.drawString(font, Component.translatable("teoe_map.import.path"), left, pathTop - 11, MapTheme.TEXT_DIM);
		drawPathStatus(g, pathTop + WIDGET + 3);
		g.drawString(font, Component.translatable("teoe_map.import.destination",
						world == null ? "-" : world.id()), left, optionsTop - 11, MapTheme.TEXT_DIM);
		drawStatus(g);
	}

	/** Sotto il campo del percorso: la cartella in uso e i suoi database, o perché non va. */
	private void drawPathStatus(GuiCanvas g, int y) {
		Component text;
		int color = MapTheme.TEXT_DIM;
		if (!customText.isBlank()) {
			if (!customChecked) {
				text = Component.translatable("teoe_map.import.path.checking");
			} else if (custom == null) {
				text = Component.translatable("teoe_map.import.path.invalid");
				color = TEXT_ERROR;
			} else {
				text = Component.translatable("teoe_map.import.path.valid", custom.sizes().size());
			}
		} else if (selected != null) {
			text = Component.translatable("teoe_map.import.selected", selected.name(), selected.sizes().size());
		} else {
			text = Component.translatable("teoe_map.import.none_selected");
		}
		g.drawString(font, font.plainSubstrByWidth(text.getString(), w), left, y, color);
	}

	/** Avanzamento, riepilogo o suggerimento, dall'alto dell'area di stato fin sopra i bottoni. */
	private void drawStatus(GuiCanvas g) {
		List<Line> lines = new ArrayList<>();
		ImportRunner r = runner();
		if (r == null) {
			lines.add(new Line(Component.translatable("teoe_map.import.hint"), MapTheme.TEXT_DIM));
		} else if (!r.isDone()) {
			lines.add(new Line(progressText(r.progress()), MapTheme.TEXT));
		} else {
			Result res = r.future().getNow(null);
			if (res != null) {
				summary(res, lines);
			}
		}
		int y = statusTop;
		int bottom = height - FOOTER - 2;
		for (Line line : lines) {
			for (FormattedCharSequence part : font.split(line.text(), w)) {
				if (y + font.lineHeight > bottom) {
					return;
				}
				g.drawString(font, part, left, y, line.color());
				y += LINE;
			}
		}
	}

	private record Line(Component text, int color) {
	}

	private static Component progressText(Progress p) {
		return switch (p.phase()) {
			case PREPARING -> Component.translatable("teoe_map.import.progress.preparing");
			case BACKUP -> Component.translatable("teoe_map.import.progress.backup", number(p.backupFiles()));
			default -> Component.translatable("teoe_map.import.progress.importing",
					p.dim() == null ? Component.literal("-") : ViewManager.dimName(p.dim()), p.dimIndex() + 1, p.dims(),
					number(p.bandsDone()), number(p.bandsTotal()), number(p.rows()));
		};
	}

	private void summary(Result res, List<Line> lines) {
		switch (res.phase()) {
			case DONE -> lines.add(new Line(Component.translatable("teoe_map.import.result.done",
					seconds(res.elapsedNanos())), MapTheme.TEXT));
			case CANCELLED -> lines.add(new Line(Component.translatable("teoe_map.import.result.cancelled"),
					TEXT_WARNING));
			default -> lines.add(new Line(Component.translatable("teoe_map.import.result.failed",
					String.valueOf(res.error())), TEXT_ERROR));
		}
		for (DimResult d : res.dims()) {
			lines.add(new Line(Component.translatable("teoe_map.import.result.dim", ViewManager.dimName(d.dim()),
					number(d.written(CellState.NEW)), number(d.written(CellState.OLD)),
					number(d.written(CellState.OLD_GEN)), number(d.alreadyPresent()), number(d.discardedNewOldGen()),
					number(d.discardedNewInverse())), MapTheme.TEXT));
		}
		if (res.backup() != null) {
			Path b = res.backup();
			lines.add(new Line(Component.translatable("teoe_map.import.result.backup",
					b.startsWith(gameDir) ? gameDir.relativize(b).toString() : b.toString()), MapTheme.TEXT_DIM));
		}
		int shown = Math.min(3, res.warnings().size());
		for (int i = 0; i < shown; i++) {
			lines.add(new Line(Component.literal(res.warnings().get(i)), TEXT_WARNING));
		}
		if (res.warnings().size() > shown) {
			lines.add(new Line(Component.translatable("teoe_map.import.result.more_warnings",
					res.warnings().size() - shown), TEXT_WARNING));
		}
	}

	/** Un numero con il separatore delle migliaia della lingua del sistema. */
	static String number(long n) {
		return String.format("%,d", n);
	}

	private static String seconds(long nanos) {
		return String.format(Locale.ROOT, "%.1f", nanos / 1e9);
	}

	/** Byte in KB, MB o GB con un decimale. */
	static String size(long bytes) {
		if (bytes < 1024 * 1024) {
			return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
		}
		if (bytes < 1024L * 1024 * 1024) {
			return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
		}
		return String.format(Locale.ROOT, "%.1f GB", bytes / (1024.0 * 1024 * 1024));
	}
}
