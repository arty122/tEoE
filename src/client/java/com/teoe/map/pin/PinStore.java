package com.teoe.map.pin;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.checkpoint.Checkpoint;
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
import java.time.Duration;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * I pin di un mondo (WP-79), nel file {@code <worldId>/pins.json}. Uno store per {@link WorldId}: lo apre {@link Pins}
 * al JOIN, come i checkpoint ({@link com.teoe.map.checkpoint.CheckpointStore}).
 * <p>
 * <b>File:</b> JSON con {@code "version": 1} e la lista {@code "pins"}, una voce per riga; ogni voce ha {@code id},
 * {@code dim}, {@code x}, {@code z} (blocchi), {@code createdAt} (millisecondi epoch) e i facoltativi {@code source},
 * {@code icon}, {@code label} (WP-80), scritti solo se non nulli. Lettura e scrittura sul thread di IO, scrittura
 * atomica. Una voce non valida si scarta con un warning; {@code source} o {@code icon} non validi diventano
 * {@code null} con un warning (la voce resta); una {@code label} oltre {@value Pin#MAX_LABEL_LENGTH} caratteri si
 * taglia. Un file illeggibile o di un'altra versione si rinomina in {@code pins.json.corrupt} e lo store parte vuoto.
 * <p>
 * <b>Scritture raggruppate</b> (a differenza dei checkpoint, perché dal WP-80 le mod possono mettere molti pin di
 * seguito): una modifica segna lo store "da scrivere"; {@link #tick()} (main thread, a ogni tick del client) avvia la
 * scrittura quando sono passati {@link #WRITE_DELAY} dall'ultima modifica. {@link #flushNow()} la avvia subito (fine
 * della sessione). Il JSON si costruisce sul thread di IO dalla lista immutabile del momento.
 * <p>
 * <b>Thread:</b> modifiche, {@link #tick()} e listener sul main thread ({@code mainThread}, l'executor passato a
 * {@link #open}); {@link #all()}, {@link #index()} e {@link #flushNow()} da qualsiasi thread (il DISCONNECT arriva dal
 * thread di rete).
 * <p>
 * <b>Caricamento:</b> asincrono, come i checkpoint: finché non termina lo store ha solo le modifiche fatte nel
 * frattempo e non scrive; al termine i pin letti si uniscono a quelli aggiunti nel frattempo (quelli tolti nel
 * frattempo restano tolti), si notificano i listener e poi si completa {@link #loaded()}; se c'erano modifiche, la
 * scrittura si programma come per ogni modifica (subito, se lo store è già stato lasciato con {@link #release()}).
 */
public final class PinStore {
	public static final String FILE_NAME = "pins.json";
	public static final int FORMAT_VERSION = 1;
	/** Attesa dall'ultima modifica alla scrittura del file. */
	public static final Duration WRITE_DELAY = Duration.ofSeconds(1);

	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

	private final WorldId worldId;
	private final Path file;
	private final IoExecutor io;
	private final LongSupplier nanoClock;
	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	private final CompletableFuture<Void> loaded = new CompletableFuture<>();
	private final AtomicInteger writes = new AtomicInteger();
	private volatile List<Pin> pins = List.of();
	private volatile IndexCache indexCache = new IndexCache(List.of(), PinIndex.EMPTY);
	// Solo main thread.
	private final Set<UUID> removedBeforeLoad = new HashSet<>();
	// Sotto il lock di writeLock: lo legge anche flushNow, da qualsiasi thread.
	private final Object writeLock = new Object();
	private boolean isLoaded;
	private boolean dirty;
	private long lastChangeNanos;
	private boolean released;

	/** L'indice costruito per una lista dello store (per identità). */
	private record IndexCache(List<Pin> list, PinIndex index) {
	}

	private PinStore(WorldId worldId, Path file, IoExecutor io, LongSupplier nanoClock) {
		this.worldId = Objects.requireNonNull(worldId, "worldId");
		this.file = Objects.requireNonNull(file, "file");
		this.io = Objects.requireNonNull(io, "io");
		this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
	}

	/** Come {@link #open(WorldId, Path, IoExecutor, Executor, LongSupplier)} con {@link System#nanoTime()}. */
	public static PinStore open(WorldId worldId, Path worldDir, IoExecutor io, Executor mainThread) {
		return open(worldId, worldDir, io, mainThread, System::nanoTime);
	}

	/**
	 * Apre lo store del mondo con la cartella {@code worldDir} ({@code .minecraft/teoe_map/<worldId>}) e ne avvia il
	 * caricamento sul thread di IO.
	 *
	 * @param mainThread dove applicare il risultato del caricamento (in gioco {@code Minecraft}; nei test
	 *                   {@code Runnable::run})
	 * @param nanoClock  l'orologio delle scritture raggruppate (nei test uno finto)
	 */
	public static PinStore open(WorldId worldId, Path worldDir, IoExecutor io, Executor mainThread,
			LongSupplier nanoClock) {
		Objects.requireNonNull(mainThread, "mainThread");
		PinStore store = new PinStore(worldId, worldDir.resolve(FILE_NAME), io, nanoClock);
		io.submit(() -> read(store.file)).whenComplete((list, error) -> {
			List<Pin> result = list;
			if (error != null) {
				TeoeMapClient.LOGGER.error("Impossibile leggere {}", store.file, error);
				result = List.of();
			}
			List<Pin> fromDisk = result;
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

	/** {@code true} dopo il caricamento del file. */
	public boolean isLoaded() {
		synchronized (writeLock) {
			return isLoaded;
		}
	}

	/** Tutti i pin, in ordine di inserimento (l'ultimo è il più recente). Lista immutabile; qualsiasi thread. */
	public List<Pin> all() {
		return pins;
	}

	/**
	 * L'indice spaziale della lista attuale ({@link PinIndex}), ricostruito alla prima lettura dopo ogni modifica
	 * (più modifiche nello stesso frame costano una ricostruzione sola). Qualsiasi thread.
	 */
	public PinIndex index() {
		List<Pin> list = pins;
		IndexCache c = indexCache;
		if (c.list() != list) {
			c = new IndexCache(list, PinIndex.of(list));
			indexCache = c;
		}
		return c.index();
	}

	/** Il pin con questo id, se c'è. */
	public @Nullable Pin get(UUID id) {
		for (Pin p : pins) {
			if (p.id().equals(id)) {
				return p;
			}
		}
		return null;
	}

	/** Main thread. Aggiunge un pin (se l'id c'è già, lo sostituisce) e programma la scrittura. */
	public void add(Pin p) {
		Objects.requireNonNull(p, "p");
		Map<UUID, Pin> map = asMap();
		Pin old = map.put(p.id(), p);
		removedBeforeLoad.remove(p.id());
		if (p.equals(old)) {
			return; // nessun effetto
		}
		replace(new ArrayList<>(map.values()));
	}

	/**
	 * Main thread. Aggiunge più pin in una volta (una notifica, una scrittura; per i dati sintetici di
	 * {@code /teoemap pins fill} e, dal WP-80, per l'API). Un id che c'è già si sostituisce.
	 */
	public void addAll(List<Pin> added) {
		if (added.isEmpty()) {
			return;
		}
		Map<UUID, Pin> map = asMap();
		for (Pin p : added) {
			map.put(Objects.requireNonNull(p, "p").id(), p);
			removedBeforeLoad.remove(p.id());
		}
		replace(new ArrayList<>(map.values()));
	}

	/**
	 * Main thread. Toglie i pin che soddisfano {@code filter} (una notifica, una scrittura). Prima del caricamento vale
	 * solo per i pin già nello store, non per quelli ancora sul disco.
	 *
	 * @return quanti pin ha tolto
	 */
	public int removeIf(Predicate<Pin> filter) {
		boolean loadedNow = isLoaded();
		List<Pin> kept = new ArrayList<>(pins.size());
		int removed = 0;
		for (Pin p : pins) {
			if (filter.test(p)) {
				removed++;
				if (!loadedNow) {
					removedBeforeLoad.add(p.id());
				}
			} else {
				kept.add(p);
			}
		}
		if (removed > 0) {
			replace(kept);
		}
		return removed;
	}

	/**
	 * Main thread. Toglie il pin con questo id e programma la scrittura.
	 *
	 * @return {@code true} se c'era
	 */
	public boolean remove(UUID id) {
		Objects.requireNonNull(id, "id");
		boolean loadedNow = isLoaded();
		Map<UUID, Pin> map = asMap();
		if (!loadedNow) {
			removedBeforeLoad.add(id);
		}
		if (map.remove(id) == null) {
			return false;
		}
		replace(new ArrayList<>(map.values()));
		return true;
	}

	/**
	 * Registra {@code r}, chiamato sul main thread una volta per ogni modifica con effetto (subito, dentro la chiamata,
	 * anche durante il caricamento) e una volta alla fine del caricamento, <b>prima</b> che {@link #loaded()} si
	 * completi (come {@link com.teoe.map.checkpoint.CheckpointStore#addListener}).
	 */
	public void addListener(Runnable r) {
		listeners.add(Objects.requireNonNull(r));
	}

	/**
	 * Main thread, a ogni tick del client: avvia la scrittura in sospeso se dall'ultima modifica sono passati
	 * {@link #WRITE_DELAY}.
	 */
	public void tick() {
		synchronized (writeLock) {
			if (!isLoaded || !dirty || nanoClock.getAsLong() - lastChangeNanos < WRITE_DELAY.toNanos()) {
				return;
			}
			startWrite();
		}
	}

	/**
	 * Qualsiasi thread: avvia subito la scrittura in sospeso, se c'è (fine della sessione). Prima del caricamento non fa
	 * nulla: le modifiche si scrivono quando il file è stato letto.
	 */
	public void flushNow() {
		synchronized (writeLock) {
			if (isLoaded && dirty) {
				startWrite();
			}
		}
	}

	/**
	 * Lo store non serve più (DISCONNECT, cambio di mondo): avvia la scrittura in sospeso e, se il caricamento non è
	 * ancora finito, fa scrivere le modifiche subito al suo termine invece di aspettare un {@link #tick()} che non
	 * arriverà più. Qualsiasi thread.
	 */
	public void release() {
		synchronized (writeLock) {
			released = true;
		}
		flushNow();
	}

	/** {@code true} se c'è una modifica non ancora mandata al thread di IO. */
	public boolean hasPendingWrite() {
		synchronized (writeLock) {
			return dirty;
		}
	}

	/** Le scritture avviate finora (per i test). */
	int writesStarted() {
		return writes.get();
	}

	/** Si completa quando le scritture avviate finora sono terminate (per i test e la chiusura). */
	public CompletableFuture<Void> drain() {
		return io.drain();
	}

	// ------------------------------------------------------------------ interno

	private Map<UUID, Pin> asMap() {
		List<Pin> list = pins;
		Map<UUID, Pin> map = new LinkedHashMap<>(list.size() * 2);
		for (Pin p : list) {
			map.put(p.id(), p);
		}
		return map;
	}

	private void replace(List<Pin> list) {
		pins = List.copyOf(list);
		markDirty();
		fireListeners();
	}

	private void markDirty() {
		synchronized (writeLock) {
			dirty = true;
			lastChangeNanos = nanoClock.getAsLong();
		}
	}

	private void onLoaded(List<Pin> fromDisk) {
		Map<UUID, Pin> merged = new LinkedHashMap<>();
		for (Pin p : fromDisk) {
			if (!removedBeforeLoad.contains(p.id())) {
				merged.put(p.id(), p);
			}
		}
		List<Pin> before = pins;
		for (Pin p : before) {
			merged.put(p.id(), p); // le modifiche fatte durante il caricamento vincono
		}
		boolean changedBeforeLoad = !before.isEmpty() || !removedBeforeLoad.isEmpty();
		pins = List.copyOf(merged.values());
		removedBeforeLoad.clear();
		synchronized (writeLock) {
			isLoaded = true;
			if (dirty || changedBeforeLoad) {
				dirty = true;
				lastChangeNanos = nanoClock.getAsLong();
				if (released) {
					startWrite();
				}
			}
		}
		// Prima i listener, poi il future (come i checkpoint, WP-13).
		fireListeners();
		loaded.complete(null);
	}

	/** Sotto {@link #writeLock}: manda al thread di IO la lista del momento. L'ordine delle scritture resta FIFO. */
	private void startWrite() {
		dirty = false;
		List<Pin> snapshot = pins;
		writes.incrementAndGet();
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
				TeoeMapClient.LOGGER.error("Errore in un listener dei pin", e);
			}
		}
	}

	// ------------------------------------------------------------------ formato (Java puro)

	/**
	 * Thread di IO. Legge il file: mancante → lista vuota; illeggibile, malformato o di un'altra versione → warning, il
	 * file si rinomina in {@code *.corrupt} e la lista è vuota. Le singole voci non valide si scartano.
	 */
	static List<Pin> read(Path file) throws IOException {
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
			TeoeMapClient.LOGGER.warn("{} illeggibile ({}): nessun pin caricato, il file è stato rinominato in {}",
					file, e.getMessage(), corrupt.getFileName());
			try {
				Files.move(file, corrupt, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException moveError) {
				TeoeMapClient.LOGGER.warn("Impossibile rinominare {}", file, moveError);
			}
			return List.of();
		}
	}

	/** La lista in JSON (formato di questa classe): un oggetto per riga, così il file resta leggibile anche grande. */
	static String toJson(List<Pin> list) {
		StringBuilder sb = new StringBuilder(64 + list.size() * 140);
		sb.append("{\n  \"version\": ").append(FORMAT_VERSION).append(",\n  \"pins\": [");
		for (int i = 0; i < list.size(); i++) {
			Pin p = list.get(i);
			JsonObject o = new JsonObject();
			o.addProperty("id", p.id().toString());
			o.addProperty("dim", p.dim().id());
			o.addProperty("x", p.blockX());
			o.addProperty("z", p.blockZ());
			o.addProperty("createdAt", p.createdAt());
			if (p.source() != null) {
				o.addProperty("source", p.source());
			}
			if (p.icon() != null) {
				o.addProperty("icon", p.icon());
			}
			if (p.label() != null) {
				o.addProperty("label", p.label());
			}
			sb.append(i == 0 ? "\n    " : ",\n    ").append(GSON.toJson(o));
		}
		sb.append(list.isEmpty() ? "]\n}\n" : "\n  ]\n}\n");
		return sb.toString();
	}

	/**
	 * Il contrario di {@link #toJson}. Le voci non valide si scartano con un warning (un id ripetuto tiene la prima
	 * voce).
	 *
	 * @throws JsonParseException se il JSON è malformato, non è un oggetto o ha un'altra {@code version}
	 */
	static List<Pin> fromJson(String json) {
		JsonElement parsed = JsonParser.parseString(json);
		if (!parsed.isJsonObject()) {
			throw new JsonParseException("non è un oggetto JSON");
		}
		JsonObject root = parsed.getAsJsonObject();
		JsonElement version = root.get("version");
		if (version == null || !version.isJsonPrimitive() || version.getAsInt() != FORMAT_VERSION) {
			throw new JsonParseException("versione " + version + " non supportata");
		}
		JsonElement array = root.get("pins");
		if (array == null || array.isJsonNull()) {
			return List.of();
		}
		if (!array.isJsonArray()) {
			throw new JsonParseException("\"pins\" non è una lista");
		}
		Map<UUID, Pin> out = new LinkedHashMap<>();
		for (JsonElement e : array.getAsJsonArray()) {
			try {
				Pin p = parseEntry(e.getAsJsonObject());
				out.putIfAbsent(p.id(), p);
			} catch (RuntimeException ex) {
				TeoeMapClient.LOGGER.warn("Pin non valido scartato: {} ({})", e, ex.getMessage());
			}
		}
		return List.copyOf(out.values());
	}

	private static Pin parseEntry(JsonObject o) {
		UUID id = UUID.fromString(o.get("id").getAsString());
		DimKey dim = new DimKey(o.get("dim").getAsString());
		int x = o.get("x").getAsInt();
		int z = o.get("z").getAsInt();
		long createdAt = o.has("createdAt") ? o.get("createdAt").getAsLong() : 0L;
		String source = optionalString(o.get("source"), id, "source", Checkpoint::isValidSource);
		String icon = optionalString(o.get("icon"), id, "icon", Pin::isValidIcon);
		String label = optionalString(o.get("label"), id, "label", s -> true);
		return new Pin(id, dim, x, z, createdAt, source, icon, Pin.sanitizeLabel(label));
	}

	/** Un campo facoltativo: assente o {@code null} → {@code null}; non stringa o non valido → {@code null} con un warning. */
	private static @Nullable String optionalString(@Nullable JsonElement e, UUID id, String field,
			Predicate<String> valid) {
		if (e == null || e.isJsonNull()) {
			return null;
		}
		if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() && valid.test(e.getAsString())) {
			return e.getAsString();
		}
		TeoeMapClient.LOGGER.warn("Pin {}: {} non valido {}, ignorato", id, field, e);
		return null;
	}
}
