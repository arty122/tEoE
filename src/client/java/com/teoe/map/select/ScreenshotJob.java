package com.teoe.map.select;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.AreaContext;
import com.teoe.map.action.MapMessages;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.WorldId;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.render.MapLayer;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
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
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Un'esportazione di un'area in PNG (SPEC §10), dall'avvio sul main thread al messaggio in chat. Una sola alla volta:
 * una seconda richiesta viene rifiutata con un errore in chat (WP-50: errori in chat, avanzamento nell'action bar,
 * niente toast; {@link MapMessages}).
 * <p>
 * <b>Thread:</b> {@link #start} sul main thread prepara piano, layer, palette e nome del file; la generazione gira sul
 * thread di IO ({@link SessionManager#io()}) <b>una striscia per task</b>: ogni striscia accoda la successiva in fondo
 * alla coda, così le letture della mappa e i flush non aspettano la fine di uno screenshot enorme. Avanzamento, errori
 * e risultato tornano sul main thread ({@code Minecraft.execute}).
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
	private final ScreenshotRenderer renderer;
	private final Path dir;
	private final String fileName;
	private Path target;
	private Path part;
	private StreamingPngWriter writer;
	private int next;
	private long lastProgress;

	private ScreenshotJob(IoExecutor io, ScreenshotRenderer renderer, Path dir, String fileName) {
		this.io = io;
		this.renderer = renderer;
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
		ScreenshotPlan plan = ScreenshotPlan.of(ctx.rectInViewSpace());
		if (plan == null) {
			MapMessages.error(MapMessages.withDetail(Component.translatable("teoe_map.screenshot.too_large"),
					Component.translatable("teoe_map.screenshot.too_large.detail", ScreenshotPlan.MAX_PX)));
			return;
		}
		MapSession session = MapSession.current().orElse(null);
		IoExecutor io = SessionManager.io();
		if (session == null || io == null) {
			return;
		}
		ColorPalette palette = MapController.get().cache().palette();
		// WP-84: con un poligono le celle fuori sono trasparenti; i limiti del piano valgono sul rettangolo che lo contiene
		ChunkShape mask = ctx.shape().isRect() ? null : ctx.shape();
		ScreenshotRenderer renderer = new ScreenshotRenderer(plan, chunkLayers(ctx.view(), session.storage()), palette,
				mask);
		Path dir = Minecraft.getInstance().gameDirectory.toPath().resolve("screenshots").resolve(FOLDER);
		String name = fileName(ctx.world(), ctx.view().id(), LocalDateTime.now());

		RUNNING.set(true);
		ScreenshotJob job = new ScreenshotJob(io, renderer, dir, name);
		TeoeMapClient.LOGGER.info("Screenshot {}: area {}{}, livello {}, {}×{} px", name, plan.area(),
				mask == null ? "" : " (poligono " + mask + ")", plan.level(), plan.width(), plan.height());
		MapMessages.info(MapMessages.withDetail(Component.translatable("teoe_map.screenshot.progress", 0),
				sizeMessage(plan)));
		job.scheduleNext();
	}

	/** Solo i {@link ChunkLayer} attivi della vista, dal basso verso l'alto (niente griglia, checkpoint, giocatore). */
	static List<ScreenshotRenderer.Layer> chunkLayers(MapView view, MapStorage storage) {
		List<ScreenshotRenderer.Layer> out = new ArrayList<>();
		for (MapLayer l : view.layers()) {
			if (l instanceof ChunkLayer c && c.isEnabled()) {
				out.add(new ScreenshotRenderer.Layer(c.dataDim(), c.style(), storage.dimension(c.dataDim())));
			}
		}
		return out;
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
	 * pixel (SPEC §10: "se L > 0 il toast lo segnala"; dal WP-50 l'action bar).
	 */
	static Component sizeMessage(ScreenshotPlan plan) {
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

	private void open() throws IOException {
		Files.createDirectories(dir);
		target = dir.resolve(fileName);
		String base = fileName.substring(0, fileName.length() - ".png".length());
		for (int i = 2; Files.exists(target); i++) {
			target = dir.resolve(base + "_" + i + ".png");
		}
		part = target.resolveSibling(target.getFileName() + ".part");
		ScreenshotPlan plan = renderer.plan();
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
		Component size = sizeMessage(renderer.plan());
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
		ScreenshotPlan plan = renderer.plan();
		MutableComponent link = Component.literal(file.getFileName().toString()).withStyle(ChatFormatting.UNDERLINE)
				.withStyle(s -> s.withClickEvent(new ClickEvent.OpenFile(file.toAbsolutePath())));
		Component message = plan.reduced()
				? Component.translatable("teoe_map.screenshot.done.reduced", link, plan.level(), plan.chunksPerPixel(),
						plan.chunksPerPixel())
				: Component.translatable("teoe_map.screenshot.done", link);
		MapMessages.chat(message); // il link cliccabile; WP-50: niente più toast "salvato"
	}

	private static void onMain(Runnable r) {
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) {
			mc.execute(r);
		}
	}
}
