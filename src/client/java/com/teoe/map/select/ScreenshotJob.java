package com.teoe.map.select;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.AreaContext;
import com.teoe.map.action.MapMessages;
import com.teoe.map.blocks.BlockTextures;
import com.teoe.map.blocks.MappedBlocksLayer;
import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.checkpoint.CheckpointStore;
import com.teoe.map.checkpoint.Checkpoints;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.hide.HiddenAreas;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.pin.Pin;
import com.teoe.map.pin.PinIndex;
import com.teoe.map.pin.PinStore;
import com.teoe.map.pin.Pins;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.render.MapLayer;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.view.MapController;
import com.teoe.map.view.MapView;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jetbrains.annotations.Nullable;

/**
 * Un'esportazione di un'area in PNG (SPEC §10), dall'avvio sul main thread al messaggio in chat. Una sola alla volta:
 * una seconda richiesta viene rifiutata con un errore in chat (WP-50: errori in chat, avanzamento nell'action bar,
 * niente toast; {@link MapMessages}).
 * <p>
 * <b>Thread:</b> {@link #start} sul main thread prepara layer, palette, nome del file e l'istantanea dei
 * checkpoint e dei pin dell'area (WP-81, con le opzioni {@code screenshotCheckpoints} e {@code screenshotPins}: liste
 * immutabili); la generazione gira sul thread di IO ({@link SessionManager#io()}) <b>una striscia per task</b>: ogni
 * striscia accoda la successiva in fondo alla coda, così le letture della mappa e i flush non aspettano la fine di uno
 * screenshot enorme. Il primo task calcola il piano ({@link #plan}: guarda se nell'area ci sono chunk mappati, WP-129),
 * legge le icone dei pin dalle risorse ({@link MarkerSprites#load}) e prepara i marker. Avanzamento, errori e risultato tornano sul main thread ({@code Minecraft.execute}).
 * <p>
 * <b>Aree nascoste</b> (WP-108): {@link #start} prende sul main thread anche l'istantanea immutabile delle aree
 * nascoste ({@link HiddenAreas#mask()}): celle e marker nascosti non entrano nell'immagine. Finché le aree del mondo non
 * sono caricate lo screenshot si rifiuta ({@code teoe_map.hide.loading}).
 * <p>
 * Il file si scrive come {@code *.png.part} e si rinomina alla fine; in caso di errore (anche disconnessione: lo
 * storage chiuso fa fallire la lettura dei tile) il file parziale si cancella.
 */
final class ScreenshotJob {
	/** Cartella degli screenshot della mod, dentro {@code .minecraft/screenshots}. */
	static final String FOLDER = "teoe_map";
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT);
	private static final long PROGRESS_INTERVAL_NANOS = 250_000_000L;
	private static final AtomicBoolean RUNNING = new AtomicBoolean();

	private final IoExecutor io;
	private final List<ScreenshotRenderer.Layer> layers;
	private final ColorPalette palette;
	private final ChunkShape shape;
	private final MarkerSnapshot snapshot;
	private final HiddenMask hidden;
	private final int startScale;
	private final Path dir;
	private final String fileName;
	/** Con il renderer, creato dal primo task sul thread di IO. */
	private ScreenshotPlan plan;
	private ScreenshotRenderer renderer;
	private Path target;
	private Path part;
	private StreamingPngWriter writer;
	private int next;
	private long lastProgress;

	/**
	 * I checkpoint e i pin da disegnare (WP-81), presi sul main thread: liste immutabili, i pin già ristretti all'area.
	 */
	record MarkerSnapshot(List<Pin> pins, List<Checkpoint> checkpoints) {
		static final MarkerSnapshot NONE = new MarkerSnapshot(List.of(), List.of());

		/** Gli id delle icone dei pin, senza doppioni, nell'ordine dei pin. */
		List<String> iconIds() {
			LinkedHashSet<String> ids = new LinkedHashSet<>();
			for (Pin p : pins) {
				if (p.icon() != null) {
					ids.add(p.icon());
				}
			}
			return List.copyOf(ids);
		}
	}

	private ScreenshotJob(IoExecutor io, List<ScreenshotRenderer.Layer> layers,
			ColorPalette palette, ChunkShape shape, MarkerSnapshot snapshot, HiddenMask hidden, int startScale,
			Path dir, String fileName) {
		this.startScale = startScale;
		this.io = io;
		this.hidden = hidden;
		this.layers = layers;
		this.palette = palette;
		this.shape = shape;
		this.snapshot = snapshot;
		this.dir = dir;
		this.fileName = fileName;
	}

	static boolean isRunning() {
		return RUNNING.get();
	}

	/** Avvia l'esportazione di {@code ctx} (main thread). Con un'esportazione in corso mostra un errore e basta. */
	static void start(AreaContext ctx) {
		if (RUNNING.get()) {
			MapMessages.error(MapMessages.withDetail(Component.translatable("teoe_map.screenshot.busy"),
					Component.translatable("teoe_map.screenshot.busy.detail")));
			return;
		}
		ChunkRect area = ctx.rectInViewSpace();
		if (ScreenshotPlan.of(area) == null) { // non dipende dai blocchi mappati
			MapMessages.error(MapMessages.withDetail(Component.translatable("teoe_map.screenshot.too_large"),
					Component.translatable("teoe_map.screenshot.too_large.detail", ScreenshotPlan.MAX_PX)));
			return;
		}
		MapSession session = MapSession.current().orElse(null);
		IoExecutor io = SessionManager.io();
		if (session == null || io == null) {
			return;
		}
		if (!HiddenAreas.ready()) {
			MapMessages.error(Component.translatable("teoe_map.hide.loading"));
			return;
		}
		HiddenMask hidden = HiddenAreas.mask();
		ColorPalette palette = MapController.get().cache().palette();
		List<ScreenshotRenderer.Layer> layers = chunkLayers(ctx.view(), session);
		TeoeMapConfig config = TeoeMapConfig.get();
		MarkerSnapshot snapshot = markers(ScreenshotMarkers.scaleShifts(layers), area,
				config.screenshotCheckpoints, config.screenshotPins);
		Path dir = Minecraft.getInstance().gameDirectory.toPath().resolve("screenshots").resolve(FOLDER);
		String name = fileName(ctx.world(), ctx.view().id(), LocalDateTime.now());

		RUNNING.set(true);
		ScreenshotJob job = new ScreenshotJob(io, layers, palette, ctx.shape(), snapshot, hidden,
				ScreenshotPlan.startScale(config.screenshotMaxQuality, MapController.get().camera()), dir, name);
		TeoeMapClient.LOGGER.info("Screenshot {}: area {}{}, {} pin e {} checkpoint da guardare, {} aree nascoste", name,
				area, ctx.shape().isRect() ? "" : " (poligono " + ctx.shape() + ")", snapshot.pins().size(),
				snapshot.checkpoints().size(), hidden.areas().size());
		MapMessages.info(Component.translatable("teoe_map.screenshot.progress", 0)); // le dimensioni non si sanno ancora
		job.scheduleNext();
	}

	/**
	 * Solo i {@link ChunkLayer} attivi della vista, dal basso verso l'alto (niente griglia, checkpoint, giocatore), con i
	 * blocchi della loro dimensione se la vista ha anche il {@link MappedBlocksLayer} (WP-129).
	 */
	static List<ScreenshotRenderer.Layer> chunkLayers(MapView view, MapSession session) {
		List<ScreenshotRenderer.Layer> out = new ArrayList<>();
		for (MapLayer l : view.layers()) {
			if (l instanceof ChunkLayer c && c.isEnabled()) {
				out.add(new ScreenshotRenderer.Layer(c.dataDim(), c.style(),
						session.storage().dimension(c.dataDim())));
			} else if (l instanceof MappedBlocksLayer b && b.isEnabled()) {
				out.replaceAll(c -> !c.dim().equals(b.dim()) ? c : new ScreenshotRenderer.Layer(c.dim(), c.style(),
						c.store(), new ScreenshotRenderer.Blocks(session.blocks(b.dim()), BlockTextures.mapColors())));
			}
		}
		return out;
	}

	/**
	 * Il piano di {@code shape} (WP-129): si parte da {@code startScale} ({@link ScreenshotPlan#startScale}) se nell'area c'è
	 * almeno un chunk mappato che si vede, altrimenti da non meno di 1 pixel per chunk; ridotto finché l'immagine sta in {@link ScreenshotPlan#MAX_PX}. Sul thread di IO: legge i tile
	 * dei blocchi. {@code null} se l'area è troppo grande.
	 */
	static @Nullable ScreenshotPlan plan(ChunkShape shape, List<ScreenshotRenderer.Layer> layers, HiddenMask hidden,
			int startScale) {
		ScreenshotPlan blocks = ScreenshotPlan.of(shape.bounds(), ScreenshotPlan.MAX_PX, startScale);
		if (blocks == null || blocks.scale() >= 0) {
			return blocks; // celle intere in ogni caso: inutile cercare
		}
		for (ScreenshotRenderer.Layer l : layers) {
			if (l.blocks() != null && l.blocks().tiles().anyCaptured(shape, hidden).join()) {
				return blocks;
			}
		}
		return ScreenshotPlan.of(shape.bounds());
	}

	/**
	 * Main thread (WP-81): i pin delle dimensioni dei layer nei chunk dei dati che coprono {@code area} (dall'indice dello
	 * store, nell'ordine dello store: il più recente in fondo) e tutti i checkpoint (lista immutabile dello store); la
	 * selezione esatta la fa {@link ScreenshotMarkers#of}. Senza store o con l'opzione spenta, nulla.
	 */
	static MarkerSnapshot markers(Map<DimKey, Integer> scaleShifts, ChunkRect area, boolean withCheckpoints,
			boolean withPins) {
		List<Checkpoint> checkpoints = List.of();
		CheckpointStore cs = withCheckpoints ? Checkpoints.current() : null;
		if (cs != null) {
			checkpoints = cs.all();
		}
		List<Pin> pins = List.of();
		PinStore ps = withPins ? Pins.current() : null;
		if (ps != null) {
			PinIndex index = ps.index();
			int[] orders = new int[0];
			for (Map.Entry<DimKey, Integer> e : scaleShifts.entrySet()) {
				int s = e.getValue();
				int[] found = index.query(e.getKey(), area.minX() >> s, area.minZ() >> s, area.maxX() >> s,
						area.maxZ() >> s);
				int n = orders.length;
				orders = Arrays.copyOf(orders, n + found.length);
				System.arraycopy(found, 0, orders, n, found.length);
			}
			Arrays.sort(orders); // l'ordine dello store anche tra le due dimensioni dell'overlay
			List<Pin> out = new ArrayList<>(orders.length);
			for (int o : orders) {
				out.add(index.pin(o));
			}
			pins = List.copyOf(out);
		}
		return pins.isEmpty() && checkpoints.isEmpty() ? MarkerSnapshot.NONE : new MarkerSnapshot(pins, checkpoints);
	}

	/** {@code <worldId>_<vista>_<yyyyMMdd-HHmmss>.png} (SPEC §10). */
	static String fileName(WorldId world, String viewId, LocalDateTime time) {
		return world.id() + "_" + viewName(viewId) + "_" + TIME.format(time) + ".png";
	}

	/**
	 * Nome breve della vista per il file: senza il prefisso {@code teoe_map:} e senza {@code minecraft:}, con i
	 * caratteri non ammessi sostituiti da {@code _} (es. {@code overworld}, {@code the_nether}, {@code overlay}).
	 */
	static String viewName(String viewId) {
		String s = viewId;
		String mod = TeoeMapClient.MOD_ID + ":";
		if (s.startsWith(mod)) {
			s = s.substring(mod.length());
		}
		if (s.startsWith("minecraft:")) {
			s = s.substring("minecraft:".length());
		}
		s = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
		return s.isEmpty() ? "view" : s;
	}

	/**
	 * Dimensioni del PNG per il messaggio di avanzamento; ai livelli ≥ 1 segnala il livello e quanti chunk vale un
	 * pixel (SPEC §10: "se L > 0 il toast lo segnala"; dal WP-50 l'action bar), con la scala sotto 0 quanti blocchi (WP-129).
	 */
	static Component sizeMessage(ScreenshotPlan plan) {
		if (plan.scale() < 0) {
			int blocks = plan.blocksPerPixel();
			return blocks == 1 ? Component.translatable("teoe_map.screenshot.size.block", plan.width(), plan.height())
					: Component.translatable("teoe_map.screenshot.size.blocks", plan.width(), plan.height(), blocks, blocks);
		}
		if (plan.reduced()) {
			return Component.translatable("teoe_map.screenshot.size.reduced", plan.width(), plan.height(), plan.level(),
					plan.chunksPerPixel(), plan.chunksPerPixel());
		}
		return Component.translatable("teoe_map.screenshot.size", plan.width(), plan.height());
	}

	private void scheduleNext() {
		io.run(this::step).whenComplete((v, e) -> {
			if (e != null) {
				fail(e); // executor chiuso (uscita dal gioco)
			}
		});
	}

	/** Una striscia, sul thread di IO; poi accoda la successiva oppure chiude il file. */
	private void step() {
		try {
			if (writer == null) {
				open();
			}
			renderer.renderStrip(next++, writer);
			if (next < renderer.strips()) {
				progress();
				scheduleNext();
				return;
			}
			writer.close();
			writer = null;
			Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
			RUNNING.set(false);
			TeoeMapClient.LOGGER.info("Screenshot salvato: {}", target);
			Path done = target;
			onMain(() -> done(done));
		} catch (Throwable e) {
			fail(e);
		}
	}

	/** Primo task: piano, renderer con i marker (icone dalle risorse), poi il file. */
	private void open() throws IOException {
		plan = Objects.requireNonNull(plan(shape, layers, hidden, startScale)); // l'area troppo grande l'ha già rifiutata start
		TeoeMapClient.LOGGER.info("Screenshot {}: scala {}, {}×{} px", fileName, plan.scale(), plan.width(), plan.height());
		ScreenshotMarkers markers = ScreenshotMarkers.EMPTY;
		if (!snapshot.pins().isEmpty() || !snapshot.checkpoints().isEmpty()) {
			MarkerSprites sprites = snapshot.pins().isEmpty() ? new MarkerSprites(null, Map.of())
					: MarkerSprites.load(snapshot.iconIds());
			markers = ScreenshotMarkers.of(plan, shape, ScreenshotMarkers.scaleShifts(layers), snapshot.pins(),
					snapshot.checkpoints(), sprites, hidden);
			TeoeMapClient.LOGGER.info("Screenshot {}: {} marker", fileName, markers.size());
		}
		// WP-84: con un poligono le celle fuori sono trasparenti; i limiti del piano valgono sul rettangolo che lo contiene
		ChunkShape mask = shape.isRect() ? null : shape;
		renderer = new ScreenshotRenderer(plan, layers, palette, mask, markers, hidden);
		Files.createDirectories(dir);
		target = dir.resolve(fileName);
		String base = fileName.substring(0, fileName.length() - ".png".length());
		for (int i = 2; Files.exists(target); i++) {
			target = dir.resolve(base + "_" + i + ".png");
		}
		part = target.resolveSibling(target.getFileName() + ".part");
		writer = new StreamingPngWriter(new BufferedOutputStream(Files.newOutputStream(part), 1 << 16), plan.width(),
				plan.height());
	}

	private void progress() {
		long now = System.nanoTime();
		if (now - lastProgress < PROGRESS_INTERVAL_NANOS) {
			return;
		}
		lastProgress = now;
		int percent = (int) (100L * next / renderer.strips());
		Component size = sizeMessage(plan);
		onMain(() -> {
			if (RUNNING.get()) {
				MapMessages.info(MapMessages.withDetail(Component.translatable("teoe_map.screenshot.progress",
						percent), size));
			}
		});
	}

	private void fail(Throwable e) {
		if (writer != null) {
			try {
				writer.close();
			} catch (IOException | RuntimeException ignored) {
				// file incompleto: si cancella qui sotto
			}
			writer = null;
		}
		if (part != null) {
			try {
				Files.deleteIfExists(part);
			} catch (IOException ignored) {
				// resta un .part: innocuo
			}
		}
		RUNNING.set(false);
		TeoeMapClient.LOGGER.error("Screenshot {} non riuscito", fileName, e);
		String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
		onMain(() -> MapMessages.error(MapMessages.withDetail(Component.translatable("teoe_map.screenshot.failed"),
				Component.literal(message))));
	}

	private void done(Path file) {
		MutableComponent link = Component.literal(file.getFileName().toString()).withStyle(ChatFormatting.UNDERLINE)
				.withStyle(s -> s.withClickEvent(new ClickEvent.OpenFile(file.toAbsolutePath())));
		MapMessages.chat(doneMessage(plan, link)); // il link cliccabile; WP-50: niente più toast "salvato"
	}

	/** Il messaggio finale, con quanto vale un pixel se non è un chunk. */
	static Component doneMessage(ScreenshotPlan plan, Component link) {
		if (plan.scale() < 0) {
			int blocks = plan.blocksPerPixel();
			return blocks == 1 ? Component.translatable("teoe_map.screenshot.done.block", link)
					: Component.translatable("teoe_map.screenshot.done.blocks", link, blocks, blocks);
		}
		return plan.reduced()
				? Component.translatable("teoe_map.screenshot.done.reduced", link, plan.level(), plan.chunksPerPixel(),
						plan.chunksPerPixel())
				: Component.translatable("teoe_map.screenshot.done", link);
	}

	private static void onMain(Runnable r) {
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) {
			mc.execute(r);
		}
	}
}
