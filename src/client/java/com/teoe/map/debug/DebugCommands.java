package com.teoe.map.debug;

import static com.teoe.map.action.MapMessages.coord;
import static com.teoe.map.compat.Commands.argument;
import static com.teoe.map.compat.Commands.literal;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.compat.Chunks;
import com.teoe.map.compat.Client;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.elytra.ElytraDump;
import com.teoe.map.elytra.ElytraPathPreview;
import com.teoe.map.hide.HideCommands;
import com.teoe.map.nav.Navigation;
import com.teoe.map.nav.follow.TrailChunkLog;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.pin.Pin;
import com.teoe.map.pin.PinStore;
import com.teoe.map.pin.Pins;
import com.teoe.map.render.CacheStats;
import com.teoe.map.render.TileTextureCache;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;
import com.teoe.map.storage.AtomicFiles;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapController;

import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Comandi client di debug sotto {@code /teoemap} (WP12):
 * <ul>
 *   <li>{@code fill <noise|trails|dense|checker> <radiusChunks> [density]}: dati sintetici nella dimensione corrente,
 *       in un quadrato di lato {@code 2·radius + 1} centrato sul chunk del giocatore ({@link SyntheticFill}, sul thread
 *       di IO, avanzamento in chat); {@code fill stop} lo interrompe. Uno alla volta;</li>
 *   <li>{@code rebuild}: {@link DimensionStore#rebuildPyramid()} sulla dimensione corrente;</li>
 *   <li>{@code stats}: tile su disco per livello e spazio occupato (scansione su un thread a parte), cache dei tile
 *       (hit/miss, MB, texture), upload per frame, chunk mappati con i blocchi (WP-127);</li>
 *   <li>{@code wipe confirm}: cancella i dati della dimensione corrente (non {@code checkpoints.json}), compreso il
 *       registro cronologico dei chunk (WP-47) e i blocchi mappati (WP-127, le aree restano);</li>
 *   <li>{@code follow status}: il trail follower (WP-47): navigatore, tipo di trail, registro della dimensione,
 *       stato del navigatore, goal corrente ed esclusi;</li>
 *   <li>{@code debug}: mostra o nasconde l'overlay di debug ({@link DebugOverlay});</li>
 *   <li>{@code elytra path <x> <z>}: anteprima del percorso elytra dal giocatore a {@code (x, z)} nel Nether, disegnata
 *       sulla mappa ({@link ElytraPathPreview}, WP-32); {@code elytra clear} la cancella;</li>
 *   <li>{@code elytra dump [raggio]}: fotografia del pilota elytra ({@link ElytraDump}, WP-42) in
 *       {@code <gameDir>/teoe_map/diagnostics/elytra-<data>.json}, scritta sul thread di IO;</li>
 *   <li>{@code api …}: prova dell'API pubblica senza una mod esterna ({@link ApiDebugCommands}, WP-49);</li>
 *   <li>{@code pins fill <numero> <raggio>}: pin sintetici ({@link SyntheticPins}, WP-79) nella dimensione corrente,
 *       entro {@code raggio} blocchi per asse dal giocatore, per provare il disegno con molti pin;
 *       {@code pins clear} toglie solo quelli sintetici.</li>
 * </ul>
 * Tutti i comandi partono dal main thread e non fanno IO lì.
 * <p>
 * <b>Nascosti</b> (WP-49, richiesta dell'operatore): si registrano solo con l'opzione JVM
 * {@code -D}{@value #ENABLE_PROPERTY}{@code =true} o con {@code teoe_map.autorun} (che li usa); altrimenti
 * per il client esistono solo i comandi pubblici: {@code /teoemap elytra dump [raggio]} (WP-53), {@code /teoemap debug}
 * (WP-107) e i comandi delle aree nascoste {@code /teoemap hide|show|delete <id>} ({@link HideCommands}, WP-108),
 * richieste dell'operatore.
 */
public final class DebugCommands {
	/** L'opzione JVM che rende disponibili i comandi. */
	public static final String ENABLE_PROPERTY = "teoe_map.debugCommands";
	/** Seme fisso: due {@code fill} uguali scrivono le stesse celle. */
	static final long SEED = 0x7E0E_3A9L;
	static final int MAX_RADIUS = 500_000;
	/** Pin sintetici al massimo per {@code pins fill}. */
	static final int MAX_PINS = 200_000;
	private static final long PROGRESS_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(10);

	/** Scansione del disco per {@code stats}: fuori dal main thread e senza occupare il thread di IO della mappa. */
	private static final ExecutorService SCANNER = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "teoe-map-debug");
		t.setDaemon(true);
		return t;
	});

	/**
	 * Opzione JVM di debug per gli smoke test: {@code -Dteoe_map.autorun="teoemap stats;teoemap debug"} esegue i comandi
	 * (separati da {@code ;}, senza la barra) uno ogni {@code teoe_map.autorunTicks} tick (default 100 = 5 s) dopo
	 * l'ingresso nel mondo, come se fossero scritti in chat.
	 */
	private static final String[] AUTORUN = System.getProperty("teoe_map.autorun", "").isBlank() ? new String[0]
			: System.getProperty("teoe_map.autorun").split(";");
	private static final int AUTORUN_TICKS = Integer.getInteger("teoe_map.autorunTicks", 100);
	private static int autorunNext;
	private static int autorunWait = AUTORUN_TICKS;

	/** Il fill in corso (solo main thread). */
	private static SyntheticFill running;
	private static String runningLabel;

	private DebugCommands() {
	}

	/** {@code true} se i comandi sono disponibili: {@value #ENABLE_PROPERTY} o un {@code autorun}. */
	static boolean enabled() {
		return Boolean.getBoolean(ENABLE_PROPERTY) || AUTORUN.length > 0;
	}

	/** Chiamato una volta da {@code onInitializeClient}: senza {@link #enabled()} registra solo i comandi pubblici. */
	public static void init() {
		if (!enabled()) {
			ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> registerPublic(dispatcher));
			return;
		}
		TeoeMapClient.LOGGER.info("Comandi di debug /teoemap attivi ({})", ENABLE_PROPERTY);
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> register(dispatcher));
		if (AUTORUN.length > 0) {
			ClientTickEvents.END_CLIENT_TICK.register(DebugCommands::autorun);
		}
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
			if (running != null) {
				running.cancel(); // lo store si chiude: il fill si ferma da solo, così non accoda altri batch
			}
		}));
	}

	private static void autorun(Minecraft mc) {
		if (autorunNext >= AUTORUN.length || mc.player == null || mc.getConnection() == null
				|| MapSession.current().isEmpty() || --autorunWait > 0) {
			return;
		}
		autorunWait = AUTORUN_TICKS;
		String cmd = AUTORUN[autorunNext++].trim();
		TeoeMapClient.LOGGER.info("autorun: /{}", cmd);
		mc.getConnection().sendCommand(cmd);
	}

	/** Il fill in corso, per l'overlay (solo main/render thread). */
	static SyntheticFill running() {
		return running;
	}

	static String runningLabel() {
		return runningLabel;
	}

	static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
		dispatcher.register(HideCommands.attach(literal("teoemap"))
				.then(literal("fill")
						.then(literal("stop").executes(c -> stopFill(c.getSource())))
						.then(argument("pattern", StringArgumentType.word())
								.suggests((c, b) -> SharedSuggestionProvider.suggest(
										Arrays.stream(SyntheticPattern.Kind.values()).map(SyntheticPattern.Kind::id), b))
								.then(argument("radiusChunks", IntegerArgumentType.integer(1, MAX_RADIUS))
										.executes(c -> fill(c, null))
										.then(argument("density", DoubleArgumentType.doubleArg(0.0001, 1))
												.executes(c -> fill(c, DoubleArgumentType.getDouble(c, "density")))))))
				.then(literal("elytra")
						.then(literal("path")
								.then(argument("x", IntegerArgumentType.integer())
										.then(argument("z", IntegerArgumentType.integer())
												.executes(c -> elytraPath(c.getSource(),
														IntegerArgumentType.getInteger(c, "x"),
														IntegerArgumentType.getInteger(c, "z"))))))
						.then(literal("clear").executes(c -> elytraClear(c.getSource())))
						.then(dumpNode()))
				.then(literal("follow")
						.then(literal("status").executes(c -> followStatus(c.getSource()))))
				.then(literal("rebuild").executes(c -> rebuild(c.getSource())))
				.then(literal("stats").executes(c -> stats(c.getSource())))
				.then(literal("wipe")
						.executes(c -> {
							c.getSource().sendError(Component.literal(
									"Cancella i dati della dimensione corrente: scrivi /teoemap wipe confirm"));
							return 0;
						})
						.then(literal("confirm").executes(c -> wipe(c.getSource()))))
				.then(ApiDebugCommands.node())
				.then(literal("pins")
						.then(literal("fill")
								.then(argument("count", IntegerArgumentType.integer(1, MAX_PINS))
										.then(argument("radius", IntegerArgumentType.integer(1, MAX_RADIUS))
												.executes(c -> pinsFill(c.getSource(),
														IntegerArgumentType.getInteger(c, "count"),
														IntegerArgumentType.getInteger(c, "radius"))))))
						.then(literal("clear").executes(c -> pinsClear(c.getSource()))))
				.then(debugNode()));
	}

	/**
	 * I comandi pubblici, sempre disponibili anche con quelli di debug nascosti: {@code /teoemap elytra dump [raggio]}
	 * (WP-53), {@code /teoemap debug} (WP-107) e {@code /teoemap hide|show|delete <id>} (WP-108). Stessi nodi
	 * dell'albero completo.
	 */
	static void registerPublic(CommandDispatcher<FabricClientCommandSource> dispatcher) {
		dispatcher.register(HideCommands.attach(literal("teoemap"))
				.then(literal("elytra").then(dumpNode()))
				.then(debugNode()));
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> debugNode() {
		return literal("debug").executes(c -> {
			boolean on = DebugOverlay.toggle();
			c.getSource().sendFeedback(Component.literal("Overlay di debug " + (on ? "attivo" : "spento")));
			return 1;
		});
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> dumpNode() {
		return literal("dump")
				.executes(c -> elytraDump(c.getSource(), ElytraDump.DEFAULT_RADIUS))
				.then(argument("radius", IntegerArgumentType.integer(0, ElytraDump.MAX_RADIUS))
						.executes(c -> elytraDump(c.getSource(), IntegerArgumentType.getInteger(c, "radius"))));
	}

	// ------------------------------------------------------------------ fill

	private static int fill(CommandContext<FabricClientCommandSource> c, Double densityArg) {
		FabricClientCommandSource src = c.getSource();
		SyntheticPattern.Kind kind = SyntheticPattern.Kind.parse(StringArgumentType.getString(c, "pattern"));
		if (kind == null) {
			src.sendError(Component.literal("Pattern sconosciuto: usa noise, trails, dense o checker"));
			return 0;
		}
		MapSession session = MapSession.current().orElse(null);
		if (session == null || session.activeDim() == null) {
			src.sendError(Component.literal("Nessuna sessione della mappa attiva"));
			return 0;
		}
		if (running != null) {
			src.sendError(Component.literal("C'è già un fill in corso (" + runningLabel + "): /teoemap fill stop"));
			return 0;
		}
		int radius = IntegerArgumentType.getInteger(c, "radiusChunks");
		double density = densityArg != null ? densityArg : kind.defaultDensity();
		ChunkPos center = src.getPlayer().chunkPosition();
		ChunkRect area = new ChunkRect(clamp(Chunks.x(center) - (long) radius), clamp(Chunks.z(center) - (long) radius),
				clamp(Chunks.x(center) + (long) radius), clamp(Chunks.z(center) + (long) radius));
		DimKey dim = session.activeDim();
		DimensionStore store = session.storage().dimension(dim);
		SyntheticPattern pattern = SyntheticPattern.create(kind, density, SEED);
		Minecraft mc = Minecraft.getInstance();
		String label = String.format(Locale.ROOT, "%s r=%d%s in %s", kind.id(), radius,
				kind == SyntheticPattern.Kind.TRAILS || kind == SyntheticPattern.Kind.NOISE
						? String.format(Locale.ROOT, " d=%.3f", density) : "", dim.id());
		SyntheticFill fill = SyntheticFill.start(store, SessionManager.io(), area, pattern,
				p -> mc.execute(() -> chat(Component.literal(String.format(Locale.ROOT,
						"fill %s: %.1f%% (%d/%d tile, %,d celle), mancano ~%s", label, p.fraction() * 100,
						p.tilesDone(), p.tilesTotal(), p.cellsWritten(), duration(p.etaSeconds())))
						.withStyle(ChatFormatting.GRAY))),
				PROGRESS_INTERVAL_NANOS);
		running = fill;
		runningLabel = label;
		src.sendFeedback(Component.literal(String.format(Locale.ROOT,
				"fill %s: %,d tile L0 da (%s, %s) a (%s, %s). Avanzamento in chat ogni 10 s; /teoemap fill stop per "
						+ "interrompere", label, fill.tilesTotal(), coord(area.minX()), coord(area.minZ()),
				coord(area.maxX()), coord(area.maxZ()))));
		TeoeMapClient.LOGGER.info("Fill avviato: {}, area {}", label, area);
		fill.future().whenComplete((r, e) -> mc.execute(() -> {
			if (running == fill) {
				running = null;
				runningLabel = null;
			}
			if (e != null) {
				TeoeMapClient.LOGGER.warn("Fill {} interrotto da un errore", label, e);
				chat(Component.literal("fill " + label + " interrotto: " + rootMessage(e)).withStyle(ChatFormatting.RED));
				return;
			}
			String msg = String.format(Locale.ROOT, "fill %s %s: %,d tile, %,d celle scritte in %s (%.0f celle/s)",
					label, r.cancelled() ? "interrotto" : "completato", r.tiles(), r.cellsWritten(),
					duration(Math.round(r.elapsedNanos() / 1e9)), r.cellsWritten() / Math.max(1e-9, r.elapsedNanos() / 1e9));
			TeoeMapClient.LOGGER.info(msg);
			chat(Component.literal(msg).withStyle(r.cancelled() ? ChatFormatting.YELLOW : ChatFormatting.GREEN));
		}));
		return 1;
	}

	/** {@code pins fill}: pin sintetici intorno al giocatore, nella sua dimensione (WP-79). */
	private static int pinsFill(FabricClientCommandSource src, int count, int radius) {
		MapSession session = MapSession.current().orElse(null);
		PinStore store = Pins.current();
		if (session == null || session.activeDim() == null || store == null) {
			src.sendError(Component.literal("Nessuna sessione della mappa attiva"));
			return 0;
		}
		if (!store.isLoaded()) {
			src.sendError(Component.literal("Pin non ancora caricati: riprova tra un attimo"));
			return 0;
		}
		DimKey dim = session.activeDim();
		List<Pin> pins = SyntheticPins.generate(dim, src.getPlayer().getBlockX(), src.getPlayer().getBlockZ(), radius,
				count, SEED + store.all().size(), System.currentTimeMillis());
		store.addAll(pins);
		src.sendFeedback(Component.literal(String.format(Locale.ROOT,
				"%,d pin sintetici in %s entro %,d blocchi; totale %,d. /teoemap pins clear per toglierli", count,
				dim.id(), radius, store.all().size())));
		return 1;
	}

	/** {@code pins clear}: toglie i pin sintetici (WP-79). */
	private static int pinsClear(FabricClientCommandSource src) {
		PinStore store = Pins.current();
		if (store == null) {
			src.sendError(Component.literal("Nessuna sessione della mappa attiva"));
			return 0;
		}
		int removed = store.removeIf(p -> SyntheticPins.SOURCE.equals(p.source()));
		src.sendFeedback(Component.literal(String.format(Locale.ROOT, "%,d pin sintetici tolti; restano %,d", removed,
				store.all().size())));
		return 1;
	}

	private static int stopFill(FabricClientCommandSource src) {
		if (running == null) {
			src.sendError(Component.literal("Nessun fill in corso"));
			return 0;
		}
		running.cancel();
		src.sendFeedback(Component.literal("fill " + runningLabel + ": interruzione richiesta"));
		return 1;
	}

	private static int clamp(long c) {
		return (int) Math.max(-Camera.MAX_CENTER, Math.min(Camera.MAX_CENTER, c));
	}

	// ------------------------------------------------------------------ elytra (WP-32)

	private static int elytraPath(FabricClientCommandSource src, int x, int z) {
		return ElytraPathPreview.start(x, z, src::sendFeedback) ? 1 : 0;
	}

	private static int elytraClear(FabricClientCommandSource src) {
		ElytraPathPreview.clear();
		src.sendFeedback(Component.literal("Anteprima del percorso elytra cancellata"));
		return 1;
	}

	private static final Gson DUMP_GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls()
			.create();

	/** WP-42: raccolta sul main thread, scrittura sul thread di IO, esito in chat. */
	private static int elytraDump(FabricClientCommandSource src, int radius) {
		JsonObject dump = ElytraDump.capture(radius);
		if (dump == null) {
			src.sendError(Component.literal("Nessun giocatore nel mondo"));
			return 0;
		}
		Minecraft mc = Minecraft.getInstance();
		Path file = mc.gameDirectory.toPath().resolve(TeoeMapClient.MOD_ID).resolve("diagnostics")
				.resolve(ElytraDump.fileName(LocalDateTime.now()));
		byte[] bytes = DUMP_GSON.toJson(dump).getBytes(StandardCharsets.UTF_8);
		SessionManager.io().run(() -> AtomicFiles.write(file, bytes)).whenComplete((v, ex) -> mc.execute(() -> {
			if (ex != null) {
				TeoeMapClient.LOGGER.error("Diagnostica elytra non scritta in {}", file, ex);
				src.sendError(Component.literal("Diagnostica elytra non scritta: " + ex.getMessage()));
			} else {
				TeoeMapClient.LOGGER.info("Diagnostica elytra scritta in {}", file);
				src.sendFeedback(Component.literal("Diagnostica elytra: " + file.toAbsolutePath()));
			}
		}));
		return 1;
	}

	// ------------------------------------------------------------------ rebuild, wipe

	private static int rebuild(FabricClientCommandSource src) {
		MapSession session = MapSession.current().orElse(null);
		if (session == null || session.activeDim() == null) {
			src.sendError(Component.literal("Nessuna sessione della mappa attiva"));
			return 0;
		}
		DimKey dim = session.activeDim();
		long t0 = System.nanoTime();
		src.sendFeedback(Component.literal("rebuild di " + dim.id() + " avviato (sul thread di IO)"));
		Minecraft mc = Minecraft.getInstance();
		session.storage().dimension(dim).rebuildPyramid().whenComplete((v, e) -> mc.execute(() -> {
			if (e != null) {
				TeoeMapClient.LOGGER.warn("Rebuild di {} fallito", dim.id(), e);
				chat(Component.literal("rebuild di " + dim.id() + " fallito: " + rootMessage(e))
						.withStyle(ChatFormatting.RED));
			} else {
				chat(Component.literal(String.format(Locale.ROOT, "rebuild di %s completato in %s", dim.id(),
						duration(Math.round((System.nanoTime() - t0) / 1e9)))).withStyle(ChatFormatting.GREEN));
			}
		}));
		return 1;
	}

	private static int wipe(FabricClientCommandSource src) {
		MapSession session = MapSession.current().orElse(null);
		if (session == null || session.activeDim() == null) {
			src.sendError(Component.literal("Nessuna sessione della mappa attiva"));
			return 0;
		}
		DimKey dim = session.activeDim();
		if (running != null && running.store() == session.storage().dimension(dim)) {
			running.cancel(); // il suo store sta per chiudersi
		}
		Minecraft mc = Minecraft.getInstance();
		src.sendFeedback(Component.literal("wipe di " + dim.id() + " avviato"));
		session.trailLogs().wipe(dim); // il file sta nella cartella della dimensione, che il wipe cancella
		session.wipeBlocks(dim); // blocchi mappati (WP-127): anche la loro cartella è lì dentro; le aree restano
		session.storage().wipe(dim).whenComplete((v, e) -> mc.execute(() -> {
			MapController.get().cache().clear(); // texture e snapshot del vecchio store
			if (e != null) {
				TeoeMapClient.LOGGER.warn("Wipe di {} fallito", dim.id(), e);
				chat(Component.literal("wipe di " + dim.id() + " fallito: " + rootMessage(e))
						.withStyle(ChatFormatting.RED));
			} else {
				TeoeMapClient.LOGGER.info("Wipe di {} ({}) completato", dim.id(), session.worldId().id());
				chat(Component.literal("wipe di " + dim.id() + " completato (checkpoint e aree mappate conservati)")
						.withStyle(ChatFormatting.GREEN));
			}
		}));
		return 1;
	}

	// ------------------------------------------------------------------ follow (WP-47)

	private static int followStatus(FabricClientCommandSource src) {
		MapSession session = MapSession.current().orElse(null);
		if (session == null || session.activeDim() == null) {
			src.sendError(Component.literal("Nessuna sessione della mappa attiva"));
			return 0;
		}
		TeoeMapConfig c = TeoeMapConfig.get();
		TrailFollower.Status st = Navigation.follower().status();
		DimKey dim = session.activeDim();
		src.sendFeedback(Component.literal("Trail follower: navigatore " + c.navFollowNavigator + ", trail "
				+ c.navFollowTrail + ", finestra " + c.navFollowDirectionWindow + " chunk"));
		TrailChunkLog log = session.trailLogs().log(dim);
		if (log == null) {
			src.sendFeedback(Component.literal("Registro di " + dim.id() + ": nessuno (solo Overworld, Nether ed End)"));
		} else {
			src.sendFeedback(Component.literal(String.format(Locale.ROOT,
					"Registro di %s (%s, %d per stato): NEW %d, OLD %d, OLD_GEN %d; aggiunte NEW %d, OLD %d, OLD_GEN %d",
					dim.id(), session.trailLogs().isLoaded(dim) ? "caricato" : "in caricamento", log.capacity(),
					log.size(CellState.NEW), log.size(CellState.OLD), log.size(CellState.OLD_GEN),
					log.totalAdded(CellState.NEW), log.totalAdded(CellState.OLD), log.totalAdded(CellState.OLD_GEN))));
		}
		if (st.task() == null) {
			src.sendFeedback(Component.literal("Follower fermo"));
		} else {
			String goal = st.goal() == null ? "?" : String.format(Locale.ROOT, "chunk %s, %s (blocchi %s %s)",
					coord(st.goal().chunkX()), coord(st.goal().chunkZ()), coord(TrailFollower.goalBlock(st.goal()).x()),
					coord(TrailFollower.goalBlock(st.goal()).z()));
			src.sendFeedback(Component.literal("Segue l'azione " + st.task() + " in " + Objects.requireNonNull(st.dim()).id()
					+ ": goal " + goal));
		}
		src.sendFeedback(Component.literal(String.format(Locale.ROOT,
				"%s: %s; candidati %d, goal esclusi %d, tick senza avvicinarsi %d", st.navigator(),
				st.navigatorStatus().isEmpty() ? "-" : st.navigatorStatus(), st.candidates(), st.abandoned(),
				st.noProgress())));
		return 1;
	}

	// ------------------------------------------------------------------ stats

	private static int stats(FabricClientCommandSource src) {
		MapSession session = MapSession.current().orElse(null);
		if (session == null || session.activeDim() == null) {
			src.sendError(Component.literal("Nessuna sessione della mappa attiva"));
			return 0;
		}
		DimKey dim = session.activeDim();
		TileTextureCache cache = MapController.get().cache();
		CacheStats cs = cache.stats();
		long hits = cache.hits();
		long misses = cache.misses();
		src.sendFeedback(Component.literal("tEoE Map stats: " + dim.id() + " (" + session.worldId().id() + ")")
				.withStyle(ChatFormatting.GOLD));
		src.sendFeedback(Component.literal(String.format(Locale.ROOT,
				"Cache dati: %d tile, %.1f/%d MB | texture %d/%d (%.0f MB di VRAM)", cs.dataTiles(),
				cs.dataBytes() / 1048576.0, cs.dataBudgetBytes() >> 20, cs.textures(), cs.textureBudget(),
				cs.textures() * 0.25)));
		src.sendFeedback(Component.literal(String.format(Locale.ROOT,
				"Richieste: hit %,d, miss %,d (hit rate %.1f%%) | caricamenti %,d, dalla cache dati %,d | errori %d",
				hits, misses, hits + misses == 0 ? 0 : 100.0 * hits / (hits + misses), cs.loads(), cache.dataHits(),
				cs.errors())));
		src.sendFeedback(Component.literal(String.format(Locale.ROOT,
				"Upload: ultimo frame %d (max %d/frame), in attesa %d, in volo %d, totali %,d | scartati %,d, espulse %,d",
				cs.uploadsLastFrame(), cache.options().uploadsPerFrame(), cs.pendingUploads(), cs.inFlight(),
				cs.uploads(), cs.discarded(), cs.evictions())));
		if (running != null) {
			SyntheticFill.Progress p = running.progress();
			src.sendFeedback(Component.literal(String.format(Locale.ROOT, "fill %s in corso: %.1f%%", runningLabel,
					p.fraction() * 100)));
		}
		Runtime rt = Runtime.getRuntime();
		src.sendFeedback(Component.literal(String.format(Locale.ROOT, "Heap: %d/%d MB (max %d MB)",
				(rt.totalMemory() - rt.freeMemory()) >> 20, rt.totalMemory() >> 20, rt.maxMemory() >> 20)));
		Path dir = session.storage().root().resolve(dim.folderName());
		Minecraft mc = Minecraft.getInstance();
		src.sendFeedback(Component.literal("Disco: scansione di " + dir.getFileName() + " in corso…")
				.withStyle(ChatFormatting.GRAY));
		session.blocks(dim).stats().whenComplete((s, e) -> mc.execute(() -> chat(e != null
				? Component.literal("Blocchi mappati non letti: " + rootMessage(e)).withStyle(ChatFormatting.RED)
				: Component.literal(String.format(Locale.ROOT, "Blocchi mappati: %,d chunk in %,d tile, %s", s.chunks(),
						s.tiles(), DiskUsage.mb(s.bytes()))))));
		SCANNER.execute(() -> {
			List<Component> lines = new ArrayList<>();
			try {
				long t0 = System.nanoTime();
				DiskUsage usage = DiskUsage.scan(dir);
				lines.add(Component.literal("Disco (" + dim.id() + ", scansione "
						+ Math.round((System.nanoTime() - t0) / 1e6) + " ms):"));
				for (String line : usage.describe().split("\n")) {
					lines.add(Component.literal("  " + line));
				}
			} catch (Exception e) {
				lines.add(Component.literal("Scansione del disco fallita: " + e.getMessage())
						.withStyle(ChatFormatting.RED));
			}
			mc.execute(() -> lines.forEach(DebugCommands::chat));
		});
		return 1;
	}

	// ------------------------------------------------------------------ utilità

	private static void chat(Component message) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null) {
			Client.chat(message);
		}
	}

	static String duration(long seconds) {
		if (seconds < 0) {
			return "?";
		}
		if (seconds < 120) {
			return seconds + " s";
		}
		return String.format(Locale.ROOT, "%d min %02d s", seconds / 60, seconds % 60);
	}

	private static String rootMessage(Throwable e) {
		Throwable t = e;
		while (t.getCause() != null) {
			t = t.getCause();
		}
		return t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : "");
	}
}
