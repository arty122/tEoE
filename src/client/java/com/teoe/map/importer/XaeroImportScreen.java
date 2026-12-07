package com.teoe.map.importer;

import com.teoe.map.compat.Client;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.CellState;
import com.teoe.map.core.WorldId;
import com.teoe.map.importer.ImportRunner.DimResult;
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
 * Dal WP-99: in cima tre paragrafi (cosa fa l'import, con la priorità ai chunk di tEoE; dove va il backup; quale
 * cartella scegliere, {@code minecraft/xaero/world-map/<id del mondo>}). Sotto, il campo del percorso della cartella
 * (validato sul thread di IO a ogni modifica) e <i>Sfoglia…</i>, la finestra di selezione del sistema
 * ({@link FolderDialog}, sul suo thread). All'apertura il campo vuoto si riempie con la cartella del server attuale in
 * {@code <gameDir>/xaero/world-map/}, se c'è ({@link XaeroPlusSource#bestMatch}). I database della cartella si
 * mostrano in sola lettura: l'import li legge sempre tutti e fa sempre il backup, nel mondo della sessione attuale.
 * <p>
 * <i>Importa</i> avvia l'import ({@link ImportController}); la finestra mostra l'avanzamento e, alla fine, il
 * riepilogo per dimensione. Chiusa durante l'import, l'import continua: riaperta lo mostra. Il gioco non va in pausa.
 * Solo main/render thread; l'IO (cartella del server, validazione) è sul thread di IO, la finestra del sistema sul
 * thread {@value FolderDialog#THREAD}.
 */
public final class XaeroImportScreen extends Screen {
	private static final int MAX_WIDTH = 360;
	private static final int WIDGET = 20;
	private static final int LINE = 10;
	private static final int FOOTER = 30;
	private static final int INTRO_TOP = 22;
	private static final int PARAGRAPH_GAP = 3;
	private static final int BROWSE_WIDTH = 80;
	/** Il percorso tipico della cartella, per la descrizione: la cartella del gioco si chiama così in Prism. */
	private static final String XAERO_HINT = "minecraft/xaero/world-map/";
	private static final int TEXT_ERROR = 0xFFFF5555;
	private static final int TEXT_WARNING = 0xFFFFD54F;

	private final Screen parent;
	private final @Nullable WorldId world;
	private final Path gameDir;
	/** La cartella dei backup del mondo ({@code teoe_map/<worldId>/backup}), {@code null} senza sessione. */
	private final @Nullable Path backupDir;

	private String customText = "";
	/** Il risultato della validazione di {@link #customText}; {@link #customChecked} falso finché è in corso. */
	private @Nullable Folder custom;
	private boolean customChecked;
	private int customGeneration;
	/** Perché <i>Sfoglia…</i> non ha aperto niente (Linux senza zenity/kdialog); si toglie quando il campo cambia. */
	private @Nullable Component browseProblem;

	// layout
	private int left;
	private int w;
	private final List<FormattedCharSequence> intro = new ArrayList<>();
	/** Indici di {@link #intro} dove inizia un paragrafo (dopo il primo). */
	private final List<Integer> introBreaks = new ArrayList<>();
	private int pathTop;
	private int databasesTop;
	private int statusTop;
	private @Nullable EditBox pathBox;
	private Button browseButton;
	private @Nullable Component shownBrowseTip;
	private Button importButton;
	private Button stopButton;

	private XaeroImportScreen(Screen parent, @Nullable WorldId world, @Nullable Path worldRoot,
			@Nullable String serverName) {
		super(Component.translatable("teoe_map.import.title"));
		this.parent = parent;
		this.world = world;
		this.gameDir = Minecraft.getInstance().gameDirectory.toPath().toAbsolutePath().normalize();
		this.backupDir = worldRoot == null ? null : worldRoot.resolve(ImportBackup.FOLDER).toAbsolutePath().normalize();
		if (world != null) {
			Path xaero = gameDir.resolve(XaeroPlusSource.XAERO_FOLDER);
			Minecraft mc = Minecraft.getInstance();
			SessionManager.io().submit(() -> {
				List<Folder> list = XaeroPlusSource.list(xaero);
				String match = XaeroPlusSource.bestMatch(list.stream().map(Folder::name).toList(), world.id(), serverName);
				if (match != null) {
					Path found = xaero.resolve(match);
					mc.execute(() -> prefill(found));
				}
				return null;
			});
		}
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

	/** Main thread: la cartella del server attuale nel campo, se il giocatore non ha ancora scritto niente. */
	private void prefill(Path folder) {
		if (customText.isBlank()) {
			setPath(folder.toString());
		}
	}

	/** Mette {@code text} nel campo (o, prima di {@link #init}, direttamente nello stato) e lo fa validare. */
	private void setPath(String text) {
		if (pathBox != null) {
			pathBox.setValue(text); // il responder lo valida
		} else {
			pathChanged(text);
		}
	}

	// ------------------------------------------------------------------ widget

	@Override
	protected void init() {
		w = Math.min(MAX_WIDTH, width - 16);
		left = (width - w) / 2;
		buildIntro();
		pathTop = INTRO_TOP + intro.size() * LINE + introBreaks.size() * PARAGRAPH_GAP + 8;
		pathBox = new EditBox(font, left, pathTop, w - BROWSE_WIDTH - 4, WIDGET,
				Component.translatable("teoe_map.import.path"));
		pathBox.setMaxLength(1024);
		pathBox.setValue(customText);
		pathBox.setResponder(this::pathChanged);
		addRenderableWidget(pathBox);
		browseButton = addRenderableWidget(Button.builder(Component.translatable("teoe_map.import.browse"),
				b -> browse()).bounds(left + w - BROWSE_WIDTH, pathTop, BROWSE_WIDTH, WIDGET).build());

		databasesTop = pathTop + WIDGET + 3 + LINE + 2;
		statusTop = databasesTop + 2 * LINE + 6;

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

	/** I tre paragrafi in cima, a capo sulla larghezza: cosa fa l'import, dove va il backup, quale cartella scegliere. */
	private void buildIntro() {
		intro.clear();
		introBreaks.clear();
		String backup = backupDir == null ? "-"
				: (backupDir.startsWith(gameDir) ? gameDir.relativize(backupDir).toString() : backupDir.toString())
						+ File.separator;
		String xaero = XAERO_HINT + Component.translatable("teoe_map.import.intro.world_id").getString();
		List<Component> paragraphs = List.of(
				Component.translatable("teoe_map.import.intro.what"),
				Component.translatable("teoe_map.import.intro.backup",
						Component.literal(shorten(backup, w)).withColor(MapTheme.TEXT)),
				Component.translatable("teoe_map.import.intro.folder", Component.literal(xaero).withColor(MapTheme.TEXT)));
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

	/**
	 * <i>Sfoglia…</i>: la finestra di selezione del sistema su un thread a parte ({@link FolderDialog}). Cartella
	 * iniziale: quella del campo se esiste, altrimenti {@code <gameDir>/xaero/world-map}, altrimenti {@code <gameDir>}.
	 */
	private void browse() {
		List<String> initial = List.of(customText, gameDir.resolve(XaeroPlusSource.XAERO_FOLDER).toString(),
				gameDir.toString());
		browseProblem = null;
		Minecraft mc = Minecraft.getInstance();
		FolderDialog.open(Component.translatable("teoe_map.import.browse.title").getString(), initial, mc::execute,
				this::browsed);
		updateButtons();
	}

	/** Main thread: la cartella scelta va nel campo, che la valida; annullato → niente. */
	private void browsed(FolderDialog.Outcome outcome) {
		if (outcome.folder() != null && !ImportController.running()) {
			setPath(outcome.folder().toString());
		} else if (outcome.noTool()) {
			browseProblem = Component.translatable("teoe_map.import.browse.no_tool");
		}
		updateButtons();
	}

	/** Il campo del percorso è cambiato: validazione sul thread di IO; vale l'ultima. */
	private void pathChanged(String text) {
		customText = text;
		custom = null;
		customChecked = false;
		browseProblem = null;
		int generation = ++customGeneration;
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

	/** La cartella da cui importare: quella del campo, se è valida. */
	private @Nullable Folder source() {
		return customText.isBlank() ? null : custom;
	}

	private @Nullable ImportRunner runner() {
		return world == null ? null : ImportController.runnerFor(world);
	}

	/** Stato dei bottoni dalla sorgente e dall'import in corso. */
	private void updateButtons() {
		if (importButton == null || pathBox == null) {
			return;
		}
		Folder src = source();
		ImportRunner r = runner();
		boolean busy = ImportController.running();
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
		drawPathStatus(g, pathTop + WIDGET + 3);
		drawDatabases(g);
		drawStatus(g);
	}

	/** Sotto il campo del percorso: lo stato della cartella scritta, o perché <i>Sfoglia…</i> non ha aperto niente. */
	private void drawPathStatus(GuiCanvas g, int y) {
		Component text;
		int color = MapTheme.TEXT_DIM;
		if (browseProblem != null) {
			text = browseProblem;
			color = TEXT_ERROR;
		} else if (customText.isBlank()) {
			text = Component.translatable("teoe_map.import.none_selected");
		} else if (!customChecked) {
			text = Component.translatable("teoe_map.import.path.checking");
		} else if (custom == null) {
			text = Component.translatable("teoe_map.import.path.invalid");
			color = TEXT_ERROR;
		} else {
			text = Component.translatable("teoe_map.import.path.valid", custom.sizes().size());
		}
		g.drawString(font, font.plainSubstrByWidth(text.getString(), w), left, y, color);
	}

	/** I database della cartella, in sola lettura: nome e grandezza, su due colonne. */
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

	/** Avanzamento o riepilogo, dall'alto dell'area di stato fin sopra i bottoni. */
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
