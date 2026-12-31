package com.teoe.map.stats;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.WorldId;
import com.teoe.map.storage.AtomicFiles;
import com.teoe.map.storage.IoExecutor;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * I {@link WorldStats} di un mondo nel file {@code <worldId>/stats.json} (WP-157). Uno store per sessione, aperto da
 * {@link Stats}, sul modello di {@code pin.PinStore}.
 * <p>
 * <b>File:</b> {@code {"version": 1, "since": <ms epoch>, "goals": {"added", "reached", "followAdded", "followReached"},
 * "distance": {"elytra", "look", "trail", "longestFlight"}, "elytraMillis", "setbacks"}}. Un campo mancante vale 0, uno
 * negativo, non finito o che non è un numero vale 0 con un warning, uno sconosciuto si ignora; {@code since} mancante o
 * non valido diventa il momento del caricamento. Un file illeggibile o di un'altra versione si rinomina in
 * {@code stats.json.corrupt} e si riparte da zero.
 * <p>
 * <b>Caricamento</b> asincrono: i contatori fatti prima che finisca si sommano a quelli letti, e fino ad allora non si
 * scrive. <b>Scritture</b> atomiche sul thread di IO: i contatori cambiano a ogni tick, quindi {@link #tick()} ne avvia una
 * al massimo ogni {@link #WRITE_INTERVAL}, solo se qualcosa è cambiato; {@link #flushNow()} la avvia subito (cambio di
 * dimensione, uscita).
 * <p>
 * <b>Thread:</b> {@link #tick()} e le modifiche dei contatori sul main thread; {@link #flushNow()} e {@link #release()} da
 * qualsiasi thread (il DISCONNECT arriva dal thread di rete).
 */
public final class WorldStatsStore {
	public static final String FILE_NAME = "stats.json";
	public static final int FORMAT_VERSION = 1;
	/** Il tempo minimo tra due scritture di {@link #tick()}. */
	public static final Duration WRITE_INTERVAL = Duration.ofSeconds(30);

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	/** Oltre, un {@code double} non distingue più gli interi. */
	private static final double MAX_COUNT = 1L << 53;

	private final WorldId worldId;
	private final Path file;
	private final IoExecutor io;
	private final LongSupplier nanoClock;
	private final WorldStats stats;
	private final CompletableFuture<Void> loaded = new CompletableFuture<>();
	private final AtomicInteger writes = new AtomicInteger();
	private final Object writeLock = new Object();
	// sotto writeLock
	private boolean isLoaded;
	private boolean released;
	/** Il file non c'è ancora: si scrive anche senza contatori, per la data d'inizio. */
	private boolean missing;
	private long writtenChanges;
	private long lastWriteNanos;

	private WorldStatsStore(WorldId worldId, Path file, IoExecutor io, LongSupplier nanoClock, long now) {
		this.worldId = Objects.requireNonNull(worldId, "worldId");
		this.file = Objects.requireNonNull(file, "file");
		this.io = Objects.requireNonNull(io, "io");
		this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
		this.stats = new WorldStats(now);
	}

	public static WorldStatsStore open(WorldId worldId, Path worldDir, IoExecutor io, Executor mainThread) {
		return open(worldId, worldDir, io, mainThread, System::nanoTime, System.currentTimeMillis());
	}

	/**
	 * Apre lo store del mondo con la cartella {@code worldDir} e ne avvia il caricamento sul thread di IO.
	 *
	 * @param mainThread dove applicare il risultato del caricamento
	 * @param nanoClock  l'orologio delle scritture (nei test uno finto)
	 * @param now        l'inizio dei contatori se il file non c'è, in millisecondi epoch
	 */
	static WorldStatsStore open(WorldId worldId, Path worldDir, IoExecutor io, Executor mainThread,
			LongSupplier nanoClock, long now) {
		Objects.requireNonNull(mainThread, "mainThread");
		WorldStatsStore store = new WorldStatsStore(worldId, worldDir.resolve(FILE_NAME), io, nanoClock, now);
		io.submit(() -> read(store.file, now)).whenComplete((saved, error) -> {
			if (error != null) {
				TeoeMapClient.LOGGER.error("Impossibile leggere {}", store.file, error);
			}
			try {
				mainThread.execute(() -> store.onLoaded(saved));
			} catch (RuntimeException e) { // il client si sta chiudendo
				store.loaded.completeExceptionally(e);
			}
		});
		return store;
	}

	public WorldId worldId() {
		return worldId;
	}

	/** I contatori, da aggiornare sul main thread. */
	public WorldStats stats() {
		return stats;
	}

	/** Si completa sul main thread quando il file è stato letto e sommato. */
	public CompletableFuture<Void> loaded() {
		return loaded;
	}

	public boolean isLoaded() {
		synchronized (writeLock) {
			return isLoaded;
		}
	}

	/** Main thread, a ogni tick del client: scrive se è cambiato qualcosa e sono passati {@link #WRITE_INTERVAL}. */
	public void tick() {
		synchronized (writeLock) {
			if (nanoClock.getAsLong() - lastWriteNanos >= WRITE_INTERVAL.toNanos()) {
				flushNow();
			}
		}
	}

	/** Scrive subito quello che è cambiato. Prima del caricamento non fa nulla. Qualsiasi thread. */
	public void flushNow() {
		synchronized (writeLock) {
			long changes = stats.changes();
			if (!isLoaded || !missing && changes == writtenChanges) {
				return;
			}
			missing = false;
			writtenChanges = changes;
			lastWriteNanos = nanoClock.getAsLong();
			WorldStats snapshot = stats.copy();
			writes.incrementAndGet();
			io.run(() -> AtomicFiles.write(file, toJson(snapshot).getBytes(StandardCharsets.UTF_8)))
					.exceptionally(e -> {
						TeoeMapClient.LOGGER.error("Impossibile salvare {}", file, e);
						return null;
					});
		}
	}

	/**
	 * Lo store non serve più (uscita dal mondo): scrive e, se il caricamento non è ancora finito, scrive al suo termine.
	 * Qualsiasi thread.
	 */
	public void release() {
		synchronized (writeLock) {
			released = true;
		}
		flushNow();
	}

	/** Le scritture avviate finora (per i test). */
	int writesStarted() {
		return writes.get();
	}

	private void onLoaded(@Nullable WorldStats saved) {
		synchronized (writeLock) {
			if (saved != null) {
				stats.addSaved(saved);
			}
			missing = saved == null;
			isLoaded = true;
			lastWriteNanos = nanoClock.getAsLong();
			if (released) {
				flushNow();
			}
		}
		loaded.complete(null);
	}

	// ------------------------------------------------------------------ formato (Java puro)

	/** Thread di IO. {@code null} se il file manca o se era illeggibile (ed è diventato {@code .corrupt}). */
	static @Nullable WorldStats read(Path file, long now) {
		try {
			return fromJson(Files.readString(file, StandardCharsets.UTF_8), now);
		} catch (NoSuchFileException e) {
			return null;
		} catch (IOException | RuntimeException e) {
			Path corrupt = file.resolveSibling(file.getFileName() + ".corrupt");
			TeoeMapClient.LOGGER.warn("{} illeggibile ({}): statistiche da zero, il file è stato rinominato in {}", file,
					e.getMessage(), corrupt.getFileName());
			try {
				Files.move(file, corrupt, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException moveError) {
				TeoeMapClient.LOGGER.warn("Impossibile rinominare {}", file, moveError);
			}
			return null;
		}
	}

	static String toJson(WorldStats s) {
		JsonObject goals = new JsonObject();
		goals.addProperty("added", s.goalsAdded());
		goals.addProperty("reached", s.goalsReached());
		goals.addProperty("followAdded", s.followAdded());
		goals.addProperty("followReached", s.followReached());
		JsonObject distance = new JsonObject();
		distance.addProperty("elytra", s.elytraBlocks());
		distance.addProperty("look", s.lookBlocks());
		distance.addProperty("trail", s.trailBlocks());
		distance.addProperty("longestFlight", s.longestFlight());
		JsonObject root = new JsonObject();
		root.addProperty("version", FORMAT_VERSION);
		root.addProperty("since", s.since());
		root.add("goals", goals);
		root.add("distance", distance);
		root.addProperty("elytraMillis", s.elytraMillis());
		root.addProperty("setbacks", s.setbacks());
		return GSON.toJson(root) + "\n";
	}

	/** @throws JsonParseException se il JSON è malformato, non è un oggetto o ha un'altra {@code version} */
	static WorldStats fromJson(String json, long now) {
		JsonElement parsed = JsonParser.parseString(json);
		if (!parsed.isJsonObject()) {
			throw new JsonParseException("non è un oggetto JSON");
		}
		JsonObject root = parsed.getAsJsonObject();
		JsonElement version = root.get("version");
		if (version == null || !version.isJsonPrimitive() || !version.getAsString().equals(Integer.toString(FORMAT_VERSION))) {
			throw new JsonParseException("versione " + version + ", attesa " + FORMAT_VERSION);
		}
		JsonObject goals = object(root, "goals");
		JsonObject distance = object(root, "distance");
		long since = count(root, "since");
		return new WorldStats(since == 0 ? now : since,
				count(goals, "added"), count(goals, "reached"), count(goals, "followAdded"), count(goals, "followReached"),
				number(distance, "elytra"), number(distance, "look"), number(distance, "trail"),
				number(distance, "longestFlight"), count(root, "elytraMillis"), count(root, "setbacks"));
	}

	private static JsonObject object(JsonObject parent, String key) {
		JsonElement e = parent.get(key);
		if (e != null && e.isJsonObject()) {
			return e.getAsJsonObject();
		}
		if (e != null) {
			TeoeMapClient.LOGGER.warn("{}: {} non è un oggetto, i suoi campi valgono 0", FILE_NAME, key);
		}
		return new JsonObject();
	}

	private static long count(JsonObject o, String key) {
		return (long) Math.min(number(o, key), MAX_COUNT);
	}

	private static double number(JsonObject o, String key) {
		JsonElement e = o.get(key);
		if (e == null) {
			return 0;
		}
		double v;
		try {
			v = e.getAsDouble();
		} catch (RuntimeException notNumber) {
			v = Double.NaN;
		}
		if (!Double.isFinite(v) || v < 0) {
			TeoeMapClient.LOGGER.warn("{}: {} = {} non è valido, vale 0", FILE_NAME, key, e);
			return 0;
		}
		return v;
	}
}
