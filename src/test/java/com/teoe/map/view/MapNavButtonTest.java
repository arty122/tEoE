package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Il bottone della navigazione (WP-72): icone, chiavi del tooltip nelle due lingue. */
class MapNavButtonTest {
	@Test
	void iconsAreTenByTenAndFitTheButton() {
		for (String[] icon : new String[][] {MapNavButton.PAUSE, MapNavButton.PLAY}) {
			assertEquals(MapCameraLock.ICON_SIZE, icon.length);
			for (String row : icon) {
				assertEquals(MapCameraLock.ICON_SIZE, row.length(), row);
				assertTrue(row.matches("[#.]+"), row);
			}
		}
		assertTrue(MapCameraLock.ICON_SIZE <= MapControlsLayout.BUTTON);
	}

	@Test
	void pauseIconIsSymmetric() {
		for (String row : MapNavButton.PAUSE) {
			assertEquals(new StringBuilder(row).reverse().toString(), row);
		}
	}

	@Test
	void tooltipSaysWhatAClickDoes() {
		assertEquals("teoe_map.map.nav_pause", MapNavButton.tooltipKey(true));
		assertEquals("teoe_map.map.nav_resume", MapNavButton.tooltipKey(false));
	}

	@Test
	void tooltipKeysAreTranslated() throws IOException {
		for (String file : new String[] {"it_it", "en_us"}) {
			JsonObject lang = lang(file);
			for (boolean running : new boolean[] {true, false}) {
				String key = MapNavButton.tooltipKey(running);
				assertTrue(lang.has(key), file + ": " + key);
				assertNotEquals("", lang.get(key).getAsString(), file + ": " + key);
			}
		}
	}

	private static JsonObject lang(String name) throws IOException {
		String path = "/assets/teoe_map/lang/" + name + ".json";
		try (InputStream in = MapNavButtonTest.class.getResourceAsStream(path)) {
			assertNotNull(in, path);
			return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}
}
