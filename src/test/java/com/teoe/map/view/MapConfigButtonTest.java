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

/** Il bottone delle opzioni (WP-76): l'ingranaggio 10 × 10, simmetrico, e la chiave del tooltip nelle due lingue. */
class MapConfigButtonTest {
	@Test
	void gearIsTenByTenAndFitsTheButton() {
		assertEquals(MapCameraLock.ICON_SIZE, MapConfigButton.GEAR.length);
		for (String row : MapConfigButton.GEAR) {
			assertEquals(MapCameraLock.ICON_SIZE, row.length(), row);
			assertTrue(row.matches("[#.]+"), row);
		}
		assertTrue(MapCameraLock.ICON_SIZE <= MapControlsLayout.BUTTON);
	}

	@Test
	void gearIsSymmetric() {
		String[] gear = MapConfigButton.GEAR;
		for (int i = 0; i < gear.length; i++) {
			assertEquals(new StringBuilder(gear[i]).reverse().toString(), gear[i], "riga " + i);
			assertEquals(gear[gear.length - 1 - i], gear[i], "riga " + i);
		}
		// il foro al centro
		assertEquals('.', gear[4].charAt(4));
		assertEquals('.', gear[5].charAt(5));
	}

	@Test
	void tooltipIsTranslated() throws IOException {
		for (String file : new String[] {"it_it", "en_us"}) {
			JsonObject lang = lang(file);
			assertTrue(lang.has(MapConfigButton.TOOLTIP_KEY), file);
			assertNotEquals("", lang.get(MapConfigButton.TOOLTIP_KEY).getAsString(), file);
		}
		assertEquals("Opzioni di tEoE Map", lang("it_it").get(MapConfigButton.TOOLTIP_KEY).getAsString());
		assertEquals("tEoE Map options", lang("en_us").get(MapConfigButton.TOOLTIP_KEY).getAsString());
	}

	private static JsonObject lang(String name) throws IOException {
		String path = "/assets/teoe_map/lang/" + name + ".json";
		try (InputStream in = MapConfigButtonTest.class.getResourceAsStream(path)) {
			assertNotNull(in, path);
			return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}
}
