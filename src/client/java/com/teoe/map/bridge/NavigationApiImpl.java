package com.teoe.map.bridge;

import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.FollowResult;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.NavAction;
import com.teoe.map.api.NavigationApi;
import com.teoe.map.api.ResumeResult;
import com.teoe.map.api.Subscription;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavActions;
import com.teoe.map.nav.NavQueue;
import com.teoe.map.nav.NavQueueStore;
import com.teoe.map.nav.NavQueues;
import com.teoe.map.nav.NavTask;
import com.teoe.map.nav.follow.TrailFollower;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * {@link NavigationApi} (WP-49): le code dello store della sessione, con le stesse azioni delle voci del menu
 * ({@link NavActions}) ma senza toast. Piena libertà: tutte le azioni, anche del giocatore, si toccano per UUID. Java
 * puro.
 * <p>
 * Con le code non ancora caricate gli accodamenti si uniscono al caricamento come quelli del giocatore
 * ({@code NavQueueStore}); le altre modifiche lavorerebbero su code incomplete (e lo stato della navigazione si
 * sovrascrive al caricamento), quindi lanciano {@link IllegalStateException}.
 */
final class NavigationApiImpl implements NavigationApi {
	private final String modId;
	private final ApiRuntime runtime;

	NavigationApiImpl(String modId, ApiRuntime runtime) {
		this.modId = modId;
		this.runtime = runtime;
	}

	// ------------------------------------------------------------------ lettura

	@Override
	public List<NavAction> tasks(MapDimension dim) {
		Objects.requireNonNull(dim, "dim");
		NavQueueStore store = runtime.host.navigation();
		NavQueue q = store == null ? null : store.queue(Conversions.toInternal(dim));
		return q == null ? List.of() : Conversions.toApiTasks(q.tasks());
	}

	@Override
	public Optional<NavAction> task(UUID taskId) {
		Objects.requireNonNull(taskId, "taskId");
		NavQueueStore store = runtime.host.navigation();
		if (store == null) {
			return Optional.empty();
		}
		for (NavQueue q : store.queues().all()) {
			List<NavTask> tasks = q.tasks();
			for (int i = 0; i < tasks.size(); i++) {
				if (tasks.get(i).id().equals(taskId)) {
					return Optional.of(Conversions.toApi(tasks.get(i), i));
				}
			}
		}
		return Optional.empty();
	}

	@Override
	public boolean isRunning() {
		NavQueueStore store = runtime.host.navigation();
		return store != null && store.queues().isRunning();
	}

	@Override
	public boolean hasQueue(MapDimension dim) {
		return NavQueues.hasQueue(Conversions.toInternal(Objects.requireNonNull(dim, "dim")));
	}

	// ------------------------------------------------------------------ accodare

	@Override
	public UUID addGoal(MapDimension dim, int x, int z) {
		return enqueue(dim, d -> NavActions.gotoTask(d, new BlockXZ(x, z), null));
	}

	@Override
	public UUID addGoal(MapDimension dim, int x, int z, String label) {
		Objects.requireNonNull(label, "label");
		return enqueue(dim, d -> NavActions.gotoTask(d, new BlockXZ(x, z), NavTask.sanitizeLabel(label)));
	}

	@Override
	public UUID finishAt(MapDimension dim, int x, int z) {
		return enqueue(dim, d -> NavActions.finishTask(d, new BlockXZ(x, z)));
	}

	@Override
	public UUID spiral(MapDimension dim, int centerX, int centerZ, int turns, int gapChunks) {
		Objects.requireNonNull(dim, "dim");
		checkRange("giri", turns, MIN_SPIRAL_TURNS, MAX_SPIRAL_TURNS);
		checkRange("gap", gapChunks, MIN_GAP_CHUNKS, MAX_GAP_CHUNKS);
		return enqueue(dim, d -> NavActions.spiralTask(d, new BlockXZ(centerX, centerZ), turns, gapChunks));
	}

	@Override
	public UUID scanArea(MapDimension dim, ChunkArea area, int gapChunks) {
		Objects.requireNonNull(dim, "dim");
		Objects.requireNonNull(area, "area");
		if (!dim.equals(MapDimension.OVERWORLD) && !dim.equals(MapDimension.END)) {
			throw new IllegalArgumentException("Scansione d'area solo in Overworld e nell'End, non in " + dim.id());
		}
		checkRange("gap", gapChunks, MIN_GAP_CHUNKS, MAX_GAP_CHUNKS);
		ChunkRect rect = Conversions.toInternal(area);
		// WP-91: coda null, la regola di prima (giocatore o centro dell'area) e non l'ultimo goal della coda come il
		// menu: l'API pubblica non cambia (decisione dell'operatore).
		return enqueue(dim, d -> NavActions.areaScanTask(d, rect, gapChunks,
				NavActions.areaScanStart(rect, d, null, runtime.host.playerDim(), runtime.host.playerPos())));
	}

	@Override
	public CompletableFuture<UUID> scanNetherTrails(ChunkArea netherArea) {
		Objects.requireNonNull(netherArea, "netherArea");
		runtime.requireMainThread();
		ChunkRect netherRect = Conversions.toInternal(netherArea);
		// WP-91: coda null, la regola di prima (giocatore, ×8 dal Nether, o centro dell'area) e non l'ultimo goal della
		// coda Overworld come il menu: l'API pubblica non cambia (decisione dell'operatore).
		BlockXZ start = NavActions.trailScanStart(netherRect, null, runtime.host.playerDim(),
				runtime.host.playerPos());
		CompletableFuture<UUID> result = new CompletableFuture<>();
		runtime.trackScan(result);
		boolean started;
		try {
			started = runtime.host.scanNetherTrails(netherRect, start, result);
		} catch (RuntimeException e) { // area troppo grande
			result.cancel(false);
			throw e;
		}
		if (!started) {
			result.cancel(false);
			throw ApiRuntime.noSession();
		}
		return result.copy(); // la mod non può completare il future della scansione
	}

	@Override
	public FollowResult followTrail() {
		runtime.requireMainThread();
		// WP-92: il follower va anche nell'End (dal menu), l'API pubblica no: WRONG_DIM come prima, senza avviarlo.
		// Con una sessione, come il rifiuto del follower: senza store il risultato resta NO_SESSION.
		if (runtime.host.navigation() != null && DimKey.END.equals(runtime.host.playerDim())) {
			return FollowResult.WRONG_DIM;
		}
		TrailFollower.Start r = runtime.host.startFollow();
		if (r == null) {
			return FollowResult.NO_SESSION;
		}
		return r.error() == null ? FollowResult.STARTED : Conversions.toApi(r.error());
	}

	/** Accoda nella coda di {@code dim} l'azione di {@code task}. */
	private UUID enqueue(MapDimension dim, Function<DimKey, NavTask> task) {
		Objects.requireNonNull(dim, "dim");
		NavQueue q = queueOf(runtime.requireNavigation(), dim);
		NavTask t = task.apply(q.dim());
		q.enqueue(t);
		return t.id();
	}

	// ------------------------------------------------------------------ togliere

	@Override
	public boolean cancel(UUID taskId) {
		Found f = find(taskId);
		if (f == null) {
			return false;
		}
		f.queue().cancelTask(taskId);
		return true;
	}

	@Override
	public boolean skipGoal(UUID taskId) {
		Found f = find(taskId);
		if (f == null) {
			return false;
		}
		if (f.position() == 0) {
			f.queue().skipGoal(); // la testa: come Salta nel menu
		} else {
			f.queue().removeGoal(taskId, f.task().index());
		}
		return true;
	}

	@Override
	public boolean removeGoal(UUID taskId, int goalIndex) {
		Found f = find(taskId);
		if (f == null || goalIndex < 0 || goalIndex >= f.task().waypoints().size()) {
			return false;
		}
		f.queue().removeGoal(taskId, goalIndex);
		return true;
	}

	@Override
	public int clear(MapDimension dim) {
		Objects.requireNonNull(dim, "dim");
		NavQueue q = queueOf(loadedNavigation(), dim);
		int n = q.tasks().size();
		q.clear();
		return n;
	}

	// ------------------------------------------------------------------ stato

	@Override
	public boolean pause() {
		return loadedNavigation().queues().pause();
	}

	@Override
	public ResumeResult resume() {
		runtime.requireMainThread();
		NavQueueStore store = runtime.host.navigation();
		DimKey playerDim = runtime.host.playerDim();
		if (store == null || !store.isLoaded() || playerDim == null) {
			return ResumeResult.NO_SESSION;
		}
		return Conversions.toApi(store.queues().resume(playerDim));
	}

	@Override
	public Subscription onChange(Runnable listener) {
		return runtime.navigationChanges.add(modId, listener);
	}

	// ------------------------------------------------------------------ interno

	/** Un'azione trovata nelle code. */
	private record Found(NavQueue queue, NavTask task, int position) {
	}

	/** L'azione {@code taskId} nelle code caricate (main thread); {@code null} se non c'è. */
	private @Nullable Found find(UUID taskId) {
		Objects.requireNonNull(taskId, "taskId");
		for (NavQueue q : loadedNavigation().queues().all()) {
			List<NavTask> tasks = q.tasks();
			for (int i = 0; i < tasks.size(); i++) {
				if (tasks.get(i).id().equals(taskId)) {
					return new Found(q, tasks.get(i), i);
				}
			}
		}
		return null;
	}

	/** Lo store delle code, caricato, dal main thread; altrimenti {@link IllegalStateException}. */
	private NavQueueStore loadedNavigation() {
		NavQueueStore store = runtime.requireNavigation();
		if (!store.isLoaded()) {
			throw new IllegalStateException("Code di navigazione non ancora caricate: riprova tra poco");
		}
		return store;
	}

	/** La coda di {@code dim}; una dimensione senza coda → {@link IllegalArgumentException}. */
	private static NavQueue queueOf(NavQueueStore store, MapDimension dim) {
		NavQueue q = store.queue(Conversions.toInternal(dim));
		if (q == null) {
			throw new IllegalArgumentException("La dimensione " + dim.id() + " non ha una coda di navigazione "
					+ "(solo Overworld, Nether ed End)");
		}
		return q;
	}

	private static void checkRange(String what, int value, int min, int max) {
		if (value < min || value > max) {
			throw new IllegalArgumentException("Valore di " + what + " " + value + " fuori da " + min + ".." + max);
		}
	}
}
