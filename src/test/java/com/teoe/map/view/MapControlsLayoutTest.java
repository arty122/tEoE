package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.DimKey;
import com.teoe.map.minimap.MinimapPosition;
import com.teoe.map.view.MapControlsLayout.Rect;

import org.junit.jupiter.api.Test;

/**
 * Il blocco dei controlli della mappa aperta (WP-68): bottoni sopra la legenda, posizioni, barre in basso, bottoni
 * fermi in alto e al centro, schermi bassi, lettere delle viste; WP-72: il bottone della navigazione a destra; WP-76:
 * il bottone delle opzioni; WP-95: il bottone <i>Disegna</i> in fondo alla riga, che a destra tocca il margine (riga di
 * 78 px invece di 62).
 */
class MapControlsLayoutTest {
	private static final int M = MapControlsLayout.MARGIN;
	private static final int B = MapControlsLayout.BUTTON;
	private static final int GAP = MapControlsLayout.GAP;
	/** Barra informativa e riga di stato delle code (2 × 12 px, come {@code MapHud}). */
	private static final int BARS = 24;
	private static final int W = 854;
	private static final int H = 480;
	private static final int LW = 90;
	private static final int LH = 66;
	/** Altezza del blocco: bottoni, distacco, legenda. */
	private static final int BLOCK = LH + GAP + B;

	private static MapControlsLayout layout(MinimapPosition p) {
		return MapControlsLayout.compute(p, LW, LH, W, H, BARS);
	}

	/** Controlla i bottoni in {@code (bx, y)} e la legenda sotto, in {@code lx}. */
	private static void assertBlock(MapControlsLayout l, int lx, int y, int bx) {
		assertEquals(new Rect(bx, y, B, B), l.lock());
		assertEquals(new Rect(bx + B + MapControlsLayout.BUTTON_GAP, y, B, B), l.viewBtn());
		assertEquals(new Rect(bx + 2 * (B + MapControlsLayout.BUTTON_GAP), y, B, B), l.navBtn());
		assertEquals(new Rect(bx + 3 * (B + MapControlsLayout.BUTTON_GAP), y, B, B), l.configBtn());
		assertEquals(new Rect(bx + 4 * (B + MapControlsLayout.BUTTON_GAP), y, B, B), l.drawBtn());
		assertEquals(new Rect(lx, y + B + GAP, LW, LH), l.legend());
	}

	@Test
	void sixPositions() {
		int right = W - M - LW;
		int buttonsRight = W - M - MapControlsLayout.BUTTONS_WIDTH;
		int middle = (H - B) / 2;
		int bottom = H - BARS - M - BLOCK;
		assertBlock(layout(MinimapPosition.TOP_LEFT), M, M, M);
		assertBlock(layout(MinimapPosition.MIDDLE_LEFT), M, middle, M);
		assertBlock(layout(MinimapPosition.BOTTOM_LEFT), M, bottom, M);
		assertBlock(layout(MinimapPosition.TOP_RIGHT), right, M, buttonsRight);
		assertBlock(layout(MinimapPosition.MIDDLE_RIGHT), right, middle, buttonsRight);
		assertBlock(layout(MinimapPosition.BOTTOM_RIGHT), right, bottom, buttonsRight);
	}

	@Test
	void defaultTopRightPutsTheButtonsInTheCornerAndTheLegendBelow() {
		MapControlsLayout l = layout(MinimapPosition.TOP_RIGHT);
		assertEquals(new Rect(W - M - B, M, B, B), l.drawBtn());
		assertEquals(new Rect(W - M - 2 * B - MapControlsLayout.BUTTON_GAP, M, B, B), l.configBtn());
		assertEquals(new Rect(W - M - 3 * B - 2 * MapControlsLayout.BUTTON_GAP, M, B, B), l.navBtn());
		assertEquals(new Rect(W - M - 4 * B - 3 * MapControlsLayout.BUTTON_GAP, M, B, B), l.viewBtn());
		// prima del WP-68 la legenda era in (screenW - MARGIN - w, MARGIN): ora scende di 14 + 2 px
		assertEquals(new Rect(W - 4 - LW, 4 + 16, LW, LH), l.legend());
	}

	@Test
	void viewButtonIsRightOfTheLockNavButtonRightOfTheViewAndTheRightButtonTouchesTheMargin() {
		for (MinimapPosition p : MinimapPosition.values()) {
			MapControlsLayout l = layout(p);
			assertEquals(l.lock().right() + MapControlsLayout.BUTTON_GAP, l.viewBtn().x(), p.name());
			assertEquals(l.viewBtn().right() + MapControlsLayout.BUTTON_GAP, l.navBtn().x(), p.name());
			assertEquals(l.navBtn().right() + MapControlsLayout.BUTTON_GAP, l.configBtn().x(), p.name());
			assertEquals(l.configBtn().right() + MapControlsLayout.BUTTON_GAP, l.drawBtn().x(), p.name());
			assertEquals(l.lock().y(), l.drawBtn().y(), p.name());
			assertEquals(l.lock().y(), l.viewBtn().y(), p.name());
			assertEquals(l.lock().y(), l.navBtn().y(), p.name());
			assertEquals(l.lock().y(), l.configBtn().y(), p.name());
			assertEquals(l.lock().bottom() + GAP, l.legend().y(), p.name());
			if (p.right()) {
				assertEquals(W - M, l.drawBtn().right(), p.name());
				assertEquals(W - M, l.legend().right(), p.name());
			} else {
				assertEquals(M, l.lock().x(), p.name());
				assertEquals(M, l.legend().x(), p.name());
			}
		}
	}

	@Test
	void bottomStaysAboveTheBars() {
		for (MinimapPosition p : new MinimapPosition[] {MinimapPosition.BOTTOM_LEFT, MinimapPosition.BOTTOM_RIGHT}) {
			MapControlsLayout l = layout(p);
			assertEquals(H - 2 * 12 - M, l.legend().bottom(), p.name());
		}
		// le barre non contano in alto, né al centro finché la legenda ci sta
		assertEquals(M, MapControlsLayout.compute(MinimapPosition.TOP_LEFT, LW, LH, W, H, 200).lock().y());
		assertEquals((H - B) / 2, MapControlsLayout.compute(MinimapPosition.MIDDLE_RIGHT, LW, LH, W, H, 100).lock().y());
	}

	@Test
	void topAndMiddleButtonsStayWithLegendsOfDifferentHeight() {
		for (MinimapPosition p : new MinimapPosition[] {MinimapPosition.TOP_LEFT, MinimapPosition.TOP_RIGHT,
				MinimapPosition.MIDDLE_LEFT, MinimapPosition.MIDDLE_RIGHT}) {
			MapControlsLayout shortLegend = MapControlsLayout.compute(p, LW, 46, W, H, BARS);
			MapControlsLayout longLegend = MapControlsLayout.compute(p, LW, 76, W, H, BARS);
			assertEquals(shortLegend.lock(), longLegend.lock(), p.name());
			assertEquals(shortLegend.viewBtn(), longLegend.viewBtn(), p.name());
			assertEquals(shortLegend.navBtn(), longLegend.navBtn(), p.name());
			assertEquals(shortLegend.configBtn(), longLegend.configBtn(), p.name());
			assertEquals(shortLegend.drawBtn(), longLegend.drawBtn(), p.name());
			assertEquals(shortLegend.legend().y(), longLegend.legend().y(), p.name());
		}
	}

	@Test
	void bottomButtonsRiseWithALongerLegend() {
		for (MinimapPosition p : new MinimapPosition[] {MinimapPosition.BOTTOM_LEFT, MinimapPosition.BOTTOM_RIGHT}) {
			MapControlsLayout shortLegend = MapControlsLayout.compute(p, LW, 46, W, H, BARS);
			MapControlsLayout longLegend = MapControlsLayout.compute(p, LW, 76, W, H, BARS);
			assertEquals(shortLegend.lock().y() - 30, longLegend.lock().y(), p.name());
			assertEquals(shortLegend.lock().x(), longLegend.lock().x(), p.name());
			assertEquals(shortLegend.legend().bottom(), longLegend.legend().bottom(), p.name());
		}
	}

	@Test
	void middleBlockRisesWhenAVeryLongLegendDoesNotFitAboveTheBars() {
		int veryLong = 300; // bottoni al centro (y = 233): la legenda finirebbe a 249 + 300 = 549 > 452
		MapControlsLayout l = MapControlsLayout.compute(MinimapPosition.MIDDLE_LEFT, LW, veryLong, W, H, BARS);
		assertEquals(H - BARS - M, l.legend().bottom());
		assertEquals(H - BARS - M - BLOCK + LH - veryLong, l.lock().y());
		// la più lunga che ci sta lascia i bottoni al centro
		int fits = H - BARS - M - (H - B) / 2 - B - GAP;
		assertEquals((H - B) / 2, MapControlsLayout.compute(MinimapPosition.MIDDLE_LEFT, LW, fits, W, H, BARS).lock().y());
		assertEquals((H - B) / 2 - 1,
				MapControlsLayout.compute(MinimapPosition.MIDDLE_LEFT, LW, fits + 1, W, H, BARS).lock().y());
	}

	@Test
	void blockTallerThanTheScreenStartsAtTheTopMargin() {
		int tall = 400;
		for (MinimapPosition p : MinimapPosition.values()) {
			MapControlsLayout l = MapControlsLayout.compute(p, LW, tall, W, 300, BARS);
			assertEquals(M, l.lock().y(), p.name());
			assertEquals(M + B + GAP, l.legend().y(), p.name());
		}
		// in basso: sopra le barre finché c'è posto, poi fermo sul margine
		int exact = 300 - BARS - 2 * M - GAP - B;
		assertEquals(M, MapControlsLayout.compute(MinimapPosition.BOTTOM_LEFT, LW, exact, W, 300, BARS).lock().y());
		assertEquals(M, MapControlsLayout.compute(MinimapPosition.BOTTOM_LEFT, LW, exact + 1, W, 300, BARS).lock().y());
		assertEquals(M + 1,
				MapControlsLayout.compute(MinimapPosition.BOTTOM_LEFT, LW, exact - 1, W, 300, BARS).lock().y());
	}

	@Test
	void buttonsDoNotMoveSidewaysWhenTheLegendWidthChanges() {
		for (MinimapPosition p : MinimapPosition.values()) {
			MapControlsLayout narrow = MapControlsLayout.compute(p, 60, LH, W, H, BARS);
			MapControlsLayout wide = MapControlsLayout.compute(p, 160, LH, W, H, BARS);
			assertEquals(narrow.lock(), wide.lock(), p.name());
			assertEquals(narrow.viewBtn(), wide.viewBtn(), p.name());
			assertEquals(narrow.navBtn(), wide.navBtn(), p.name());
			assertEquals(narrow.configBtn(), wide.configBtn(), p.name());
			assertEquals(narrow.drawBtn(), wide.drawBtn(), p.name());
		}
	}

	@Test
	void rowOfFiveButtonsIsSeventyEightPixelsWide() {
		// WP-95: il quinto bottone (Disegna) allarga la riga da 62 a 78 px
		assertEquals(5, MapControlsLayout.BUTTONS);
		assertEquals(78, MapControlsLayout.BUTTONS_WIDTH);
		for (MinimapPosition p : MinimapPosition.values()) {
			MapControlsLayout l = layout(p);
			assertEquals(MapControlsLayout.BUTTONS_WIDTH, l.drawBtn().right() - l.lock().x(), p.name());
		}
	}

	@Test
	void rectContainsOnlyItsPixels() {
		Rect r = new Rect(10, 20, B, B);
		assertTrue(r.contains(10, 20));
		assertTrue(r.contains(10 + B - 0.5, 20 + B - 0.5));
		assertFalse(r.contains(9.5, 20));
		assertFalse(r.contains(10, 19.5));
		assertFalse(r.contains(10 + B, 20));
		assertFalse(r.contains(10, 20 + B));
	}

	@Test
	void viewLetters() {
		ViewManager views = new ViewManager();
		assertEquals("O", letter(views.viewFor(DimKey.OVERWORLD)));
		assertEquals("N", letter(views.viewFor(DimKey.NETHER)));
		assertEquals("E", letter(views.viewFor(DimKey.END)));
		assertEquals("+", letter(views.overlay()));
		assertEquals("C", letter(views.viewFor(new DimKey("othermod:moon"))));
	}

	private static String letter(MapView v) {
		return MapControlsLayout.viewLetter(v.id(), v.spaceDim());
	}
}
