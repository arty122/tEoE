package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.teoe.map.draw.DrawingKind;
import com.teoe.map.minimap.MinimapPosition;
import com.teoe.map.view.MapControlsLayout.Rect;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * La colonna della modalità disegno (WP-95): i quattro strumenti nell'ordine dell'enum a 2 px l'uno dall'altro,
 * <i>Esci</i> staccato di 6 px, icone 10 × 10 e tooltip nelle due lingue. WP-96: la colonna sta nella posizione della
 * minimappa (lato e altezza, in basso sopra le barre, al centro centrata, schermo basso) dentro un solo riquadro di
 * 18 px di larghezza con 2 px di margine interno, e {@code contains} vale su tutto il riquadro.
 */
class MapDrawToolbarTest {
	private static final int M = MapControlsLayout.MARGIN;
	private static final int B = MapControlsLayout.BUTTON;
	private static final int P = MapControlsLayout.PAD;
	private static final int PW = MapDrawToolbar.PANEL_WIDTH;
	private static final int PH = MapDrawToolbar.PANEL_HEIGHT;
	private static final int BARS = 24;
	private static final int W = 854;
	private static final int H = 480;

	private static MapDrawToolbar layout(MinimapPosition p) {
		return MapDrawToolbar.layout(p, W, H, BARS);
	}

	@Test
	void columnFollowsTheMinimapPosition() {
		for (MinimapPosition p : MinimapPosition.values()) {
			MapDrawToolbar t = layout(p);
			int x = p.right() ? W - M - PW : M;
			int y = switch (p.vertical()) {
				case TOP -> M;
				case MIDDLE -> (H - PH) / 2;
				case BOTTOM -> H - BARS - M - PH;
			};
			assertEquals(new Rect(x, y, PW, PH), t.panel(), p.name());
			assertEquals(DrawingKind.values().length, t.tools().size());
			for (Rect r : t.tools()) {
				assertEquals(x + P, r.x(), p.name());
			}
			assertEquals(x + P, t.exit().x(), p.name());
			assertEquals(new Rect(x + P, y + P, B, B), t.tools().getFirst(), p.name());
			assertEquals(new Rect(x + P, y + PH - P - B, B, B), t.exit(), p.name());
			// il layout del blocco dei controlli usa la stessa colonna
			assertEquals(t, MapControlsLayout.compute(p, 90, 66, W, H, BARS).toolbar(), p.name());
		}
	}

	@Test
	void panelSideTouchesTheMargin() {
		for (MinimapPosition p : MinimapPosition.values()) {
			MapDrawToolbar t = layout(p);
			if (p.right()) {
				assertEquals(W - M, t.panel().right(), p.name());
			} else {
				assertEquals(M, t.panel().x(), p.name());
			}
		}
	}

	@Test
	void defaultTopRightPutsTheFirstToolWhereTheDrawButtonWas() {
		MapControlsLayout l = MapControlsLayout.compute(MinimapPosition.TOP_RIGHT, 90, 66, W, H, BARS);
		assertEquals(new Rect(W - M - PW, M, PW, PH), l.toolbar().panel());
		assertEquals(l.drawBtn(), l.toolbar().tools().getFirst());
	}

	@Test
	void bottomStaysAboveTheBarsAndMiddleIsCentered() {
		for (MinimapPosition p : new MinimapPosition[] {MinimapPosition.BOTTOM_LEFT, MinimapPosition.BOTTOM_RIGHT}) {
			assertEquals(H - BARS - M, layout(p).panel().bottom(), p.name());
			// un altro schermo: sempre 4 px sopra le barre riservate
			assertEquals(400 - BARS - M, MapDrawToolbar.layout(p, W, 400, BARS).panel().bottom(), p.name());
		}
		for (MinimapPosition p : new MinimapPosition[] {MinimapPosition.MIDDLE_LEFT, MinimapPosition.MIDDLE_RIGHT}) {
			Rect panel = layout(p).panel();
			assertEquals(H, panel.y() + panel.bottom() + (H - PH) % 2, p.name());
		}
		// le barre non contano in alto, né al centro finché la colonna ci sta
		assertEquals(M, MapDrawToolbar.layout(MinimapPosition.TOP_LEFT, W, H, 300).panel().y());
		assertEquals((H - PH) / 2, MapDrawToolbar.layout(MinimapPosition.MIDDLE_RIGHT, W, H, 100).panel().y());
	}

	@Test
	void middleColumnRisesWhenItDoesNotFitAboveTheBars() {
		// centrata: y = (h - 86) / 2; sopra le barre: y <= h - 24 - 4 - 86
		int fits = 2 * (BARS + M) + PH; // il più basso con la colonna centrata che finisce proprio sopra le barre
		MapDrawToolbar centered = MapDrawToolbar.layout(MinimapPosition.MIDDLE_LEFT, W, fits, BARS);
		assertEquals((fits - PH) / 2, centered.panel().y());
		assertEquals(fits - BARS - M, centered.panel().bottom());
		int low = fits - 20;
		MapDrawToolbar t = MapDrawToolbar.layout(MinimapPosition.MIDDLE_RIGHT, W, low, BARS);
		assertEquals(low - BARS - M, t.panel().bottom());
		assertTrue(t.panel().y() < (low - PH) / 2);
	}

	@Test
	void lowScreenStopsTheColumnAtTheTopMargin() {
		int exact = BARS + 2 * M + PH;
		for (MinimapPosition p : new MinimapPosition[] {MinimapPosition.BOTTOM_LEFT, MinimapPosition.BOTTOM_RIGHT,
				MinimapPosition.MIDDLE_LEFT}) {
			assertEquals(M, MapDrawToolbar.layout(p, W, exact, BARS).panel().y(), p.name());
			assertEquals(M + P, MapDrawToolbar.layout(p, W, exact, BARS).tools().getFirst().y(), p.name());
			assertEquals(M, MapDrawToolbar.layout(p, W, exact - 30, BARS).panel().y(), p.name());
		}
		assertEquals(M + 1, MapDrawToolbar.layout(MinimapPosition.BOTTOM_LEFT, W, exact + 1, BARS).panel().y());
		for (MinimapPosition p : MinimapPosition.values()) {
			assertEquals(M, MapDrawToolbar.layout(p, W, 60, BARS).panel().y(), p.name());
		}
	}

	@Test
	void toolsTwoPixelsApartAndExitSixPixelsBelowInEveryPosition() {
		for (MinimapPosition p : MinimapPosition.values()) {
			MapDrawToolbar t = layout(p);
			List<Rect> tools = t.tools();
			for (int i = 1; i < tools.size(); i++) {
				assertEquals(tools.get(i - 1).bottom() + MapDrawToolbar.GAP, tools.get(i).y(), p.name());
			}
			assertEquals(tools.getLast().bottom() + MapDrawToolbar.EXIT_GAP, t.exit().y(), p.name());
			assertEquals(MapDrawToolbar.HEIGHT, t.exit().bottom() - tools.getFirst().y(), p.name());
		}
		assertEquals(4 * B + 3 * 2 + 6 + B, MapDrawToolbar.HEIGHT);
	}

	@Test
	void onePanelAroundTheWholeColumn() {
		assertEquals(18, PW);
		assertEquals(MapDrawToolbar.HEIGHT + 4, PH);
		for (MinimapPosition p : MinimapPosition.values()) {
			MapDrawToolbar t = layout(p);
			assertEquals(t.panel().y() + P, t.tools().getFirst().y(), p.name());
			assertEquals(t.panel().bottom() - P, t.exit().bottom(), p.name());
			assertEquals(t.panel().x() + P, t.exit().x(), p.name());
			assertEquals(t.panel().right() - P, t.exit().right(), p.name());
		}
	}

	@Test
	void toolAtAndTooltips() {
		MapDrawToolbar t = layout(MinimapPosition.BOTTOM_LEFT);
		DrawingKind[] kinds = DrawingKind.values();
		for (int i = 0; i < kinds.length; i++) {
			Rect r = t.tools().get(i);
			assertEquals(kinds[i], t.toolAt(r.x() + 1, r.y() + 1));
			assertEquals(kinds[i].translationKey(), t.tooltipKeyAt(r.x() + 1, r.y() + 1));
		}
		assertNull(t.toolAt(t.exit().x() + 1, t.exit().y() + 1));
		assertEquals(MapDrawToolbar.EXIT_KEY, t.tooltipKeyAt(t.exit().x() + 1, t.exit().y() + 1));
		assertNull(t.tooltipKeyAt(300, 300));
	}

	@Test
	void containsCoversTheWholePanel() {
		for (MinimapPosition p : MinimapPosition.values()) {
			MapDrawToolbar t = layout(p);
			Rect panel = t.panel();
			Rect exit = t.exit();
			assertTrue(t.contains(exit.x() + 1, exit.y() + 1), p.name());
			// margine interno, distacco tra gli strumenti e distacco prima di Esci: niente bottone, ma nel riquadro
			double[][] margins = {{panel.x() + 0.5, panel.y() + 0.5}, {panel.right() - 0.5, panel.bottom() - 0.5},
					{panel.x() + 0.5, exit.y() + 1}, {exit.x() + 1, t.tools().getFirst().bottom() + 1},
					{exit.x() + 1, exit.y() - 2}};
			for (double[] m : margins) {
				assertTrue(t.contains(m[0], m[1]), p.name());
				assertNull(t.toolAt(m[0], m[1]), p.name());
				assertNull(t.tooltipKeyAt(m[0], m[1]), p.name());
			}
			assertFalse(t.contains(panel.x() - 0.5, panel.y() + 1), p.name());
			assertFalse(t.contains(panel.right(), panel.y() + 1), p.name());
			assertFalse(t.contains(panel.x() + 1, panel.y() - 0.5), p.name());
			assertFalse(t.contains(panel.x() + 1, panel.bottom()), p.name());
		}
	}

	@Test
	void iconsAreTenByTen() {
		List<String[]> icons = new ArrayList<>();
		icons.add(MapDrawToolbar.PENCIL);
		for (DrawingKind k : DrawingKind.values()) {
			icons.add(MapDrawToolbar.icon(k));
		}
		for (String[] icon : icons) {
			assertEquals(MapCameraLock.ICON_SIZE, icon.length);
			for (String row : icon) {
				assertEquals(MapCameraLock.ICON_SIZE, row.length(), row);
				assertTrue(row.matches("[#.]+"), row);
			}
		}
	}

	@Test
	void tooltipsAreTranslated() throws IOException {
		List<String> keys = new ArrayList<>(List.of(MapDrawToolbar.ENTER_KEY, MapDrawToolbar.EXIT_KEY,
				MapHud.DRAW_HELP_FIRST, MapHud.DRAW_HELP_SECOND));
		for (DrawingKind k : DrawingKind.values()) {
			keys.add(k.translationKey());
		}
		for (String file : new String[] {"it_it", "en_us"}) {
			JsonObject lang = lang(file);
			for (String key : keys) {
				assertTrue(lang.has(key), file + ": " + key);
				assertNotEquals("", lang.get(key).getAsString(), file + ": " + key);
			}
		}
		assertEquals("Disegna", lang("it_it").get(MapDrawToolbar.ENTER_KEY).getAsString());
		assertEquals("Rettangolo", lang("it_it").get(DrawingKind.RECT.translationKey()).getAsString());
		assertEquals("Circle", lang("en_us").get(DrawingKind.CIRCLE.translationKey()).getAsString());
	}

	@Test
	void helpFollowsTheConstruction() {
		assertNull(MapHud.drawHelpKey(false, true, false, false, false));
		assertNull(MapHud.drawHelpKey(true, false, false, false, false), "senza strumento");
		assertEquals(MapHud.DRAW_HELP_FIRST, MapHud.drawHelpKey(true, true, false, false, false));
		assertEquals(MapHud.DRAW_HELP_SECOND, MapHud.drawHelpKey(true, true, true, false, false));
		assertNull(MapHud.drawHelpKey(true, true, true, true, false), "col popup aperto");
		assertNull(MapHud.drawHelpKey(true, true, false, false, true), "sulla colonna: il tooltip del bottone");
	}

	private static JsonObject lang(String name) throws IOException {
		String path = "/assets/teoe_map/lang/" + name + ".json";
		try (InputStream in = MapDrawToolbarTest.class.getResourceAsStream(path)) {
			assertNotNull(in, path);
			return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}
}
