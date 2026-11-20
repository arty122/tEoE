package com.teoe.map.nav;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.BlockXZ;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Le {@link NavQueues} di un mondo salvate in {@code <worldId>/nav-queue.json} (SPEC §15.1, WP-20). Stessa struttura
 * di {@code checkpoint.CheckpointStore}: uno store per {@link WorldId}, aperto al JOIN da {@link Navigation},
 * caricamento asincrono e scrittura atomica sul thread di IO a ogni modifica di una coda (anche a ogni avanzamento).
 * <p>
 * <b>File</b> ({@code "version": 2}): JSON (Gson) con l'oggetto {@code "queues"}, una voce per dimensione con delle
 * azioni ({@code "minecraft:overworld"}, {@code "minecraft:the_nether"}, {@code "minecraft:the_end"}), ognuna con la
 * lista {@code "tasks"}; ogni azione ha {@code id}, {@code kind}, {@code dim} (quella della coda), {@code mode},
 * {@code label}, {@code index}, {@code waypoints} (lista di coppie {@code [x, z]} in blocchi) e, dal WP-74,
 * {@code color} (indice nella palette di {@link NavLayer}, {@code 0..15}). Dal WP-28 la radice ha
 * anche {@code "running": true} se la navigazione è attiva ({@link NavQueues#isRunning()}, scritto solo quando è vero,
 * anche con tutte le code vuote; se manca vale {@code false}). Una voce non valida (anche una già finita o di un'altra dimensione) si scarta
 * con un warning; un file illeggibile o di una versione sconosciuta si rinomina in {@code nav-queue.json.corrupt} e le
 * code partono vuote.
 * <p>
 * <b>Migrazione:</b> un file {@code "version": 1} (WP-15: una sola lista {@code "tasks"} e {@code "paused"}) si legge
 * distribuendo le azioni per {@code dim}; quelle di dimensioni senza coda si scartano con un warning. A caricamento
 * finito il file si riscrive in v2. Un file v2 del WP-21, con {@code "running": true} in una coda, si legge con la
 * navigazione attiva e si riscrive nel formato nuovo alla prima modifica (il {@code running} per coda non si scrive
 * più). Una versione precedente della mod ignora il {@code running} in radice e carica tutto in pausa.
 * <p>
 * <b>Colore</b> (WP-74): un campo in più che le versioni precedenti della mod ignorano ({@code "version"} resta 2).
 * Mancante (file di prima) o non valido (con un warning) → la voce resta e il colore si assegna al caricamento con
 * {@link NavQueue#pickColor}, nell'ordine della coda; i doppioni scritti a mano restano. Il file si riscrive con i
 * colori alla prima modifica.
 * <p>
 * <b>Modalità</b> (WP-35): {@link NavTask.Mode#ELYTRA} si scrive con l'id storico {@code "BARITONE_ELYTRA"}, così le
 * versioni precedenti della mod leggono ancora il file; si legge sia {@code "BARITONE_ELYTRA"} sia {@code "ELYTRA"}
 * (scritto a mano). Le altre modalità usano il nome della costante.
 * <p>
 * <b>Caricamento:</b> asincrono. Finché non termina le code contengono solo le azioni accodate nel frattempo e non si
 * scrive; al termine in ogni coda le azioni lette vengono prima di quelle (le modifiche fatte nel frattempo riguardano
 * solo le azioni accodate nel frattempo, le uniche visibili) e, se c'erano modifiche o il file era v1, il file si
 * riscrive. Lo stato della navigazione si ripristina sempre com'era nel file (WP-28); il driver parte dopo l'attesa a
 * mondo pronto del {@link NavRunner}. La disconnessione non tocca lo store: lo store si lascia e basta, senza pause né
 * scritture.
 * <p>
 * <b>Thread:</b> come {@link NavQueue}; il risultato del caricamento si applica su {@code mainThread}.
 */
public final class NavQueueStore {
	public static final String FILE_NAME = "nav-queue.json";
	public static final int FORMAT_VERSION = 2;
	/** La versione del WP-15, che si migra. */
	static final int LEGACY_VERSION = 1;
	/** L'id su disco di {@link NavTask.Mode#ELYTRA}: il nome della costante fino al WP-34 (WP-35). */
	static final String ELYTRA_MODE_ID = "BARITONE_ELYTRA";

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	/**
	 * Quello che c'è nel file.
	 *
	 * @param queues   le azioni per dimensione (solo dimensioni con coda, liste non vuote)
	 * @param running  {@code true} se la navigazione era attiva (WP-28; o una coda del WP-21 era {@code "running"})
	 * @param migrated {@code true} se il file era v1 (va riscritto in v2)
	 */
	record Contents(Map<DimKey, List<NavTask>> queues, boolean running, boolean migrated) {
		static final Contents EMPTY = new Contents(Map.of(), false);

		Contents {
			queues = Map.copyOf(queues);
		}

		/** Con la navigazione in pausa (v1 e file senza {@code "running"}). */
		Contents(Map<DimKey, List<NavTask>> queues, boolean migrated) {
			this(queues, false, migrated);
		}

		/** Le azioni della coda di {@code dim} (lista vuota se non ce ne sono). */
		List<NavTask> tasks(DimKey dim) {
			return queues.getOrDefault(dim, List.of());
		}
	}

	private final WorldId worldId;
	private final Path file;
	private final IoExecutor io;
	private final NavQueues queues;
	private final CompletableFuture<Void> loaded = new CompletableFuture<>();
	// Solo main thread.
	private boolean isLoaded;
	private boolean dirtyBeforeLoad;
	private final Map<DimKey, Integer> restored = new HashMap<>();

	private NavQueueStore(WorldId worldId, Path file, IoExecutor io) {
		this.worldId = Objects.requireNonNull(worldId, "worldId");
		this.file = Objects.requireNonNull(file, "file");
		this.io = Objects.requireNonNull(io, "io");
		this.queues = new NavQueues(this::onQueueChanged);
	}

	/**
	 * Apre lo store del mondo con la cartella {@code worldDir} ({@code .minecraft/teoe_map/<worldId>}) e ne avvia il
	 * caricamento sul thread di IO.
	 *
	 * @param mainThread dove applicare il risultato del caricamento (in gioco {@code Minecraft}; nei test
	 *                   {@code Runnable::run})
	 */
	public static NavQueueStore open(WorldId worldId, Path worldDir, IoExecutor io, Executor mainThread) {
		NavQueueStore store = new NavQueueStore(worldId, worldDir.resolve(FILE_NAME), io);
		io.submit(() -> read(store.file)).whenComplete((contents, error) -> {
			Contents result = contents;
			if (error != null) {
				TeoeMapClient.LOGGER.error("Impossibile leggere {}", store.file, error);
				result = Contents.EMPTY;
			}
			Contents fromDisk = result;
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

	/** Le code del mondo. Prima del caricamento contengono solo le azioni accodate nel frattempo. */
	public NavQueues queues() {
		return queues;
	}

	/** La coda di {@code dim}; {@code null} per una dimensione senza coda. */
	public @Nullable NavQueue queue(DimKey dim) {
		return queues.get(dim);
	}

	/**
	 * Si completa (sul main thread) quando il file è stato letto e unito alle code, <b>dopo</b> la notifica del
	 * caricamento ai listener delle code (WP-13).
	 */
	public CompletableFuture<Void> loaded() {
		return loaded;
	}

	/** Main thread. {@code true} dopo il caricamento. */
	public boolean isLoaded() {
		return isLoaded;
	}

	/** Main thread. Quante azioni sono state lette dal file in tutte le code (dopo il caricamento). */
	public int restoredCount() {
		int n = 0;
		for (int c : restored.values()) {
			n += c;
		}
		return n;
	}

	/** Main thread. Quante azioni della coda di {@code dim} sono state lette dal file (dopo il caricamento). */
	public int restoredCount(DimKey dim) {
		return restored.getOrDefault(dim, 0);
	}

	/** Si completa quando le scritture avviate finora sono terminate (per i test e la chiusura). */
	public CompletableFuture<Void> flush() {
		return io.drain();
	}

	// ------------------------------------------------------------------ interno

	private void onQueueChanged() {
		if (isLoaded) {
			save();
		} else {
			dirtyBeforeLoad = true;
		}
	}

	private void onLoaded(Contents fromDisk) {
		Set<UUID> ids = new HashSet<>();
		Map<NavQueue, List<NavTask>> merged = new LinkedHashMap<>();
		for (NavQueue q : queues.all()) {
			List<NavTask> list = new ArrayList<>();
			for (NavTask t : fromDisk.tasks(q.dim())) {
				if (ids.add(t.id())) {
					list.add(t);
				}
			}
			restored.put(q.dim(), list.size());
			merged.put(q, list);
		}
		for (Map.Entry<NavQueue, List<NavTask>> e : merged.entrySet()) {
			List<NavTask> list = e.getValue();
			Set<Integer> colors = new HashSet<>();
			list.forEach(t -> colors.add(t.color()));
			for (NavTask t : e.getKey().tasks()) {
				if (ids.add(t.id())) {
					// Quelle accodate durante il caricamento vengono dopo; il colore preso dalla coda di allora
					// cambia solo se lo usa già un'azione che viene prima (del file o ricolorata qui, WP-74).
					if (!t.hasColor() || colors.contains(t.color())) {
						t = t.withColor(NavQueue.pickColor(list));
					}
					colors.add(t.color());
					list.add(t);
				}
			}
		}
		isLoaded = true;
		boolean rewrite = dirtyBeforeLoad || fromDisk.migrated();
		dirtyBeforeLoad = false;
		// Lo stato della navigazione com'era nel file (WP-28), poi la notifica ai listener e infine il future (WP-13).
		queues.load(fromDisk.running());
		merged.forEach(NavQueue::load);
		if (rewrite) {
			save();
		}
		loaded.complete(null);
	}

	private void save() {
		Map<DimKey, List<NavTask>> content = new LinkedHashMap<>();
		for (NavQueue q : queues.all()) {
			content.put(q.dim(), q.tasks());
		}
		byte[] json = toJson(content, queues.isRunning()).getBytes(StandardCharsets.UTF_8);
		io.run(() -> AtomicFiles.write(file, json)).exceptionally(e -> {
			TeoeMapClient.LOGGER.error("Impossibile salvare {}", file, e);
			return null;
		});
	}

	// ------------------------------------------------------------------ formato (Java puro)

	/**
	 * Thread di IO. Legge il file: mancante → code vuote; illeggibile, malformato o di una versione sconosciuta →
	 * warning, il file si rinomina in {@code *.corrupt} e le code sono vuote. Le singole voci non valide si scartano.
	 */
	static Contents read(Path file) throws IOException {
		String json;
		try {
			json = Files.readString(file, StandardCharsets.UTF_8);
		} catch (NoSuchFileException e) {
			return Contents.EMPTY;
		}
		try {
			return fromJson(json);
		} catch (RuntimeException e) {
			Path corrupt = file.resolveSibling(file.getFileName() + ".corrupt");
			TeoeMapClient.LOGGER.warn("{} illeggibile ({}): code di navigazione vuote, il file è stato rinominato in {}",
					file, e.getMessage(), corrupt.getFileName());
			try {
				Files.move(file, corrupt, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException moveError) {
				TeoeMapClient.LOGGER.warn("Impossibile rinominare {}", file, moveError);
			}
			return Contents.EMPTY;
		}
	}

	/** Le code in JSON v2 (formato di questa classe), navigazione in pausa; le code vuote non si scrivono. */
	static String toJson(Map<DimKey, List<NavTask>> content) {
		return toJson(content, false);
	}

	/**
	 * Le code in JSON v2 (formato di questa classe); le code vuote non si scrivono, {@code "running": true} in radice
	 * solo con la navigazione attiva (WP-28).
	 */
	static String toJson(Map<DimKey, List<NavTask>> content, boolean running) {
		JsonObject root = new JsonObject();
		root.addProperty("version", FORMAT_VERSION);
		if (running) {
			root.addProperty("running", true);
		}
		JsonObject queuesJson = new JsonObject();
		for (DimKey dim : NavQueues.DIMS) {
			List<NavTask> tasks = content.getOrDefault(dim, List.of());
			if (tasks.isEmpty()) {
				continue;
			}
			JsonArray array = new JsonArray();
			for (NavTask t : tasks) {
				array.add(toJson(t));
			}
			JsonObject q = new JsonObject();
			q.add("tasks", array);
			queuesJson.add(dim.id(), q);
		}
		root.add("queues", queuesJson);
		return GSON.toJson(root);
	}

	private static JsonObject toJson(NavTask t) {
		JsonObject o = new JsonObject();
		o.addProperty("id", t.id().toString());
		o.addProperty("kind", t.kind().name());
		o.addProperty("dim", t.dim().id());
		o.addProperty("mode", modeId(t.mode()));
		o.addProperty("label", t.label());
		o.addProperty("index", t.index());
		JsonArray wps = new JsonArray();
		for (BlockXZ p : t.waypoints()) {
			JsonArray xz = new JsonArray();
			xz.add(p.x());
			xz.add(p.z());
			wps.add(xz);
		}
		o.add("waypoints", wps);
		if (t.hasColor()) {
			o.addProperty("color", t.color());
		}
		return o;
	}

	/**
	 * Il contrario di {@link #toJson(Map)}, più la migrazione dalla v1. Le voci non valide (campi mancanti o
	 * sconosciuti, nessun waypoint, indice fuori intervallo, azione già finita, dimensione diversa da quella della coda
	 * o senza coda) si scartano con un warning; un id ripetuto, anche in code diverse, tiene la prima voce.
	 *
	 * @throws JsonParseException se il JSON è malformato, non è un oggetto o ha una {@code version} sconosciuta
	 */
	static Contents fromJson(String json) {
		JsonElement parsed = JsonParser.parseString(json);
		if (!parsed.isJsonObject()) {
			throw new JsonParseException("non è un oggetto JSON");
		}
		JsonObject root = parsed.getAsJsonObject();
		JsonElement version = root.get("version");
		if (version == null || !version.isJsonPrimitive()) {
			throw new JsonParseException("versione " + version + " non supportata");
		}
		int v = version.getAsInt();
		if (v == LEGACY_VERSION) {
			return fromLegacyJson(root);
		}
		if (v != FORMAT_VERSION) {
			throw new JsonParseException("versione " + version + " non supportata");
		}
		Map<DimKey, List<NavTask>> out = new LinkedHashMap<>();
		boolean running = isRunning(root, "radice");
		JsonElement queuesEl = root.get("queues");
		if (queuesEl == null || queuesEl.isJsonNull()) {
			return new Contents(out, running, false);
		}
		if (!queuesEl.isJsonObject()) {
			throw new JsonParseException("\"queues\" non è un oggetto");
		}
		Set<UUID> ids = new HashSet<>();
		for (Map.Entry<String, JsonElement> e : queuesEl.getAsJsonObject().entrySet()) {
			DimKey dim = NavQueues.DIMS.stream().filter(d -> d.id().equals(e.getKey())).findFirst().orElse(null);
			if (dim == null) {
				TeoeMapClient.LOGGER.warn("Coda di navigazione di una dimensione senza coda scartata: {}", e.getKey());
				continue;
			}
			JsonElement tasksEl = e.getValue().isJsonObject() ? e.getValue().getAsJsonObject().get("tasks") : null;
			if (tasksEl == null || !tasksEl.isJsonArray()) {
				TeoeMapClient.LOGGER.warn("Coda di navigazione {} non valida scartata: {}", e.getKey(), e.getValue());
				continue;
			}
			List<NavTask> list = new ArrayList<>();
			for (JsonElement entry : tasksEl.getAsJsonArray()) {
				NavTask t = parseOrWarn(entry, ids);
				if (t == null) {
					continue;
				}
				if (!t.dim().equals(dim)) {
					TeoeMapClient.LOGGER.warn("Azione di navigazione di {} nella coda {} scartata: {}", t.dim().id(),
							dim.id(), entry);
					continue;
				}
				list.add(t);
			}
			if (!list.isEmpty()) {
				out.put(dim, List.copyOf(NavQueue.withMissingColors(list)));
				// Migrazione dal WP-21: una coda con "running" vuol dire navigazione attiva.
				if (isRunning(e.getValue().getAsJsonObject(), "coda " + dim.id())) {
					running = true;
				}
			}
		}
		return new Contents(out, running, false);
	}

	/**
	 * Il campo facoltativo {@code "running"} della radice (WP-28) o di una coda (WP-21, migrazione): {@code true} solo
	 * con il booleano {@code true}; mancante o {@code false} → in pausa; un valore di un altro tipo si ignora con un
	 * warning (le code restano).
	 */
	private static boolean isRunning(JsonObject o, String where) {
		JsonElement r = o.get("running");
		if (r == null || r.isJsonNull()) {
			return false;
		}
		if (r.isJsonPrimitive() && r.getAsJsonPrimitive().isBoolean()) {
			return r.getAsBoolean();
		}
		TeoeMapClient.LOGGER.warn("Campo \"running\" non valido ({}) ignorato: {}", where, r);
		return false;
	}

	/** La v1 del WP-15: le azioni si distribuiscono per {@code dim}; {@code "paused"} si ignora. */
	private static Contents fromLegacyJson(JsonObject root) {
		JsonElement array = root.get("tasks");
		if (array == null || array.isJsonNull()) {
			return new Contents(Map.of(), true);
		}
		if (!array.isJsonArray()) {
			throw new JsonParseException("\"tasks\" non è una lista");
		}
		Map<DimKey, List<NavTask>> out = new LinkedHashMap<>();
		Set<UUID> ids = new HashSet<>();
		int discarded = 0;
		for (JsonElement e : array.getAsJsonArray()) {
			NavTask t = parseOrWarn(e, ids);
			if (t == null) {
				continue;
			}
			if (!NavQueues.hasQueue(t.dim())) {
				TeoeMapClient.LOGGER.warn("Migrazione di {}: azione della dimensione {} (senza coda) scartata: {}",
						FILE_NAME, t.dim().id(), t.label());
				discarded++;
				continue;
			}
			out.computeIfAbsent(t.dim(), d -> new ArrayList<>()).add(t);
		}
		out.replaceAll((d, l) -> List.copyOf(NavQueue.withMissingColors(l)));
		int kept = out.values().stream().mapToInt(List::size).sum();
		TeoeMapClient.LOGGER.info("{} v1 migrato alla v2: {} azioni distribuite nelle code, {} scartate", FILE_NAME,
				kept, discarded);
		return new Contents(out, true);
	}

	/** Una voce valida e con un id nuovo (aggiunto a {@code ids}); altrimenti un warning e {@code null}. */
	private static @Nullable NavTask parseOrWarn(JsonElement e, Set<UUID> ids) {
		try {
			NavTask t = parseEntry(e.getAsJsonObject());
			if (!ids.add(t.id())) {
				throw new IllegalArgumentException("id ripetuto");
			}
			return t;
		} catch (RuntimeException ex) {
			TeoeMapClient.LOGGER.warn("Azione di navigazione non valida scartata: {} ({})", e, ex.getMessage());
			return null;
		}
	}

	/** L'id su disco della modalità: {@link NavTask.Mode#ELYTRA} con l'id storico (WP-35), le altre col nome. */
	static String modeId(NavTask.Mode mode) {
		return mode == NavTask.Mode.ELYTRA ? ELYTRA_MODE_ID : mode.name();
	}

	/**
	 * La modalità dell'id su disco: l'id storico {@value #ELYTRA_MODE_ID} o il nome della costante.
	 *
	 * @throws IllegalArgumentException se l'id non è una modalità
	 */
	static NavTask.Mode parseMode(String id) {
		return ELYTRA_MODE_ID.equals(id) ? NavTask.Mode.ELYTRA : NavTask.Mode.valueOf(id);
	}

	private static NavTask parseEntry(JsonObject o) {
		UUID id = UUID.fromString(o.get("id").getAsString());
		NavTask.Kind kind = NavTask.Kind.valueOf(o.get("kind").getAsString());
		DimKey dim = new DimKey(o.get("dim").getAsString());
		NavTask.Mode mode = parseMode(o.get("mode").getAsString());
		String label = o.has("label") ? o.get("label").getAsString() : "";
		int index = o.get("index").getAsInt();
		List<BlockXZ> waypoints = new ArrayList<>();
		for (JsonElement w : o.getAsJsonArray("waypoints")) {
			JsonArray xz = w.getAsJsonArray();
			if (xz.size() != 2) {
				throw new IllegalArgumentException("waypoint non valido: " + xz);
			}
			waypoints.add(new BlockXZ(xz.get(0).getAsInt(), xz.get(1).getAsInt()));
		}
		NavTask task = new NavTask(id, kind, dim, mode, label, waypoints, index, parseColor(o));
		if (task.finished()) {
			throw new IllegalArgumentException("azione già finita");
		}
		return task;
	}

	/**
	 * Il campo {@code "color"} (WP-74): mancante → {@link NavTask#NO_COLOR} senza warning (file di prima del WP-74);
	 * non intero o fuori da {@code 0..}{@link NavTask#COLORS}{@code  - 1} → {@link NavTask#NO_COLOR} con un warning.
	 * La voce non si scarta: il colore si riassegna ({@link NavQueue#withMissingColors}).
	 */
	private static int parseColor(JsonObject o) {
		JsonElement c = o.get("color");
		if (c == null || c.isJsonNull()) {
			return NavTask.NO_COLOR;
		}
		if (c.isJsonPrimitive() && c.getAsJsonPrimitive().isNumber()) {
			double v = c.getAsDouble();
			if (v == Math.rint(v) && v >= 0 && v < NavTask.COLORS) {
				return (int) v;
			}
		}
		TeoeMapClient.LOGGER.warn("Colore di un'azione di navigazione non valido ({}): riassegnato", c);
		return NavTask.NO_COLOR;
	}
}
