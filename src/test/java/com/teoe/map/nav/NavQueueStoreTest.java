package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.storage.IoExecutor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

class NavQueueStoreTest {
	private static final WorldId WORLD_A = WorldId.ofSingleplayer("mondo A");
	private static final WorldId WORLD_B = WorldId.ofServer("play.example.org");

	@TempDir
	Path root;
	private IoExecutor io;

	@BeforeEach
	void setUp() {
		io = new IoExecutor();
	}

	@AfterEach
	void tearDown() {
		io.close();
	}

	private Path dirOf(WorldId w) {
		return root.resolve("teoe_map").resolve(w.folderName());
	}

	private Path fileOf(WorldId w) {
		return dirOf(w).resolve(NavQueueStore.FILE_NAME);
	}

	/** Apre lo store con il "main thread" sincrono e ne attende il caricamento (come in {@code CheckpointStoreTest}). */
	private NavQueueStore openLoaded(WorldId w) throws Exception {
		NavQueueStore s = NavQueueStore.open(w, dirOf(w), io, Runnable::run);
		s.loaded().get(5, TimeUnit.SECONDS);
		return s;
	}

	private static NavTask goTo(DimKey dim, NavTask.Mode mode, int x, int z) {
		return NavTask.create(NavTask.Kind.GOTO, dim, mode, "Vai a " + x + " " + z, List.of(new BlockXZ(x, z)));
	}

	private static NavTask ow(int x, int z) {
		return goTo(DimKey.OVERWORLD, NavTask.Mode.LOOK, x, z);
	}

	private static NavTask nether(int x, int z) {
		return goTo(DimKey.NETHER, NavTask.Mode.ELYTRA, x, z);
	}

	/** {@code json} senza i campi {@code "color"} delle azioni (WP-74), per confrontarlo con un file di prima. */
	private static JsonElement withoutColors(JsonElement json) {
		JsonElement copy = json.deepCopy();
		for (Map.Entry<String, JsonElement> q : copy.getAsJsonObject().getAsJsonObject("queues").entrySet()) {
			q.getValue().getAsJsonObject().getAsJsonArray("tasks").forEach(t -> t.getAsJsonObject().remove("color"));
		}
		return copy;
	}

	private JsonObject readJson(WorldId w) throws Exception {
		return JsonParser.parseString(Files.readString(fileOf(w))).getAsJsonObject();
	}

	@Test
	void jsonRoundTrip() {
		Map<DimKey, List<NavTask>> queues = new LinkedHashMap<>();
		queues.put(DimKey.OVERWORLD, List.of(
				new NavTask(UUID.randomUUID(), NavTask.Kind.AREA_SCAN, DimKey.OVERWORLD, NavTask.Mode.LOOK,
						"Righe \"area\" — àèìòù ✓", List.of(new BlockXZ(Integer.MIN_VALUE, Integer.MAX_VALUE),
								new BlockXZ(0, 0), new BlockXZ(-5, 7)), 2, 0),
				new NavTask(UUID.randomUUID(), NavTask.Kind.TRAIL_SCAN, DimKey.OVERWORLD, NavTask.Mode.LOOK, "T",
						List.of(new BlockXZ(1, 2), new BlockXZ(3, 4)), 1, 15)));
		queues.put(DimKey.NETHER, List.of(nether(1200, -340).withColor(7),
				new NavTask(UUID.randomUUID(), NavTask.Kind.SPIRAL, DimKey.NETHER, NavTask.Mode.ELYTRA, "",
						List.of(new BlockXZ(1, 2)), 0, 7)));
		queues.put(DimKey.END, List.of(goTo(DimKey.END, NavTask.Mode.LOOK, 100, 0).withColor(3)));
		String json = NavQueueStore.toJson(queues);
		assertTrue(json.contains("\"version\": 2"), json);
		assertTrue(json.contains("\"minecraft:the_nether\": {"), json);
		assertTrue(json.contains("\"kind\": \"GOTO\""), json);
		assertTrue(json.contains("\"mode\": \"BARITONE_ELYTRA\""), json);
		assertTrue(json.contains("\"color\": 15"), json);
		assertFalse(json.contains("paused"), "nessuno stato di pausa nel file");
		NavQueueStore.Contents back = NavQueueStore.fromJson(json);
		assertEquals(queues, back.queues());
		assertFalse(back.migrated());

		// Le code vuote non si scrivono.
		String empty = NavQueueStore.toJson(Map.of(DimKey.OVERWORLD, List.of()));
		assertFalse(empty.contains("overworld"), empty);
		assertEquals(new NavQueueStore.Contents(Map.of(), false), NavQueueStore.fromJson(empty));
	}

	/**
	 * WP-47: l'azione del trail follower si scrive come {@code "TRAIL_FOLLOW"} e si rilegge; un {@code kind}
	 * sconosciuto (come lo vede una versione precedente della mod) resta scartato con un warning
	 * ({@link #invalidEntriesAreSkippedAndBadFilesRejected}).
	 */
	@Test
	void trailFollowIsWrittenAndRead() {
		NavTask follow = NavTask.create(NavTask.Kind.TRAIL_FOLLOW, DimKey.NETHER, NavTask.Mode.ELYTRA,
				"Trail follower (Predictive)", List.of(new BlockXZ(1608, -40))).withColor(5);
		Map<DimKey, List<NavTask>> queues = Map.of(DimKey.NETHER, List.of(follow));
		String json = NavQueueStore.toJson(queues);
		assertTrue(json.contains("\"kind\": \"TRAIL_FOLLOW\""), json);
		assertEquals(queues, NavQueueStore.fromJson(json).queues());
		NavQueueStore.Contents older = NavQueueStore.fromJson(json.replace("TRAIL_FOLLOW", "TRAIL_FOLLOW_V3"));
		assertTrue(older.tasks(DimKey.NETHER).isEmpty(), "kind sconosciuto: voce scartata");
	}

	/**
	 * WP-74: il colore si scrive e si rilegge; un file senza colore (scritto prima del WP-74) li assegna in ordine di
	 * coda, un valore non valido si riassegna senza scartare la voce, i doppioni scritti a mano restano.
	 */
	@Test
	void colorsAreWrittenAndMissingOrInvalidOnesAreAssignedInQueueOrder() {
		String file = """
				{"version": 2, "queues": {
				  "minecraft:overworld": {"tasks": [
				    {"id": "00000000-0000-0000-0000-000000000001", "kind": "GOTO", "dim": "minecraft:overworld",
				     "mode": "LOOK", "label": "A", "index": 0, "waypoints": [[1, 1]]},
				    {"id": "00000000-0000-0000-0000-000000000002", "kind": "GOTO", "dim": "minecraft:overworld",
				     "mode": "LOOK", "label": "B", "index": 0, "waypoints": [[2, 2]], "color": 9},
				    {"id": "00000000-0000-0000-0000-000000000003", "kind": "GOTO", "dim": "minecraft:overworld",
				     "mode": "LOOK", "label": "C", "index": 0, "waypoints": [[3, 3]], "color": 16},
				    {"id": "00000000-0000-0000-0000-000000000004", "kind": "GOTO", "dim": "minecraft:overworld",
				     "mode": "LOOK", "label": "D", "index": 0, "waypoints": [[4, 4]], "color": "rosso"},
				    {"id": "00000000-0000-0000-0000-000000000005", "kind": "GOTO", "dim": "minecraft:overworld",
				     "mode": "LOOK", "label": "E", "index": 0, "waypoints": [[5, 5]], "color": 9}
				  ]},
				  "minecraft:the_nether": {"tasks": [
				    {"id": "00000000-0000-0000-0000-000000000006", "kind": "GOTO", "dim": "minecraft:the_nether",
				     "mode": "BARITONE_ELYTRA", "label": "N", "index": 0, "waypoints": [[6, 6]]}
				  ]}
				}}
				""";
		NavQueueStore.Contents c = NavQueueStore.fromJson(file);
		// A senza colore → 0; B 9; C (fuori intervallo) e D (non un numero) dopo il 9: 10 e 11; E doppione di B resta.
		assertEquals(List.of(0, 9, 10, 11, 9), c.tasks(DimKey.OVERWORLD).stream().map(NavTask::color).toList(),
				"nessuna voce scartata");
		assertEquals(0, c.tasks(DimKey.NETHER).getFirst().color(), "ogni coda assegna i suoi");

		String json = NavQueueStore.toJson(c.queues());
		assertTrue(json.contains("\"version\": 2"), json);
		JsonObject first = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("queues")
				.getAsJsonObject("minecraft:overworld").getAsJsonArray("tasks").get(0).getAsJsonObject();
		assertEquals(0, first.get("color").getAsInt(), "dopo il caricamento ogni azione ha il colore");
		assertEquals(c.queues(), NavQueueStore.fromJson(json).queues());
	}

	@Test
	void theDocumentedFormatIsRead() {
		String json = """
				{"version": 2, "queues": {
				  "minecraft:overworld": {"tasks": [
				    {"id": "1b5c2a7e-0d3f-4f43-8a9e-3c6d2e1f0a22", "kind": "GOTO", "dim": "minecraft:overworld",
				     "mode": "LOOK", "label": "Vai a 10 20", "index": 0, "waypoints": [[10, 20]]}
				  ]},
				  "minecraft:the_nether": {"tasks": [
				    {"id": "6f1c1d3e-8c1b-4e43-9d2a-0b8f6f0c1a11", "kind": "GOTO", "dim": "minecraft:the_nether",
				     "mode": "BARITONE_ELYTRA", "label": "Vai a 1200 -340", "index": 0, "waypoints": [[1200, -340]]}
				  ]}
				}}
				""";
		NavQueueStore.Contents c = NavQueueStore.fromJson(json);
		NavTask t = c.tasks(DimKey.NETHER).getFirst();
		assertEquals(UUID.fromString("6f1c1d3e-8c1b-4e43-9d2a-0b8f6f0c1a11"), t.id());
		assertEquals(DimKey.NETHER, t.dim());
		assertEquals(NavTask.Mode.ELYTRA, t.mode());
		assertEquals(new BlockXZ(1200, -340), t.currentGoal());
		assertEquals(new BlockXZ(10, 20), c.tasks(DimKey.OVERWORLD).getFirst().currentGoal());
		assertTrue(c.tasks(DimKey.END).isEmpty());
	}

	/**
	 * WP-35: {@link NavTask.Mode#ELYTRA} su disco resta {@code "BARITONE_ELYTRA"}. Un file del WP-33 si carica intero
	 * e, riscritto, è uguale; un {@code "ELYTRA"} scritto a mano si accetta; una modalità sconosciuta si scarta.
	 */
	@Test
	void theElytraModeKeepsItsHistoricalIdOnDisk() {
		String wp33 = """
				{"version": 2, "running": true, "queues": {
				  "minecraft:the_nether": {"tasks": [
				    {"id": "6f1c1d3e-8c1b-4e43-9d2a-0b8f6f0c1a11", "kind": "SPIRAL", "dim": "minecraft:the_nether",
				     "mode": "BARITONE_ELYTRA", "label": "Spirale", "index": 1, "waypoints": [[0, 0], [96, 0], [96, 96]]},
				    {"id": "7a2d2e4f-9d2c-4f54-8e3b-1c9a7a1d2b22", "kind": "FINISH", "dim": "minecraft:the_nether",
				     "mode": "BARITONE_ELYTRA", "label": "Finisci qui 5 6", "index": 0, "waypoints": [[5, 6]]}
				  ]},
				  "minecraft:overworld": {"tasks": [
				    {"id": "1b5c2a7e-0d3f-4f43-8a9e-3c6d2e1f0a22", "kind": "GOTO", "dim": "minecraft:overworld",
				     "mode": "LOOK", "label": "Vai a 10 20", "index": 0, "waypoints": [[10, 20]]}
				  ]}
				}}
				""";
		NavQueueStore.Contents c = NavQueueStore.fromJson(wp33);
		assertTrue(c.running());
		List<NavTask> nether = c.tasks(DimKey.NETHER);
		assertEquals(2, nether.size(), "nessuna azione persa");
		nether.forEach(t -> assertEquals(NavTask.Mode.ELYTRA, t.mode()));
		assertEquals(1, nether.getFirst().index());
		assertEquals(NavTask.Mode.LOOK, c.tasks(DimKey.OVERWORLD).getFirst().mode());

		String rewritten = NavQueueStore.toJson(c.queues(), true);
		assertEquals(2, rewritten.split("\"mode\": \"BARITONE_ELYTRA\"", -1).length - 1, rewritten);
		assertFalse(rewritten.contains("\"mode\": \"ELYTRA\""), rewritten);
		// WP-74: senza colore nel file, i colori in ordine di coda; per il resto lo stesso contenuto.
		assertEquals(List.of(0, 1), nether.stream().map(NavTask::color).toList());
		assertEquals(0, c.tasks(DimKey.OVERWORLD).getFirst().color());
		assertEquals(JsonParser.parseString(wp33), withoutColors(JsonParser.parseString(rewritten)),
				"stesso contenuto del WP-33");

		String handWritten = wp33.replace("BARITONE_ELYTRA", "ELYTRA");
		NavQueueStore.Contents h = NavQueueStore.fromJson(handWritten);
		assertEquals(c.queues(), h.queues());
		assertEquals(rewritten, NavQueueStore.toJson(h.queues(), true), "riscritto con l'id storico");

		NavQueueStore.Contents unknown = NavQueueStore.fromJson(wp33.replaceFirst("BARITONE_ELYTRA", "PIPPO"));
		assertEquals(1, unknown.tasks(DimKey.NETHER).size(), "modalità sconosciuta: voce scartata");
		assertEquals(NavTask.Kind.FINISH, unknown.tasks(DimKey.NETHER).getFirst().kind());

		assertEquals("BARITONE_ELYTRA", NavQueueStore.modeId(NavTask.Mode.ELYTRA));
		assertEquals("LOOK", NavQueueStore.modeId(NavTask.Mode.LOOK));
		for (NavTask.Mode m : NavTask.Mode.values()) {
			assertEquals(m, NavQueueStore.parseMode(NavQueueStore.modeId(m)));
			assertEquals(m, NavQueueStore.parseMode(m.name()));
		}
	}

	@Test
	void invalidEntriesAreSkippedAndBadFilesRejected() {
		String id = UUID.randomUUID().toString();
		String json = """
				{"version": 2, "queues": {
				  "minecraft:overworld": {"tasks": [
				  {"id": "%s", "kind": "GOTO", "dim": "minecraft:overworld", "mode": "LOOK", "label": "ok", "index": 0, "waypoints": [[1, 2]]},
				  {"id": "%s", "kind": "GOTO", "dim": "minecraft:overworld", "mode": "LOOK", "label": "id ripetuto", "index": 0, "waypoints": [[3, 4]]},
				  {"id": "non-un-uuid", "kind": "GOTO", "dim": "minecraft:overworld", "mode": "LOOK", "index": 0, "waypoints": [[1, 2]]},
				  {"id": "%s", "kind": "BOH", "dim": "minecraft:overworld", "mode": "LOOK", "index": 0, "waypoints": [[1, 2]]},
				  {"id": "%s", "kind": "GOTO", "dim": "minecraft:overworld", "mode": "VOLA", "index": 0, "waypoints": [[1, 2]]},
				  {"id": "%s", "kind": "GOTO", "dim": "minecraft:overworld", "mode": "LOOK", "index": 0, "waypoints": []},
				  {"id": "%s", "kind": "GOTO", "dim": "minecraft:overworld", "mode": "LOOK", "index": 1, "waypoints": [[1, 2]]},
				  {"id": "%s", "kind": "GOTO", "dim": "minecraft:overworld", "mode": "LOOK", "index": -1, "waypoints": [[1, 2]]},
				  {"id": "%s", "kind": "GOTO", "dim": "minecraft:overworld", "mode": "LOOK", "index": 0, "waypoints": [[1, 2, 3]]},
				  {"id": "%s", "kind": "GOTO", "dim": "", "mode": "LOOK", "index": 0, "waypoints": [[1, 2]]},
				  {"id": "%s", "kind": "GOTO", "mode": "LOOK", "index": 0, "waypoints": [[1, 2]]},
				  {"id": "%s", "kind": "GOTO", "dim": "minecraft:the_end", "mode": "LOOK", "label": "altra dimensione", "index": 0, "waypoints": [[1, 2]]},
				  42
				  ]},
				  "minecraft:the_nether": {"tasks": [
				  {"id": "%s", "kind": "GOTO", "dim": "minecraft:the_nether", "mode": "BARITONE_ELYTRA", "label": "id già nella coda OW", "index": 0, "waypoints": [[5, 6]]}
				  ]},
				  "mymod:moon": {"tasks": [
				  {"id": "%s", "kind": "GOTO", "dim": "mymod:moon", "mode": "LOOK", "label": "senza coda", "index": 0, "waypoints": [[1, 2]]}
				  ]},
				  "minecraft:the_end": 7
				}}
				""".formatted(id, id, rnd(), rnd(), rnd(), rnd(), rnd(), rnd(), rnd(), rnd(), rnd(), id, rnd());
		NavQueueStore.Contents c = NavQueueStore.fromJson(json);
		assertEquals(1, c.tasks(DimKey.OVERWORLD).size());
		assertEquals("ok", c.tasks(DimKey.OVERWORLD).getFirst().label());
		assertTrue(c.tasks(DimKey.NETHER).isEmpty());
		assertTrue(c.tasks(DimKey.END).isEmpty());
		assertEquals(1, c.queues().size());

		assertThrows(JsonParseException.class, () -> NavQueueStore.fromJson("{\"version\": 3, \"queues\": {}}"));
		assertThrows(JsonParseException.class, () -> NavQueueStore.fromJson("{\"queues\": {}}"));
		assertThrows(RuntimeException.class, () -> NavQueueStore.fromJson("{\"queues\": "));
		assertThrows(JsonParseException.class, () -> NavQueueStore.fromJson("[1, 2]"));
		assertThrows(JsonParseException.class, () -> NavQueueStore.fromJson("{\"version\": 2, \"queues\": 3}"));
		assertThrows(JsonParseException.class, () -> NavQueueStore.fromJson("{\"version\": 1, \"tasks\": 3}"));
	}

	private static String rnd() {
		return UUID.randomUUID().toString();
	}

	/** Un file v1 del WP-15 con azioni di tutte le dimensioni, una di una dimensione custom e una non valida. */
	private static String legacyFile(UUID owA, UUID netherA, UUID owB, UUID end) {
		return """
				{"version": 1, "paused": false, "tasks": [
				  {"id": "%s", "kind": "GOTO", "dim": "minecraft:overworld", "mode": "LOOK", "label": "OW A", "index": 0, "waypoints": [[1, 2]]},
				  {"id": "%s", "kind": "SPIRAL", "dim": "minecraft:the_nether", "mode": "BARITONE_ELYTRA", "label": "N A", "index": 1, "waypoints": [[3, 4], [5, 6]]},
				  {"id": "%s", "kind": "GOTO", "dim": "mymod:moon", "mode": "LOOK", "label": "luna", "index": 0, "waypoints": [[7, 8]]},
				  {"id": "%s", "kind": "AREA_SCAN", "dim": "minecraft:overworld", "mode": "LOOK", "label": "OW B", "index": 0, "waypoints": [[9, 10], [11, 12]]},
				  {"id": "%s", "kind": "GOTO", "dim": "minecraft:the_end", "mode": "LOOK", "label": "E", "index": 0, "waypoints": [[13, 14]]},
				  {"id": "rotto"}
				]}
				""".formatted(owA, netherA, UUID.randomUUID(), owB, end);
	}

	@Test
	void version1IsMigratedByDimensionAndRewrittenAsVersion2() throws Exception {
		UUID owA = UUID.randomUUID();
		UUID netherA = UUID.randomUUID();
		UUID owB = UUID.randomUUID();
		UUID end = UUID.randomUUID();
		String legacy = legacyFile(owA, netherA, owB, end);

		NavQueueStore.Contents c = NavQueueStore.fromJson(legacy);
		assertTrue(c.migrated());
		assertEquals(List.of(owA, owB), c.tasks(DimKey.OVERWORLD).stream().map(NavTask::id).toList());
		assertEquals(List.of(netherA), c.tasks(DimKey.NETHER).stream().map(NavTask::id).toList());
		assertEquals(1, c.tasks(DimKey.NETHER).getFirst().index());
		assertEquals(List.of(end), c.tasks(DimKey.END).stream().map(NavTask::id).toList());
		assertEquals(3, c.queues().size(), "l'azione della dimensione custom è scartata");

		Files.createDirectories(dirOf(WORLD_A));
		Files.writeString(fileOf(WORLD_A), legacy, StandardCharsets.UTF_8);
		NavQueueStore s = openLoaded(WORLD_A);
		assertEquals(4, s.restoredCount());
		assertEquals(2, s.restoredCount(DimKey.OVERWORLD));
		assertEquals(1, s.restoredCount(DimKey.NETHER));
		assertEquals(1, s.restoredCount(DimKey.END));
		assertFalse(s.queues().isRunning(), "migrata e ripristinata in pausa");
		s.flush().get(5, TimeUnit.SECONDS);
		JsonObject json = readJson(WORLD_A);
		assertEquals(2, json.get("version").getAsInt(), "riscritto in v2 subito dopo il caricamento");
		assertFalse(json.has("tasks"));
		assertFalse(json.has("paused"));
		assertEquals(2, json.getAsJsonObject("queues").getAsJsonObject("minecraft:overworld")
				.getAsJsonArray("tasks").size());
		assertFalse(Files.exists(dirOf(WORLD_A).resolve(NavQueueStore.FILE_NAME + ".corrupt")));

		// Riaperto: è v2 e uguale.
		NavQueueStore again = openLoaded(WORLD_A);
		for (DimKey d : NavQueues.DIMS) {
			assertEquals(s.queue(d).tasks(), again.queue(d).tasks());
		}
	}

	@Test
	void corruptFileIsRenamedAndTheQueuesStartEmpty() throws Exception {
		Files.createDirectories(dirOf(WORLD_A));
		Files.writeString(fileOf(WORLD_A), "{ \"version\": 2, \"queues\": {", StandardCharsets.UTF_8);
		NavQueueStore s = openLoaded(WORLD_A);
		assertEquals(0, s.queues().taskCount());
		assertFalse(s.queues().isRunning());
		Path corrupt = dirOf(WORLD_A).resolve(NavQueueStore.FILE_NAME + ".corrupt");
		assertEquals("{ \"version\": 2, \"queues\": {", Files.readString(corrupt));
		assertFalse(Files.exists(fileOf(WORLD_A)), "il file corrotto non viene sovrascritto al caricamento");

		// Alla prima modifica si scrive un file nuovo, il .corrupt resta.
		s.queue(DimKey.OVERWORLD).enqueue(ow(1, 1));
		s.flush().get(5, TimeUnit.SECONDS);
		assertEquals(1, openLoaded(WORLD_A).queue(DimKey.OVERWORLD).tasks().size());
		assertTrue(Files.exists(corrupt));

		// Anche una versione sconosciuta.
		Files.writeString(fileOf(WORLD_A), "{\"version\": 9}", StandardCharsets.UTF_8);
		assertEquals(0, openLoaded(WORLD_A).queues().taskCount());
		assertEquals("{\"version\": 9}", Files.readString(corrupt));
	}

	@Test
	void everyChangeIsSavedAndTheStateIsRestored() throws Exception {
		NavQueueStore first = openLoaded(WORLD_A);
		assertTrue(first.queue(DimKey.NETHER).isEmpty());
		assertEquals(0, first.restoredCount());
		NavTask a = NavTask.create(NavTask.Kind.GOTO, DimKey.NETHER, NavTask.Mode.ELYTRA, "A",
				List.of(new BlockXZ(100, 0), new BlockXZ(200, 0)));
		NavTask b = nether(0, 300);
		NavTask c = ow(5, 5);
		NavQueue n = first.queue(DimKey.NETHER);
		n.enqueue(a);
		n.enqueue(b);
		first.queue(DimKey.OVERWORLD).enqueue(c);
		assertEquals(NavQueues.ResumeResult.STARTED, first.queues().resume(DimKey.NETHER));
		n.advance(); // avanzamento salvato
		first.flush().get(5, TimeUnit.SECONDS);
		assertFalse(readJson(WORLD_A).has("paused"));

		NavQueueStore second = openLoaded(WORLD_A);
		assertEquals(List.of(a.withIndex(1).withColor(0), b.withColor(1)), second.queue(DimKey.NETHER).tasks());
		assertEquals(List.of(c.withColor(0)), second.queue(DimKey.OVERWORLD).tasks());
		assertTrue(second.queues().isRunning(), "lo stato si ripristina com'era");
		assertTrue(second.queue(DimKey.END).isEmpty());
		assertEquals(3, second.restoredCount());
		assertEquals(2, second.restoredCount(DimKey.NETHER));

		second.queues().pause();
		second.queue(DimKey.NETHER).cancelHead();
		second.flush().get(5, TimeUnit.SECONDS);
		NavQueueStore third = openLoaded(WORLD_A);
		assertEquals(List.of(b.withColor(1)), third.queue(DimKey.NETHER).tasks(), "il colore resta (WP-74)");
		assertFalse(third.queues().isRunning());

		// Un altro mondo non vede le code, e le sue code non finiscono nel primo.
		NavQueueStore other = openLoaded(WORLD_B);
		assertEquals(0, other.queues().taskCount());
		other.queue(DimKey.OVERWORLD).enqueue(ow(9, 9));
		other.flush().get(5, TimeUnit.SECONDS);
		assertEquals(List.of(c.withColor(0)), openLoaded(WORLD_A).queue(DimKey.OVERWORLD).tasks());

		third.queue(DimKey.NETHER).clear();
		third.queue(DimKey.OVERWORLD).clear();
		third.flush().get(5, TimeUnit.SECONDS);
		NavQueueStore empty = openLoaded(WORLD_A);
		assertEquals(0, empty.queues().taskCount());
	}

	@Test
	void tasksQueuedDuringLoadingComeAfterTheFile() throws Exception {
		NavTask onDisk = ow(1, 1);
		NavQueueStore first = openLoaded(WORLD_A);
		first.queue(DimKey.OVERWORLD).enqueue(onDisk);
		first.flush().get(5, TimeUnit.SECONDS);

		// Il "main thread" è una coda che si svuota a mano: il caricamento resta in sospeso.
		List<Runnable> mainQueue = new ArrayList<>();
		NavQueueStore s = NavQueueStore.open(WORLD_A, dirOf(WORLD_A), io, mainQueue::add);
		NavTask added = ow(2, 2);
		NavTask addedNether = nether(3, 3);
		s.queue(DimKey.OVERWORLD).enqueue(added);
		s.queue(DimKey.NETHER).enqueue(addedNether);
		assertEquals(List.of(added.withColor(0)), s.queue(DimKey.OVERWORLD).tasks());
		assertFalse(s.isLoaded());
		io.drain().get(5, TimeUnit.SECONDS);
		assertFalse(s.loaded().isDone());
		mainQueue.forEach(Runnable::run);
		assertTrue(s.loaded().isDone());
		// WP-74: il colore 0 di quella accodata nel frattempo è già dell'azione del file: prende il primo libero.
		assertEquals(List.of(onDisk.withColor(0), added.withColor(1)), s.queue(DimKey.OVERWORLD).tasks());
		assertEquals(List.of(addedNether.withColor(0)), s.queue(DimKey.NETHER).tasks());
		assertFalse(s.queues().isRunning());

		s.flush().get(5, TimeUnit.SECONDS);
		NavQueueStore reopened = openLoaded(WORLD_A);
		assertEquals(List.of(onDisk.withColor(0), added.withColor(1)), reopened.queue(DimKey.OVERWORLD).tasks());
		assertEquals(List.of(addedNether.withColor(0)), reopened.queue(DimKey.NETHER).tasks());
	}

	@Test
	void loadNotificationIsDeliveredBeforeLoadedCompletes() throws Exception {
		List<Runnable> mainQueue = new ArrayList<>();
		NavQueueStore s = NavQueueStore.open(WORLD_A, dirOf(WORLD_A), io, mainQueue::add);
		NavQueue q = s.queue(DimKey.OVERWORLD);
		AtomicInteger before = new AtomicInteger();
		q.addListener(before::incrementAndGet);
		AtomicInteger seenAtLoad = new AtomicInteger(-1);
		AtomicInteger after = new AtomicInteger();
		s.loaded().thenRun(() -> {
			seenAtLoad.set(before.get());
			q.addListener(after::incrementAndGet); // registrato a caricamento finito
		});
		io.drain().get(5, TimeUnit.SECONDS);
		assertEquals(1, mainQueue.size());
		mainQueue.forEach(Runnable::run);

		assertEquals(1, seenAtLoad.get(), "la notifica del caricamento precede il completamento di loaded()");
		assertEquals(1, before.get());
		assertEquals(0, after.get(), "chi si registra a caricamento finito non riceve la notifica del caricamento");
		q.enqueue(ow(1, 1));
		assertEquals(2, before.get());
		assertEquals(1, after.get());
	}

	// ------------------------------------------------------------------ "running" in radice (WP-28) e migrazione dal WP-21

	/** La coda {@code dim} nel file salvato, o {@code null} se non c'è. */
	private JsonObject queueJson(WorldId w, DimKey dim) throws Exception {
		JsonObject queues = readJson(w).getAsJsonObject("queues");
		return queues.has(dim.id()) ? queues.getAsJsonObject(dim.id()) : null;
	}

	private static final String NETHER_TASK = """
			{"id": "6f1c1d3e-8c1b-4e43-9d2a-0b8f6f0c1a11", "kind": "GOTO", "dim": "minecraft:the_nether",
			 "mode": "BARITONE_ELYTRA", "label": "N", "index": 0, "waypoints": [[1200, -340]]}""";
	private static final String OW_TASK = """
			{"id": "1b5c2a7e-0d3f-4f43-8a9e-3c6d2e1f0a22", "kind": "GOTO", "dim": "minecraft:overworld",
			 "mode": "LOOK", "label": "O", "index": 0, "waypoints": [[10, 20]]}""";

	@Test
	void runningIsWrittenInTheRootOnlyWhenTrue() {
		Map<DimKey, List<NavTask>> queues = new LinkedHashMap<>();
		queues.put(DimKey.OVERWORLD, List.of(ow(1, 2).withColor(0)));
		queues.put(DimKey.NETHER, List.of(nether(3, 4).withColor(0)));
		String json = NavQueueStore.toJson(queues, true);
		JsonObject root = JsonParser.parseString(json).getAsJsonObject();
		assertTrue(root.get("running").getAsBoolean(), json);
		JsonObject q = root.getAsJsonObject("queues");
		assertFalse(q.getAsJsonObject("minecraft:the_nether").has("running"), "niente più \"running\" per coda");
		assertTrue(json.contains("\"version\": 2"), json);
		NavQueueStore.Contents back = NavQueueStore.fromJson(json);
		assertEquals(queues, back.queues());
		assertTrue(back.running());
		assertFalse(back.migrated());

		String paused = NavQueueStore.toJson(queues, false);
		assertFalse(JsonParser.parseString(paused).getAsJsonObject().has("running"), "si scrive solo se vero");
		assertFalse(NavQueueStore.fromJson(paused).running());

		// Attiva anche con tutte le code vuote.
		String empty = NavQueueStore.toJson(Map.of(), true);
		assertTrue(NavQueueStore.fromJson(empty).running(), empty);
		assertTrue(NavQueueStore.fromJson(empty).queues().isEmpty());
	}

	@Test
	void runningOfTheRootWithTheWrongTypeIsIgnored() {
		for (String value : List.of("\"yes\"", "1", "[true]", "{}", "null", "false")) {
			String doc = "{\"version\": 2, \"running\": " + value + ", \"queues\": {\"minecraft:the_nether\": "
					+ "{\"tasks\": [" + NETHER_TASK + "]}}}";
			NavQueueStore.Contents c = NavQueueStore.fromJson(doc);
			assertFalse(c.running(), value);
			assertEquals(1, c.queues().size(), "le code restano: " + value);
		}
	}

	@Test
	void aWp21FileWithRunningPerQueueLoadsRunning() throws Exception {
		// Il formato del WP-21: "running" nella coda; un "running" di un altro tipo non scarta la coda.
		String doc = """
				{"version": 2, "queues": {
				  "minecraft:the_nether": {"running": true, "tasks": [%s]},
				  "minecraft:overworld": {"running": "yes", "tasks": [%s]}
				}}
				""".formatted(NETHER_TASK, OW_TASK);
		NavQueueStore.Contents c = NavQueueStore.fromJson(doc);
		assertTrue(c.running(), "migrazione: una coda \"running\" vuol dire navigazione attiva");
		assertEquals(2, c.queues().size());
		assertFalse(c.migrated(), "il file si riscrive alla prima modifica, non al caricamento");
		assertFalse(NavQueueStore.fromJson(doc.replace("\"running\": true", "\"running\": false")).running());

		Files.createDirectories(dirOf(WORLD_A));
		Files.writeString(fileOf(WORLD_A), doc, StandardCharsets.UTF_8);
		NavQueueStore s = openLoaded(WORLD_A);
		assertTrue(s.queues().isRunning());
		s.flush().get(5, TimeUnit.SECONDS);
		assertEquals(doc, Files.readString(fileOf(WORLD_A)), "il caricamento non riscrive il file");
		assertFalse(Files.exists(dirOf(WORLD_A).resolve(NavQueueStore.FILE_NAME + ".corrupt")));

		// Alla prima modifica: formato nuovo, "running" in radice e non per coda.
		s.queue(DimKey.OVERWORLD).enqueue(ow(5, 5));
		s.flush().get(5, TimeUnit.SECONDS);
		assertTrue(readJson(WORLD_A).get("running").getAsBoolean());
		assertFalse(queueJson(WORLD_A, DimKey.NETHER).has("running"));
		assertEquals(2, readJson(WORLD_A).get("version").getAsInt());
	}

	@Test
	void filesWithoutRunningAndVersion1LoadPaused() throws Exception {
		// v2 senza il campo (WP-20).
		Files.createDirectories(dirOf(WORLD_A));
		Files.writeString(fileOf(WORLD_A), NavQueueStore.toJson(Map.of(DimKey.NETHER, List.of(nether(1, 1)),
				DimKey.OVERWORLD, List.of(ow(2, 2)))), StandardCharsets.UTF_8);
		NavQueueStore v2 = openLoaded(WORLD_A);
		assertFalse(v2.queues().isRunning());
		assertEquals(2, v2.queues().taskCount());

		// v1 migrato (anche con "paused": false, cioè una coda che era in esecuzione nel WP-15).
		Files.createDirectories(dirOf(WORLD_B));
		Files.writeString(fileOf(WORLD_B), """
				{"version": 1, "paused": false, "tasks": [%s]}
				""".formatted(NETHER_TASK), StandardCharsets.UTF_8);
		NavQueueStore v1 = openLoaded(WORLD_B);
		assertFalse(v1.queues().isRunning());
		v1.flush().get(5, TimeUnit.SECONDS);
		assertFalse(readJson(WORLD_B).has("running"), "riscritto in v2 senza \"running\"");
	}

	@Test
	void pauseAndResumeRewriteRunning() throws Exception {
		NavQueueStore s = openLoaded(WORLD_A);
		NavQueues queues = s.queues();
		queues.get(DimKey.NETHER).enqueue(nether(1, 1));
		s.flush().get(5, TimeUnit.SECONDS);
		assertFalse(readJson(WORLD_A).has("running"), "accodare non fa partire la navigazione");
		assertEquals(NavQueues.ResumeResult.EMPTY, queues.resume(DimKey.OVERWORLD));
		s.flush().get(5, TimeUnit.SECONDS);
		assertFalse(readJson(WORLD_A).has("running"), "un rifiuto non scrive nulla");
		queues.resume(DimKey.NETHER);
		s.flush().get(5, TimeUnit.SECONDS);
		assertTrue(readJson(WORLD_A).get("running").getAsBoolean());
		queues.pause();
		s.flush().get(5, TimeUnit.SECONDS);
		assertFalse(readJson(WORLD_A).has("running"));
		queues.resume(DimKey.NETHER);
		queues.get(DimKey.NETHER).clear(); // senza runner nulla mette in pausa: lo stato resta
		s.flush().get(5, TimeUnit.SECONDS);
		assertEquals(null, queueJson(WORLD_A, DimKey.NETHER));
		assertTrue(readJson(WORLD_A).get("running").getAsBoolean());
	}

	@Test
	void anOlderModReadingTheNewFileKeepsTheQueues() throws Exception {
		// La lettura del WP-21 guarda solo il "running" per coda: con quello in radice tutto è in pausa e le code restano.
		NavQueueStore s = openLoaded(WORLD_A);
		s.queue(DimKey.NETHER).enqueue(nether(1, 1));
		s.queues().resume(DimKey.NETHER);
		s.flush().get(5, TimeUnit.SECONDS);
		JsonObject q = queueJson(WORLD_A, DimKey.NETHER);
		assertFalse(q.has("running"));
		assertEquals(1, q.getAsJsonArray("tasks").size());
	}
}
