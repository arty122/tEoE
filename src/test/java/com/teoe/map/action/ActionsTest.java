package com.teoe.map.action;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.checkpoint.CheckpointActions;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.nav.NavActions;
import com.teoe.map.nav.NavGoalActions;
import com.teoe.map.pin.Pin;
import com.teoe.map.pin.PinActions;
import com.teoe.map.select.ScreenshotAction;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

class ActionsTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");

	private static PointContext point(DimKey viewDim, Set<DimKey> dataDims, int cx, int cz) {
		return new PointContext(WORLD, viewDim, dataDims, MapActions.chunkCenter(cx), MapActions.chunkCenter(cz),
				CellState.OLD, null);
	}

	@Test
	void copyCoordsInSingleDimensionViews() {
		assertEquals("8 -24", CopyCoordsAction.format(point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 0, -2)));
		assertEquals("-152 40", CopyCoordsAction.format(point(DimKey.NETHER, Set.of(DimKey.NETHER), -10, 2)));
		assertEquals("1000008 8", CopyCoordsAction.format(point(DimKey.END, Set.of(DimKey.END), 62500, 0)));
	}

	@Test
	void copyCoordsInOverlayHasBothDimensions() {
		Set<DimKey> overlay = Set.of(DimKey.OVERWORLD, DimKey.NETHER);
		// Chunk OW (100, -3): blocco (1608, -40); Nether = floorDiv 8 → (201, -5).
		assertEquals("OW: 1608 -40 | Nether: 201 -5",
				CopyCoordsAction.format(point(DimKey.OVERWORLD, overlay, 100, -3)));
		assertEquals("OW: -8 -8 | Nether: -1 -1", CopyCoordsAction.format(point(DimKey.OVERWORLD, overlay, -1, -1)));
	}

	@Test
	void menuHasTheSameEntriesInTheSameOrder() {
		// WP-49: le azioni non sono più plugin dell'API; registrate come in gioco, il menu resta quello del WP-48.
		ActionRegistry registry = new ActionRegistry();
		DefaultActions.register(registry);
		NavActions.register(registry);
		// WP-79: le voci dei pin dopo quelle dei checkpoint (order 13; a pari order per id).
		assertEquals(List.of(CopyCoordsAction.ID, CheckpointActions.CREATE_ID, CheckpointActions.EDIT_ID,
				CheckpointActions.DELETE_ID, PinActions.ADD_ID, PinActions.REMOVE_ID, NavActions.FINISH_ID,
				NavActions.GOTO_ID, NavGoalActions.SKIP_ID, NavGoalActions.CANCEL_TASK_ID, NavGoalActions.CLEAR_ID,
				NavActions.SPIRAL_ID, NavActions.FOLLOW_ID),
				registry.pointActions().stream().map(MapAction::id).toList());
		assertEquals(List.of(ScreenshotAction.ID, NavActions.SCAN_AREA_ID, NavActions.SCAN_NETHER_TRAILS_ID),
				registry.areaActions().stream().map(MapAction::id).toList());

		// Senza sessione restano le azioni che non ne hanno bisogno (Aggiungi un pin c'è: senza sessione dà l'errore).
		PointContext ow = point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 3, 4);
		assertEquals(List.of(CopyCoordsAction.ID, CheckpointActions.CREATE_ID, PinActions.ADD_ID),
				registry.available(ow).stream().map(MapAction::id).toList());
		assertEquals(3, MapActions.entries(registry.available(ow), ow).size());
	}

	@Test
	void checkpointActionsNeedAMarkerToEditOrDelete() {
		ActionRegistry registry = new ActionRegistry();
		DefaultActions.register(registry);
		PointContext empty = point(DimKey.NETHER, Set.of(DimKey.NETHER), 1, 1);
		assertEquals(List.of(CopyCoordsAction.ID, CheckpointActions.CREATE_ID, PinActions.ADD_ID),
				registry.available(empty).stream().map(MapAction::id).toList());
		Checkpoint marker = new Checkpoint(java.util.UUID.randomUUID(), "Base", 0xFFFF0000, DimKey.NETHER, 24, 24, 0);
		PointContext onMarker = new PointContext(WORLD, DimKey.NETHER, Set.of(DimKey.NETHER), 24, 24, CellState.OLD,
				marker);
		// WP-16: Modifica ed Elimina solo per un checkpoint salvato nello store della sessione; qui non c'è sessione,
		// quindi il marker non è un checkpoint vero (il caso con lo store è in checkpoint.CheckpointActionsTest).
		assertEquals(List.of(CopyCoordsAction.ID, CheckpointActions.CREATE_ID, PinActions.ADD_ID),
				registry.available(onMarker).stream().map(MapAction::id).toList());
	}

	/** WP-79: sopra un pin <i>Rimuovi il pin</i> al posto di <i>Aggiungi un pin</i>; le altre voci restano. */
	@Test
	void pinActionsDependOnThePinUnderTheCursor() {
		ActionRegistry registry = new ActionRegistry();
		DefaultActions.register(registry);
		NavActions.register(registry);
		Pin pin = Pin.ofPlayer(DimKey.OVERWORLD, 50, 60, 0);
		PointContext onPin = new PointContext(WORLD, DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 56, 56,
				CellState.OLD, null, pin, 50, 60);
		List<String> ids = registry.available(onPin).stream().map(MapAction::id).toList();
		assertEquals(List.of(CopyCoordsAction.ID, CheckpointActions.CREATE_ID, PinActions.REMOVE_ID), ids.subList(0, 3));
		assertEquals(false, ids.contains(PinActions.ADD_ID));
		for (MapAction<PointContext> a : PinActions.all()) {
			assertEquals(13, a.order());
		}
		// Il contesto senza pin del costruttore corto: blocco esatto = centro del chunk.
		PointContext shortCtx = point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 3, 4);
		assertEquals(null, shortCtx.pin());
		assertEquals(shortCtx.blockX(), shortCtx.cursorX());
		assertEquals(shortCtx.blockZ(), shortCtx.cursorZ());
	}

	/** WP-79: il blocco esatto sotto il cursore, con la formula della barra ({@code floor(chunk * 16)}). */
	@Test
	void cursorBlockIsTheBlockUnderTheCursor() {
		assertEquals(0, MapActions.cursorBlock(0.0));
		assertEquals(15, MapActions.cursorBlock(0.999));
		assertEquals(-1, MapActions.cursorBlock(-0.001));
		assertEquals(-16, MapActions.cursorBlock(-1.0));
		assertEquals(1610, MapActions.cursorBlock(100.65));
	}

	@Test
	void duplicateRegistrationIsRejected() {
		ActionRegistry registry = new ActionRegistry();
		DefaultActions.register(registry);
		assertThrows(IllegalArgumentException.class, () -> DefaultActions.register(registry));
		assertEquals(1 + CheckpointActions.all().size() + PinActions.all().size(), registry.pointActions().size());
	}

	@Test
	void menuStaysOnScreen() {
		// Ci sta: a destra e sotto il cursore.
		assertArrayEquals(new int[] {10, 20}, ContextMenu.place(10, 20, 100, 50, 400, 300));
		// Sfora a destra e in basso: si ribalta a sinistra e in alto.
		assertArrayEquals(new int[] {290, 240}, ContextMenu.place(390, 290, 100, 50, 400, 300));
		// Sfora solo in basso: si ribalta solo in verticale.
		assertArrayEquals(new int[] {110, 5}, ContextMenu.place(110, 55, 100, 50, 400, 60));
		// Non ci sta né da una parte né dall'altra: si appoggia al bordo destro e inferiore.
		assertArrayEquals(new int[] {20, 10}, ContextMenu.place(50, 20, 100, 50, 120, 60));
		assertArrayEquals(new int[] {20, 10}, ContextMenu.place(70, 30, 100, 50, 120, 60));
		// Più grande dello schermo: allineato a 0.
		assertArrayEquals(new int[] {0, 0}, ContextMenu.place(5, 5, 500, 500, 400, 300));
	}
}
