package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.DimKey;
import com.teoe.map.draw.Drawing;
import com.teoe.map.draw.DrawingKind;
import com.teoe.map.view.DrawMode.Click;
import com.teoe.map.view.DrawMode.Shape;
import com.teoe.map.view.DrawMode.Target;

import org.junit.jupiter.api.Test;

import java.util.function.Supplier;

/**
 * La modalità disegno in Java puro (WP-95): strumento scelto e tolto, primo e secondo punto, A = B, annullamenti,
 * strumento che resta, celle oltre il limite e la dimensione della forma (vista singola, overlay col giocatore in OW,
 * nel Nether con le celle dei chunk OW di 2 blocchi, altrove).
 */
class DrawModeTest {
	private static final Supplier<Target> OW = () -> new Target(DimKey.OVERWORLD, Drawing.CHUNK_CELL);

	private static DrawMode withTool(DrawingKind kind) {
		DrawMode m = new DrawMode();
		m.enter();
		m.selectTool(kind);
		return m;
	}

	@Test
	void targetFollowsThePinRule() {
		assertEquals(new Target(DimKey.NETHER, 16), DrawMode.target(DimKey.NETHER, false, DimKey.OVERWORLD));
		assertEquals(new Target(DimKey.END, 16), DrawMode.target(DimKey.END, false, null));
		DimKey custom = new DimKey("mod:moon");
		assertEquals(new Target(custom, 16), DrawMode.target(custom, false, custom));
		// overlay: la dimensione del giocatore; dal Nether i chunk OW portati nel Nether (2 × 2 blocchi)
		assertEquals(new Target(DimKey.OVERWORLD, 16), DrawMode.target(DimKey.OVERWORLD, true, DimKey.OVERWORLD));
		assertEquals(new Target(DimKey.NETHER, 2), DrawMode.target(DimKey.OVERWORLD, true, DimKey.NETHER));
		assertNull(DrawMode.target(DimKey.OVERWORLD, true, DimKey.END));
		assertNull(DrawMode.target(DimKey.OVERWORLD, true, null));
	}

	@Test
	void cellIndexIsTheFloorOfTheViewChunk() {
		assertEquals(3, DrawMode.cellIndex(3.99));
		assertEquals(-1, DrawMode.cellIndex(-0.01));
		assertEquals(Long.MAX_VALUE, DrawMode.cellIndex(1e30));
	}

	@Test
	void toolIsChosenAndToggledOnlyWithTheModeOn() {
		DrawMode m = new DrawMode();
		m.selectTool(DrawingKind.RECT);
		assertNull(m.tool(), "modalità spenta");
		m.enter();
		assertTrue(m.active());
		assertNull(m.tool(), "si entra senza strumento");
		m.selectTool(DrawingKind.RECT);
		assertEquals(DrawingKind.RECT, m.tool());
		m.selectTool(DrawingKind.CIRCLE);
		assertEquals(DrawingKind.CIRCLE, m.tool());
		m.selectTool(DrawingKind.CIRCLE);
		assertNull(m.tool(), "un click sullo strumento scelto lo toglie");
		assertEquals(Click.IGNORED, m.click(1, 1, OW), "senza strumento nessun punto");
	}

	@Test
	void twoClicksMakeAShapeAndTheToolStays() {
		DrawMode m = withTool(DrawingKind.SEGMENT);
		assertEquals(Click.FIRST, m.click(-5, 7, OW));
		assertTrue(m.building());
		assertEquals(-5, m.firstX());
		assertEquals(7, m.firstZ());
		assertEquals(Click.DONE, m.click(10, 20, OW));
		assertEquals(new Shape(DrawingKind.SEGMENT, DimKey.OVERWORLD, 16, -5, 7, 10, 20), m.lastShape());
		assertFalse(m.building());
		assertEquals(DrawingKind.SEGMENT, m.tool(), "lo strumento resta scelto");
		assertEquals(Click.FIRST, m.click(0, 0, OW), "subito un'altra forma");
	}

	@Test
	void sameCellsAreIgnoredForLinesButNotForAreas() {
		for (DrawingKind k : new DrawingKind[] {DrawingKind.SEGMENT, DrawingKind.LINE}) {
			DrawMode m = withTool(k);
			m.click(4, 4, OW);
			assertEquals(Click.IGNORED, m.click(4, 4, OW), k.name());
			assertTrue(m.building(), "si resta in costruzione");
			assertEquals(Click.DONE, m.click(4, 5, OW));
		}
		for (DrawingKind k : new DrawingKind[] {DrawingKind.RECT, DrawingKind.CIRCLE}) {
			DrawMode m = withTool(k);
			m.click(4, 4, OW);
			assertEquals(Click.DONE, m.click(4, 4, OW), k.name() + ": una cella");
			assertEquals(new Shape(k, DimKey.OVERWORLD, 16, 4, 4, 4, 4), m.lastShape());
		}
	}

	@Test
	void targetIsTakenAtTheFirstClick() {
		DrawMode m = withTool(DrawingKind.RECT);
		Target[] t = {new Target(DimKey.NETHER, 2)};
		assertEquals(Click.FIRST, m.click(1, 2, () -> t[0]));
		t[0] = new Target(DimKey.OVERWORLD, 16); // il giocatore cambia dimensione tra i click
		m.click(3, 4, () -> t[0]);
		assertEquals(new Shape(DrawingKind.RECT, DimKey.NETHER, 2, 1, 2, 3, 4), m.lastShape());
	}

	@Test
	void noDimensionMeansNoShape() {
		DrawMode m = withTool(DrawingKind.CIRCLE);
		assertEquals(Click.NO_DIMENSION, m.click(1, 1, () -> null));
		assertFalse(m.building());
	}

	@Test
	void cellsBeyondTheLimitAreIgnored() {
		DrawMode m = withTool(DrawingKind.RECT);
		assertEquals(Click.IGNORED, m.click(Drawing.MAX_INDEX + 1L, 0, OW));
		assertEquals(Click.IGNORED, m.click(0, -Drawing.MAX_INDEX - 1L, OW));
		assertEquals(Click.FIRST, m.click(Drawing.MAX_INDEX, -Drawing.MAX_INDEX, OW));
		assertEquals(Click.IGNORED, m.click(Long.MAX_VALUE, 0, OW));
		assertTrue(m.building());
	}

	@Test
	void cancelToolChangeAndExit() {
		DrawMode m = withTool(DrawingKind.LINE);
		assertFalse(m.cancel(), "niente da annullare");
		m.click(0, 0, OW);
		assertTrue(m.cancel());
		assertFalse(m.building());
		assertEquals(DrawingKind.LINE, m.tool(), "l'annullamento lascia lo strumento");
		m.click(0, 0, OW);
		m.selectTool(DrawingKind.RECT);
		assertFalse(m.building(), "cambiare strumento annulla");
		m.click(0, 0, OW);
		assertTrue(m.exit());
		assertFalse(m.active());
		assertFalse(m.building());
		assertNull(m.tool());
		assertFalse(m.exit(), "già spenta");
		m.enter();
		assertNull(m.tool(), "rientrando nessuno strumento");
	}
}
