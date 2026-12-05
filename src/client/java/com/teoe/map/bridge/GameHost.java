package com.teoe.map.bridge;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.api.SessionInfo;
import com.teoe.map.api.TeoeMapPlugin;
import com.teoe.map.checkpoint.CheckpointStore;
import com.teoe.map.checkpoint.Checkpoints;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.NavActions;
import com.teoe.map.nav.NavQueueStore;
import com.teoe.map.nav.Navigation;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.pin.PinStore;
import com.teoe.map.pin.Pins;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Il collante dell'API pubblica con la mod e con Minecraft (WP-49): l'{@link ApiRuntime.Host} del gioco, gli agganci
 * agli store di checkpoint, pin (WP-80) e code di ogni sessione, gli eventi di sessione e la chiamata dei plugin dell'entrypoint
 * {@code "teoe_map"}.
 * <p>
 * Gli store di checkpoint, pin e code si aprono dal main thread ({@code Checkpoints.current()},
 * {@code Pins.current()}, {@code Navigation.current()}); da un altro thread si legge l'ultimo store aperto, se è del mondo della sessione
 * corrente.
 */
public final class GameHost implements ApiRuntime.Host {
	/** Nome dell'entrypoint Fabric dei plugin. */
	public static final String ENTRYPOINT = "teoe_map";

	/**
	 * Uno store aperto e il mondo per cui è stato aperto ({@code Checkpoints} tiene lo stesso store se si rientra nello
	 * stesso mondo, quindi conta il mondo e non l'istanza della sessione).
	 */
	private record Opened<S>(WorldId world, S store) {
	}

	private volatile @Nullable Opened<CheckpointStore> checkpointStore;
	private volatile @Nullable Opened<PinStore> pinStore;
	private volatile @Nullable Opened<NavQueueStore> navStore;

	private GameHost() {
	}

	/**
	 * Chiamato una volta alla fine di {@code onInitializeClient}, dopo checkpoint, pin, navigazione e sessione: installa
	 * l'API e chiama i plugin.
	 */
	public static void init() {
		GameHost host = new GameHost();
		ApiRuntime runtime = new ApiRuntime(host);
		Checkpoints.addOpenListener(store -> {
			host.checkpointStore = new Opened<>(store.worldId(), store);
			store.addListener(() -> runtime.checkpointChanges.dispatch(Runnable::run));
		});
		Pins.addOpenListener(store -> {
			host.pinStore = new Opened<>(store.worldId(), store);
			store.addListener(() -> runtime.pinChanges.dispatch(Runnable::run));
		});
		Navigation.addOpenListener(store -> {
			host.navStore = new Opened<>(store.worldId(), store);
			store.queues().addListener(() -> runtime.navigationChanges.dispatch(Runnable::run));
		});
		// Registrati dopo SessionManager: al JOIN la sessione è già aperta. Il tick recupera un DISCONNECT perso.
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(() -> sync(runtime)));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> sync(runtime)));
		ClientTickEvents.END_CLIENT_TICK.register(client -> sync(runtime));
		TeoeMapApiImpl.install(runtime);
		callPlugins();
	}

	/** Main thread: gli eventi di sessione allineati alla sessione corrente. */
	private static void sync(ApiRuntime runtime) {
		MapSession session = MapSession.current().orElse(null);
		runtime.syncSession(session, session == null ? null : new SessionInfo(session.worldId().id()));
	}

	private static void callPlugins() {
		List<EntrypointContainer<TeoeMapPlugin>> plugins;
		try {
			plugins = FabricLoader.getInstance().getEntrypointContainers(ENTRYPOINT, TeoeMapPlugin.class);
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Impossibile leggere gli entrypoint \"{}\"", ENTRYPOINT, e);
			return;
		}
		int ok = 0;
		for (EntrypointContainer<TeoeMapPlugin> c : plugins) {
			String modId = c.getProvider().getMetadata().getId();
			if (TeoeMapApiImpl.callPlugin(modId, c::getEntrypoint)) {
				ok++;
			}
		}
		TeoeMapClient.LOGGER.info("tEoE Map: API pronta, {} plugin su {}", ok, plugins.size());
	}

	// ------------------------------------------------------------------ Host

	@Override
	public boolean isMainThread() {
		return Minecraft.getInstance().isSameThread();
	}

	@Override
	public @Nullable SessionInfo session() {
		MapSession s = MapSession.current().orElse(null);
		return s == null ? null : new SessionInfo(s.worldId().id());
	}

	@Override
	public @Nullable CheckpointStore checkpoints() {
		return isMainThread() ? Checkpoints.current() : ifCurrent(checkpointStore);
	}

	@Override
	public @Nullable PinStore pins() {
		return isMainThread() ? Pins.current() : ifCurrent(pinStore);
	}

	@Override
	public @Nullable NavQueueStore navigation() {
		return isMainThread() ? Navigation.current() : ifCurrent(navStore);
	}

	private static <S> @Nullable S ifCurrent(@Nullable Opened<S> opened) {
		MapSession session = MapSession.current().orElse(null);
		return opened != null && session != null && session.worldId().equals(opened.world()) ? opened.store() : null;
	}

	@Override
	public @Nullable MapStorage storage() {
		return MapSession.current().map(MapSession::storage).orElse(null);
	}

	@Override
	public @Nullable IoExecutor io() {
		return SessionManager.io();
	}

	@Override
	public Executor mainThread() {
		return Minecraft.getInstance();
	}

	@Override
	public @Nullable DimKey playerDim() {
		return Navigation.playerDim();
	}

	@Override
	public @Nullable BlockXZ playerPos() {
		LocalPlayer p = Minecraft.getInstance().player;
		return p == null ? null : new BlockXZ(p.getBlockX(), p.getBlockZ());
	}

	@Override
	public TrailFollower.@Nullable Start startFollow() {
		return Navigation.tryStartFollow(null);
	}

	@Override
	public boolean scanNetherTrails(ChunkRect netherRect, BlockXZ start, CompletableFuture<UUID> result) {
		return NavActions.scanNetherTrails(netherRect, start, result);
	}

	@Override
	public long currentTimeMillis() {
		return System.currentTimeMillis();
	}
}
