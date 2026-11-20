package com.teoe.map.nav;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.plan.TrailGapFiller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Il ciclo di vita delle celle presunte del layer (WP-27): un esito resta finché il suo task {@code TRAIL_SCAN} è nella
 * coda Overworld (goal raggiunti, annullamento, svuotamento, rimozione dell'ultimo goal lo tolgono) e si svuota a fine
 * sessione.
 */
class TrailFillOverlaysTest {
	private static final ChunkRect RECT = new ChunkRect(10, 20, 13, 22);

	private NavQueues queues;
	private NavQueue ow;
	private TrailFillOverlays fills;

	@BeforeEach
	void setUp() {
		queues = new NavQueues();
		ow = queues.get(DimKey.OVERWORLD);
		fills = new TrailFillOverlays();
		queues.addListener(() -> Navigation.retainTrailFills(fills, queues));
	}

	/** Un esito 4×3 con una OLD e una NEW presunta. */
	private static TrailGapFiller.Result result(boolean empty) {
		long[] old = new long[3];
		long[] nw = new long[3];
		if (!empty) {
			old[0] = 1L;
			nw[2] = 1L << 3;
		}
		return new TrailGapFiller.Result(4, 3, null, 12, old, nw, empty ? 0 : 1, empty ? 0 : 1, 0);
	}

	/** Accoda un task con due goal e ne registra l'esito come fa {@code TrailScanJob.done}. */
	private NavTask enqueue() {
		NavTask task = NavTask.create(NavTask.Kind.TRAIL_SCAN, DimKey.OVERWORLD, NavTask.Mode.LOOK, "trail",
				List.of(new BlockXZ(0, 0), new BlockXZ(100, 0)));
		ow.enqueue(task);
		TrailScanJob.register(fills, task, RECT, result(false));
		return task;
	}

	@Test
	void anOutcomeStaysWhileItsTaskIsQueued() {
		NavTask a = enqueue();
		NavTask b = enqueue();
		assertEquals(List.of(a.id(), b.id()), List.copyOf(fills.snapshot().keySet()));
		TrailFillOverlays.Fill f = fills.snapshot().get(a.id());
		assertEquals(RECT, f.netherRect());
		assertTrue(f.cells().isOld(0, 0));
		assertTrue(f.cells().isNew(3, 2));
		ow.advance(); // primo goal di a raggiunto: a resta in coda
		assertEquals(2, fills.snapshot().size());
	}

	@Test
	void allGoalsReachedRemovesIt() {
		NavTask a = enqueue();
		NavTask b = enqueue();
		ow.advance();
		ow.advance();
		assertEquals(List.of(b.id()), List.copyOf(fills.snapshot().keySet()), "tolto " + a.id());
	}

	@Test
	void cancellingTheTaskOrSkippingTheLastGoalRemovesIt() {
		NavTask a = enqueue();
		NavTask b = enqueue();
		ow.cancelTask(b.id());
		assertEquals(List.of(a.id()), List.copyOf(fills.snapshot().keySet()));
		ow.skipGoal();
		ow.skipGoal();
		assertTrue(fills.isEmpty());
	}

	@Test
	void clearingTheQueueOrRemovingTheLastGoalsRemovesIt() {
		NavTask a = enqueue();
		ow.removeGoal(a.id(), 0);
		assertEquals(1, fills.snapshot().size(), "resta un goal");
		ow.removeGoal(a.id(), 0);
		assertTrue(fills.isEmpty());
		enqueue();
		enqueue();
		ow.clear();
		assertTrue(fills.isEmpty());
	}

	@Test
	void otherQueuesDoNotMatterAndTheSessionEndClearsEverything() {
		NavTask a = enqueue();
		NavTask other = NavTask.create(NavTask.Kind.GOTO, DimKey.NETHER, NavTask.Mode.ELYTRA, "goto",
				List.of(new BlockXZ(1, 1)));
		queues.get(DimKey.NETHER).enqueue(other);
		queues.get(DimKey.NETHER).clear();
		assertEquals(List.of(a.id()), List.copyOf(fills.snapshot().keySet()));
		fills.clear();
		assertTrue(fills.isEmpty());
	}

	@Test
	void nothingIsRegisteredWithoutPresumedCells() {
		NavTask task = NavTask.create(NavTask.Kind.TRAIL_SCAN, DimKey.OVERWORLD, NavTask.Mode.LOOK, "trail",
				List.of(new BlockXZ(0, 0)));
		ow.enqueue(task);
		TrailScanJob.register(fills, task, RECT, null);
		TrailScanJob.register(fills, task, RECT, result(true));
		assertTrue(fills.isEmpty());
	}

	@Test
	void theSnapshotIsImmutableAndTheSizeMustMatch() {
		enqueue();
		Map<UUID, TrailFillOverlays.Fill> snap = fills.snapshot();
		assertThrows(UnsupportedOperationException.class, snap::clear);
		assertThrows(IllegalArgumentException.class,
				() -> new TrailFillOverlays.Fill(new ChunkRect(0, 0, 9, 9), result(false)));
		assertFalse(snap.isEmpty());
	}
}
