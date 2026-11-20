package com.teoe.map.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.action.MapAction;
import com.teoe.map.action.PointContext;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.NavGoalActions;
import com.teoe.map.nav.NavLayer;
import com.teoe.map.nav.NavQueue;
import com.teoe.map.nav.NavQueues;
import com.teoe.map.nav.NavTask;
import com.teoe.map.storage.IoExecutor;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * WP-16: <i>Modifica</i> ed <i>Elimina checkpoint</i> solo per i checkpoint salvati nello store, mai per il
 * {@code Checkpoint} sintetico di un goal della navigazione; per le azioni di navigazione il contrario. WP-60:
 * <i>Elimina</i> agisce subito.
 */
class CheckpointActionsTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");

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

	private static PointContext on(Checkpoint c) {
		return new PointContext(WORLD, c.dim(), Set.of(c.dim()), c.blockX(), c.blockZ(), CellState.OLD, c);
	}

	@Test
	void editAndDeleteOnlyForStoredCheckpointsAndNavActionsOnlyForGoals() throws Exception {
		CheckpointStore store = CheckpointStore.open(WORLD, root, io, Runnable::run);
		store.loaded().get(5, TimeUnit.SECONDS);
		Checkpoint real = new Checkpoint(UUID.randomUUID(), "Base", 0xFFE53935, DimKey.OVERWORLD, 100, -40, 1);
		store.add(real);

		NavQueues queues = new NavQueues();
		NavQueue queue = queues.get(DimKey.OVERWORLD);
		NavTask task = NavTask.create(NavTask.Kind.GOTO, DimKey.OVERWORLD, NavTask.Mode.LOOK, "Vai a 100 -40",
				List.of(new BlockXZ(100, -40)));
		queue.enqueue(task);
		Checkpoint synthetic = NavLayer.checkpointOf(new NavQueue.GoalRef(task, 0));

		List<MapAction<PointContext>> checkpointActions = List.of(new CheckpointActions.Edit(() -> store),
				new CheckpointActions.Delete(() -> store));
		for (MapAction<PointContext> a : checkpointActions) {
			assertTrue(a.isAvailable(on(real)), a.id());
			assertFalse(a.isAvailable(on(synthetic)), a.id());
			assertFalse(new CheckpointActions.Edit(() -> null).isAvailable(on(real)), "senza store");
		}
		List<MapAction<PointContext>> navActions = NavGoalActions.all(() -> queues);
		for (MapAction<PointContext> a : navActions) {
			assertTrue(a.isAvailable(on(synthetic)), a.id());
			assertFalse(a.isAvailable(on(real)), a.id());
		}

		// Un checkpoint eliminato dallo store non si modifica più.
		store.remove(real.id());
		assertFalse(checkpointActions.getFirst().isAvailable(on(real)));
	}

	private static String key(Component c) {
		return ((TranslatableContents) c.getContents()).getKey();
	}

	/**
	 * WP-60: <i>Elimina</i> toglie subito il checkpoint e lo conferma, senza schermate: qui non c'è client, quindi un
	 * {@code Client.setScreen} farebbe fallire il test con un'eccezione.
	 */
	@Test
	void deleteRemovesTheCheckpointAtOnceWithoutAScreen() throws Exception {
		CheckpointStore store = CheckpointStore.open(WORLD, root, io, Runnable::run);
		store.loaded().get(5, TimeUnit.SECONDS);
		Checkpoint real = new Checkpoint(UUID.randomUUID(), "Base", 0xFFE53935, DimKey.OVERWORLD, 100, -40, 1);
		Checkpoint other = new Checkpoint(UUID.randomUUID(), "Altro", 0xFF43A047, DimKey.OVERWORLD, 0, 0, 2);
		store.add(real);
		store.add(other);
		List<Component> infos = new ArrayList<>();
		List<Component> errors = new ArrayList<>();

		new CheckpointActions.Delete(() -> store, infos::add, errors::add).execute(on(real));

		assertNull(store.get(real.id()));
		assertNotNull(store.get(other.id()));
		assertTrue(errors.isEmpty());
		assertEquals(1, infos.size());
		TranslatableContents line = (TranslatableContents) infos.getFirst().getContents();
		assertEquals("teoe_map.message.with_detail", line.getKey());
		assertEquals("teoe_map.checkpoint.deleted", key((Component) line.getArgs()[0]));
		assertEquals("Base", ((Component) line.getArgs()[1]).getString());
	}

	/** WP-60: senza store (nessuna sessione) resta l'errore di sempre e nessuna conferma. */
	@Test
	void deleteWithoutStoreGivesTheNoSessionError() {
		Checkpoint real = new Checkpoint(UUID.randomUUID(), "Base", 0xFFE53935, DimKey.OVERWORLD, 100, -40, 1);
		List<Component> infos = new ArrayList<>();
		List<Component> errors = new ArrayList<>();

		new CheckpointActions.Delete(() -> null, infos::add, errors::add).execute(on(real));

		assertTrue(infos.isEmpty());
		assertEquals(1, errors.size());
		assertEquals("teoe_map.checkpoint.no_session", key(errors.getFirst()));
	}
}
