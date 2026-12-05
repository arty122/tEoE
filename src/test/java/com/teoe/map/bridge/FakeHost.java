package com.teoe.map.bridge;

import com.teoe.map.api.SessionInfo;
import com.teoe.map.checkpoint.CheckpointStore;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.NavQueueStore;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.pin.PinStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StorageOptions;

import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * Un {@link ApiRuntime.Host} finto per i test dell'API (WP-49): store veri (checkpoint, pin con un orologio finto
 * {@link #nanos}, code, mappa con {@link StorageOptions#forTests()}) aperti con il "main thread" sincrono, giocatore e
 * thread impostabili.
 */
final class FakeHost implements ApiRuntime.Host {
	static final WorldId WORLD = WorldId.ofSingleplayer("api test");

	final IoExecutor io;
	final Path root;
	boolean mainThread = true;
	boolean sessionOpen;
	@Nullable CheckpointStore checkpoints;
	@Nullable PinStore pins;
	/** L'orologio delle scritture raggruppate dei pin. */
	long nanos;
	@Nullable NavQueueStore navigation;
	@Nullable MapStorage storage;
	@Nullable DimKey playerDim = DimKey.OVERWORLD;
	@Nullable BlockXZ playerPos = new BlockXZ(0, 0);
	TrailFollower.@Nullable Start followResult;
	int followCalls;
	final List<ChunkRect> trailScans = new ArrayList<>();
	/** La partenza del planner di ogni scansione delle trail (WP-91), in blocchi dell'Overworld. */
	final List<BlockXZ> trailStarts = new ArrayList<>();
	final List<CompletableFuture<UUID>> trailResults = new ArrayList<>();
	long now = 1_760_000_000_000L;

	FakeHost(IoExecutor io, Path root) {
		this.io = io;
		this.root = root;
	}

	/** Apre la sessione: store caricati. */
	FakeHost open() throws Exception {
		Path dir = root.resolve(WORLD.folderName());
		checkpoints = CheckpointStore.open(WORLD, dir, io, Runnable::run);
		pins = PinStore.open(WORLD, dir, io, Runnable::run, () -> nanos);
		navigation = NavQueueStore.open(WORLD, dir, io, Runnable::run);
		storage = new MapStorage(dir, io, StorageOptions.forTests());
		checkpoints.loaded().get(5, TimeUnit.SECONDS);
		pins.loaded().get(5, TimeUnit.SECONDS);
		navigation.loaded().get(5, TimeUnit.SECONDS);
		sessionOpen = true;
		return this;
	}

	/** Chiude la sessione (gli store restano a chi li ha). */
	void close() {
		sessionOpen = false;
		checkpoints = null;
		pins = null;
		navigation = null;
		if (storage != null) {
			storage.close();
		}
		storage = null;
	}

	@Override
	public boolean isMainThread() {
		return mainThread;
	}

	@Override
	public @Nullable SessionInfo session() {
		return sessionOpen ? new SessionInfo(WORLD.id()) : null;
	}

	@Override
	public @Nullable CheckpointStore checkpoints() {
		return checkpoints;
	}

	@Override
	public @Nullable PinStore pins() {
		return pins;
	}

	@Override
	public @Nullable NavQueueStore navigation() {
		return navigation;
	}

	@Override
	public @Nullable MapStorage storage() {
		return storage;
	}

	@Override
	public @Nullable IoExecutor io() {
		return io;
	}

	@Override
	public Executor mainThread() {
		return Runnable::run;
	}

	@Override
	public @Nullable DimKey playerDim() {
		return playerDim;
	}

	@Override
	public @Nullable BlockXZ playerPos() {
		return playerPos;
	}

	@Override
	public TrailFollower.@Nullable Start startFollow() {
		followCalls++;
		return followResult;
	}

	@Override
	public boolean scanNetherTrails(ChunkRect netherRect, BlockXZ start, CompletableFuture<UUID> result) {
		if (!sessionOpen) {
			return false;
		}
		trailScans.add(netherRect);
		trailStarts.add(start);
		trailResults.add(result);
		return true;
	}

	@Override
	public long currentTimeMillis() {
		return now;
	}
}
