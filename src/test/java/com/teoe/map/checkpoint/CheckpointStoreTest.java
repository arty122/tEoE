package com.teoe.map.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParseException;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

class CheckpointStoreTest {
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

	private static Checkpoint cp(String name, int argb, DimKey dim, int x, int z) {
		return new Checkpoint(UUID.randomUUID(), name, argb, dim, x, z, 1_760_000_000_000L + x);
	}

	private Path dirOf(WorldId w) {
		return root.resolve("teoe_map").resolve(w.folderName());
	}

	/**
	 * Apre lo store con il "main thread" sincrono e ne attende il caricamento. Con {@code Runnable::run} il caricamento
	 * si applica sul thread di IO; quando {@code loaded()} si completa la sua notifica ai listener è già stata
	 * consegnata, quindi un listener registrato dopo vede solo le modifiche del test (WP-13).
	 */
	private CheckpointStore openLoaded(WorldId w) throws Exception {
		CheckpointStore s = CheckpointStore.open(w, dirOf(w), io, Runnable::run);
		s.loaded().get(5, TimeUnit.SECONDS);
		return s;
	}

	@Test
	void jsonRoundTrip() {
		List<Checkpoint> list = List.of(
				cp("Base \"principale\" — àèìòù ✓", 0xFFE53935, DimKey.OVERWORLD, 1_234_567, -7_654_321),
				cp("Portale", 0x80123456, DimKey.NETHER, -168, 40),
				cp("", 0xFFFFFFFF, DimKey.END, 0, 0),
				cp("Custom", 0x00000000, new DimKey("mymod:mining"), Integer.MIN_VALUE, Integer.MAX_VALUE));
		String json = CheckpointStore.toJson(list);
		assertTrue(json.contains("\"version\": 1"), json);
		assertTrue(json.contains("\"color\": \"#80123456\""), json);
		assertEquals(list, CheckpointStore.fromJson(json));
		assertEquals(List.of(), CheckpointStore.fromJson(CheckpointStore.toJson(List.of())));
	}

	@Test
	void invalidEntriesAreSkippedAndBadFilesRejected() {
		UUID id = UUID.randomUUID();
		String json = """
				{"version": 1, "checkpoints": [
				  {"id": "%s", "name": "ok", "color": "#FF0000", "dim": "minecraft:overworld", "x": 1, "z": 2},
				  {"id": "non-un-uuid", "name": "x", "color": "#FF0000", "dim": "minecraft:overworld", "x": 1, "z": 2},
				  {"id": "%s", "name": "colore", "color": "rosso", "dim": "minecraft:overworld", "x": 1, "z": 2},
				  {"id": "%s", "name": "senza dim", "color": "#FF0000", "x": 1, "z": 2},
				  {"id": "%s", "name": "doppione", "color": "#00FF00", "dim": "minecraft:overworld", "x": 9, "z": 9}
				]}""".formatted(id, UUID.randomUUID(), UUID.randomUUID(), id);
		List<Checkpoint> parsed = CheckpointStore.fromJson(json);
		assertEquals(List.of(new Checkpoint(id, "ok", 0xFFFF0000, DimKey.OVERWORLD, 1, 2, 0)), parsed);

		assertThrows(JsonParseException.class, () -> CheckpointStore.fromJson("{\"version\": 2, \"checkpoints\": []}"));
		assertThrows(JsonParseException.class, () -> CheckpointStore.fromJson("{\"checkpoints\": []}"));
		assertThrows(JsonParseException.class, () -> CheckpointStore.fromJson("[]"));
		assertThrows(RuntimeException.class, () -> CheckpointStore.fromJson("{non json"));
	}

	@Test
	void sourceRoundTripAndOldFiles() throws Exception {
		// WP-49: source facoltativo, scritto solo se c'è; version resta 1.
		UUID id = UUID.randomUUID();
		Checkpoint byMod = new Checkpoint(id, "Mod", 0xFF00FF00, DimKey.NETHER, 1, 2, 3, "mymod");
		Checkpoint byPlayer = cp("Giocatore", 0xFFFF0000, DimKey.OVERWORLD, 4, 5);
		String json = CheckpointStore.toJson(List.of(byMod, byPlayer));
		assertTrue(json.contains("\"source\": \"mymod\""), json);
		assertEquals(1, json.split("\"source\"", -1).length - 1, "solo la voce della mod");
		assertTrue(json.contains("\"version\": 1"), json);
		assertEquals(List.of(byMod, byPlayer), CheckpointStore.fromJson(json));

		// Un file della versione precedente (senza source) si legge senza .corrupt: tutto del giocatore.
		Path dir = dirOf(WORLD_A);
		Files.createDirectories(dir);
		Files.writeString(dir.resolve(CheckpointStore.FILE_NAME), """
				{"version": 1, "checkpoints": [
				  {"id": "%s", "name": "Vecchio", "color": "#FF0000", "dim": "minecraft:overworld", "x": 1, "z": 2,
				   "createdAt": 7}
				]}""".formatted(id), StandardCharsets.UTF_8);
		CheckpointStore s = openLoaded(WORLD_A);
		assertNull(s.all().getFirst().source());
		assertFalse(Files.exists(dir.resolve(CheckpointStore.FILE_NAME + ".corrupt")));

		// Con source: riletto uguale dopo una scrittura.
		s.add(byMod.with("Mod", 0xFF00FF00, 9, 9));
		s.flush().get(5, TimeUnit.SECONDS);
		assertEquals(s.all(), openLoaded(WORLD_A).all());
		assertEquals("mymod", openLoaded(WORLD_A).get(id).source());
	}

	@Test
	void invalidSourceBecomesThePlayer() {
		UUID a = UUID.randomUUID();
		UUID b = UUID.randomUUID();
		UUID c = UUID.randomUUID();
		String json = """
				{"version": 1, "checkpoints": [
				  {"id": "%s", "name": "a", "color": "#FF0000", "dim": "minecraft:overworld", "x": 1, "z": 2,
				   "source": 42},
				  {"id": "%s", "name": "b", "color": "#FF0000", "dim": "minecraft:overworld", "x": 1, "z": 2,
				   "source": "Non Valido"},
				  {"id": "%s", "name": "c", "color": "#FF0000", "dim": "minecraft:overworld", "x": 1, "z": 2,
				   "source": null}
				]}""".formatted(a, b, c);
		List<Checkpoint> parsed = CheckpointStore.fromJson(json);
		assertEquals(List.of(a, b, c), parsed.stream().map(Checkpoint::id).toList(), "le voci restano");
		assertTrue(parsed.stream().allMatch(cp -> cp.source() == null));
		assertThrows(IllegalArgumentException.class,
				() -> new Checkpoint(a, "x", 0, DimKey.OVERWORLD, 0, 0, 0, "Non Valido"));
	}

	@Test
	void corruptFileIsRenamedAndStoreStartsEmpty() throws Exception {
		Path dir = dirOf(WORLD_A);
		Files.createDirectories(dir);
		Path file = dir.resolve(CheckpointStore.FILE_NAME);
		Files.writeString(file, "{ rotto", StandardCharsets.UTF_8);

		CheckpointStore s = openLoaded(WORLD_A);
		assertTrue(s.all().isEmpty());
		assertTrue(Files.exists(dir.resolve(CheckpointStore.FILE_NAME + ".corrupt")));
		assertFalse(Files.exists(file));

		s.add(cp("nuovo", 0xFF00FF00, DimKey.OVERWORLD, 5, 5));
		s.flush().get(5, TimeUnit.SECONDS);
		assertEquals("{ rotto", Files.readString(dir.resolve(CheckpointStore.FILE_NAME + ".corrupt")));
		assertEquals(1, CheckpointStore.read(file).size());
	}

	@Test
	void savedCheckpointsSurviveReopeningAndStayInTheirWorld() throws Exception {
		CheckpointStore a = openLoaded(WORLD_A);
		AtomicInteger changes = new AtomicInteger();
		a.addListener(changes::incrementAndGet);
		Checkpoint base = cp("Base", 0xFFE53935, DimKey.OVERWORLD, 1000, -2000);
		Checkpoint portal = cp("Portale", 0xFF8E24AA, DimKey.NETHER, 125, -250);
		Checkpoint tmp = cp("Temporaneo", 0xFFFFFFFF, DimKey.OVERWORLD, 0, 0);
		a.add(base);
		a.add(portal);
		a.add(tmp);
		Checkpoint renamed = new Checkpoint(base.id(), "Base nuova", 0xFF43A047, base.dim(), base.blockX(),
				base.blockZ(), base.createdAt());
		a.update(renamed);
		a.remove(tmp.id());
		a.update(tmp); // eliminato: niente
		a.remove(UUID.randomUUID()); // inesistente: niente
		assertEquals(5, changes.get());
		assertEquals(List.of(renamed, portal), a.all());
		assertEquals(List.of(portal), a.in(DimKey.NETHER));
		assertEquals(portal, a.get(portal.id()));
		assertNull(a.get(tmp.id()));
		a.flush().get(5, TimeUnit.SECONDS);

		// "Riavvio": un nuovo store dello stesso WorldId legge il file.
		CheckpointStore reopened = openLoaded(WORLD_A);
		assertEquals(List.of(renamed, portal), reopened.all());
		assertEquals(dirOf(WORLD_A).resolve("checkpoints.json"), reopened.file());

		// Un altro WorldId ha il suo file: non vede i checkpoint di A, e i suoi non finiscono in A.
		CheckpointStore b = openLoaded(WORLD_B);
		assertTrue(b.all().isEmpty());
		b.add(cp("Solo B", 0xFF1E88E5, DimKey.OVERWORLD, 7, 7));
		b.flush().get(5, TimeUnit.SECONDS);
		assertEquals(List.of(renamed, portal), openLoaded(WORLD_A).all());
		assertEquals(1, openLoaded(WORLD_B).all().size());
	}

	@Test
	void changesDuringLoadingAreMergedWithTheFile() throws Exception {
		Checkpoint onDisk1 = cp("Disco 1", 0xFFFF0000, DimKey.OVERWORLD, 1, 1);
		Checkpoint onDisk2 = cp("Disco 2", 0xFFFF0000, DimKey.OVERWORLD, 2, 2);
		CheckpointStore first = openLoaded(WORLD_A);
		first.add(onDisk1);
		first.add(onDisk2);
		first.flush().get(5, TimeUnit.SECONDS);

		// Il "main thread" è una coda che si svuota a mano: il caricamento resta in sospeso.
		List<Runnable> mainQueue = new ArrayList<>();
		CheckpointStore s = CheckpointStore.open(WORLD_A, dirOf(WORLD_A), io, mainQueue::add);
		Checkpoint added = cp("Durante il caricamento", 0xFF00FF00, DimKey.NETHER, 3, 3);
		s.add(added);
		s.remove(onDisk1.id());
		assertEquals(List.of(added), s.all());
		io.drain().get(5, TimeUnit.SECONDS);
		assertFalse(s.loaded().isDone());
		mainQueue.forEach(Runnable::run);
		assertTrue(s.loaded().isDone());
		assertEquals(List.of(onDisk2, added), s.all());

		s.flush().get(5, TimeUnit.SECONDS);
		assertEquals(List.of(onDisk2, added), openLoaded(WORLD_A).all());
	}

	@Test
	void loadNotificationIsDeliveredBeforeLoadedCompletes() throws Exception {
		// Il "main thread" è una coda che si svuota a mano: l'ordine tra caricamento e listener è fissato dal test.
		List<Runnable> mainQueue = new ArrayList<>();
		CheckpointStore s = CheckpointStore.open(WORLD_A, dirOf(WORLD_A), io, mainQueue::add);
		AtomicInteger before = new AtomicInteger();
		s.addListener(before::incrementAndGet);
		AtomicInteger seenAtLoad = new AtomicInteger(-1);
		AtomicInteger after = new AtomicInteger();
		s.loaded().thenRun(() -> {
			seenAtLoad.set(before.get());
			s.addListener(after::incrementAndGet); // registrato a caricamento finito
		});
		io.drain().get(5, TimeUnit.SECONDS);
		assertEquals(1, mainQueue.size());
		mainQueue.forEach(Runnable::run);

		assertEquals(1, seenAtLoad.get(), "la notifica del caricamento precede il completamento di loaded()");
		assertEquals(1, before.get());
		assertEquals(0, after.get(), "chi si registra a caricamento finito non riceve la notifica del caricamento");
		s.add(cp("Dopo", 0xFF00FF00, DimKey.OVERWORLD, 1, 1));
		assertEquals(2, before.get());
		assertEquals(1, after.get());
	}

	@Test
	void namesAreTrimmedAndLimited() {
		assertEquals("Base", CheckpointStore.sanitizeName("  Base \t"));
		assertEquals(CheckpointStore.MAX_NAME_LENGTH, CheckpointStore.sanitizeName("x".repeat(100)).length());
	}
}
