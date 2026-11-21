package com.teoe.map.pin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Lo store dei pin (WP-79): formato, caricamento con unione, listener, scritture raggruppate, chiusura. */
class PinStoreTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("mondo dei pin");
	private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

	@TempDir
	Path dir;
	private IoExecutor io;
	private final AtomicLong clock = new AtomicLong(1_000 * SECOND);

	@BeforeEach
	void setUp() {
		io = new IoExecutor();
	}

	@AfterEach
	void tearDown() {
		io.close();
	}

	private static Pin pin(DimKey dim, int x, int z) {
		return Pin.ofPlayer(dim, x, z, 1_760_000_000_000L + x);
	}

	/** Lo store con il "main thread" sincrono e l'orologio finto, caricato. */
	private PinStore openLoaded() throws Exception {
		PinStore s = PinStore.open(WORLD, dir, io, Runnable::run, clock::get);
		s.loaded().get(5, TimeUnit.SECONDS);
		return s;
	}

	/** Lo store con un "main thread" che esegue solo quando lo dice il test ({@code tasks}). */
	private PinStore openDeferred(Queue<Runnable> tasks) throws Exception {
		Executor main = tasks::add;
		PinStore s = PinStore.open(WORLD, dir, io, main, clock::get);
		io.drain().get(5, TimeUnit.SECONDS); // la lettura è finita e ha accodato il suo task
		return s;
	}

	private static void runAll(Queue<Runnable> tasks) {
		for (Runnable r; (r = tasks.poll()) != null;) {
			r.run();
		}
	}

	private Path file() {
		return dir.resolve(PinStore.FILE_NAME);
	}

	private List<Pin> onDisk() throws Exception {
		io.drain().get(5, TimeUnit.SECONDS);
		return PinStore.read(file());
	}

	@Test
	void jsonRoundTripWithOptionalFields() {
		Pin player = pin(DimKey.OVERWORLD, 1_234_567, -7_654_321);
		Pin byMod = new Pin(UUID.randomUUID(), DimKey.NETHER, -168, 40, 7, "mymod", "mymod:pins/portal",
				"Portale \"nord\" — àèì ✓");
		Pin custom = new Pin(UUID.randomUUID(), new DimKey("mymod:moon"), Integer.MIN_VALUE, Integer.MAX_VALUE, 0,
				null, null, null);
		Pin local = new Pin(UUID.randomUUID(), DimKey.OVERWORLD, 0, 0, 0, null, null, null, 72);
		List<Pin> list = List.of(player, byMod, custom, local);
		String json = PinStore.toJson(list);
		assertTrue(json.contains("\"version\": 1"), json);
		assertEquals(1, json.split("\"source\"", -1).length - 1, "facoltativi scritti solo se non nulli: " + json);
		assertEquals(1, json.split("\"icon\"", -1).length - 1, json);
		assertEquals(1, json.split("\"label\"", -1).length - 1, json);
		assertEquals(1, json.split("\"worldSize\"", -1).length - 1, "WP-86: solo se c'è un limite: " + json);
		assertTrue(json.contains("\"worldSize\":72"), json);
		assertEquals(list.size() + 6, json.split("\n", -1).length, "un pin per riga: " + json);
		assertEquals(list, PinStore.fromJson(json));
		assertEquals(List.of(), PinStore.fromJson(PinStore.toJson(List.of())));
	}

	@Test
	void invalidEntriesAndFieldsAndBadFiles() {
		UUID id = UUID.randomUUID();
		UUID badSource = UUID.randomUUID();
		UUID badIcon = UUID.randomUUID();
		UUID longLabel = UUID.randomUUID();
		String json = """
				{"version": 1, "pins": [
				  {"id": "%s", "dim": "minecraft:overworld", "x": 1, "z": 2, "createdAt": 3},
				  {"id": "non-un-uuid", "dim": "minecraft:overworld", "x": 1, "z": 2},
				  {"id": "%s", "x": 1, "z": 2},
				  {"id": "%s", "dim": "minecraft:overworld", "z": 2},
				  {"id": "%s", "dim": "minecraft:overworld", "x": 9, "z": 9},
				  {"id": "%s", "dim": "minecraft:the_nether", "x": 5, "z": 6, "source": "Non Valido"},
				  {"id": "%s", "dim": "minecraft:the_nether", "x": 5, "z": 6, "icon": "senza due punti"},
				  {"id": "%s", "dim": "minecraft:the_end", "x": 0, "z": 0, "label": "%s"}
				]}""".formatted(id, UUID.randomUUID(), UUID.randomUUID(), id, badSource, badIcon, longLabel,
				"x".repeat(80));
		List<Pin> parsed = PinStore.fromJson(json);
		assertEquals(4, parsed.size(), parsed.toString());
		assertEquals(new Pin(id, DimKey.OVERWORLD, 1, 2, 3, null, null, null), parsed.get(0), "doppione: la prima");
		assertTrue(parsed.get(0).unlimitedSize(), "senza worldSize (i file di prima del WP-86): senza limite");
		assertEquals(badSource, parsed.get(1).id());
		assertNull(parsed.get(1).source(), "source non valido → giocatore");
		assertEquals(badIcon, parsed.get(2).id());
		assertNull(parsed.get(2).icon(), "icon non valida → bandierina");
		assertEquals("x".repeat(Pin.MAX_LABEL_LENGTH), parsed.get(3).label(), "label tagliata");

		// WP-86: worldSize non valido → senza limite, la voce resta.
		String sizes = """
				{"version": 1, "pins": [
				  {"id": "%s", "dim": "minecraft:overworld", "x": 1, "z": 2, "worldSize": 300},
				  {"id": "%s", "dim": "minecraft:overworld", "x": 1, "z": 2, "worldSize": 0},
				  {"id": "%s", "dim": "minecraft:overworld", "x": 1, "z": 2, "worldSize": 2.5},
				  {"id": "%s", "dim": "minecraft:overworld", "x": 1, "z": 2, "worldSize": "grande"},
				  {"id": "%s", "dim": "minecraft:overworld", "x": 1, "z": 2, "worldSize": 1e12},
				  {"id": "%s", "dim": "minecraft:overworld", "x": 1, "z": 2, "worldSize": null}
				]}""".formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
				UUID.randomUUID(), UUID.randomUUID());
		assertEquals(List.of(300, Pin.UNLIMITED_SIZE, Pin.UNLIMITED_SIZE, Pin.UNLIMITED_SIZE, Pin.UNLIMITED_SIZE,
				Pin.UNLIMITED_SIZE), PinStore.fromJson(sizes).stream().map(Pin::worldSize).toList());

		assertThrows(JsonParseException.class, () -> PinStore.fromJson("{\"version\": 2, \"pins\": []}"));
		assertThrows(JsonParseException.class, () -> PinStore.fromJson("{\"pins\": []}"));
		assertThrows(JsonParseException.class, () -> PinStore.fromJson("[]"));
		assertThrows(RuntimeException.class, () -> PinStore.fromJson("{non json"));
	}

	@Test
	void unreadableFileBecomesCorruptAndTheStoreStartsEmpty() throws Exception {
		Files.writeString(file(), "{\"version\": 7, \"pins\": []}", StandardCharsets.UTF_8);
		PinStore s = openLoaded();
		assertEquals(List.of(), s.all());
		assertTrue(Files.exists(dir.resolve(PinStore.FILE_NAME + ".corrupt")));
		assertFalse(Files.exists(file()), "non si sovrascrive: si rinomina");
		assertFalse(s.hasPendingWrite());
	}

	@Test
	void roundTripThroughTheFile() throws Exception {
		PinStore s = openLoaded();
		Pin a = pin(DimKey.OVERWORLD, 10, 20);
		Pin b = new Pin(UUID.randomUUID(), DimKey.NETHER, -5, 7, 9, "mymod", "mymod:portal", "Etichetta");
		s.add(a);
		s.add(b);
		s.flushNow();
		assertEquals(List.of(a, b), onDisk());
		PinStore again = openLoaded();
		assertEquals(List.of(a, b), again.all());
		assertEquals(b, again.get(b.id()));
	}

	@Test
	void changesDuringLoadingAreMergedAndListenersRunBeforeLoaded() throws Exception {
		Pin a = pin(DimKey.OVERWORLD, 1, 1);
		Pin b = pin(DimKey.OVERWORLD, 2, 2);
		Files.writeString(file(), PinStore.toJson(List.of(a, b)), StandardCharsets.UTF_8);

		Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
		PinStore s = openDeferred(tasks);
		AtomicInteger notified = new AtomicInteger();
		List<Integer> atLoaded = new ArrayList<>();
		s.addListener(notified::incrementAndGet);
		s.loaded().thenRun(() -> atLoaded.add(notified.get()));
		assertFalse(s.isLoaded());

		Pin c = pin(DimKey.NETHER, 3, 3);
		s.add(c);
		assertTrue(s.remove(c.id()));
		s.add(c);
		s.remove(a.id()); // ancora solo sul disco: resta tolto dopo il caricamento
		assertEquals(List.of(c), s.all());
		assertEquals(3, notified.get(), "una notifica per modifica con effetto (la rimozione di a non ne ha)");
		clock.addAndGet(10 * SECOND);
		s.tick();
		assertEquals(0, s.writesStarted(), "prima del caricamento non si scrive");

		runAll(tasks);
		assertTrue(s.isLoaded());
		assertEquals(List.of(b, c), s.all(), "prima il disco, poi le aggiunte; a resta tolto");
		assertEquals(List.of(4), atLoaded, "la notifica del caricamento arriva prima di loaded()");
		assertTrue(s.hasPendingWrite(), "le modifiche fatte durante il caricamento si scrivono");
		s.tick();
		assertEquals(0, s.writesStarted(), "dopo WRITE_DELAY dal caricamento");
		clock.addAndGet(SECOND);
		s.tick();
		assertEquals(1, s.writesStarted());
		assertEquals(List.of(b, c), onDisk());
	}

	@Test
	void writesAreGroupedAfterTheLastChange() throws Exception {
		PinStore s = openLoaded();
		List<Pin> added = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			Pin p = pin(DimKey.OVERWORLD, i * 100, 0);
			added.add(p);
			s.add(p);
			clock.addAndGet(SECOND / 2); // meno di WRITE_DELAY tra una modifica e l'altra
			s.tick();
		}
		assertEquals(0, s.writesStarted(), "ancora modifiche ravvicinate");
		assertTrue(s.hasPendingWrite());
		clock.addAndGet(SECOND / 2 - 1);
		s.tick();
		assertEquals(0, s.writesStarted());
		clock.addAndGet(1);
		s.tick();
		assertEquals(1, s.writesStarted(), "più modifiche → una scrittura");
		assertFalse(s.hasPendingWrite());
		s.tick();
		clock.addAndGet(10 * SECOND);
		s.tick();
		assertEquals(1, s.writesStarted(), "niente da scrivere");
		assertEquals(added, onDisk());

		// Una modifica senza effetto non programma nulla.
		s.add(added.getFirst());
		assertFalse(s.remove(UUID.randomUUID()));
		assertFalse(s.hasPendingWrite());
	}

	@Test
	void theEndOfTheSessionWritesThePendingChangeAtOnce() throws Exception {
		PinStore s = openLoaded();
		Pin a = pin(DimKey.END, 0, 0);
		s.add(a);
		s.flushNow(); // DISCONNECT, da qualsiasi thread
		assertEquals(1, s.writesStarted());
		assertEquals(List.of(a), onDisk());
		s.flushNow();
		assertEquals(1, s.writesStarted(), "niente in sospeso");

		// Lasciato prima della fine del caricamento: le modifiche si scrivono appena il file è letto.
		Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
		PinStore late = openDeferred(tasks);
		Pin b = pin(DimKey.OVERWORLD, 5, 5);
		late.add(b);
		late.release();
		assertEquals(0, late.writesStarted());
		runAll(tasks);
		assertEquals(1, late.writesStarted(), "senza aspettare un tick che non arriverà");
		assertEquals(List.of(a, b), onDisk());
	}

	@Test
	void bulkChangesNotifyOnceAndTheIndexFollowsTheList() throws Exception {
		PinStore s = openLoaded();
		AtomicInteger notified = new AtomicInteger();
		s.addListener(notified::incrementAndGet);
		PinIndex empty = s.index();
		assertEquals(0, empty.size());
		List<Pin> many = new ArrayList<>();
		for (int i = 0; i < 1000; i++) {
			many.add(new Pin(UUID.randomUUID(), DimKey.OVERWORLD, i, -i, i, i % 2 == 0 ? "mymod" : null, null, null));
		}
		s.addAll(many);
		assertEquals(1, notified.get());
		PinIndex index = s.index();
		assertSame(index, s.index(), "ricostruito solo dopo una modifica");
		assertEquals(1000, index.size());
		assertEquals(500, s.removeIf(p -> "mymod".equals(p.source())));
		assertEquals(2, notified.get());
		assertEquals(500, s.index().size());
		assertEquals(0, s.removeIf(p -> false));
		assertEquals(2, notified.get());
	}

	/** WP-80: dopo un {@code addAll} l'indice si ricostruisce una volta sola, e solo quando si legge. */
	@Test
	void theIndexIsRebuiltOnceAfterAddAllAndOnlyWhenRead() throws Exception {
		PinStore s = openLoaded();
		s.index();
		int builds = s.indexBuilds();
		List<Pin> many = new ArrayList<>();
		for (int i = 0; i < 20_000; i++) {
			many.add(new Pin(UUID.randomUUID(), DimKey.OVERWORLD, i * 16, 0, i, "mymod", null, null));
		}
		s.addAll(many);
		assertEquals(builds, s.indexBuilds(), "nessuna ricostruzione senza letture");
		assertEquals(20_000, s.index().size());
		s.index();
		s.index();
		assertEquals(builds + 1, s.indexBuilds());
		// Tante modifiche singole di fila (stesso frame): una ricostruzione alla lettura dopo.
		for (int i = 0; i < 100; i++) {
			s.add(pin(DimKey.NETHER, i, i));
		}
		assertEquals(builds + 1, s.indexBuilds());
		assertEquals(20_100, s.index().size());
		assertEquals(builds + 2, s.indexBuilds());
		// E una scrittura sola per tutte, un secondo dopo l'ultima.
		int writes = s.writesStarted();
		s.tick();
		clock.addAndGet(SECOND);
		s.tick();
		s.tick();
		assertEquals(writes + 1, s.writesStarted());
		assertEquals(20_100, onDisk().size());
	}

	/** WP-80: {@code get} e {@code count} restano al passo con ogni modifica, singola o in blocco. */
	@Test
	void lookupsAndCountsFollowEveryChange() throws Exception {
		PinStore s = openLoaded();
		Pin player = pin(DimKey.OVERWORLD, 1, 1);
		Pin a = new Pin(UUID.randomUUID(), DimKey.OVERWORLD, 2, 2, 0, "mymod", null, null);
		Pin b = new Pin(UUID.randomUUID(), DimKey.NETHER, 3, 3, 0, "othermod", null, null);
		s.add(player);
		s.addAll(List.of(a, b));
		assertEquals(1, s.count(null));
		assertEquals(1, s.count("mymod"));
		assertEquals(1, s.count("othermod"));
		assertEquals(0, s.count("nessuna"));
		assertSame(a, s.get(a.id()));

		// Stesso id, altra mod: si sostituisce al suo posto e i conteggi seguono.
		Pin moved = new Pin(a.id(), DimKey.OVERWORLD, 9, 9, 0, "othermod", "othermod:x.png", "X");
		s.add(moved);
		assertEquals(List.of(player, moved, b), s.all());
		assertEquals(0, s.count("mymod"));
		assertEquals(2, s.count("othermod"));
		assertSame(moved, s.get(a.id()));

		assertEquals(1, s.removeAll(List.of(b.id(), UUID.randomUUID())));
		assertNull(s.get(b.id()));
		assertEquals(1, s.count("othermod"));
		assertEquals(0, s.removeAll(List.of()));
		assertTrue(s.remove(player.id()));
		assertEquals(0, s.count(null));
		assertEquals(List.of(moved), s.all());
		assertEquals(1, s.removeIf(p -> true));
		assertEquals(0, s.count("othermod"));
		assertNull(s.get(a.id()));

		// Dopo il caricamento i pin letti dal disco contano anche loro.
		s.addAll(List.of(a, b, player));
		s.flushNow();
		io.drain().get(5, TimeUnit.SECONDS);
		PinStore reopened = openLoaded();
		assertEquals(1, reopened.count("mymod"));
		assertEquals(1, reopened.count(null));
		assertEquals(b, reopened.get(b.id()));
	}
}
