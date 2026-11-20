package com.teoe.map.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;

import java.util.List;

import org.junit.jupiter.api.Test;

class ColorPaletteTest {
	private static final DimKey OW = DimKey.OVERWORLD;

	private static byte mask(CellState... states) {
		int m = 0;
		for (CellState s : states) {
			m |= s.bit();
		}
		return (byte) m;
	}

	@Test
	void defaultsMatchSpec() {
		ColorPalette p = ColorPalette.defaults();
		assertEquals(0, p.colorOf(OW, CellState.EMPTY));
		assertEquals(0xB0FF3030, p.colorOf(OW, CellState.NEW));
		assertEquals(0xB030FF30, p.colorOf(OW, CellState.OLD));
		assertEquals(0xB0FFD020, p.colorOf(DimKey.NETHER, CellState.OLD_GEN));
		assertEquals(0xB040A0FF, p.colorOf(DimKey.NETHER, CellState.OLD_RECENT));
		assertEquals(List.of(CellState.NEW, CellState.OLD_GEN, CellState.OLD_RECENT, CellState.OLD), p.priority());
	}

	@Test
	void maskUsesPriority() {
		ColorPalette p = ColorPalette.defaults();
		assertEquals(0, p.colorOfMask(OW, (byte) 0));
		assertEquals(ColorPalette.DEFAULT_NEW, p.colorOfMask(OW, mask(CellState.OLD, CellState.NEW)));
		assertEquals(ColorPalette.DEFAULT_OLD_GEN, p.colorOfMask(OW, mask(CellState.OLD, CellState.OLD_GEN)));
		assertEquals(ColorPalette.DEFAULT_OLD, p.colorOfMask(OW, mask(CellState.OLD)));
		assertEquals(ColorPalette.DEFAULT_OLD_RECENT, p.colorOfMask(OW, mask(CellState.OLD, CellState.OLD_RECENT)));
		assertEquals(ColorPalette.DEFAULT_OLD_GEN, p.colorOfMask(OW, mask(CellState.OLD_GEN, CellState.OLD_RECENT)));
		assertEquals(ColorPalette.DEFAULT_OLD_RECENT, p.colorOfMask(OW, (byte) (CellState.OLD_RECENT.bit() | 0x80)), "bit riservati ignorati");

		ColorPalette custom = ColorPalette.builder().priority(List.of(CellState.OLD)).build();
		assertEquals(List.of(CellState.OLD, CellState.NEW, CellState.OLD_GEN, CellState.OLD_RECENT), custom.priority(),
				"completata in coda");
		assertEquals(ColorPalette.DEFAULT_OLD, custom.colorOfMask(OW, mask(CellState.OLD, CellState.NEW)));
	}

	/** Una priorità della V1 (3 stati) riceve OLD_RECENT subito dopo lo stato che lo precede nel default (WP-26). */
	@Test
	void completionPlacesMissingStatesAfterTheirDefaultPredecessor() {
		assertEquals(ColorPalette.DEFAULT_PRIORITY,
				ColorPalette.complete(List.of(CellState.NEW, CellState.OLD_GEN, CellState.OLD)));
		assertEquals(List.of(CellState.OLD, CellState.NEW, CellState.OLD_GEN, CellState.OLD_RECENT),
				ColorPalette.complete(List.of(CellState.OLD, CellState.NEW, CellState.OLD_GEN)));
		assertEquals(List.of(CellState.OLD_GEN, CellState.OLD_RECENT, CellState.OLD, CellState.NEW),
				ColorPalette.complete(List.of(CellState.OLD_GEN, CellState.OLD, CellState.NEW)));
		assertEquals(ColorPalette.DEFAULT_PRIORITY, ColorPalette.complete(List.of()));
	}

	@Test
	void perDimensionColorsOverrideBase() {
		ColorPalette p = ColorPalette.builder()
				.color(CellState.NEW, 0xFF111111)
				.color(DimKey.NETHER, CellState.NEW, 0xFF222222)
				.build();
		assertEquals(0xFF111111, p.colorOf(OW, CellState.NEW));
		assertEquals(0xFF222222, p.colorOf(DimKey.NETHER, CellState.NEW));
		assertEquals(ColorPalette.DEFAULT_OLD, p.colorOf(DimKey.NETHER, CellState.OLD));
		assertEquals(0xFF222222, p.colorOfMask(DimKey.NETHER, mask(CellState.NEW)));
	}

	@Test
	void invalidInputsRejected() {
		assertThrows(IllegalArgumentException.class, () -> ColorPalette.builder().color(CellState.EMPTY, 1));
		assertThrows(IllegalArgumentException.class,
				() -> ColorPalette.builder().priority(List.of(CellState.NEW, CellState.NEW)));
		assertThrows(IllegalArgumentException.class, () -> ColorPalette.builder().priority(List.of(CellState.EMPTY)));
	}

	@Test
	void abgrSwapsRedAndBlue() {
		assertEquals(0xB03030FF, ColorPalette.toAbgr(0xB0FF3030));
		assertEquals(0x80332211, ColorPalette.toAbgr(0x80112233));
		assertEquals(ColorPalette.toAbgr(ColorPalette.DEFAULT_NEW), ColorPalette.defaults().stateAbgr(OW)[CellState.NEW.id()]);
		assertEquals(0, ColorPalette.defaults().stateAbgr(OW)[15], "id riservati trasparenti");
	}
}
