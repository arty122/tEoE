package com.teoe.map.draw;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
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
 * Le forme disegnate di un mondo (WP-95), nel file {@code <worldId>/drawings.json}. Uno store per {@link WorldId}: lo
 * apre {@link Drawings} al JOIN, come i checkpoint.
 * <p>
 * <b>File:</b> {@code {"version": 1, "drawings": [...]}}, <b>una forma per riga</b> (come {@code pins.json}); voce
 * {@code {"id", "type", "dim", "view"?, "x1", "z1", "x2", "z2", "color", "width"?, "createdAt"}}: {@code type} è
 * {@link DrawingKind#id()}, {@code view} {@value #VIEW_OVERLAY} per le forme dell'overlay (WP-110, con {@code dim}
 * l'Overworld; mancante = la vista di {@code dim}), {@code x1}..{@code z2} gli indici delle due celle (i chunk di
 * {@code dim}), {@code color} {@code "#AARRGGBB"}, {@code width} solo per segmento e retta.
 * <b>Migrazione (WP-110):</b> la voce di prima del WP-110 con {@code "cell": 2} (forma del Nether fatta dall'overlay,
 * celle di 2 blocchi del Nether) diventa una forma dell'overlay con gli stessi indici (la cella {@code c} è il chunk
 * dell'Overworld {@code c}) e si riscrive col formato nuovo alla prima modifica; {@code cell} non si scrive più.
 * Una voce non valida (tipo sconosciuto, {@code view} sconosciuta o {@value #VIEW_OVERLAY} fuori dall'Overworld,
 * {@code cell} diversa da 16 e 2 o 2 fuori dal Nether, coordinate oltre ±{@value Drawing#MAX_INDEX}, segmento o
 * retta con le due celle uguali, colore non valido) si scarta con un warning;
 * uno spessore mancante o fuori intervallo diventa {@value Drawing#DEFAULT_WIDTH} con un warning; un id ripetuto tiene
 * la prima voce. Un file illeggibile o di un'altra versione si rinomina in {@code drawings.json.corrupt} e lo store
 * parte vuoto.
 * <p>
 * <b>Thread:</b> modifiche e listener sul main thread ({@code mainThread} di {@link #open}); la lista è immutabile e si
 * sostituisce a ogni modifica, quindi {@link #all()} si legge da qualsiasi thread (il render thread a ogni frame).
 * Lettura e scrittura sul thread di IO; la scrittura è atomica e parte a ogni modifica (le forme si fanno a mano:
 * poche scritture).
 * <p>
 * <b>Caricamento:</b> asincrono, come {@code CheckpointStore}: finché non termina lo store ha solo le forme fatte nel
 * frattempo e non scrive; al termine prima le forme del disco, poi quelle aggiunte nel frattempo (quelle tolte nel
 * frattempo restano tolte) e, se ci sono state modifiche, il file si riscrive.
 */
public final class DrawingStore {
	public static final String FILE_NAME = "drawings.json";
	public static final int FORMAT_VERSION = 1;
	/** Il valore di {@code view} delle forme dell'overlay (WP-110). */
	static final String VIEW_OVERLAY = "overlay";
	/** La cella di 2 blocchi del Nether delle forme dell'overlay di prima del WP-110 (il chunk dell'Overworld). */
	private static final int LEGACY_OVERLAY_CELL = 2;
	private static final int CHUNK_CELL = 16;

	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

	private final WorldId worldId;
	private final Path file;
	private final IoExecutor io;
	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	private final CompletableFuture<Void> loaded = new CompletableFuture<>();
	private volatile List<Drawing> drawings = List.of();
	// Solo main thread.
	private boolean isLoaded;
	private boolean dirtyBeforeLoad;
	private final Set<UUID> removedBeforeLoad = new HashSet<>();

	private DrawingStore(WorldId worldId, Path file, IoExecutor io) {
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
	public static DrawingStore open(WorldId worldId, Path worldDir, IoExecutor io, Executor mainThread) {
		DrawingStore store = new DrawingStore(worldId, worldDir.resolve(FILE_NAME), io);
		io.submit(() -> read(store.file)).whenComplete((list, error) -> {
			List<Drawing> result = list;
			if (error != null) {
				TeoeMapClient.LOGGER.error("Impossibile leggere {}", store.file, error);
				result = List.of();
			}
			List<Drawing> fromDisk = result;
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

	/** Tutte le forme in ordine di inserimento (l'ultima è la più recente). Lista immutabile; qualsiasi thread. */
	public List<Drawing> all() {
		return drawings;
	}

	/** La forma con questo id, se c'è. Qualsiasi thread. */
	public @Nullable Drawing get(UUID id) {
		for (Drawing d : drawings) {
			if (d.id().equals(id)) {
				return d;
			}
		}
		return null;
	}

	/** Main thread. Aggiunge una forma in cima (se l'id c'è già, la sostituisce al suo posto) e salva. */
	public void add(Drawing d) {
		Objects.requireNonNull(d, "d");
		Map<UUID, Drawing> map = asMap();
		map.put(d.id(), d);
		removedBeforeLoad.remove(d.id());
		replace(new ArrayList<>(map.values()));
	}

	/** Main thread. Sostituisce la forma con lo stesso id e salva; se non c'è (tolta nel frattempo) niente. */
	public void update(Drawing d) {
		Objects.requireNonNull(d, "d");
		Map<UUID, Drawing> map = asMap();
		if (map.replace(d.id(), d) != null) {
			replace(new ArrayList<>(map.values()));
		}
	}

	/**
	 * Main thread. Toglie la forma con questo id e salva.
	 *
	 * @return {@code true} se c'era
	 */
	public boolean remove(UUID id) {
		Map<UUID, Drawing> map = asMap();
		if (!isLoaded) {
			removedBeforeLoad.add(id);
		}
		if (map.remove(id) == null) {
			return false;
		}
		replace(new ArrayList<>(map.values()));
		return true;
	}

	/**
	 * Registra {@code r}, chiamato sul main thread: una volta per ogni modifica con effetto, subito (anche durante il
	 * caricamento), e una volta alla fine del caricamento, <b>prima</b> che {@link #loaded()} si completi (lo stesso
	 * contratto di {@code CheckpointStore.addListener}).
	 */
	public void addListener(Runnable r) {
		listeners.add(Objects.requireNonNull(r));
	}

	/** Si completa quando le scritture avviate finora sono terminate (per i test). */
	public CompletableFuture<Void> flush() {
		return io.drain();
	}

	// ------------------------------------------------------------------ interno

	private Map<UUID, Drawing> asMap() {
		Map<UUID, Drawing> map = new LinkedHashMap<>();
		for (Drawing d : drawings) {
			map.put(d.id(), d);
		}
		return map;
	}

	private void replace(List<Drawing> list) {
		drawings = List.copyOf(list);
		if (isLoaded) {
			save();
		} else {
			dirtyBeforeLoad = true;
		}
		fireListeners();
	}

	private void onLoaded(List<Drawing> fromDisk) {
		Map<UUID, Drawing> merged = new LinkedHashMap<>();
		for (Drawing d : fromDisk) {
			if (!removedBeforeLoad.contains(d.id())) {
				merged.put(d.id(), d);
			}
		}
		for (Drawing d : drawings) {
			merged.put(d.id(), d); // le modifiche fatte durante il caricamento vincono
		}
		drawings = List.copyOf(merged.values());
		isLoaded = true;
		removedBeforeLoad.clear();
		if (dirtyBeforeLoad) {
			dirtyBeforeLoad = false;
			save();
		}
		fireListeners(); // prima i listener, poi il future (come i checkpoint)
		loaded.complete(null);
	}

	private void save() {
		List<Drawing> snapshot = drawings;
		io.run(() -> AtomicFiles.write(file, toJson(snapshot).getBytes(StandardCharsets.UTF_8))).exceptionally(e -> {
			TeoeMapClient.LOGGER.error("Impossibile salvare {}", file, e);
			return null;
		});
	}

	private void fireListeners() {
		for (Runnable l : listeners) {
			try {
				l.run();
			} catch (RuntimeException e) {
				TeoeMapClient.LOGGER.error("Errore in un listener dei disegni", e);
			}
		}
	}

	// ------------------------------------------------------------------ formato (Java puro)

	/**
	 * Thread di IO. Legge il file: mancante → lista vuota; illeggibile, malformato o di un'altra versione → warning, il
	 * file si rinomina in {@code *.corrupt} e la lista è vuota. Le singole voci non valide si scartano.
	 */
	static List<Drawing> read(Path file) throws IOException {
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
			TeoeMapClient.LOGGER.warn("{} illeggibile ({}): nessun disegno caricato, il file è stato rinominato in {}",
					file, e.getMessage(), corrupt.getFileName());
			try {
				Files.move(file, corrupt, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException moveError) {
				TeoeMapClient.LOGGER.warn("Impossibile rinominare {}", file, moveError);
			}
			return List.of();
		}
	}

	/** La lista in JSON, una forma per riga (formato di questa classe). */
	static String toJson(List<Drawing> list) {
		StringBuilder sb = new StringBuilder(64 + list.size() * 200);
		sb.append("{\n  \"version\": ").append(FORMAT_VERSION).append(",\n  \"drawings\": [");
		for (int i = 0; i < list.size(); i++) {
			Drawing d = list.get(i);
			JsonObject o = new JsonObject();
			o.addProperty("id", d.id().toString());
			o.addProperty("type", d.kind().id());
			o.addProperty("dim", d.dim().id());
			if (d.overlay()) {
				o.addProperty("view", VIEW_OVERLAY);
			}
			o.addProperty("x1", d.x1());
			o.addProperty("z1", d.z1());
			o.addProperty("x2", d.x2());
			o.addProperty("z2", d.z2());
			o.addProperty("color", TeoeMapConfig.formatColor(d.argb()));
			if (d.kind().isLine()) {
				o.addProperty("width", d.width());
			}
			o.addProperty("createdAt", d.createdAt());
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
	static List<Drawing> fromJson(String json) {
		JsonElement parsed = JsonParser.parseString(json);
		if (!parsed.isJsonObject()) {
			throw new JsonParseException("non è un oggetto JSON");
		}
		JsonObject root = parsed.getAsJsonObject();
		JsonElement version = root.get("version");
		if (version == null || !version.isJsonPrimitive() || version.getAsInt() != FORMAT_VERSION) {
			throw new JsonParseException("versione " + version + " non supportata");
		}
		JsonElement array = root.get("drawings");
		if (array == null || array.isJsonNull()) {
			return List.of();
		}
		if (!array.isJsonArray()) {
			throw new JsonParseException("\"drawings\" non è una lista");
		}
		Map<UUID, Drawing> out = new LinkedHashMap<>();
		for (JsonElement e : array.getAsJsonArray()) {
			try {
				Drawing d = parseEntry(e.getAsJsonObject());
				if (out.putIfAbsent(d.id(), d) != null) {
					TeoeMapClient.LOGGER.warn("Disegno ripetuto scartato: {}", e);
				}
			} catch (RuntimeException ex) {
				TeoeMapClient.LOGGER.warn("Disegno non valido scartato: {} ({})", e, ex.getMessage());
			}
		}
		return List.copyOf(out.values());
	}

	private static Drawing parseEntry(JsonObject o) {
		UUID id = UUID.fromString(o.get("id").getAsString());
		DrawingKind kind = DrawingKind.fromId(o.get("type").getAsString());
		if (kind == null) {
			throw new IllegalArgumentException("tipo sconosciuto");
		}
		DimKey dim = new DimKey(o.get("dim").getAsString());
		boolean overlay = false;
		if (o.has("view")) {
			if (!VIEW_OVERLAY.equals(o.get("view").getAsString())) {
				throw new IllegalArgumentException("vista sconosciuta");
			}
			overlay = true;
		}
		int cell = o.has("cell") ? exactInt(o.get("cell")) : CHUNK_CELL;
		if (cell == LEGACY_OVERLAY_CELL && dim.isNether() && !overlay) {
			// prima del WP-110: forma del Nether fatta dall'overlay, la cella c è il chunk dell'Overworld c
			dim = DimKey.OVERWORLD;
			overlay = true;
		} else if (cell != CHUNK_CELL) {
			throw new IllegalArgumentException("cella di " + cell + " blocchi non valida in " + dim.id());
		}
		Integer argb = TeoeMapConfig.parseColor(o.get("color").getAsString());
		if (argb == null) {
			throw new IllegalArgumentException("colore non valido");
		}
		int x1 = exactInt(o.get("x1"));
		int z1 = exactInt(o.get("z1"));
		int x2 = exactInt(o.get("x2"));
		int z2 = exactInt(o.get("z2"));
		int width = 0;
		if (kind.isLine()) {
			width = parseWidth(o.get("width"), id);
		}
		long createdAt = o.has("createdAt") ? o.get("createdAt").getAsLong() : 0L;
		Drawing d = new Drawing(id, kind, dim, overlay, x1, z1, x2, z2, argb, width, createdAt);
		if (d.degenerate()) {
			throw new IllegalArgumentException("le due celle sono uguali");
		}
		return d;
	}

	/** Un intero senza parte decimale né overflow; altrimenti {@link IllegalArgumentException}. */
	private static int exactInt(JsonElement e) {
		double v = e.getAsDouble();
		if (v != Math.rint(v) || v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("non è un intero: " + e);
		}
		return (int) v;
	}

	/** Lo spessore di una linea: mancante, non intero o fuori intervallo → il default con un warning. */
	private static int parseWidth(@Nullable JsonElement e, UUID id) {
		try {
			if (e != null && !e.isJsonNull()) {
				int w = exactInt(e);
				if (w >= Drawing.MIN_WIDTH && w <= Drawing.MAX_WIDTH) {
					return w;
				}
			}
		} catch (RuntimeException ignored) {
			// sotto: il default
		}
		TeoeMapClient.LOGGER.warn("Disegno {}: spessore {} non valido, uso {}", id, e, Drawing.DEFAULT_WIDTH);
		return Drawing.DEFAULT_WIDTH;
	}
}
