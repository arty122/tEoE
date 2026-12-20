package com.teoe.map.debug;

import static com.teoe.map.action.MapMessages.coord;
import static com.teoe.map.compat.Commands.argument;
import static com.teoe.map.compat.Commands.literal;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.api.ChunkApi;
import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.ChunkGrid;
import com.teoe.map.api.ChunkState;
import com.teoe.map.api.MapCheckpoint;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.MapPin;
import com.teoe.map.api.PinApi;
import com.teoe.map.api.PinRequest;
import com.teoe.map.api.Subscription;
import com.teoe.map.api.TeoeMapApi;
import com.teoe.map.compat.Client;

import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.ToIntFunction;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * {@code /teoemap api …} (WP-49): prova l'API pubblica senza una mod esterna, con l'istanza
 * {@code forMod("}{@value #MOD_ID}{@code ")}. Le chiamate dell'API sono silenziose: i messaggi in chat sono del
 * comando.
 * <ul>
 *   <li>{@code checkpoint add <nome>} (alla posizione del giocatore), {@code checkpoint list},
 *       {@code checkpoint removeown};</li>
 *   <li>{@code pin add [icona]} (alla posizione del giocatore, WP-80), {@code pin list} (conteggi e i primi
 *       {@value #MAX_LISTED_PINS} di teoemap_debug), {@code pin removeown}, {@code pin fill <n> <raggio> [icona]}
 *       ({@code n} pin a caso entro {@code raggio} blocchi dal giocatore con un solo {@code addAll}, per provare il
 *       carico); {@code pin size <blocchi> add|fill …} come {@code add} e {@code fill} con la grandezza nel mondo
 *       (WP-86, senza: illimitata);</li>
 *   <li>{@code goal <x> <z>} (coda della dimensione del giocatore), {@code cancel <uuid>}, {@code pause},
 *       {@code resume};</li>
 *   <li>{@code events on|off}: conta gli eventi della classificazione per stato e le riconsiderazioni e li scrive nel
 *       log ogni {@value #EVENTS_LOG_SEC} s;</li>
 *   <li>{@code query <raggio>}: gli stati salvati attorno al giocatore (conteggi in chat, griglia nel log e, fino a
 *       raggio {@value #MAX_GRID_RADIUS}, in chat).</li>
 * </ul>
 * Solo main thread.
 */
final class ApiDebugCommands {
	static final String MOD_ID = "teoemap_debug";
	static final int EVENTS_LOG_SEC = 5;
	static final int MAX_GRID_RADIUS = 8;
	static final int MAX_LISTED_PINS = 10;
	private static final int CHECKPOINT_COLOR = 0xFF26C6DA;
	private static final long EVENTS_LOG_NANOS = TimeUnit.SECONDS.toNanos(EVENTS_LOG_SEC);

	// Solo main thread: il conteggio degli eventi.
	private static @Nullable Subscription classifiedSub;
	private static @Nullable Subscription reclassifiedSub;
	private static final Map<ChunkState, Integer> classified = new EnumMap<>(ChunkState.class);
	private static final Map<ChunkState, Integer> firstOnMap = new EnumMap<>(ChunkState.class);
	private static final Map<String, Integer> reclassified = new TreeMap<>();
	private static long lastLog;
	private static boolean tickRegistered;

	private ApiDebugCommands() {
	}

	private static TeoeMapApi api() {
		return TeoeMapApi.forMod(MOD_ID);
	}

	static LiteralArgumentBuilder<FabricClientCommandSource> node() {
		return literal("api")
				.then(literal("checkpoint")
						.then(literal("add").then(argument("name", StringArgumentType.greedyString())
								.executes(c -> run(c, () -> checkpointAdd(c.getSource(),
										StringArgumentType.getString(c, "name"))))))
						.then(literal("list").executes(c -> run(c, () -> checkpointList(c.getSource()))))
						.then(literal("removeown").executes(c -> run(c, () -> checkpointRemoveOwn(c.getSource())))))
				.then(literal("pin")
						.then(pinAddNode(c -> PinApi.UNLIMITED_SIZE))
						.then(literal("list").executes(c -> run(c, () -> pinList(c.getSource()))))
						.then(literal("removeown").executes(c -> run(c, () -> pinRemoveOwn(c.getSource()))))
						.then(pinFillNode(c -> PinApi.UNLIMITED_SIZE))
						.then(literal("size").then(argument("blocks", IntegerArgumentType.integer(1))
								.then(pinAddNode(c -> IntegerArgumentType.getInteger(c, "blocks")))
								.then(pinFillNode(c -> IntegerArgumentType.getInteger(c, "blocks"))))))
				.then(literal("goal").then(argument("x", IntegerArgumentType.integer())
						.then(argument("z", IntegerArgumentType.integer()).executes(c -> run(c, () -> goal(
								c.getSource(), IntegerArgumentType.getInteger(c, "x"),
								IntegerArgumentType.getInteger(c, "z")))))))
				.then(literal("cancel").then(argument("uuid", StringArgumentType.word())
						.executes(c -> run(c, () -> cancel(c.getSource(), StringArgumentType.getString(c, "uuid"))))))
				.then(literal("pause").executes(c -> run(c, () -> pause(c.getSource()))))
				.then(literal("resume").executes(c -> run(c, () -> resume(c.getSource()))))
				.then(literal("events")
						.then(literal("on").executes(c -> run(c, () -> events(c.getSource(), true))))
						.then(literal("off").executes(c -> run(c, () -> events(c.getSource(), false)))))
				.then(literal("query").then(argument("radius", IntegerArgumentType.integer(0,
								(ChunkApi.MAX_QUERY_SIDE - 1) / 2))
						.executes(c -> run(c, () -> query(c.getSource(), IntegerArgumentType.getInteger(c, "radius"))))));
	}

	/** Un sottocomando: le eccezioni dell'API diventano un errore in chat. */
	private static int run(CommandContext<FabricClientCommandSource> c, Runnable cmd) {
		try {
			cmd.run();
			return 1;
		} catch (IllegalArgumentException | IllegalStateException e) {
			c.getSource().sendError(Component.translatable("teoe_map.debug.api.error", e.getMessage()));
			return 0;
		}
	}

	// ------------------------------------------------------------------ checkpoint

	private static void checkpointAdd(FabricClientCommandSource src, String name) {
		LocalPlayer p = player();
		MapCheckpoint c = api().checkpoints().add(playerDim(), p.getBlockX(), p.getBlockZ(), name, CHECKPOINT_COLOR);
		src.sendFeedback(Component.translatable("teoe_map.debug.api.checkpoint.added", c.name(), coord(c.x()),
				coord(c.z()), c.dim().id(), c.id().toString()));
	}

	private static void checkpointList(FabricClientCommandSource src) {
		List<MapCheckpoint> all = api().checkpoints().all();
		src.sendFeedback(Component.translatable("teoe_map.debug.api.checkpoint.list", all.size(),
				api().checkpoints().own().size()));
		for (MapCheckpoint c : all) {
			Component source = c.source() == null ? Component.translatable("teoe_map.debug.api.checkpoint.player")
					: Component.literal(c.source());
			src.sendFeedback(Component.translatable("teoe_map.debug.api.checkpoint.entry", c.name(), coord(c.x()),
					coord(c.z()), c.dim().id(), source).withStyle(api().checkpoints().isMine(c) ? ChatFormatting.AQUA
					: ChatFormatting.GRAY));
		}
	}

	private static void checkpointRemoveOwn(FabricClientCommandSource src) {
		int n = api().checkpoints().removeAllOwn();
		src.sendFeedback(Component.translatable("teoe_map.debug.api.checkpoint.removed", n));
	}

	// ------------------------------------------------------------------ pin (WP-80)

	/** {@code add [icona]} con la grandezza nel mondo {@code size} (WP-86). */
	private static LiteralArgumentBuilder<FabricClientCommandSource> pinAddNode(
			ToIntFunction<CommandContext<FabricClientCommandSource>> size) {
		return literal("add").executes(c -> run(c, () -> pinAdd(c.getSource(), null, size.applyAsInt(c))))
				.then(argument("icon", StringArgumentType.greedyString())
						.executes(c -> run(c, () -> pinAdd(c.getSource(), StringArgumentType.getString(c, "icon"),
								size.applyAsInt(c)))));
	}

	/** {@code fill <n> <raggio> [icona]} con la grandezza nel mondo {@code size} (WP-86). */
	private static LiteralArgumentBuilder<FabricClientCommandSource> pinFillNode(
			ToIntFunction<CommandContext<FabricClientCommandSource>> size) {
		return literal("fill").then(argument("count", IntegerArgumentType.integer(1, PinApi.MAX_PINS_PER_MOD))
				.then(argument("radius", IntegerArgumentType.integer(0, PinApi.MAX_COORDINATE))
						.executes(c -> run(c, () -> pinFill(c.getSource(), IntegerArgumentType.getInteger(c, "count"),
								IntegerArgumentType.getInteger(c, "radius"), null, size.applyAsInt(c))))
						.then(argument("icon", StringArgumentType.greedyString())
								.executes(c -> run(c, () -> pinFill(c.getSource(),
										IntegerArgumentType.getInteger(c, "count"),
										IntegerArgumentType.getInteger(c, "radius"),
										StringArgumentType.getString(c, "icon"), size.applyAsInt(c)))))));
	}

	private static void pinAdd(FabricClientCommandSource src, @Nullable String icon, int worldSize) {
		LocalPlayer p = player();
		MapPin pin = api().pins().add(playerDim(), p.getBlockX(), p.getBlockZ(), icon, null, worldSize);
		src.sendFeedback(Component.translatable("teoe_map.debug.api.pin.added", coord(pin.x()), coord(pin.z()),
				pin.dim().id(), iconText(pin), sizeText(pin), pin.id().toString()));
	}

	private static void pinList(FabricClientCommandSource src) {
		PinApi pins = api().pins();
		List<MapPin> own = pins.own();
		src.sendFeedback(Component.translatable("teoe_map.debug.api.pin.list", pins.all().size(), own.size()));
		for (int i = Math.max(0, own.size() - MAX_LISTED_PINS); i < own.size(); i++) { // i più recenti
			MapPin pin = own.get(i);
			src.sendFeedback(Component.translatable("teoe_map.debug.api.pin.entry", coord(pin.x()), coord(pin.z()),
					pin.dim().id(), iconText(pin), sizeText(pin), pin.id().toString()).withStyle(ChatFormatting.AQUA));
		}
		if (own.size() > MAX_LISTED_PINS) {
			src.sendFeedback(Component.translatable("teoe_map.debug.api.pin.more", own.size() - MAX_LISTED_PINS)
					.withStyle(ChatFormatting.GRAY));
		}
	}

	private static void pinRemoveOwn(FabricClientCommandSource src) {
		int n = api().pins().removeAllOwn();
		src.sendFeedback(Component.translatable("teoe_map.debug.api.pin.removed", n));
	}

	/** {@code count} pin a caso (distribuzione uniforme) entro {@code radius} blocchi per asse dal giocatore. */
	private static void pinFill(FabricClientCommandSource src, int count, int radius, @Nullable String icon,
			int worldSize) {
		LocalPlayer p = player();
		MapDimension dim = playerDim();
		Random rnd = new Random();
		List<PinRequest> requests = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			int x = clampCoordinate((long) p.getBlockX() + rnd.nextInt(2 * radius + 1) - radius);
			int z = clampCoordinate((long) p.getBlockZ() + rnd.nextInt(2 * radius + 1) - radius);
			requests.add(new PinRequest(dim, x, z, icon, "fill " + (i + 1), worldSize));
		}
		long t0 = System.nanoTime();
		api().pins().addAll(requests);
		long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
		TeoeMapClient.LOGGER.info("API pin fill: {} pin in {} ms", count, ms);
		src.sendFeedback(Component.translatable("teoe_map.debug.api.pin.filled", count, radius, ms,
				api().pins().own().size()));
	}

	private static int clampCoordinate(long v) {
		return (int) Math.max(-PinApi.MAX_COORDINATE, Math.min(PinApi.MAX_COORDINATE, v));
	}

	private static Component iconText(MapPin pin) {
		return pin.icon() == null ? Component.translatable("teoe_map.debug.api.pin.flag") : Component.literal(pin.icon());
	}

	/** La grandezza nel mondo del pin (WP-86): "illimitata" o i blocchi. */
	private static Component sizeText(MapPin pin) {
		return pin.unlimitedSize() ? Component.translatable("teoe_map.debug.api.pin.unlimited")
				: Component.translatable("teoe_map.debug.api.pin.blocks", pin.worldSize());
	}

	// ------------------------------------------------------------------ navigazione

	private static void goal(FabricClientCommandSource src, int x, int z) {
		MapDimension dim = playerDim();
		UUID id = api().navigation().addGoal(dim, x, z);
		src.sendFeedback(Component.translatable("teoe_map.debug.api.goal", coord(x), coord(z), dim.id(),
				id.toString()));
	}

	private static void cancel(FabricClientCommandSource src, String uuid) {
		UUID id;
		try {
			id = UUID.fromString(uuid);
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("UUID non valido: " + uuid);
		}
		boolean ok = api().navigation().cancel(id);
		src.sendFeedback(Component.translatable(ok ? "teoe_map.debug.api.cancel" : "teoe_map.debug.api.cancel.none",
				uuid));
	}

	private static void pause(FabricClientCommandSource src) {
		boolean was = api().navigation().pause();
		src.sendFeedback(Component.translatable("teoe_map.debug.api.pause", String.valueOf(was)));
	}

	private static void resume(FabricClientCommandSource src) {
		src.sendFeedback(Component.translatable("teoe_map.debug.api.resume", api().navigation().resume().name()));
	}

	// ------------------------------------------------------------------ eventi

	private static void events(FabricClientCommandSource src, boolean on) {
		if (!tickRegistered) {
			tickRegistered = true;
			ClientTickEvents.END_CLIENT_TICK.register(client -> logEvents(false));
		}
		if (on && classifiedSub == null) {
			resetCounts();
			lastLog = System.nanoTime();
			classifiedSub = api().chunks().onClassified(e -> {
				classified.merge(e.verdict(), 1, Integer::sum);
				if (e.firstOnMap()) {
					firstOnMap.merge(e.verdict(), 1, Integer::sum);
				}
			});
			reclassifiedSub = api().chunks().onReclassified(e -> reclassified.merge(e.from() + " → " + e.to() + " ("
					+ e.dim().id() + ")", 1, Integer::sum));
		} else if (!on && classifiedSub != null) {
			logEvents(true);
			classifiedSub.close();
			classifiedSub = null;
			if (reclassifiedSub != null) {
				reclassifiedSub.close();
				reclassifiedSub = null;
			}
		}
		src.sendFeedback(Component.translatable(on ? "teoe_map.debug.api.events.on" : "teoe_map.debug.api.events.off",
				EVENTS_LOG_SEC));
	}

	private static void logEvents(boolean force) {
		long now = System.nanoTime();
		if (classifiedSub == null || (!force && now - lastLog < EVENTS_LOG_NANOS)) {
			return;
		}
		lastLog = now;
		if (classified.isEmpty() && reclassified.isEmpty()) {
			return;
		}
		TeoeMapClient.LOGGER.info("API eventi (ultimi {} s): classificati {}, prima volta sulla mappa {}, "
				+ "riconsiderati {}", EVENTS_LOG_SEC, classified, firstOnMap, reclassified);
		resetCounts();
	}

	private static void resetCounts() {
		classified.clear();
		firstOnMap.clear();
		reclassified.clear();
	}

	// ------------------------------------------------------------------ letture

	private static void query(FabricClientCommandSource src, int radius) {
		LocalPlayer p = player();
		MapDimension dim = playerDim();
		int cx = p.getBlockX() >> 4;
		int cz = p.getBlockZ() >> 4;
		String here = api().chunks().stateAt(dim, cx, cz).map(Enum::name).orElse("-");
		ChunkArea area = ChunkArea.around(cx, cz, radius);
		api().chunks().query(dim, area).whenComplete((grid, e) -> {
			if (e != null) {
				chat(Component.translatable("teoe_map.debug.api.error", e.getMessage()).withStyle(ChatFormatting.RED));
				return;
			}
			Map<ChunkState, Integer> counts = new EnumMap<>(ChunkState.class);
			for (ChunkState s : ChunkState.values()) {
				counts.put(s, grid.count(s));
			}
			chat(Component.translatable("teoe_map.debug.api.query", area.width(), area.height(), dim.id(), counts,
					here));
			String rows = gridText(grid);
			TeoeMapClient.LOGGER.info("API query {} attorno a {} {} ({}; N=NEW O=OLD G=OLD_GEN S=SOFT_OLD .=UNKNOWN, "
					+ "nord in alto, giocatore al centro):\n{}", area, cx, cz, dim.id(), rows);
			if (radius <= MAX_GRID_RADIUS) {
				for (String row : rows.split("\n")) {
					chat(Component.literal(row).withStyle(ChatFormatting.GRAY));
				}
			}
		});
	}

	/** La griglia in lettere, una riga per Z (nord in alto). */
	static String gridText(ChunkGrid grid) {
		ChunkArea a = grid.area();
		StringBuilder sb = new StringBuilder();
		for (int z = a.minZ(); z <= a.maxZ(); z++) {
			if (z > a.minZ()) {
				sb.append('\n');
			}
			for (int x = a.minX(); x <= a.maxX(); x++) {
				sb.append(switch (grid.get(x, z)) {
					case NEW -> 'N';
					case OLD -> 'O';
					case OLD_GEN -> 'G';
					case SOFT_OLD -> 'S';
					default -> '.';
				});
			}
		}
		return sb.toString();
	}

	// ------------------------------------------------------------------ utilità

	private static LocalPlayer player() {
		LocalPlayer p = Minecraft.getInstance().player;
		if (p == null) {
			throw new IllegalStateException("Nessun giocatore nel mondo");
		}
		return p;
	}

	private static MapDimension playerDim() {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			throw new IllegalStateException("Nessun giocatore nel mondo");
		}
		return new MapDimension(level.dimension().identifier().toString());
	}

	private static void chat(Component message) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null) {
			Client.chat(message);
		}
	}
}
