package com.teoe.map.bridge;

import com.teoe.map.api.CheckpointApi;
import com.teoe.map.api.MapCheckpoint;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.Subscription;
import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.checkpoint.CheckpointStore;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * {@link CheckpointApi} per una mod (WP-49): legge tutti i checkpoint dello store della sessione, modifica ed elimina
 * solo quelli con {@code source} uguale al suo mod id. Java puro.
 */
final class CheckpointApiImpl implements CheckpointApi {
	private final String modId;
	private final ApiRuntime runtime;
	/** L'ultima lista dello store convertita: lo store la sostituisce a ogni modifica, quindi basta l'identità. */
	private volatile @Nullable Converted cache;

	private record Converted(List<Checkpoint> source, List<MapCheckpoint> converted) {
	}

	CheckpointApiImpl(String modId, ApiRuntime runtime) {
		this.modId = modId;
		this.runtime = runtime;
	}

	@Override
	public List<MapCheckpoint> all() {
		CheckpointStore store = runtime.host.checkpoints();
		if (store == null) {
			return List.of();
		}
		List<Checkpoint> list = store.all();
		Converted c = cache;
		if (c == null || c.source() != list) {
			c = new Converted(list, Conversions.toApiCheckpoints(list));
			cache = c;
		}
		return c.converted();
	}

	@Override
	public List<MapCheckpoint> in(MapDimension dim) {
		Objects.requireNonNull(dim, "dim");
		List<MapCheckpoint> out = new ArrayList<>();
		for (MapCheckpoint c : all()) {
			if (c.dim().equals(dim)) {
				out.add(c);
			}
		}
		return List.copyOf(out);
	}

	@Override
	public List<MapCheckpoint> own() {
		List<MapCheckpoint> out = new ArrayList<>();
		for (MapCheckpoint c : all()) {
			if (modId.equals(c.source())) {
				out.add(c);
			}
		}
		return List.copyOf(out);
	}

	@Override
	public Optional<MapCheckpoint> get(UUID id) {
		Objects.requireNonNull(id, "id");
		for (MapCheckpoint c : all()) {
			if (c.id().equals(id)) {
				return Optional.of(c);
			}
		}
		return Optional.empty();
	}

	@Override
	public boolean isMine(MapCheckpoint checkpoint) {
		return modId.equals(checkpoint.source());
	}

	@Override
	public CompletableFuture<Void> loaded() {
		CheckpointStore store = runtime.host.checkpoints();
		if (store == null) {
			return CompletableFuture.failedFuture(ApiRuntime.noSession());
		}
		return store.loaded().copy(); // la mod non può completare il future dello store
	}

	@Override
	public MapCheckpoint add(MapDimension dim, int x, int z, String name, int argb) {
		Objects.requireNonNull(dim, "dim");
		CheckpointStore store = runtime.requireCheckpoints();
		Checkpoint c = new Checkpoint(UUID.randomUUID(), name(name), argb, Conversions.toInternal(dim), x, z,
				runtime.host.currentTimeMillis(), modId);
		store.add(c);
		return Conversions.toApi(c);
	}

	@Override
	public MapCheckpoint update(UUID id, String name, int argb, int x, int z) {
		Objects.requireNonNull(id, "id");
		CheckpointStore store = runtime.requireCheckpoints();
		Checkpoint old = store.get(id);
		if (old == null) {
			throw new IllegalArgumentException("Checkpoint " + id + " inesistente");
		}
		requireOwn(old);
		Checkpoint c = old.with(name(name), argb, x, z);
		store.update(c);
		return Conversions.toApi(c);
	}

	@Override
	public boolean remove(UUID id) {
		Objects.requireNonNull(id, "id");
		CheckpointStore store = runtime.requireCheckpoints();
		Checkpoint old = store.get(id);
		if (old == null) {
			return false;
		}
		requireOwn(old);
		store.remove(id);
		return true;
	}

	@Override
	public int removeAllOwn() {
		CheckpointStore store = runtime.requireCheckpoints();
		int n = 0;
		for (Checkpoint c : store.all()) {
			if (modId.equals(c.source())) {
				store.remove(c.id());
				n++;
			}
		}
		return n;
	}

	@Override
	public Subscription onChange(Runnable listener) {
		return runtime.checkpointChanges.add(modId, listener);
	}

	private void requireOwn(Checkpoint c) {
		if (!modId.equals(c.source())) {
			String owner = c.source() == null ? "del giocatore" : "della mod " + c.source();
			throw new IllegalArgumentException("Il checkpoint " + c.id() + " è " + owner + ": la mod " + modId
					+ " modifica ed elimina solo i suoi");
		}
	}

	/** Il nome come lo salva lo store; vuoto → {@link IllegalArgumentException}. */
	private static String name(String name) {
		String n = CheckpointStore.sanitizeName(Objects.requireNonNull(name, "name"));
		if (n.isEmpty()) {
			throw new IllegalArgumentException("Nome del checkpoint vuoto");
		}
		return n;
	}
}
