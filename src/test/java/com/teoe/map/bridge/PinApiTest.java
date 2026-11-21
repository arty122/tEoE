package com.teoe.map.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.MapPin;
import com.teoe.map.api.PinApi;
import com.teoe.map.api.PinRequest;
import com.teoe.map.api.Subscription;
import com.teoe.map.core.DimKey;
import com.teoe.map.pin.Pin;
import com.teoe.map.pin.PinActions;
import com.teoe.map.pin.PinStore;
import com.teoe.map.storage.IoExecutor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** {@link PinApiImpl} (WP-80): proprietà per mod, rimozione del giocatore, blocchi, limiti, area, thread, sessione. */
class PinApiTest {
	private static final String ICON = "mymod:textures/pin/portal.png";

	@TempDir
	Path root;
	private IoExecutor io;
	private FakeHost host;
	private ApiRuntime runtime;
	private PinApi mine;
	private PinApi other;
	private final AtomicInteger notified = new AtomicInteger();

	@BeforeEach
	void setUp() throws Exception {
		io = new IoExecutor();
		host = new FakeHost(io, root).open();
		runtime = new ApiRuntime(host);
		mine = new TeoeMapApiImpl("mymod", runtime).pins();
		other = new TeoeMapApiImpl("othermod", runtime).pins();
		// In gioco GameHost aggancia lo store di ogni sessione; qui a mano.
		store().addListener(() -> runtime.pinChanges.dispatch(Runnable::run));
		mine.onChange(notified::incrementAndGet);
	}

	@AfterEach
	void tearDown() {
		host.close();
		io.close();
	}

	private PinStore store() {
		return Objects.requireNonNull(host.pins);
	}

	/** Un pin del giocatore, come da Ctrl + rotellina. */
	private Pin playerPin() {
		Pin p = Pin.ofPlayer(DimKey.NETHER, 10, 20, 5);
		store().add(p);
		return p;
	}

	@Test
	void addSavesTheModIconAndLabelAndTheFileRemembersThem() throws Exception {
		MapPin p = mine.add(MapDimension.OVERWORLD, 100, -40, ICON, "  Portale  ");
		assertEquals(new MapPin(p.id(), MapDimension.OVERWORLD, 100, -40, ICON, "Portale", "mymod", host.now), p);
		assertTrue(mine.isMine(p));
		assertFalse(other.isMine(p));
		assertFalse(p.byPlayer());
		assertEquals(p, mine.get(p.id()).orElseThrow());
		assertEquals(1, notified.get());

		// Il file lo ricorda: riaperto, il pin è ancora della mod, con icona ed etichetta.
		store().flushNow();
		store().drain().get(5, TimeUnit.SECONDS);
		PinStore reopened = PinStore.open(FakeHost.WORLD, root.resolve(FakeHost.WORLD.folderName()), io, Runnable::run);
		reopened.loaded().get(5, TimeUnit.SECONDS);
		assertEquals(Conversions.toInternal(p), reopened.get(p.id()));
	}

	@Test
	void everyModReadsEverythingButOwnsOnlyItsPins() {
		Pin player = playerPin();
		MapPin a = mine.add(MapDimension.OVERWORLD, 1, 2, null, null);
		MapPin b = other.add(MapDimension.NETHER, 3, 4, "othermod:textures/stash.png", "Stash");

		assertEquals(3, mine.all().size());
		assertEquals(List.of(a), mine.own());
		assertEquals(List.of(b), other.own());
		assertEquals(2, mine.in(MapDimension.NETHER).size());
		assertTrue(mine.get(player.id()).orElseThrow().byPlayer());
		assertSame(mine.all(), mine.all(), "la lista convertita si riusa finché lo store non cambia");

		// Modifiche ai pin di un'altra mod o del giocatore: rifiutate, niente cambia.
		assertThrows(IllegalArgumentException.class, () -> mine.update(b.id(), 0, 0, null, null));
		assertThrows(IllegalArgumentException.class, () -> mine.update(player.id(), 0, 0, null, null));
		assertThrows(IllegalArgumentException.class, () -> mine.remove(b.id()));
		assertThrows(IllegalArgumentException.class, () -> mine.remove(player.id()));
		assertThrows(IllegalArgumentException.class, () -> mine.removeAll(List.of(a.id(), b.id())),
				"tutto o niente: neanche il proprio si toglie");
		assertEquals(3, store().all().size());
		assertEquals("Stash", other.get(b.id()).orElseThrow().label());

		assertThrows(IllegalArgumentException.class, () -> mine.update(UUID.randomUUID(), 0, 0, null, null));
		assertFalse(mine.remove(UUID.randomUUID()));
		assertEquals(1, mine.removeAll(List.of(a.id(), UUID.randomUUID())), "gli id che non ci sono si ignorano");
		assertEquals(List.of(player.id(), b.id()), store().all().stream().map(Pin::id).toList());
	}

	@Test
	void thePlayerRemovesModPinsAndTheModIsNotified() {
		MapPin a = mine.add(MapDimension.OVERWORLD, 1, 2, ICON, "A");
		notified.set(0);
		// Dalla mappa (rotellina o "Rimuovi il pin") il giocatore toglie anche i pin delle mod.
		Pin internal = Objects.requireNonNull(store().get(a.id()));
		assertEquals(PinActions.Result.REMOVED, PinActions.remove(internal, store()));
		assertEquals(1, notified.get());
		assertTrue(mine.own().isEmpty());
		assertTrue(mine.get(a.id()).isEmpty());
		assertFalse(mine.remove(a.id()));
	}

	@Test
	void addAllNotifiesOnceAndIsAllOrNothing() {
		List<PinRequest> requests = new ArrayList<>();
		for (int i = 0; i < 1000; i++) {
			requests.add(new PinRequest(MapDimension.OVERWORLD, i, -i, i % 2 == 0 ? ICON : null, "n" + i));
		}
		List<MapPin> added = mine.addAll(requests);
		assertEquals(1, notified.get());
		assertEquals(1000, added.size());
		assertEquals(added, mine.own(), "nell'ordine delle richieste");
		assertEquals("n999", added.get(999).label());

		// Una richiesta non valida in mezzo: nessun pin.
		List<PinRequest> bad = new ArrayList<>(requests.subList(0, 10));
		bad.add(new PinRequest(MapDimension.OVERWORLD, 0, 0, "Non:Valido", null));
		assertThrows(IllegalArgumentException.class, () -> mine.addAll(bad));
		List<PinRequest> outside = List.of(new PinRequest(MapDimension.OVERWORLD, 0, 0, null, null),
				new PinRequest(MapDimension.OVERWORLD, PinApi.MAX_COORDINATE + 1, 0, null, null));
		assertThrows(IllegalArgumentException.class, () -> mine.addAll(outside));
		assertEquals(1000, mine.own().size());
		assertEquals(1, notified.get());
		assertEquals(List.of(), mine.addAll(List.of()));
		assertEquals(1, notified.get(), "nessuna modifica, nessuna notifica");

		assertEquals(1000, mine.removeAllOwn());
		assertEquals(2, notified.get(), "una notifica anche per togliere tutto");
		assertEquals(0, mine.removeAllOwn());
		assertEquals(2, notified.get());
	}

	@Test
	void theLimitPerModIsAllOrNothing() {
		List<PinRequest> requests = new ArrayList<>();
		for (int i = 0; i < PinApi.MAX_PINS_PER_MOD - 1; i++) {
			requests.add(new PinRequest(MapDimension.NETHER, i, i, null, null));
		}
		mine.addAll(requests);
		List<PinRequest> two = List.of(new PinRequest(MapDimension.NETHER, 1, 1, null, null),
				new PinRequest(MapDimension.NETHER, 2, 2, null, null));
		assertThrows(IllegalStateException.class, () -> mine.addAll(two));
		assertEquals(PinApi.MAX_PINS_PER_MOD - 1, mine.own().size(), "oltre il limite: nessun pin");
		mine.add(MapDimension.NETHER, 0, 0, null, null);
		assertThrows(IllegalStateException.class, () -> mine.add(MapDimension.NETHER, 0, 0, null, null));
		assertEquals(PinApi.MAX_PINS_PER_MOD, mine.own().size());

		// Il limite è per mod, e i pin del giocatore non contano.
		playerPin();
		other.addAll(two);
		assertEquals(2, other.own().size());
		// Tolto un pin, ce n'è di nuovo uno libero.
		assertTrue(mine.remove(mine.own().getFirst().id()));
		mine.add(MapDimension.NETHER, 0, 0, null, null);
	}

	@Test
	void inAreaMatchesAScanOfAllPins() {
		Random rnd = new Random(80);
		List<PinRequest> requests = new ArrayList<>();
		for (int i = 0; i < 3000; i++) {
			MapDimension dim = rnd.nextBoolean() ? MapDimension.OVERWORLD : MapDimension.NETHER;
			requests.add(new PinRequest(dim, rnd.nextInt(20_000) - 10_000, rnd.nextInt(20_000) - 10_000, null, null));
		}
		mine.addAll(requests);
		playerPin();
		for (int q = 0; q < 50; q++) {
			int x = rnd.nextInt(1400) - 700;
			int z = rnd.nextInt(1400) - 700;
			ChunkArea area = new ChunkArea(x, z, x + rnd.nextInt(200), z + rnd.nextInt(200));
			for (MapDimension dim : List.of(MapDimension.OVERWORLD, MapDimension.NETHER)) {
				List<MapPin> expected = mine.all().stream().filter(p -> p.dim().equals(dim)
						&& area.contains(p.x() >> 4, p.z() >> 4)).toList();
				assertEquals(expected, mine.in(dim, area), area + " " + dim);
			}
		}
		assertEquals(List.of(), mine.in(MapDimension.END, new ChunkArea(-10_000, -10_000, 10_000, 10_000)));
	}

	@Test
	void updateKeepsIdDimensionCreationAndSource() {
		MapPin a = mine.add(MapDimension.NETHER, 1, 2, null, null);
		MapPin b = mine.add(MapDimension.NETHER, 3, 4, null, null);
		host.now += 1000;
		MapPin u = mine.update(a.id(), 30, 40, ICON, "Nuovo");
		assertEquals(new MapPin(a.id(), MapDimension.NETHER, 30, 40, ICON, "Nuovo", "mymod", a.createdAt()), u);
		assertEquals(u, mine.get(a.id()).orElseThrow());
		assertEquals(List.of(a.id(), b.id()), mine.all().stream().map(MapPin::id).toList(), "resta al suo posto");
		assertThrows(IllegalArgumentException.class, () -> mine.update(a.id(), 0, 0, "senza-namespace", null));
		assertThrows(IllegalArgumentException.class, () -> mine.update(a.id(), 0, -PinApi.MAX_COORDINATE - 1,
				null, null));
		assertEquals(u, mine.get(a.id()).orElseThrow());
		assertNull(mine.update(a.id(), 30, 40, null, "   ").label(), "etichetta vuota → nessuna");
	}

	/** WP-86: la grandezza nel mondo: senza limite di default, una per pin, tenuta da update senza grandezza. */
	@Test
	void eachPinHasAWorldSize() {
		MapPin unlimited = mine.add(MapDimension.OVERWORLD, 1, 2, ICON, null);
		assertEquals(PinApi.UNLIMITED_SIZE, unlimited.worldSize());
		assertTrue(unlimited.unlimitedSize());
		MapPin local = mine.add(MapDimension.OVERWORLD, 3, 4, ICON, null, 64);
		assertEquals(64, local.worldSize());
		assertEquals(64, mine.get(local.id()).orElseThrow().worldSize());
		assertEquals(64, mine.update(local.id(), 5, 6, null, "x").worldSize(), "update senza grandezza la tiene");
		assertEquals(PinApi.UNLIMITED_SIZE, mine.update(local.id(), 5, 6, null, "x", PinApi.UNLIMITED_SIZE)
				.worldSize());
		assertEquals(1, mine.update(local.id(), 5, 6, null, "x", 1).worldSize());
		for (int bad : new int[] {0, -1, Integer.MIN_VALUE}) {
			assertThrows(IllegalArgumentException.class, () -> mine.add(MapDimension.OVERWORLD, 0, 0, null, null, bad));
			assertThrows(IllegalArgumentException.class, () -> mine.update(local.id(), 0, 0, null, null, bad));
		}
		assertEquals(1, mine.get(local.id()).orElseThrow().worldSize(), "update rifiutato: nulla cambia");
		List<MapPin> added = mine.addAll(List.of(new PinRequest(MapDimension.NETHER, 0, 0, null, null),
				new PinRequest(MapDimension.NETHER, 1, 1, null, null, 500)));
		assertEquals(List.of(PinApi.UNLIMITED_SIZE, 500), added.stream().map(MapPin::worldSize).toList());
		int before = mine.own().size();
		assertThrows(IllegalArgumentException.class, () -> mine.addAll(List.of(
				new PinRequest(MapDimension.NETHER, 0, 0, null, null),
				new PinRequest(MapDimension.NETHER, 0, 0, null, null, 0))));
		assertEquals(before, mine.own().size(), "tutto o niente");
	}

	@Test
	void labelsAreTrimmedAndCut() {
		assertEquals(Pin.MAX_LABEL_LENGTH, PinApi.MAX_LABEL_LENGTH);
		String longLabel = "  " + "x".repeat(100) + "  ";
		assertEquals("x".repeat(PinApi.MAX_LABEL_LENGTH), mine.add(MapDimension.END, 0, 0, null, longLabel).label());
		assertNull(mine.add(MapDimension.END, 0, 0, null, "  ").label());
		assertNull(mine.add(MapDimension.END, 0, 0, null, null).label());
	}

	@Test
	void iconIdsAndCoordinatesAreValidated() {
		for (String ok : new String[] {ICON, "minecraft:textures/item/ender_eye.png", "a-b.c:d_e/f.g"}) {
			assertEquals(ok, mine.add(MapDimension.OVERWORLD, 0, 0, ok, null).icon());
		}
		for (String bad : new String[] {"", "portal.png", "MyMod:textures/a.png", "mymod:Textures/a.png",
				"mymod:a b.png", "mymod:", ":a.png", "a:b:c"}) {
			assertThrows(IllegalArgumentException.class, () -> mine.add(MapDimension.OVERWORLD, 0, 0, bad, null), bad);
		}
		int max = PinApi.MAX_COORDINATE;
		mine.add(MapDimension.OVERWORLD, max, -max, null, null);
		for (int[] xz : new int[][] {{max + 1, 0}, {0, -max - 1}, {Integer.MIN_VALUE, 0}, {0, Integer.MAX_VALUE}}) {
			assertThrows(IllegalArgumentException.class, () -> mine.add(MapDimension.OVERWORLD, xz[0], xz[1], null,
					null));
		}
		assertEquals(4, mine.own().size());
	}

	@Test
	void modificationsOnlyFromTheMainThread() {
		MapPin a = mine.add(MapDimension.OVERWORLD, 1, 2, null, null);
		host.mainThread = false;
		List<PinRequest> one = List.of(new PinRequest(MapDimension.OVERWORLD, 1, 2, null, null));
		assertThrows(IllegalStateException.class, () -> mine.add(MapDimension.OVERWORLD, 1, 2, null, null));
		assertThrows(IllegalStateException.class, () -> mine.addAll(one));
		assertThrows(IllegalStateException.class, () -> mine.update(a.id(), 0, 0, null, null));
		assertThrows(IllegalStateException.class, () -> mine.remove(a.id()));
		assertThrows(IllegalStateException.class, () -> mine.removeAll(List.of(a.id())));
		assertThrows(IllegalStateException.class, () -> mine.removeAllOwn());
		assertEquals(1, mine.all().size(), "le letture sì");
		assertEquals(List.of(a), mine.in(MapDimension.OVERWORLD, ChunkArea.around(0, 0, 1)));
		assertEquals(a, mine.get(a.id()).orElseThrow());
	}

	@Test
	void withoutSessionReadsAreEmptyAndModificationsThrow() {
		host.close();
		assertEquals(List.of(), mine.all());
		assertEquals(List.of(), mine.own());
		assertEquals(List.of(), mine.in(MapDimension.OVERWORLD));
		assertEquals(List.of(), mine.in(MapDimension.OVERWORLD, ChunkArea.around(0, 0, 10)));
		assertTrue(mine.get(UUID.randomUUID()).isEmpty());
		assertThrows(IllegalStateException.class, () -> mine.add(MapDimension.OVERWORLD, 1, 2, null, null));
		assertThrows(IllegalStateException.class, () -> mine.addAll(Collections.emptyList()));
		assertThrows(IllegalStateException.class, () -> mine.remove(UUID.randomUUID()));
		assertThrows(IllegalStateException.class, () -> mine.removeAllOwn());
		CompletionException e = assertThrows(CompletionException.class, () -> mine.loaded().join());
		assertTrue(e.getCause() instanceof IllegalStateException);
	}

	@Test
	void loadedIsACopyAndSubscriptionsClose() throws Exception {
		assertNull(mine.loaded().get(5, TimeUnit.SECONDS));
		mine.loaded().completeExceptionally(new RuntimeException("da una mod"));
		assertTrue(store().loaded().isDone() && !store().loaded().isCompletedExceptionally());

		AtomicInteger calls = new AtomicInteger();
		Subscription sub = other.onChange(calls::incrementAndGet);
		other.onChange(() -> {
			throw new IllegalStateException("listener rotto");
		});
		mine.add(MapDimension.OVERWORLD, 1, 2, null, null);
		playerPin();
		assertEquals(2, calls.get(), "anche le modifiche del giocatore e delle altre mod");
		sub.close();
		sub.close();
		mine.add(MapDimension.OVERWORLD, 1, 2, null, null);
		assertEquals(2, calls.get());
	}
}
