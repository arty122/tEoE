package com.teoe.map.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.api.CheckpointApi;
import com.teoe.map.api.MapCheckpoint;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.Subscription;
import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.checkpoint.CheckpointStore;
import com.teoe.map.core.DimKey;
import com.teoe.map.storage.IoExecutor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** {@link CheckpointApiImpl} (WP-49): proprietà per mod, thread, sessione. */
class CheckpointApiTest {
	@TempDir
	Path root;
	private IoExecutor io;
	private FakeHost host;
	private ApiRuntime runtime;
	private CheckpointApi mine;
	private CheckpointApi other;

	@BeforeEach
	void setUp() throws Exception {
		io = new IoExecutor();
		host = new FakeHost(io, root).open();
		runtime = new ApiRuntime(host);
		mine = new TeoeMapApiImpl("mymod", runtime).checkpoints();
		other = new TeoeMapApiImpl("othermod", runtime).checkpoints();
	}

	@AfterEach
	void tearDown() {
		host.close();
		io.close();
	}

	private CheckpointStore store() {
		return Objects.requireNonNull(host.checkpoints);
	}

	/** Un checkpoint del giocatore, come dalla mappa. */
	private Checkpoint playerCheckpoint() {
		Checkpoint c = new Checkpoint(UUID.randomUUID(), "Base", 0xFFE53935, DimKey.NETHER, 10, 20, 5);
		store().add(c);
		return c;
	}

	@Test
	void addSavesTheModAsSource() throws Exception {
		MapCheckpoint c = mine.add(MapDimension.OVERWORLD, 100, -40, "  Portale  ", 0xFF00FF00);
		assertEquals("Portale", c.name());
		assertEquals("mymod", c.source());
		assertEquals(host.now, c.createdAt());
		assertTrue(mine.isMine(c));
		assertFalse(other.isMine(c));
		assertEquals("mymod", Objects.requireNonNull(store().get(c.id())).source());

		// Il file lo ricorda: riaperto, il checkpoint è ancora della mod.
		store().flush().get(5, TimeUnit.SECONDS);
		CheckpointStore reopened = CheckpointStore.open(FakeHost.WORLD, root.resolve(FakeHost.WORLD.folderName()), io,
				Runnable::run);
		reopened.loaded().get(5, TimeUnit.SECONDS);
		assertEquals("mymod", Objects.requireNonNull(reopened.get(c.id())).source());
	}

	@Test
	void everyModReadsEverythingButOwnsOnlyItsCheckpoints() {
		Checkpoint player = playerCheckpoint();
		MapCheckpoint a = mine.add(MapDimension.OVERWORLD, 1, 2, "A", 0xFF000000);
		MapCheckpoint b = other.add(MapDimension.NETHER, 3, 4, "B", 0xFF000000);

		assertEquals(3, mine.all().size());
		assertEquals(List.of(a), mine.own());
		assertEquals(List.of(b), other.own());
		assertEquals(2, mine.in(MapDimension.NETHER).size());
		assertTrue(mine.get(player.id()).orElseThrow().byPlayer());
		assertSame(mine.all(), mine.all(), "la lista convertita si riusa finché lo store non cambia");

		// update e remove di un checkpoint di un'altra mod o del giocatore: rifiutati, niente cambia.
		assertThrows(IllegalArgumentException.class, () -> mine.update(b.id(), "x", 0, 0, 0));
		assertThrows(IllegalArgumentException.class, () -> mine.update(player.id(), "x", 0, 0, 0));
		assertThrows(IllegalArgumentException.class, () -> mine.remove(b.id()));
		assertThrows(IllegalArgumentException.class, () -> mine.remove(player.id()));
		assertEquals(3, store().all().size());
		assertEquals("B", other.get(b.id()).orElseThrow().name());

		assertThrows(IllegalArgumentException.class, () -> mine.update(UUID.randomUUID(), "x", 0, 0, 0));
		assertFalse(mine.remove(UUID.randomUUID()));
	}

	@Test
	void updateKeepsIdDimensionCreationAndSource() {
		MapCheckpoint a = mine.add(MapDimension.NETHER, 1, 2, "A", 0xFF000000);
		host.now += 1000;
		MapCheckpoint u = mine.update(a.id(), "Nuovo", 0xFF112233, 30, 40);
		assertEquals(new MapCheckpoint(a.id(), "Nuovo", 0xFF112233, MapDimension.NETHER, 30, 40, a.createdAt(),
				"mymod"), u);
		assertEquals(u, mine.get(a.id()).orElseThrow());
		assertThrows(IllegalArgumentException.class, () -> mine.update(a.id(), "   ", 0, 0, 0));
		assertThrows(IllegalArgumentException.class, () -> mine.add(MapDimension.END, 0, 0, "", 0));
	}

	@Test
	void removeAllOwnLeavesThePlayerAndOtherMods() {
		Checkpoint player = playerCheckpoint();
		mine.add(MapDimension.OVERWORLD, 1, 2, "A", 0);
		mine.add(MapDimension.END, 3, 4, "B", 0);
		MapCheckpoint c = other.add(MapDimension.OVERWORLD, 5, 6, "C", 0);
		assertEquals(2, mine.removeAllOwn());
		assertEquals(List.of(player.id(), c.id()), store().all().stream().map(Checkpoint::id).toList());
		assertEquals(0, mine.removeAllOwn());
		MapCheckpoint d = mine.add(MapDimension.OVERWORLD, 1, 2, "D", 0);
		assertTrue(mine.remove(d.id()));
		assertFalse(mine.remove(d.id()));
	}

	@Test
	void theMapPlayerEditKeepsTheSource() {
		// CheckpointEditScreen usa Checkpoint.with: il source resta.
		MapCheckpoint a = mine.add(MapDimension.OVERWORLD, 1, 2, "A", 0);
		Checkpoint edited = Objects.requireNonNull(store().get(a.id())).with("Rinominato", 0xFF00FF00, 1, 2);
		store().update(edited);
		assertEquals("mymod", mine.get(a.id()).orElseThrow().source());
		assertTrue(mine.remove(a.id()));
	}

	@Test
	void changesAreNotifiedAndSubscriptionsClose() {
		AtomicInteger calls = new AtomicInteger();
		// In gioco GameHost aggancia lo store di ogni sessione; qui a mano.
		store().addListener(() -> runtime.checkpointChanges.dispatch(Runnable::run));
		Subscription sub = mine.onChange(calls::incrementAndGet);
		other.onChange(() -> {
			throw new IllegalStateException("listener rotto");
		});
		MapCheckpoint a = mine.add(MapDimension.OVERWORLD, 1, 2, "A", 0);
		playerCheckpoint();
		assertEquals(2, calls.get(), "anche le modifiche del giocatore; il listener rotto non ferma gli altri");
		sub.close();
		sub.close();
		mine.remove(a.id());
		assertEquals(2, calls.get());
	}

	@Test
	void modificationsOnlyFromTheMainThread() {
		MapCheckpoint a = mine.add(MapDimension.OVERWORLD, 1, 2, "A", 0);
		host.mainThread = false;
		assertThrows(IllegalStateException.class, () -> mine.add(MapDimension.OVERWORLD, 1, 2, "B", 0));
		assertThrows(IllegalStateException.class, () -> mine.update(a.id(), "B", 0, 0, 0));
		assertThrows(IllegalStateException.class, () -> mine.remove(a.id()));
		assertThrows(IllegalStateException.class, () -> mine.removeAllOwn());
		assertEquals(1, mine.all().size(), "le letture sì");
	}

	@Test
	void withoutSessionReadsAreEmptyAndModificationsThrow() {
		host.close();
		assertEquals(List.of(), mine.all());
		assertEquals(List.of(), mine.own());
		assertTrue(mine.get(UUID.randomUUID()).isEmpty());
		assertThrows(IllegalStateException.class, () -> mine.add(MapDimension.OVERWORLD, 1, 2, "A", 0));
		assertThrows(IllegalStateException.class, () -> mine.remove(UUID.randomUUID()));
		CompletionException e = assertThrows(CompletionException.class, () -> mine.loaded().join());
		assertTrue(e.getCause() instanceof IllegalStateException);
	}

	@Test
	void loadedIsACopy() throws Exception {
		assertNull(mine.loaded().get(5, TimeUnit.SECONDS));
		mine.loaded().completeExceptionally(new RuntimeException("da una mod"));
		assertTrue(store().loaded().isDone() && !store().loaded().isCompletedExceptionally());
	}
}
