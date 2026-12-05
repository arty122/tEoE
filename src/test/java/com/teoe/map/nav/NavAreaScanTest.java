package com.teoe.map.nav;

import static com.teoe.map.nav.NavTestTasks.uncolored;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.action.ActionRegistry;
import com.teoe.map.action.AreaContext;
import com.teoe.map.action.MapAction;
import com.teoe.map.action.PointContext;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.NavActions.AreaScanAction;
import com.teoe.map.nav.NavActions.GotoAction;
import com.teoe.map.nav.NavActions.Queued;
import com.teoe.map.nav.plan.RowSweepPlanner;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

/**
 * <i>Carica l'area</i> (SPEC §15.4, WP-18): disponibilità per spazio della vista, coda della vista (overlay:
 * Overworld), partenza della serpentina dalla posizione convertita del giocatore, modalità e avvio esplicito; dal WP-93
 * anche nella vista Nether, con l'elytra e lo stesso piano.
 */
class NavAreaScanTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");
	private static final DimKey MOON = new DimKey("mymod:moon");
	private static final ChunkRect RECT = new ChunkRect(100, -20, 159, 9); // 60 × 30

	private static MapView view(String id, DimKey spaceDim) {
		return new MapView(id, Component.literal(id), spaceDim, List.of());
	}

	private static final MapView OW = view("ow", DimKey.OVERWORLD);
	/** Lo spazio dell'overlay è l'Overworld: per l'azione d'area conta solo quello. */
	private static final MapView OVERLAY = view("overlay", DimKey.OVERWORLD);
	private static final MapView NETHER = view("nether", DimKey.NETHER);
	private static final MapView END = view("end", DimKey.END);
	private static final MapView CUSTOM = view("moon", MOON);

	private static AreaContext area(MapView view) {
		return new AreaContext(WORLD, view, RECT);
	}

	@Test
	void availableInOverworldOverlayNetherAndEndViewsWhateverThePlayerDimension() {
		assertTrue(AreaScanAction.isAvailable(area(OW), true));
		assertTrue(AreaScanAction.isAvailable(area(OVERLAY), true));
		assertTrue(AreaScanAction.isAvailable(area(END), true));
		assertTrue(AreaScanAction.isAvailable(area(NETHER), true), "WP-93: anche nel Nether");
		assertFalse(AreaScanAction.isAvailable(area(CUSTOM), true), "dimensione custom: nessuna coda");
		assertFalse(AreaScanAction.isAvailable(area(OW), false), "senza sessione");
	}

	@Test
	void theQueueIsTheOneOfTheViewSpace() {
		assertEquals(DimKey.OVERWORLD, AreaScanAction.queueDim(OW));
		assertEquals(DimKey.OVERWORLD, AreaScanAction.queueDim(OVERLAY));
		assertEquals(DimKey.END, AreaScanAction.queueDim(END));
		assertEquals(DimKey.NETHER, AreaScanAction.queueDim(NETHER), "WP-93");
		assertNull(AreaScanAction.queueDim(CUSTOM));
	}

	@Test
	void theStartIsThePlayerPositionInTheDimensionOfTheQueue() {
		BlockXZ pos = new BlockXZ(1000, -500);
		BlockXZ center = new BlockXZ(RowSweepPlanner.center(129), RowSweepPlanner.center(-6));
		assertEquals(pos, AreaScanAction.start(RECT, DimKey.OVERWORLD, DimKey.OVERWORLD, pos), "stessa dimensione");
		assertEquals(pos, AreaScanAction.start(RECT, DimKey.END, DimKey.END, pos));
		assertEquals(new BlockXZ(8000, -4000), AreaScanAction.start(RECT, DimKey.OVERWORLD, DimKey.NETHER, pos),
				"dal Nether ×8");
		assertEquals(pos, AreaScanAction.start(RECT, DimKey.NETHER, DimKey.NETHER, pos), "WP-93");
		assertEquals(new BlockXZ(125, -63), AreaScanAction.start(RECT, DimKey.NETHER, DimKey.OVERWORLD, pos),
				"WP-93: dall'Overworld ÷8, per difetto");
		assertEquals(center, AreaScanAction.start(RECT, DimKey.NETHER, DimKey.END, pos), "coda Nether dall'End");
		assertEquals(center, AreaScanAction.start(RECT, DimKey.OVERWORLD, DimKey.END, pos), "dall'End: centro");
		assertEquals(center, AreaScanAction.start(RECT, DimKey.END, DimKey.OVERWORLD, pos), "coda End da fuori");
		assertEquals(center, AreaScanAction.start(RECT, DimKey.END, DimKey.NETHER, pos));
		assertEquals(center, AreaScanAction.start(RECT, DimKey.OVERWORLD, MOON, pos));
		assertEquals(center, AreaScanAction.start(RECT, DimKey.OVERWORLD, null, null), "senza giocatore");
	}

	@Test
	void anAreaLandsInTheQueueOfTheViewWithLookAndDoesNotStartIt() {
		for (DimKey dim : new DimKey[] {DimKey.OVERWORLD, DimKey.END}) {
			NavQueues queues = new NavQueues();
			BlockXZ start = new BlockXZ(5000, 5000);
			Queued q = AreaScanAction.enqueue(queues, dim, RECT, 12, start);
			assertSame(queues.get(dim), q.queue());
			assertEquals(1, q.position());
			NavTask t = q.task();
			assertEquals(NavTask.Kind.AREA_SCAN, t.kind());
			assertEquals(dim, t.dim());
			assertEquals(NavTask.Mode.LOOK, t.mode(), "\"guarda lì\"");
			assertEquals(RowSweepPlanner.plan(RECT, 12, start), t.waypoints());
			assertEquals(2 * RowSweepPlanner.rowCount(RECT, 12), t.waypoints().size());
			assertEquals(new BlockXZ(RowSweepPlanner.center(159), RowSweepPlanner.center(3)), t.currentGoal(),
					"angolo più vicino alla partenza");
			assertFalse(queues.isRunning(), "accodare una scansione non fa partire la navigazione");
			assertEquals(1, queues.taskCount(), "niente nelle altre code");
		}
	}

	/** WP-93: nella vista Nether la stessa scansione dell'Overworld, nella coda del Nether, con l'elytra. */
	@Test
	void aNetherAreaHasTheSamePlanWithTheElytra() {
		NavQueues queues = new NavQueues();
		BlockXZ start = new BlockXZ(5000, 5000);
		Queued q = AreaScanAction.enqueue(queues, DimKey.NETHER, RECT, 12, start);
		assertSame(queues.get(DimKey.NETHER), q.queue());
		NavTask t = q.task();
		assertEquals(NavTask.Kind.AREA_SCAN, t.kind());
		assertEquals(DimKey.NETHER, t.dim());
		assertEquals(NavTask.Mode.ELYTRA, t.mode());
		assertEquals(RowSweepPlanner.plan(RECT, 12, start), t.waypoints(), "due goal per riga, come in Overworld");
		assertEquals(AreaScanAction.enqueue(new NavQueues(), DimKey.OVERWORLD, RECT, 12, start).task().waypoints(),
				t.waypoints());
		assertFalse(queues.isRunning());
	}

	@Test
	void twoAreasAndAGotoKeepTheirOrderAndWait() {
		NavQueues queues = new NavQueues();
		Queued a = AreaScanAction.enqueue(queues, DimKey.OVERWORLD, RECT, 12, new BlockXZ(0, 0));
		Queued b = AreaScanAction.enqueue(queues, DimKey.OVERWORLD, new ChunkRect(0, 0, 9, 9), 12,
				new BlockXZ(0, 0));
		Queued g = GotoAction.enqueue(new PointContext(WORLD, DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 50, 50,
				CellState.NEW, null), queues, DimKey.OVERWORLD);
		assertEquals(List.of(1, 2, 3), List.of(a.position(), b.position(), g.position()));
		NavQueue ow = queues.get(DimKey.OVERWORLD);
		assertEquals(List.of(a.task(), b.task(), g.task()), uncolored(ow.tasks()));
		assertFalse(queues.isRunning());

		// Con la navigazione attiva la scansione va in fondo e non cambia il goal corrente.
		assertEquals(NavQueues.ResumeResult.STARTED, queues.resume(DimKey.OVERWORLD));
		BlockXZ current = ow.head().currentGoal();
		Queued c = AreaScanAction.enqueue(queues, DimKey.OVERWORLD, RECT, 12, new BlockXZ(0, 0));
		assertEquals(4, c.position());
		assertTrue(queues.isRunning());
		assertEquals(current, ow.head().currentGoal());
	}

	@Test
	void pluginRegistersTheAreaAction() {
		ActionRegistry registry = new ActionRegistry();
		NavActions.register(registry);
		List<MapAction<AreaContext>> area = registry.areaActions();
		assertEquals(2, area.size(), "dal WP-19 anche le trail del Nether, dopo");
		assertEquals(NavActions.SCAN_AREA_ID, area.getFirst().id());
		assertEquals(20, area.getFirst().order());
	}
}
