package com.teoe.map.lod;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.teoe.map.core.CellState;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;

import java.util.Random;

import org.junit.jupiter.api.Test;

class LodPyramidTest {
	@Test
	void nibblesRoundTripWithoutTouchingNeighbours() {
		byte[] states = new byte[LodPyramid.STATE_BYTES];
		LodPyramid.setStateId(states, 0, 3);
		LodPyramid.setStateId(states, 1, 2);
		LodPyramid.setStateId(states, LodPyramid.CELLS - 1, 1);
		assertEquals(3, LodPyramid.stateId(states, 0));
		assertEquals(2, LodPyramid.stateId(states, 1));
		assertEquals(1, LodPyramid.stateId(states, LodPyramid.CELLS - 1));
		assertEquals(0, LodPyramid.stateId(states, LodPyramid.CELLS - 2));
		LodPyramid.setStateId(states, 0, 0);
		assertEquals(0, LodPyramid.stateId(states, 0));
		assertEquals(2, LodPyramid.stateId(states, 1));
	}

	@Test
	void bitOfMatchesCellState() {
		for (CellState s : CellState.values()) {
			assertEquals(s.bit(), LodPyramid.bitOf(s.id()));
		}
	}

	@Test
	void quadrantAndChildCellsMatchCoordinateMath() {
		Random r = new Random(7);
		for (int n = 0; n < 20_000; n++) {
			int cx = r.nextInt(2_000_000) - 1_000_000;
			int cz = r.nextInt(2_000_000) - 1_000_000;
			int level = 1 + r.nextInt(Lod.MAX_LEVEL);
			TileKey parent = TileKey.ofChunk(level, cx, cz);
			int px = Lod.cellCoord(level, cx);
			int pz = Lod.cellCoord(level, cz);
			TileKey child = parent.children().get(LodPyramid.childQuadrant(px, pz));
			assertEquals(TileKey.ofChunk(level - 1, cx, cz), child);
			// La cella del chunk al livello inferiore è una delle 2×2 figlie.
			assertEquals((px << 1) & 255, Lod.cellCoord(level - 1, cx) & ~1);
			assertEquals((pz << 1) & 255, Lod.cellCoord(level - 1, cz) & ~1);
		}
	}

	@Test
	void aggregateCellFromStatesAndMasks() {
		byte[] states = new byte[LodPyramid.STATE_BYTES];
		// Figli della cella genitore (200, 3): celle (144..145, 6..7) del quadrante 1.
		LodPyramid.setStateId(states, 6 * 256 + 144, CellState.OLD.id());
		LodPyramid.setStateId(states, 7 * 256 + 145, CellState.OLD_GEN.id());
		LodPyramid.setStateId(states, 7 * 256 + 146, CellState.NEW.id()); // cella genitore accanto
		assertEquals(1, LodPyramid.childQuadrant(200, 3));
		assertEquals(CellState.OLD.bit() | CellState.OLD_GEN.bit(), LodPyramid.aggregateCell(states, 0, 200, 3));
		assertEquals(CellState.NEW.bit(), LodPyramid.aggregateCell(states, 0, 201, 3));
		assertEquals(0, LodPyramid.aggregateCell(null, 0, 200, 3));

		byte[] masks = new byte[LodPyramid.MASK_BYTES];
		masks[0] = 1;
		masks[257] = 4;
		assertEquals(5, LodPyramid.aggregateCell(masks, 1, 0, 0));
	}

	@Test
	void aggregateTileMatchesCellByCell() {
		Random r = new Random(3);
		byte[][] children = new byte[4][];
		for (int q = 0; q < 3; q++) { // il quarto resta null (vuoto)
			children[q] = new byte[LodPyramid.STATE_BYTES];
			for (int k = 0; k < 2000; k++) {
				LodPyramid.setStateId(children[q], r.nextInt(LodPyramid.CELLS), 1 + r.nextInt(3));
			}
		}
		byte[] out = LodPyramid.aggregateTile(children, 0, new byte[LodPyramid.MASK_BYTES]);
		for (int pz = 0; pz < 256; pz++) {
			for (int px = 0; px < 256; px++) {
				int expected = LodPyramid.aggregateCell(children[LodPyramid.childQuadrant(px, pz)], 0, px, pz);
				assertEquals(expected, out[pz * 256 + px] & 0xFF);
			}
		}
	}
}
