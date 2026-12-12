package com.teoe.map.hide;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

/**
 * Le aree nascoste di un mondo (WP-108), nel file {@code <worldId>/hidden-areas.json}. Uno store per {@link WorldId}:
 * lo apre {@link HiddenAreas} al JOIN, come i disegni.
 * <p>
 * <b>File:</b> {@code {"version": 1, "areas": [...]}}, <b>un'area per riga</b> (come {@code drawings.json}); voce
 * {@code {"id", "dim", "hidden", "createdAt", "rect": [minX, minZ, maxX, maxZ]}} (chunk, estremi compresi) oppure
 * {@code "polygon": [[x, z], ...]} al posto di {@code rect} (vertici interi, angoli di chunk, da 3 a
 * {@value ChunkShape#MAX_VERTICES}). Una voce non valida (nome non valido o ripetuto senza distinguere maiuscole e
 * minuscole, forma non valida o oltre ±{@value HiddenArea#MAX_COORD} chunk, dimensione malformata) si scarta con un
 * warning; un id ripetuto tiene la prima voce. Un file illeggibile o di un'altra versione si rinomina in
 * {@code hidden-areas.json.corrupt} e lo store parte vuoto.
 * <p>
 * <b>Thread:</b> modifiche e listener sul main thread; la lista è immutabile e si sostituisce a ogni modifica, quindi
 * {@link #all()} si legge da qualsiasi thread. Lettura e scrittura (atomica, a ogni modifica) sul thread di IO.
 * <p>
 * <b>Caricamento:</b> asincrono. A differenza dei disegni finché non termina lo store non si modifica
 * ({@link #isLoaded()}: l'azione e i comandi lo controllano prima), così non c'è nulla da unire.
 */
public final class HiddenAreaStore {
	public static final String FILE_NAME = "hidden-areas.json";
	public static final int FORMAT_VERSION = 1;

	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

	private final WorldId worldId;
	private final Path file;
	private final IoExecutor io;
	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	private final CompletableFuture<Void> loaded = new CompletableFuture<>();
	private volatile List<HiddenArea> areas = List.of();
	private volatile boolean isLoaded;

	private HiddenAreaStore(WorldId worldId, Path file, IoExecutor io) {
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
	public static HiddenAreaStore open(WorldId worldId, Path worldDir, IoExecutor io, Executor mainThread) {
		HiddenAreaStore store = new HiddenAreaStore(worldId, worldDir.resolve(FILE_NAME), io);
		io.submit(() -> read(store.file)).whenComplete((list, error) -> {
			List<HiddenArea> result = list;
			if (error != null) {
				TeoeMapClient.LOGGER.error("Impossibile leggere {}", store.file, error);
				result = List.of();
			}
			List<HiddenArea> fromDisk = result;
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

	/** {@code true} quando il file è stato letto: da qui lo store si modifica. Qualsiasi thread. */
	public boolean isLoaded() {
		return isLoaded;
	}

	/** Si completa (sul main thread) quando il file è stato letto, dopo la notifica ai listener. */
	public CompletableFuture<Void> loaded() {
		return loaded;
	}

	/** Tutte le aree in ordine di creazione. Lista immutabile; qualsiasi thread. */
	public List<HiddenArea> all() {
		return areas;
	}

	/** L'area con questo nome senza distinguere maiuscole e minuscole, se c'è. Qualsiasi thread. */
	public @Nullable HiddenArea get(String id) {
		String key = HiddenArea.key(id);
		for (HiddenArea a : areas) {
			if (HiddenArea.key(a.id()).equals(key)) {
				return a;
			}
		}
		return null;
	}

	/**
	 * Main thread, a store caricato. Aggiunge un'area in fondo e salva.
	 *
	 * @return {@code false} se il nome è già usato (anche con maiuscole diverse): nulla cambia
	 */
	public boolean add(HiddenArea area) {
		Objects.requireNonNull(area, "area");
		checkLoaded();
		if (get(area.id()) != null) {
			return false;
		}
		List<HiddenArea> list = new ArrayList<>(areas);
		list.add(area);
		replace(list);
		return true;
	}

	/**
	 * Main thread, a store caricato. Nasconde o mostra l'area {@code id} e salva.
	 *
	 * @return l'area prima della modifica ({@code hidden} uguale a quello chiesto: nulla cambia); {@code null} se non
	 *         c'è
	 */
	public @Nullable HiddenArea setHidden(String id, boolean hidden) {
		checkLoaded();
		HiddenArea old = get(id);
		if (old == null || old.hidden() == hidden) {
			return old;
		}
		List<HiddenArea> list = new ArrayList<>(areas);
		list.set(list.indexOf(old), old.withHidden(hidden));
		replace(list);
		return old;
	}

	/**
	 * Main thread, a store caricato. Toglie l'area {@code id} e salva.
	 *
	 * @return l'area tolta, {@code null} se non c'era
	 */
	public @Nullable HiddenArea remove(String id) {
		checkLoaded();
		HiddenArea old = get(id);
		if (old == null) {
			return null;
		}
		List<HiddenArea> list = new ArrayList<>(areas);
		list.remove(old);
		replace(list);
		return old;
	}

	/**
	 * Registra {@code r}, chiamato sul main thread: una volta per ogni modifica e una volta alla fine del caricamento,
	 * <b>prima</b> che {@link #loaded()} si completi.
	 */
	public void addListener(Runnable r) {
		listeners.add(Objects.requireNonNull(r));
	}

	/** Si completa quando le scritture avviate finora sono terminate (per i test). */
	public CompletableFuture<Void> flush() {
		return io.drain();
	}

	// ------------------------------------------------------------------ interno

	private void checkLoaded() {
		if (!isLoaded) {
			throw new IllegalStateException("aree nascoste di " + worldId.id() + " non ancora caricate");
		}
	}

	private void replace(List<HiddenArea> list) {
		areas = List.copyOf(list);
		save();
		fireListeners();
	}

	private void onLoaded(List<HiddenArea> fromDisk) {
		areas = List.copyOf(fromDisk);
		isLoaded = true;
		fireListeners(); // prima i listener, poi il future (come i checkpoint)
		loaded.complete(null);
	}

	private void save() {
		List<HiddenArea> snapshot = areas;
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
				TeoeMapClient.LOGGER.error("Errore in un listener delle aree nascoste", e);
			}
		}
	}

	// ------------------------------------------------------------------ formato (Java puro)

	/**
	 * Thread di IO. Legge il file: mancante → lista vuota; illeggibile, malformato o di un'altra versione → warning, il
	 * file si rinomina in {@code *.corrupt} e la lista è vuota. Le singole voci non valide si scartano.
	 */
	static List<HiddenArea> read(Path file) throws IOException {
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
			TeoeMapClient.LOGGER.warn("{} illeggibile ({}): nessuna area nascosta caricata, il file è stato rinominato"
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
	static String toJson(List<HiddenArea> list) {
		StringBuilder sb = new StringBuilder(64 + list.size() * 160);
		sb.append("{\n  \"version\": ").append(FORMAT_VERSION).append(",\n  \"areas\": [");
		for (int i = 0; i < list.size(); i++) {
			HiddenArea a = list.get(i);
			JsonObject o = new JsonObject();
			o.addProperty("id", a.id());
			o.addProperty("dim", a.dim().id());
			o.addProperty("hidden", a.hidden());
			o.addProperty("createdAt", a.createdAt());
			JsonArray shape = new JsonArray();
			if (a.shape() instanceof ChunkShape.Polygon p) {
				for (int v = 0; v < p.size(); v++) {
					JsonArray xz = new JsonArray();
					xz.add(p.x(v));
					xz.add(p.z(v));
					shape.add(xz);
				}
				o.add("polygon", shape);
			} else {
				ChunkRect r = a.shape().bounds();
				shape.add(r.minX());
				shape.add(r.minZ());
				shape.add(r.maxX());
				shape.add(r.maxZ());
				o.add("rect", shape);
			}
			sb.append(i == 0 ? "\n    " : ",\n    ").append(GSON.toJson(o));
		}
		sb.append(list.isEmpty() ? "]\n}\n" : "\n  ]\n}\n");
		return sb.toString();
	}

	/**
	 * Il contrario di {@link #toJson}. Le voci non valide si scartano con un warning (un nome ripetuto, anche con
	 * maiuscole diverse, tiene la prima).
	 *
	 * @throws JsonParseException se il JSON è malformato, non è un oggetto o ha un'altra {@code version}
	 */
	static List<HiddenArea> fromJson(String json) {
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
		Map<String, HiddenArea> out = new LinkedHashMap<>();
		for (JsonElement e : array.getAsJsonArray()) {
			try {
				HiddenArea a = parseEntry(e.getAsJsonObject());
				if (out.putIfAbsent(HiddenArea.key(a.id()), a) != null) {
					TeoeMapClient.LOGGER.warn("Area nascosta ripetuta scartata: {}", e);
				}
			} catch (RuntimeException ex) {
				TeoeMapClient.LOGGER.warn("Area nascosta non valida scartata: {} ({})", e, ex.getMessage());
			}
		}
		return List.copyOf(out.values());
	}

	private static HiddenArea parseEntry(JsonObject o) {
		String id = o.get("id").getAsString();
		DimKey dim = new DimKey(o.get("dim").getAsString());
		boolean hidden = !o.has("hidden") || o.get("hidden").getAsBoolean();
		long createdAt = o.has("createdAt") ? o.get("createdAt").getAsLong() : 0L;
		ChunkShape shape;
		if (o.has("polygon")) {
			JsonArray vs = o.getAsJsonArray("polygon");
			int[] xs = new int[vs.size()];
			int[] zs = new int[vs.size()];
			for (int i = 0; i < xs.length; i++) {
				JsonArray xz = vs.get(i).getAsJsonArray();
				if (xz.size() != 2) {
					throw new IllegalArgumentException("vertice senza due coordinate");
				}
				xs[i] = exactInt(xz.get(0));
				zs[i] = exactInt(xz.get(1));
			}
			shape = ChunkShape.polygon(xs, zs);
		} else {
			JsonArray r = o.getAsJsonArray("rect");
			if (r == null || r.size() != 4) {
				throw new IllegalArgumentException("né rect di 4 numeri né polygon");
			}
			int minX = exactInt(r.get(0));
			int minZ = exactInt(r.get(1));
			int maxX = exactInt(r.get(2));
			int maxZ = exactInt(r.get(3));
			shape = ChunkShape.rect(new ChunkRect(minX, minZ, maxX, maxZ));
		}
		return new HiddenArea(id, dim, shape, hidden, createdAt);
	}

	/** Un intero senza parte decimale né overflow; altrimenti {@link IllegalArgumentException}. */
	private static int exactInt(JsonElement e) {
		double v = e.getAsDouble();
		if (v != Math.rint(v) || v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("non è un intero: " + e);
		}
		return (int) v;
	}
}
