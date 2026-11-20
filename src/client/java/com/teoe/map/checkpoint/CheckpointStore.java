package com.teoe.map.checkpoint;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.DimKey;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

/**
 * I checkpoint di un mondo (SPEC §9), nel file {@code <worldId>/checkpoints.json}. Uno store per {@link WorldId}:
 * lo apre {@link Checkpoints} al JOIN.
 * <p>
 * <b>File:</b> JSON (Gson) con {@code "version": 1} e la lista {@code "checkpoints"}; ogni voce ha {@code id},
 * {@code name}, {@code color} ({@code "#AARRGGBB"}), {@code dim}, {@code x}, {@code z} (blocchi), {@code createdAt}
 * (millisecondi epoch) e, dal WP-49, il facoltativo {@code source} (mod id della mod che l'ha creato con l'API, scritto
 * solo se c'è; assente = giocatore; non valido = giocatore, con un warning; la {@code version} resta 1). Lettura e
 * scrittura avvengono sul thread di IO; la scrittura è atomica (SPEC §5.2). Una voce non valida si scarta con un
 * warning; un file illeggibile o di un'altra versione si rinomina in {@code checkpoints.json.corrupt} (resta
 * recuperabile, come i tile) e lo store parte vuoto.
 * <p>
 * <b>Thread:</b> le modifiche e i listener stanno sul main thread ({@code mainThread}, l'executor passato a
 * {@link #open}). La lista è immutabile e si sostituisce a ogni modifica, quindi {@link #all()} e {@link #in} sono
 * economiche e si possono chiamare da qualsiasi thread (il render thread a ogni frame).
 * <p>
 * <b>Caricamento:</b> asincrono. Finché non termina lo store è vuoto e le modifiche non si scrivono; al termine i
 * checkpoint letti si uniscono a quelli aggiunti nel frattempo (quelli rimossi nel frattempo restano rimossi) e, se ci
 * sono state modifiche, il file si riscrive. Dopo il caricamento ogni modifica avvia una scrittura dell'intera lista.
 */
public final class CheckpointStore {
	public static final String FILE_NAME = "checkpoints.json";
	public static final int FORMAT_VERSION = 1;
	/** Lunghezza massima del nome. */
	public static final int MAX_NAME_LENGTH = 64;

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	private final WorldId worldId;
	private final Path file;
	private final IoExecutor io;
	private final Executor mainThread;
	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	private final CompletableFuture<Void> loaded = new CompletableFuture<>();
	private volatile List<Checkpoint> checkpoints = List.of();
	// Solo main thread.
	private boolean isLoaded;
	private boolean dirtyBeforeLoad;
	private final Set<UUID> removedBeforeLoad = new HashSet<>();

	private CheckpointStore(WorldId worldId, Path file, IoExecutor io, Executor mainThread) {
		this.worldId = Objects.requireNonNull(worldId, "worldId");
		this.file = Objects.requireNonNull(file, "file");
		this.io = Objects.requireNonNull(io, "io");
		this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
	}

	/**
	 * Apre lo store del mondo con la cartella {@code worldDir} ({@code .minecraft/teoe_map/<worldId>}) e ne avvia il
	 * caricamento sul thread di IO.
	 *
	 * @param mainThread dove applicare il risultato del caricamento (in gioco {@code Minecraft}; nei test
	 *                   {@code Runnable::run})
	 */
	public static CheckpointStore open(WorldId worldId, Path worldDir, IoExecutor io, Executor mainThread) {
		CheckpointStore store = new CheckpointStore(worldId, worldDir.resolve(FILE_NAME), io, mainThread);
		io.submit(() -> read(store.file)).whenComplete((list, error) -> {
			List<Checkpoint> result = list;
			if (error != null) {
				TeoeMapClient.LOGGER.error("Impossibile leggere {}", store.file, error);
				result = List.of();
			}
			List<Checkpoint> fromDisk = result;
			try {
				mainThread.execute(() -> store.onLoaded(fromDisk));
			} catch (RuntimeException e) { // il client si sta chiudendo
				store.loaded.completeExceptionally(e);
			}
		});
		return store;
	}

	public WorldId worldId() {
		return worldId;
	}

	public Path file() {
		return file;
	}

	/** Si completa (sul main thread) quando il file è stato letto e unito allo store, dopo la notifica ai listener. */
	public CompletableFuture<Void> loaded() {
		return loaded;
	}

	/** Tutti i checkpoint, in ordine di inserimento. Lista immutabile; qualsiasi thread. */
	public List<Checkpoint> all() {
		return checkpoints;
	}

	/** I checkpoint della dimensione {@code dim}. Qualsiasi thread. */
	public List<Checkpoint> in(DimKey dim) {
		List<Checkpoint> out = new ArrayList<>();
		for (Checkpoint c : checkpoints) {
			if (c.dim().equals(dim)) {
				out.add(c);
			}
		}
		return out;
	}

	/** Il checkpoint con questo id, se c'è. */
	public @Nullable Checkpoint get(UUID id) {
		for (Checkpoint c : checkpoints) {
			if (c.id().equals(id)) {
				return c;
			}
		}
		return null;
	}

	/** Main thread. Aggiunge un checkpoint (se l'id c'è già, lo sostituisce) e salva. */
	public void add(Checkpoint c) {
		Objects.requireNonNull(c, "c");
		Map<UUID, Checkpoint> map = asMap();
		map.put(c.id(), c);
		removedBeforeLoad.remove(c.id());
		replace(new ArrayList<>(map.values()));
	}

	/** Main thread. Sostituisce il checkpoint con lo stesso id e salva; se non c'è (es. eliminato nel frattempo) niente. */
	public void update(Checkpoint c) {
		Objects.requireNonNull(c, "c");
		Map<UUID, Checkpoint> map = asMap();
		if (map.replace(c.id(), c) != null) {
			replace(new ArrayList<>(map.values()));
		}
	}

	/** Main thread. Rimuove il checkpoint con questo id e salva; se non c'è, niente. */
	public void remove(UUID id) {
		Map<UUID, Checkpoint> map = asMap();
		if (map.remove(id) != null) {
			if (!isLoaded) {
				removedBeforeLoad.add(id);
			}
			replace(new ArrayList<>(map.values()));
		} else if (!isLoaded) {
			removedBeforeLoad.add(id);
		}
	}

	/**
	 * Registra {@code r}, che viene chiamato sul main thread (l'executor passato a {@link #open}):
	 * <ul>
	 * <li>una volta per ogni {@link #add}, per ogni {@link #update} che trova il checkpoint e per ogni {@link #remove}
	 * che lo trova, subito, dentro la chiamata (anche durante il caricamento); le chiamate senza effetto non
	 * notificano;</li>
	 * <li>una volta alla fine del caricamento, anche se il file era vuoto o mancante, <b>prima</b> che {@link #loaded()}
	 * si completi.</li>
	 * </ul>
	 * Quindi un listener registrato dopo il completamento di {@link #loaded()} (per esempio dopo un
	 * {@code loaded().get()} o dentro un {@code loaded().thenRun}) non riceve la notifica del caricamento, ma solo quelle
	 * delle modifiche successive. Un listener registrato prima la riceve esattamente una volta.
	 */
	public void addListener(Runnable r) {
		listeners.add(Objects.requireNonNull(r));
	}

	/** Si completa quando le scritture avviate finora sono terminate (per i test e la chiusura). */
	public CompletableFuture<Void> flush() {
		return io.drain();
	}

	// ------------------------------------------------------------------ interno

	private Map<UUID, Checkpoint> asMap() {
		Map<UUID, Checkpoint> map = new LinkedHashMap<>();
		for (Checkpoint c : checkpoints) {
			map.put(c.id(), c);
		}
		return map;
	}

	private void replace(List<Checkpoint> list) {
		checkpoints = List.copyOf(list);
		if (isLoaded) {
			save();
		} else {
			dirtyBeforeLoad = true;
		}
		fireListeners();
	}

	private void onLoaded(List<Checkpoint> fromDisk) {
		Map<UUID, Checkpoint> merged = new LinkedHashMap<>();
		for (Checkpoint c : fromDisk) {
			if (!removedBeforeLoad.contains(c.id())) {
				merged.put(c.id(), c);
			}
		}
		for (Checkpoint c : checkpoints) {
			merged.put(c.id(), c); // le modifiche fatte durante il caricamento vincono
		}
		checkpoints = List.copyOf(merged.values());
		isLoaded = true;
		removedBeforeLoad.clear();
		if (dirtyBeforeLoad) {
			dirtyBeforeLoad = false;
			save();
		}
		// Prima i listener, poi il future: chi aspetta loaded() (o vi aggancia un addListener) trova la notifica del
		// caricamento già consegnata e non ne riceve una tardiva (WP-13).
		fireListeners();
		loaded.complete(null);
	}

	private void save() {
		byte[] json = toJson(checkpoints).getBytes(StandardCharsets.UTF_8);
		io.run(() -> AtomicFiles.write(file, json)).exceptionally(e -> {
			TeoeMapClient.LOGGER.error("Impossibile salvare {}", file, e);
			return null;
		});
	}

	private void fireListeners() {
		for (Runnable l : listeners) {
			try {
				l.run();
			} catch (RuntimeException e) {
				TeoeMapClient.LOGGER.error("Errore in un listener dei checkpoint", e);
			}
		}
	}

	// ------------------------------------------------------------------ formato (Java puro)

	/**
	 * Thread di IO. Legge il file: mancante → lista vuota; illeggibile, malformato o di un'altra versione → warning, il
	 * file si rinomina in {@code *.corrupt} e la lista è vuota. Le singole voci non valide si scartano.
	 */
	static List<Checkpoint> read(Path file) throws IOException {
		String json;
		try {
			json = Files.readString(file, StandardCharsets.UTF_8);
		} catch (NoSuchFileException e) {
			return List.of();
		}
		try {
			return fromJson(json);
		} catch (RuntimeException e) {
			Path corrupt = file.resolveSibling(file.getFileName() + ".corrupt");
			TeoeMapClient.LOGGER.warn("{} illeggibile ({}): nessun checkpoint caricato, il file è stato rinominato in {}",
					file, e.getMessage(), corrupt.getFileName());
			try {
				Files.move(file, corrupt, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException moveError) {
				TeoeMapClient.LOGGER.warn("Impossibile rinominare {}", file, moveError);
			}
			return List.of();
		}
	}

	/** La lista in JSON (formato di questa classe). */
	static String toJson(List<Checkpoint> list) {
		JsonObject root = new JsonObject();
		root.addProperty("version", FORMAT_VERSION);
		JsonArray array = new JsonArray();
		for (Checkpoint c : list) {
			JsonObject o = new JsonObject();
			o.addProperty("id", c.id().toString());
			o.addProperty("name", c.name());
			o.addProperty("color", TeoeMapConfig.formatColor(c.argb()));
			o.addProperty("dim", c.dim().id());
			o.addProperty("x", c.blockX());
			o.addProperty("z", c.blockZ());
			o.addProperty("createdAt", c.createdAt());
			if (c.source() != null) {
				o.addProperty("source", c.source());
			}
			array.add(o);
		}
		root.add("checkpoints", array);
		return GSON.toJson(root);
	}

	/**
	 * Il contrario di {@link #toJson}. Le voci non valide si scartano con un warning (e un id ripetuto tiene la prima
	 * voce).
	 *
	 * @throws JsonParseException se il JSON è malformato, non è un oggetto o ha un'altra {@code version}
	 */
	static List<Checkpoint> fromJson(String json) {
		JsonElement parsed = JsonParser.parseString(json);
		if (!parsed.isJsonObject()) {
			throw new JsonParseException("non è un oggetto JSON");
		}
		JsonObject root = parsed.getAsJsonObject();
		JsonElement version = root.get("version");
		if (version == null || !version.isJsonPrimitive() || version.getAsInt() != FORMAT_VERSION) {
			throw new JsonParseException("versione " + version + " non supportata");
		}
		JsonElement array = root.get("checkpoints");
		if (array == null || array.isJsonNull()) {
			return List.of();
		}
		if (!array.isJsonArray()) {
			throw new JsonParseException("\"checkpoints\" non è una lista");
		}
		Map<UUID, Checkpoint> out = new LinkedHashMap<>();
		for (JsonElement e : array.getAsJsonArray()) {
			try {
				Checkpoint c = parseEntry(e.getAsJsonObject());
				out.putIfAbsent(c.id(), c);
			} catch (RuntimeException ex) {
				TeoeMapClient.LOGGER.warn("Checkpoint non valido scartato: {} ({})", e, ex.getMessage());
			}
		}
		return List.copyOf(out.values());
	}

	private static Checkpoint parseEntry(JsonObject o) {
		UUID id = UUID.fromString(o.get("id").getAsString());
		String name = sanitizeName(o.get("name").getAsString());
		Integer argb = TeoeMapConfig.parseColor(o.get("color").getAsString());
		if (argb == null) {
			throw new IllegalArgumentException("colore non valido");
		}
		DimKey dim = new DimKey(o.get("dim").getAsString());
		int x = o.get("x").getAsInt();
		int z = o.get("z").getAsInt();
		long createdAt = o.has("createdAt") ? o.get("createdAt").getAsLong() : 0L;
		return new Checkpoint(id, name, argb, dim, x, z, createdAt, parseSource(o.get("source"), id));
	}

	/**
	 * Il {@code source} di una voce (WP-49): assente o {@code null} → giocatore; non stringa o mod id non valido →
	 * giocatore con un warning (la voce resta).
	 */
	private static @Nullable String parseSource(@Nullable JsonElement e, UUID id) {
		if (e == null || e.isJsonNull()) {
			return null;
		}
		if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() && Checkpoint.isValidSource(e.getAsString())) {
			return e.getAsString();
		}
		TeoeMapClient.LOGGER.warn("Checkpoint {}: source non valido {}, considerato del giocatore", id, e);
		return null;
	}

	/** Nome senza spazi ai lati e al massimo {@link #MAX_NAME_LENGTH} caratteri. */
	public static String sanitizeName(String name) {
		String s = name.strip();
		return s.length() > MAX_NAME_LENGTH ? s.substring(0, MAX_NAME_LENGTH) : s;
	}
}
