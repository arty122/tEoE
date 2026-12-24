package com.teoe.map.blocks;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.ChunkShapeJson;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.storage.AtomicFiles;
import com.teoe.map.storage.IoExecutor;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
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
import java.util.function.Consumer;

/**
 * Le aree mappate di un mondo (WP-126), nel file {@code <worldId>/mapped-areas.json}. Lo apre {@link MappedAreas} al
 * JOIN, come i disegni.
 * <p>
 * <b>File:</b> {@code {"version": 1, "areas": [...]}}, <b>un'area per riga</b>; voce {@code {"id", "dim", "shape",
 * "createdAt"}}, con {@code shape} nel formato di {@link ChunkShapeJson} ({@code {"rect": [...]}} o
 * {@code {"polygon": [...]}}). Una voce non valida (dimensione diversa da Overworld ed End, forma non valida o oltre
 * ±{@value MappedArea#MAX_COORD} chunk) si scarta con un warning; un id ripetuto tiene la prima voce. Un file
 * illeggibile o di un'altra versione si rinomina in {@code mapped-areas.json.corrupt} e lo store parte vuoto.
 * <p>
 * <b>Thread e caricamento</b> come {@code DrawingStore}: modifiche e listener sul main thread, lista immutabile
 * ({@link #all()}) leggibile da ogni thread, lettura e scrittura atomica sul thread di IO; le aree aggiunte durante il
 * caricamento si vedono subito in {@link #all()} e si uniscono a quelle del disco. {@link #contains} e i listener
 * invece partono solo a caricamento finito.
 */
public final class MappedAreaStore {
	public static final String FILE_NAME = "mapped-areas.json";
	public static final int FORMAT_VERSION = 1;

	/** I cambi delle aree, sul main thread e dopo che {@link #contains} li vede già. */
	public interface Listener {
		/** Un'area nuova, oppure, a caricamento finito, ognuna di quelle dello store. */
		void added(MappedArea area);

		/** Un'area eliminata a caricamento finito. */
		void removed(MappedArea area);
	}

	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
	private static final MappedArea[] NO_AREAS = {};

	private final WorldId worldId;
	private final Path file;
	private final IoExecutor io;
	private final List<Listener> listeners = new CopyOnWriteArrayList<>();
	private final CompletableFuture<Void> loaded = new CompletableFuture<>();
	private volatile List<MappedArea> areas = List.of();
	/** Le aree per dimensione, per {@link #contains}; vuota finché il file non è stato letto. */
	private volatile Map<DimKey, MappedArea[]> index = Map.of();
	// Solo main thread.
	private boolean isLoaded;
	private boolean dirtyBeforeLoad;
	private final Set<UUID> removedBeforeLoad = new HashSet<>();

	private MappedAreaStore(WorldId worldId, Path file, IoExecutor io) {
		this.worldId = Objects.requireNonNull(worldId, "worldId");
		this.file = Objects.requireNonNull(file, "file");
		this.io = Objects.requireNonNull(io, "io");
	}

	/**
	 * Apre lo store del mondo con la cartella {@code worldDir} ({@code .minecraft/teoe_map/<worldId>}) e ne avvia il
	 * caricamento sul thread di IO.
	 *
	 * @param mainThread dove applicare il risultato del caricamento (in gioco {@code Minecraft}; nei test
	 *                   {@code Runnable::run})
	 */
	public static MappedAreaStore open(WorldId worldId, Path worldDir, IoExecutor io, Executor mainThread) {
		MappedAreaStore store = new MappedAreaStore(worldId, worldDir.resolve(FILE_NAME), io);
		io.submit(() -> read(store.file)).whenComplete((list, error) -> {
			List<MappedArea> result = list;
			if (error != null) {
				TeoeMapClient.LOGGER.error("Impossibile leggere {}", store.file, error);
				result = List.of();
			}
			List<MappedArea> fromDisk = result;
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

	/** Si completa (sul main thread) quando il file è stato letto e unito allo store, dopo i listener. */
	public CompletableFuture<Void> loaded() {
		return loaded;
	}

	/** Tutte le aree in ordine di inserimento (l'ultima è la più recente). Lista immutabile; qualsiasi thread. */
	public List<MappedArea> all() {
		return areas;
	}

	/**
	 * {@code true} se almeno un'area copre il chunk; sempre {@code false} finché il file non è stato letto. Qualsiasi
	 * thread, senza IO: prima il rettangolo che contiene l'area, poi la forma.
	 */
	public boolean contains(DimKey dim, int cx, int cz) {
		for (MappedArea a : index.getOrDefault(dim, NO_AREAS)) {
			if (a.shape().bounds().contains(cx, cz) && (a.shape().isRect() || a.shape().contains(cx, cz))) {
				return true;
			}
		}
		return false;
	}

	/** Main thread. Aggiunge un'area nuova in cima e salva; con un id già presente non fa nulla. */
	public void add(MappedArea a) {
		Objects.requireNonNull(a, "a");
		for (MappedArea old : areas) {
			if (old.id().equals(a.id())) {
				return;
			}
		}
		List<MappedArea> list = new ArrayList<>(areas);
		list.add(a);
		removedBeforeLoad.remove(a.id());
		if (replace(list)) {
			fire(l -> l.added(a));
		}
	}

	/**
	 * Main thread. Toglie l'area con questo id e salva.
	 *
	 * @return {@code true} se c'era
	 */
	public boolean remove(UUID id) {
		if (!isLoaded) {
			removedBeforeLoad.add(id);
		}
		for (MappedArea a : areas) {
			if (a.id().equals(id)) {
				List<MappedArea> list = new ArrayList<>(areas);
				list.remove(a);
				if (replace(list)) {
					fire(l -> l.removed(a));
				}
				return true;
			}
		}
		return false;
	}

	/** Registra un listener. Main thread, prima della fine del caricamento per ricevere anche le aree del disco. */
	public void addListener(Listener l) {
		listeners.add(Objects.requireNonNull(l));
	}

	/** Si completa quando le scritture avviate finora sono terminate (per i test). */
	public CompletableFuture<Void> flush() {
		return io.drain();
	}

	// ------------------------------------------------------------------ interno

	/** @return {@code true} a caricamento finito: il cambio è salvato e va detto ai listener */
	private boolean replace(List<MappedArea> list) {
		areas = List.copyOf(list);
		if (!isLoaded) {
			dirtyBeforeLoad = true;
			return false;
		}
		index = indexOf(areas);
		save();
		return true;
	}

	private void onLoaded(List<MappedArea> fromDisk) {
		Map<UUID, MappedArea> merged = new LinkedHashMap<>();
		for (MappedArea a : fromDisk) {
			if (!removedBeforeLoad.contains(a.id())) {
				merged.put(a.id(), a);
			}
		}
		for (MappedArea a : areas) {
			merged.put(a.id(), a);
		}
		List<MappedArea> all = List.copyOf(merged.values());
		areas = all;
		index = indexOf(all);
		isLoaded = true;
		removedBeforeLoad.clear();
		if (dirtyBeforeLoad) {
			dirtyBeforeLoad = false;
			save();
		}
		for (MappedArea a : all) {
			fire(l -> l.added(a));
		}
		loaded.complete(null);
	}

	private static Map<DimKey, MappedArea[]> indexOf(List<MappedArea> list) {
		Map<DimKey, List<MappedArea>> byDim = new LinkedHashMap<>();
		for (MappedArea a : list) {
			byDim.computeIfAbsent(a.dim(), d -> new ArrayList<>()).add(a);
		}
		Map<DimKey, MappedArea[]> out = new LinkedHashMap<>();
		byDim.forEach((d, l) -> out.put(d, l.toArray(NO_AREAS)));
		return Map.copyOf(out);
	}

	private void save() {
		List<MappedArea> snapshot = areas;
		io.run(() -> AtomicFiles.write(file, toJson(snapshot).getBytes(StandardCharsets.UTF_8))).exceptionally(e -> {
			TeoeMapClient.LOGGER.error("Impossibile salvare {}", file, e);
			return null;
		});
	}

	private void fire(Consumer<Listener> event) {
		for (Listener l : listeners) {
			try {
				event.accept(l);
			} catch (RuntimeException e) {
				TeoeMapClient.LOGGER.error("Errore in un listener delle aree mappate", e);
			}
		}
	}

	// ------------------------------------------------------------------ formato (Java puro)

	/**
	 * Thread di IO. Legge il file: mancante → lista vuota; illeggibile, malformato o di un'altra versione → warning, il
	 * file si rinomina in {@code *.corrupt} e la lista è vuota. Le singole voci non valide si scartano.
	 */
	static List<MappedArea> read(Path file) throws IOException {
		String json;
		try {
			json = Files.readString(file, StandardCharsets.UTF_8);
		} catch (NoSuchFileException e) {
			return List.of();
		} catch (CharacterCodingException e) {
			json = ""; // non è testo: come un JSON malformato
		}
		try {
			return fromJson(json);
		} catch (RuntimeException e) {
			Path corrupt = file.resolveSibling(file.getFileName() + ".corrupt");
			TeoeMapClient.LOGGER.warn("{} illeggibile ({}): nessuna area mappata caricata, il file è stato rinominato"
					+ " in {}", file, e.getMessage(), corrupt.getFileName());
			try {
				Files.move(file, corrupt, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException moveError) {
				TeoeMapClient.LOGGER.warn("Impossibile rinominare {}", file, moveError);
			}
			return List.of();
		}
	}

	/** La lista in JSON, un'area per riga (formato di questa classe). */
	static String toJson(List<MappedArea> list) {
		StringBuilder sb = new StringBuilder(64 + list.size() * 160);
		sb.append("{\n  \"version\": ").append(FORMAT_VERSION).append(",\n  \"areas\": [");
		for (int i = 0; i < list.size(); i++) {
			MappedArea a = list.get(i);
			JsonObject shape = new JsonObject();
			ChunkShapeJson.write(a.shape(), shape);
			JsonObject o = new JsonObject();
			o.addProperty("id", a.id().toString());
			o.addProperty("dim", a.dim().id());
			o.add("shape", shape);
			o.addProperty("createdAt", a.createdAt());
			sb.append(i == 0 ? "\n    " : ",\n    ").append(GSON.toJson(o));
		}
		sb.append(list.isEmpty() ? "]\n}\n" : "\n  ]\n}\n");
		return sb.toString();
	}

	/**
	 * Il contrario di {@link #toJson}. Le voci non valide si scartano con un warning (un id ripetuto tiene la prima).
	 *
	 * @throws JsonParseException se il JSON è malformato, non è un oggetto o ha un'altra {@code version}
	 */
	static List<MappedArea> fromJson(String json) {
		JsonElement parsed = JsonParser.parseString(json);
		if (!parsed.isJsonObject()) {
			throw new JsonParseException("non è un oggetto JSON");
		}
		JsonObject root = parsed.getAsJsonObject();
		JsonElement version = root.get("version");
		if (version == null || !version.isJsonPrimitive() || version.getAsInt() != FORMAT_VERSION) {
			throw new JsonParseException("versione " + version + " non supportata");
		}
		JsonElement array = root.get("areas");
		if (array == null || array.isJsonNull()) {
			return List.of();
		}
		if (!array.isJsonArray()) {
			throw new JsonParseException("\"areas\" non è una lista");
		}
		Map<UUID, MappedArea> out = new LinkedHashMap<>();
		for (JsonElement e : array.getAsJsonArray()) {
			try {
				MappedArea a = parseEntry(e.getAsJsonObject());
				if (out.putIfAbsent(a.id(), a) != null) {
					TeoeMapClient.LOGGER.warn("Area mappata ripetuta scartata: {}", e);
				}
			} catch (RuntimeException ex) {
				TeoeMapClient.LOGGER.warn("Area mappata non valida scartata: {} ({})", e, ex.getMessage());
			}
		}
		return List.copyOf(out.values());
	}

	private static MappedArea parseEntry(JsonObject o) {
		UUID id = UUID.fromString(o.get("id").getAsString());
		DimKey dim = new DimKey(o.get("dim").getAsString());
		long createdAt = o.has("createdAt") ? o.get("createdAt").getAsLong() : 0L;
		return new MappedArea(id, dim, ChunkShapeJson.read(o.getAsJsonObject("shape")), createdAt);
	}
}
