package com.teoe.map.classify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkXZ;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class RecentOldFilterTest {
	/** WP-45: il raggio attorno al giocatore è una costante, 8 blocchi (il default della vecchia opzione). */
	@Test
	void playerRadiusIsEightBlocks() {
		assertEquals(8, RecentOldFilter.PLAYER_RADIUS);
	}

	@Test
	void nearPlayerUsesDistanceFromBlockCenter() {
		// Centro del blocco (10, 64, 10) = (10.5, 64.5, 10.5).
		assertTrue(RecentOldFilter.nearPlayer(10, 64, 10, 10.5, 64.5, 10.5, 0));
		assertTrue(RecentOldFilter.nearPlayer(18, 64, 10, 10.5, 64.5, 10.5, 8), "8 blocchi esatti: dentro");
		assertFalse(RecentOldFilter.nearPlayer(19, 64, 10, 10.5, 64.5, 10.5, 8));
		assertFalse(RecentOldFilter.nearPlayer(10, 73, 10, 10.5, 64.5, 10.5, 8), "conta anche la Y");
		assertFalse(RecentOldFilter.nearPlayer(10, 64, 10, 11.6, 64.5, 10.5, 1));
		assertTrue(RecentOldFilter.nearPlayer(-17, 30, -1, -16.2, 30.0, -0.7, 2), "coordinate negative");
	}

	@Test
	void edgeTowardNewOnlyOnTheBorderFacingANewChunk() {
		Map<ChunkXZ, CellState> states = new HashMap<>();
		states.put(new ChunkXZ(-1, 0), CellState.NEW);  // a ovest di (0, 0)
		states.put(new ChunkXZ(1, 0), CellState.OLD);   // a est
		states.put(new ChunkXZ(0, 1), CellState.NEW);   // a sud
		RecentOldFilter.ChunkStates lookup = (cx, cz) -> states.getOrDefault(new ChunkXZ(cx, cz), CellState.EMPTY);

		assertTrue(RecentOldFilter.edgeTowardNew(0, 5, lookup), "bordo ovest, vicino NEW");
		assertFalse(RecentOldFilter.edgeTowardNew(15, 5, lookup), "bordo est, vicino OLD");
		assertFalse(RecentOldFilter.edgeTowardNew(5, 0, lookup), "bordo nord, vicino vuoto");
		assertTrue(RecentOldFilter.edgeTowardNew(5, 15, lookup), "bordo sud, vicino NEW");
		assertFalse(RecentOldFilter.edgeTowardNew(1, 14, lookup), "interno");
		assertTrue(RecentOldFilter.edgeTowardNew(15, 15, lookup), "angolo: conta il lato sud");
		// Chunk (-1, 0) con coordinate negative: il suo bordo est (x = -1) confina con (0, 0), che è vuoto.
		assertFalse(RecentOldFilter.edgeTowardNew(-1, 3, lookup));
		// Chunk (-2, 0): il bordo est (x = -17) confina con (-1, 0), che è NEW.
		assertTrue(RecentOldFilter.edgeTowardNew(-17, 3, lookup));
	}

	/** WP-29: conta qualunque fluido che scorre, senza sorgente accanto; restano i filtri del giocatore e del bordo. */
	@Test
	void signalsOnAnyFlowingFluidWithTheFilters() {
		RecentOldFilter.ChunkStates lookup = (cx, cz) -> cx == -1 && cz == 0 ? CellState.NEW : CellState.OLD;
		// Fluido che scorre all'interno del chunk (0, 0), giocatore lontano.
		assertTrue(RecentOldFilter.signals(false, false, 7, 40, 7, true, 500, 64, 500, 8, lookup));
		assertTrue(RecentOldFilter.signals(false, false, 7, 40, 7, false, 0, 0, 0, 8, lookup), "senza giocatore");
		assertFalse(RecentOldFilter.signals(true, false, 7, 40, 7, true, 500, 64, 500, 8, lookup), "nessun fluido");
		assertFalse(RecentOldFilter.signals(false, true, 7, 40, 7, true, 500, 64, 500, 8, lookup), "sorgente");
		assertFalse(RecentOldFilter.signals(false, false, 7, 40, 7, true, 10.5, 40.5, 7.5, 8, lookup),
				"vicino al giocatore");
		assertTrue(RecentOldFilter.signals(false, false, 7, 40, 7, true, 10.5, 40.5, 7.5, 0, lookup),
				"raggio 0: solo il blocco del giocatore");
		assertFalse(RecentOldFilter.signals(false, false, 0, 40, 7, true, 500, 64, 500, 8, lookup),
				"bordo verso NEW");
		assertTrue(RecentOldFilter.signals(false, false, 15, 40, 7, true, 500, 64, 500, 8, lookup),
				"bordo verso OLD");
		assertTrue(RecentOldFilter.signals(false, false, 1, 40, 7, true, 500, 64, 500, 8, lookup),
				"nessuna fascia: la colonna 1 conta");
	}
}
