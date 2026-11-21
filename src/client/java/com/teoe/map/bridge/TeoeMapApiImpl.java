package com.teoe.map.bridge;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.api.CheckpointApi;
import com.teoe.map.api.ChunkApi;
import com.teoe.map.api.NavigationApi;
import com.teoe.map.api.PinApi;
import com.teoe.map.api.SessionInfo;
import com.teoe.map.api.Subscription;
import com.teoe.map.api.TeoeMapApi;
import com.teoe.map.api.TeoeMapPlugin;
import com.teoe.map.checkpoint.Checkpoint;

import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * {@link TeoeMapApi} per una mod (WP-49): un'istanza per mod id ({@link #forMod}), con le sue
 * {@link CheckpointApiImpl}, {@link PinApiImpl} (WP-80), {@link NavigationApiImpl} e {@link ChunkApiImpl} sullo stesso
 * {@link ApiRuntime}. Il
 * runtime del gioco si installa una volta alla fine dell'inizializzazione ({@link #install}); prima {@link #forMod}
 * lancia {@link IllegalStateException}.
 */
public final class TeoeMapApiImpl implements TeoeMapApi {
	private static final Map<String, TeoeMapApiImpl> INSTANCES = new ConcurrentHashMap<>();
	private static volatile @Nullable ApiRuntime installed;

	private final String modId;
	private final ApiRuntime runtime;
	private final CheckpointApiImpl checkpoints;
	private final PinApiImpl pins;
	private final NavigationApiImpl navigation;
	private final ChunkApiImpl chunks;

	TeoeMapApiImpl(String modId, ApiRuntime runtime) {
		this.modId = validateModId(modId);
		this.runtime = Objects.requireNonNull(runtime, "runtime");
		this.checkpoints = new CheckpointApiImpl(modId, runtime);
		this.pins = new PinApiImpl(modId, runtime);
		this.navigation = new NavigationApiImpl(modId, runtime);
		this.chunks = new ChunkApiImpl(modId, runtime);
	}

	/** {@link TeoeMapApi#forMod}: stessa istanza per lo stesso mod id. */
	public static TeoeMapApi forMod(String modId) {
		String id = validateModId(modId);
		ApiRuntime r = installed;
		if (r == null) {
			throw new IllegalStateException("tEoE Map non ha ancora finito l'inizializzazione: usa l'entrypoint "
					+ "\"teoe_map\" o chiama forMod più tardi");
		}
		return INSTANCES.computeIfAbsent(id, m -> new TeoeMapApiImpl(m, r));
	}

	/** Installa il runtime del gioco (una volta, da {@link GameHost#init}). */
	static void install(ApiRuntime runtime) {
		installed = Objects.requireNonNull(runtime, "runtime");
	}

	/**
	 * Il mod id se è valido ({@code [a-z][a-z0-9_-]{1,63}}, come Fabric) e non è {@code "teoe_map"} (riservato al
	 * giocatore: i checkpoint senza {@code source}).
	 *
	 * @throws IllegalArgumentException altrimenti
	 */
	static String validateModId(String modId) {
		Objects.requireNonNull(modId, "modId");
		if (!Checkpoint.isValidSource(modId)) {
			throw new IllegalArgumentException("Mod id non valido: \"" + modId + "\" (serve [a-z][a-z0-9_-]{1,63})");
		}
		if (modId.equals(TeoeMapClient.MOD_ID)) {
			throw new IllegalArgumentException("Il mod id \"" + TeoeMapClient.MOD_ID + "\" è riservato");
		}
		return modId;
	}

	/**
	 * Chiama {@link TeoeMapPlugin#onInitialize} del plugin della mod {@code modId}; un'eccezione (anche
	 * nell'istanziazione, {@code plugin}) si logga e il plugin si ignora.
	 *
	 * @return {@code true} se il plugin si è inizializzato senza errori
	 */
	static boolean callPlugin(String modId, Supplier<TeoeMapPlugin> plugin) {
		try {
			TeoeMapApi api = forMod(modId);
			plugin.get().onInitialize(api);
			return true;
		} catch (RuntimeException | LinkageError e) {
			TeoeMapClient.LOGGER.error("Plugin di tEoE Map della mod {} non inizializzato", modId, e);
			return false;
		}
	}

	@Override
	public String modId() {
		return modId;
	}

	@Override
	public Optional<SessionInfo> session() {
		return Optional.ofNullable(runtime.host.session());
	}

	@Override
	public Subscription onSessionStart(Consumer<SessionInfo> listener) {
		return runtime.sessionStarts.add(modId, listener);
	}

	@Override
	public Subscription onSessionEnd(Consumer<SessionInfo> listener) {
		return runtime.sessionEnds.add(modId, listener);
	}

	@Override
	public CheckpointApi checkpoints() {
		return checkpoints;
	}

	@Override
	public PinApi pins() {
		return pins;
	}

	@Override
	public NavigationApi navigation() {
		return navigation;
	}

	@Override
	public ChunkApi chunks() {
		return chunks;
	}
}
