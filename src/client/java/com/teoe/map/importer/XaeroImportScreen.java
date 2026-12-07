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
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;

import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * La finestra <i>Importa da XaeroPlus</i> (WP-98), aperta dal bottone della scheda Mappa della config
 * ({@code ConfigScreen}); alla chiusura si torna lì con la bozza intatta.
 * <p>
 * In cima tre paragrafi (WP-99): cosa fa l'import (priorità ai chunk di tEoE), dove va il backup, quale cartella
 * scegliere. <b>Sorgente:</b> le cartelle di {@code <gameDir>/xaero/world-map/} e di {@code <gameDir>/XaeroWorldMap/}
 * con almeno un database (elencate sul thread di IO all'apertura; quelle della radice vecchia con un segno),
 * preselezionata quella del server attuale ({@link XaeroPlusSource#bestFolder}); sotto, un campo per un percorso
 * qualsiasi (validato sul thread di IO a ogni modifica), che se non è vuoto vale al posto della lista, e il bottone
 * <i>Sfoglia…</i> con la finestra di selezione del sistema ({@link FolderDialog}, sul suo thread). I database della
 * cartella scelta si mostrano in sola lettura: dal WP-99 l'import li legge sempre tutti e fa sempre il backup.
 * <b>Destinazione:</b> il mondo della sessione attuale.
 * <p>
 * <i>Importa</i> avvia l'import ({@link ImportController}); la finestra mostra l'avanzamento e, alla fine, il
 * riepilogo per dimensione. Chiusa durante l'import, l'import continua: riaperta lo mostra. Il gioco non va in pausa.
 * Solo main/render thread; l'IO (elenco e validazione delle cartelle) è sul thread di IO, la finestra del sistema sul
 * thread {@value FolderDialog#THREAD}.
 */
public final class XaeroImportScreen extends Screen {
	private static final int MAX_WIDTH = 360;
	private static final int ROW = 22;
	private static final int WIDGET = 20;
	private static final int LINE = 10;
	private static final int MAX_LIST_ROWS = 4;
	private static final int FOOTER = 30;
	private static final int INTRO_TOP = 22;
	private static final int PARAGRAPH_GAP = 3;
	private static final int BROWSE_WIDTH = 80;
	/** Altezza sotto la lista: percorso, stato, database (2 righe), destinazione, 3 righe di stato, bottoni. */
	private static final int BELOW_LIST = 14 + WIDGET + 3 + LINE + 2 + 2 * LINE + 4 + LINE + 6 + 3 * LINE + FOOTER;
	private static final int TEXT_ERROR = 0xFFFF5555;
	private static final int TEXT_WARNING = 0xFFFFD54F;

	private final Screen parent;
	private final @Nullable WorldId world;
	private final Path gameDir;
	/** La cartella dei backup del mondo ({@code teoe_map/<worldId>/backup}), {@code null} senza sessione. */
	private final @Nullable Path backupDir;

	/** Le cartelle di Xaero (le due radici); {@code null} finché il thread di IO non le ha elencate. */
	private @Nullable List<Folder> folders;
	private @Nullable Folder selected;
	private String customText = "";
	/** Il risultato della validazione di {@link #customText}; {@link #customChecked} falso finché è in corso. */
	private @Nullable Folder custom;
	private boolean customChecked;
	private int customGeneration;
	private int listScroll;

	// layout
	private int left;
	private int w;
	private final List<FormattedCharSequence> intro = new ArrayList<>();
	/** Indici di {@link #intro} dove inizia un paragrafo (dopo il primo). */
	private final List<Integer> introBreaks = new ArrayList<>();
	private int listTop;
	private int listRows;
	private int pathTop;
	private int databasesTop;
	private int destinationTop;
	private int statusTop;
	private EditBox pathBox;
	private Button browseButton;
	private @Nullable Component shownBrowseTip;
	private final List<Button> folderButtons = new ArrayList<>();
	private Button importButton;
	private Button stopButton;

	private XaeroImportScreen(Screen parent, @Nullable WorldId world, @Nullable Path worldRoot,
			@Nullable String serverName) {
		super(Component.translatable("teoe_map.import.title"));
		this.parent = parent;
		this.world = world;
		this.gameDir = Minecraft.getInstance().gameDirectory.toPath().toAbsolutePath().normalize();
		this.backupDir = worldRoot == null ? null : worldRoot.resolve(ImportBackup.FOLDER).toAbsolutePath().normalize();
		Path dir = gameDir;
		Minecraft mc = Minecraft.getInstance();
		SessionManager.io().submit(() -> {
			List<Folder> list = XaeroPlusSource.list(dir);
			Folder match = world == null ? null : XaeroPlusSource.bestFolder(list, world.id(), serverName);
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
		MapSession session = MapSession.current().orElse(null);
		ServerData server = Minecraft.getInstance().getCurrentServer();
		return new XaeroImportScreen(parent, session == null ? null : session.worldId(),
				session == null ? null : session.storage().root(), server != null ? server.name : null);
	}

	private void foldersLoaded(List<Folder> list, @Nullable Folder match) {
		folders = list;
		if (match != null) {
			selected = match;
			listScroll = Math.max(0, list.indexOf(match) - MAX_LIST_ROWS + 1);
		}
		if (Client.screen() == this) {
			rebuildWidgets();
		}
	}

	// ------------------------------------------------------------------ widget

	@Override
	protected void init() {
		folderButtons.clear();
		w = Math.min(MAX_WIDTH, width - 16);
		left = (width - w) / 2;
		buildIntro();
		listTop = INTRO_TOP + intro.size() * LINE + introBreaks.size() * PARAGRAPH_GAP + 6 + 11;
		// righe della lista che stanno, sopra al resto e a 3 righe di stato
		listRows = Math.clamp((height - listTop - BELOW_LIST) / ROW, 1, MAX_LIST_ROWS);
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
		pathBox = new EditBox(font, left, pathTop, w - BROWSE_WIDTH - 4, WIDGET,
				Component.translatable("teoe_map.import.path"));
		pathBox.setMaxLength(1024);
		pathBox.setValue(customText);
		pathBox.setResponder(this::pathChanged);
		addRenderableWidget(pathBox);
		browseButton = addRenderableWidget(Button.builder(Component.translatable("teoe_map.import.browse"),
				b -> browse()).bounds(left + w - BROWSE_WIDTH, pathTop, BROWSE_WIDTH, WIDGET).build());

		databasesTop = pathTop + WIDGET + 3 + LINE + 2;
		destinationTop = databasesTop + 2 * LINE + 4;
		statusTop = destinationTop + LINE + 6;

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

	/**
	 * I tre paragrafi in cima, a capo sulla larghezza: cosa fa l'import, dove va il backup, quale cartella scegliere
	 * (percorsi assoluti accorciati a una riga).
	 */
	private void buildIntro() {
		intro.clear();
		introBreaks.clear();
		String backup = backupDir == null ? "-"
				: (backupDir.startsWith(gameDir) ? gameDir.relativize(backupDir).toString() : backupDir.toString())
						+ File.separator;
		String xaero = gameDir.resolve(XaeroPlusSource.XAERO_FOLDER) + File.separator
				+ Component.translatable("teoe_map.import.intro.world_id").getString();
		List<Component> paragraphs = List.of(
				Component.translatable("teoe_map.import.intro.what"),
				Component.translatable("teoe_map.import.intro.backup",
						Component.literal(shorten(backup, w)).withColor(MapTheme.TEXT)),
				Component.translatable("teoe_map.import.intro.folder",
						Component.literal(shorten(xaero, w)).withColor(MapTheme.TEXT)));
		for (Component p : paragraphs) {
			if (!intro.isEmpty()) {
				introBreaks.add(intro.size());
			}
			intro.addAll(font.split(p, w));
		}
	}

	/** {@code text} se sta in {@code maxWidth}, altrimenti la sua parte finale preceduta da {@code …}. */
	private String shorten(String text, int maxWidth) {
		if (font.width(text) <= maxWidth) {
			return text;
		}
		int start = 0;
		while (start < text.length() - 1 && font.width("…" + text.substring(start)) > maxWidth) {
			start++;
		}
		return "…" + text.substring(start);
	}

	private Component folderLabel(Folder f) {
		long total = f.sizes().values().stream().mapToLong(Long::longValue).sum();
		MutableComponent c = Component.literal((f == selected && customText.isBlank() ? "▶ " : "") + f.name());
		if (f.legacy()) {
			c.append(Component.literal(" ").append(Component.translatable("teoe_map.import.legacy"))
					.withColor(TEXT_WARNING));
		}
		return c.append(Component.literal("  " + size(total)).withColor(MapTheme.TEXT_DIM));
	}

	/** Il percorso della cartella (con la radice: {@code xaero/world-map} o {@code XaeroWorldMap}) e i database. */
	private static Component folderTooltip(Folder f) {
		MutableComponent c = Component.literal(f.path().toAbsolutePath().normalize().toString());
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

	/**
	 * <i>Sfoglia…</i>: la finestra di selezione del sistema su un thread a parte ({@link FolderDialog}). Cartella
	 * iniziale: quella del campo se esiste, altrimenti {@code <gameDir>/xaero/world-map}, altrimenti {@code <gameDir>}.
	 */
	private void browse() {
		List<String> initial = List.of(customText, gameDir.resolve(XaeroPlusSource.XAERO_FOLDER).toString(),
				gameDir.toString());
		Minecraft mc = Minecraft.getInstance();
		FolderDialog.open(Component.translatable("teoe_map.import.browse.title").getString(), initial, mc::execute,
				this::browsed);
		updateButtons();
	}

	/** Main thread: la cartella scelta va nel campo, che la valida; annullato → niente. */
	private void browsed(FolderDialog.Outcome outcome) {
		if (outcome.folder() != null && !ImportController.running()) {
			pathBox.setValue(outcome.folder().toString()); // il responder la valida
		}
		updateButtons();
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
		for (Button b : folderButtons) {
			b.active = !busy;
		}
		pathBox.setEditable(!busy);
		String failure = FolderDialog.failure();
		browseButton.active = !busy && !FolderDialog.isOpen() && failure == null;
		Component browseTip = failure == null ? Component.translatable("teoe_map.import.browse.tooltip")
				: Component.translatable("teoe_map.import.browse.failed", failure);
		if (!browseTip.equals(shownBrowseTip)) { // il tooltip si ricrea solo quando cambia (updateButtons gira a ogni tick)
			shownBrowseTip = browseTip;
			browseButton.setTooltip(Tooltip.create(browseTip));
		}
		importButton.active = !busy && src != null && available() && world != null
				&& world.equals(MapSession.current().map(MapSession::worldId).orElse(null));
		stopButton.active = r != null && !r.isDone();
	}

	private void startImport() {
		Folder src = source();
		if (src == null) {
			return;
		}
		ImportController.start(new ImportRunner.Options(src.path()));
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
		int y = INTRO_TOP;
		for (int i = 0; i < intro.size(); i++) {
			if (introBreaks.contains(i)) {
				y += PARAGRAPH_GAP;
			}
			g.drawString(font, intro.get(i), left, y, MapTheme.TEXT_DIM);
			y += LINE;
		}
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
		drawDatabases(g);
		g.drawString(font, Component.translatable("teoe_map.import.destination",
						world == null ? "-" : world.id()), left, destinationTop, MapTheme.TEXT_DIM);
		drawStatus(g);
	}

	/** I database della cartella scelta, in sola lettura: nome e grandezza, su due colonne. */
	private void drawDatabases(GuiCanvas g) {
		Folder src = source();
		if (src == null) {
			return;
		}
		int col = w / 2;
		int i = 0;
		for (Database db : Database.values()) {
			Long bytes = src.sizes().get(db);
			if (bytes == null) {
				continue;
			}
			String text = font.plainSubstrByWidth("• " + db.shortName() + "  " + size(bytes), col - 4);
			g.drawString(font, text, left + (i % 2) * col, databasesTop + (i / 2) * LINE, MapTheme.TEXT);
			i++;
		}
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
			return;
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
