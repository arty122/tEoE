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
 * La colonna della modalità disegno (WP-95): in basso a sinistra sopra le barre in ogni posizione della minimappa, i
 * quattro strumenti nell'ordine dell'enum a 2 px l'uno dall'altro, <i>Esci</i> staccato di 6 px, schermo basso, icone
 * 10 × 10 e tooltip nelle due lingue.
 */
class MapDrawToolbarTest {
	private static final int M = MapControlsLayout.MARGIN;
	private static final int B = MapControlsLayout.BUTTON;
	private static final int BARS = 24;

	@Test
	void columnIsBottomLeftAboveTheBarsWhateverTheMinimapPosition() {
		for (MinimapPosition p : MinimapPosition.values()) {
			MapDrawToolbar t = MapControlsLayout.compute(p, 90, 66, 854, 480, BARS).toolbar();
			assertEquals(new Rect(M, 480 - BARS - M - B, B, B), t.exit(), p.name());
			assertEquals(DrawingKind.values().length, t.tools().size());
			for (Rect r : t.tools()) {
				assertEquals(M, r.x(), p.name());
			}
		}
	}

	@Test
	void toolsTwoPixelsApartAndExitSixPixelsBelow() {
		MapDrawToolbar t = MapDrawToolbar.layout(480, BARS);
		List<Rect> tools = t.tools();
		for (int i = 1; i < tools.size(); i++) {
			assertEquals(tools.get(i - 1).bottom() + MapDrawToolbar.GAP, tools.get(i).y());
		}
		assertEquals(tools.getLast().bottom() + MapDrawToolbar.EXIT_GAP, t.exit().y());
		assertEquals(MapDrawToolbar.HEIGHT, t.exit().bottom() - tools.getFirst().y());
		assertEquals(4 * B + 3 * 2 + 6 + B, MapDrawToolbar.HEIGHT);
	}

	@Test
	void lowScreenStopsTheColumnAtTheTopMargin() {
		int exact = BARS + 2 * M + MapDrawToolbar.HEIGHT;
		assertEquals(M, MapDrawToolbar.layout(exact, BARS).tools().getFirst().y());
		assertEquals(M, MapDrawToolbar.layout(exact - 30, BARS).tools().getFirst().y());
		assertEquals(M + 1, MapDrawToolbar.layout(exact + 1, BARS).tools().getFirst().y());
	}

	@Test
	void toolAtAndTooltips() {
		MapDrawToolbar t = MapDrawToolbar.layout(480, BARS);
		DrawingKind[] kinds = DrawingKind.values();
		for (int i = 0; i < kinds.length; i++) {
			Rect r = t.tools().get(i);
			assertEquals(kinds[i], t.toolAt(r.x() + 1, r.y() + 1));
			assertEquals(kinds[i].translationKey(), t.tooltipKeyAt(r.x() + 1, r.y() + 1));
		}
		assertNull(t.toolAt(t.exit().x() + 1, t.exit().y() + 1));
		assertEquals(MapDrawToolbar.EXIT_KEY, t.tooltipKeyAt(t.exit().x() + 1, t.exit().y() + 1));
		assertTrue(t.contains(t.exit().x() + 1, t.exit().y() + 1));
		// il distacco prima di Esci non è un bottone
		assertFalse(t.contains(M + 1, t.exit().y() - 2));
		assertNull(t.tooltipKeyAt(300, 300));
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
