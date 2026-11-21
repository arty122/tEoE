package com.teoe.map.bridge;

import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.MapPin;
import com.teoe.map.api.PinApi;
import com.teoe.map.api.PinRequest;
import com.teoe.map.api.Subscription;
import com.teoe.map.core.DimKey;
import com.teoe.map.pin.Pin;
import com.teoe.map.pin.PinStore;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * {@link PinApi} per una mod (WP-80), sul modello di {@link CheckpointApiImpl}: legge tutti i pin dello store della
 * sessione ({@code Pins.current()}), modifica e toglie solo quelli con {@code source} uguale al suo mod id. Gli
 * argomenti si controllano tutti prima di toccare lo store, così {@link #addAll} e {@link #removeAll} sono tutto o
 * niente. Java puro.
 */
final class PinApiImpl implements PinApi {
	private final String modId;
	private final ApiRuntime runtime;
	/** L'ultima lista dello store convertita: lo store la sostituisce a ogni modifica, quindi basta l'identità. */
	private volatile @Nullable Converted cache;

	private record Converted(List<Pin> source, List<MapPin> converted) {
	}

	PinApiImpl(String modId, ApiRuntime runtime) {
		this.modId = modId;
		this.runtime = runtime;
	}

	// ------------------------------------------------------------------ letture

	@Override
	public List<MapPin> all() {
		PinStore store = runtime.host.pins();
		if (store == null) {
			return List.of();
		}
		List<Pin> list = store.all();
		Converted c = cache;
		if (c == null || c.source() != list) {
			c = new Converted(list, Conversions.toApiPins(list));
			cache = c;
		}
		return c.converted();
	}

	@Override
	public List<MapPin> in(MapDimension dim) {
		Objects.requireNonNull(dim, "dim");
		List<MapPin> out = new ArrayList<>();
		for (MapPin p : all()) {
			if (p.dim().equals(dim)) {
				out.add(p);
			}
		}
		return List.copyOf(out);
	}

	@Override
	public List<MapPin> in(MapDimension dim, ChunkArea area) {
		Objects.requireNonNull(dim, "dim");
		Objects.requireNonNull(area, "area");
		PinStore store = runtime.host.pins();
		if (store == null) {
			return List.of();
		}
		DimKey d = Conversions.toInternal(dim);
		return Conversions.toApiPins(store.index().pinsIn(d, area.minX(), area.minZ(), area.maxX(), area.maxZ()));
	}

	@Override
	public List<MapPin> own() {
		List<MapPin> out = new ArrayList<>();
		for (MapPin p : all()) {
			if (modId.equals(p.source())) {
				out.add(p);
			}
		}
		return List.copyOf(out);
	}

	@Override
	public Optional<MapPin> get(UUID id) {
		Objects.requireNonNull(id, "id");
		PinStore store = runtime.host.pins();
		Pin p = store == null ? null : store.get(id);
		return p == null ? Optional.empty() : Optional.of(Conversions.toApi(p));
	}

	@Override
	public boolean isMine(MapPin pin) {
		return modId.equals(pin.source());
	}

	@Override
	public CompletableFuture<Void> loaded() {
		PinStore store = runtime.host.pins();
		if (store == null) {
			return CompletableFuture.failedFuture(ApiRuntime.noSession());
		}
		return store.loaded().copy(); // la mod non può completare il future dello store
	}

	// ------------------------------------------------------------------ modifiche

	@Override
	public MapPin add(MapDimension dim, int x, int z, @Nullable String icon, @Nullable String label, int worldSize) {
		PinStore store = runtime.requirePins();
		Pin p = newPin(new PinRequest(dim, x, z, icon, label, worldSize));
		requireRoom(store, 1);
		store.add(p);
		return Conversions.toApi(p);
	}

	@Override
	public List<MapPin> addAll(Collection<PinRequest> requests) {
		Objects.requireNonNull(requests, "requests");
		PinStore store = runtime.requirePins();
		List<Pin> pins = new ArrayList<>(requests.size());
		for (PinRequest r : requests) {
			pins.add(newPin(Objects.requireNonNull(r, "request")));
		}
		requireRoom(store, pins.size());
		store.addAll(pins);
		return Conversions.toApiPins(pins);
	}

	@Override
	public MapPin update(UUID id, int x, int z, @Nullable String icon, @Nullable String label) {
		return replace(id, x, z, icon, label, null);
	}

	@Override
	public MapPin update(UUID id, int x, int z, @Nullable String icon, @Nullable String label, int worldSize) {
		return replace(id, x, z, icon, label, worldSize);
	}

	/** Il pin {@code id} con i valori nuovi; {@code worldSize} nullo: quella del pin di prima. */
	private MapPin replace(UUID id, int x, int z, @Nullable String icon, @Nullable String label,
			@Nullable Integer worldSize) {
		Objects.requireNonNull(id, "id");
		PinStore store = runtime.requirePins();
		Pin old = store.get(id);
		if (old == null) {
			throw new IllegalArgumentException("Pin " + id + " inesistente");
		}
		requireOwn(old);
		requireCoordinates(x, z);
		int size = worldSize == null ? old.worldSize() : worldSize(worldSize);
		Pin p = new Pin(old.id(), old.dim(), x, z, old.createdAt(), old.source(), icon(icon), Pin.sanitizeLabel(label),
				size);
		store.add(p); // stesso id: lo sostituisce al suo posto
		return Conversions.toApi(p);
	}

	@Override
	public boolean remove(UUID id) {
		Objects.requireNonNull(id, "id");
		PinStore store = runtime.requirePins();
		Pin old = store.get(id);
		if (old == null) {
			return false;
		}
		requireOwn(old);
		return store.remove(id);
	}

	@Override
	public int removeAll(Collection<UUID> ids) {
		Objects.requireNonNull(ids, "ids");
		PinStore store = runtime.requirePins();
		Set<UUID> present = new HashSet<>();
		for (UUID id : ids) {
			Pin p = store.get(Objects.requireNonNull(id, "id"));
			if (p != null) {
				requireOwn(p); // prima di togliere qualsiasi pin: tutto o niente
				present.add(id);
			}
		}
		return store.removeAll(present);
	}

	@Override
	public int removeAllOwn() {
		PinStore store = runtime.requirePins();
		if (store.count(modId) == 0) {
			return 0;
		}
		return store.removeIf(p -> modId.equals(p.source()));
	}

	@Override
	public Subscription onChange(Runnable listener) {
		return runtime.pinChanges.add(modId, listener);
	}

	// ------------------------------------------------------------------ controlli

	/** Il pin di una richiesta, con un id nuovo e {@code source} = questa mod; argomenti non validi → eccezione. */
	private Pin newPin(PinRequest r) {
		requireCoordinates(r.x(), r.z());
		return new Pin(UUID.randomUUID(), Conversions.toInternal(r.dim()), r.x(), r.z(), runtime.host.currentTimeMillis(),
				modId, icon(r.icon()), Pin.sanitizeLabel(r.label()), worldSize(r.worldSize()));
	}

	private void requireRoom(PinStore store, int added) {
		int have = store.count(modId);
		if (have + (long) added > MAX_PINS_PER_MOD) {
			throw new IllegalStateException("La mod " + modId + " ha già " + have + " pin: con altri " + added
					+ " supererebbe il massimo di " + MAX_PINS_PER_MOD);
		}
	}

	private void requireOwn(Pin p) {
		if (!modId.equals(p.source())) {
			String owner = p.source() == null ? "del giocatore" : "della mod " + p.source();
			throw new IllegalArgumentException("Il pin " + p.id() + " è " + owner + ": la mod " + modId
					+ " modifica e toglie solo i suoi");
		}
	}

	private static void requireCoordinates(int x, int z) {
		if (Math.abs((long) x) > MAX_COORDINATE || Math.abs((long) z) > MAX_COORDINATE) {
			throw new IllegalArgumentException("Coordinate fuori dal mondo: " + x + " " + z + " (al massimo ±"
					+ MAX_COORDINATE + ")");
		}
	}

	/** La grandezza nel mondo se è valida (almeno 1 blocco). */
	private static int worldSize(int worldSize) {
		if (worldSize < 1) {
			throw new IllegalArgumentException("Grandezza nel mondo non valida: " + worldSize + " (almeno 1 blocco, "
					+ "PinApi.UNLIMITED_SIZE = senza limite)");
		}
		return worldSize;
	}

	/** L'id dell'icona se è valido ({@code namespace:percorso}); {@code null} resta {@code null}. */
	private static @Nullable String icon(@Nullable String icon) {
		if (icon != null && !Pin.isValidIcon(icon)) {
			throw new IllegalArgumentException("Id dell'icona non valido: \"" + icon + "\" (serve namespace:percorso, "
					+ "minuscole, cifre e _ - . /)");
		}
		return icon;
	}
}
