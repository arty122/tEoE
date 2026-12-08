package com.teoe.map.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

/**
 * WP-45: i tooltip della schermata della config sono brevi. Ogni chiave {@code teoe_map.config.*.tooltip} e la nota
 * dei colori ({@code colors.note}, sempre visibile) sta in {@value #MAX_EN} caratteri in inglese e {@value #MAX_IT} in
 * italiano, intervallo {@code (%s–%s …)} compreso: ogni {@code %s} conta {@value #PLACEHOLDER_CHARS} caratteri (il
 * valore più lungo che la schermata ci mette è 1024). Le chiavi della config sono le stesse nei due file e quelle delle
 * voci tolte (WP-45, WP-54, WP-64, WP-66, WP-97) non ci sono più.
 */
class ConfigTooltipLengthTest {
	static final int MAX_EN = 100;
	static final int MAX_IT = 120;
	static final int PLACEHOLDER_CHARS = 4;
	private static final String PREFIX = "teoe_map.config.";
	/**
	 * Voci e categorie tolte nel WP-45, la modalità di volo del WP-54, il metodo del WP-64, il raggio del WP-66,
	 * <i>Mostra i disegni</i> del WP-97, la direzione del riempimento del WP-103 (prefissi).
	 */
	private static final List<String> REMOVED = List.of("priority", "map.hover_highlight", "performance", "screenshot",
			"classify", "elytra.free_look", "elytra.minimum_avoidance", "elytra.render_ignore_depth",
			"elytra.flight_mode.meteor_packet", "nav.trail_method", "nav.trail_skip_loaded_radius",
			"map.show_drawings", "nav.trail_fill_mode");

	@Test
	void tooltipsAreShort() throws IOException {
		List<String> tooLong = new ArrayList<>();
		check(lang("en_us"), "en_us", MAX_EN, tooLong);
		check(lang("it_it"), "it_it", MAX_IT, tooLong);
		assertTrue(tooLong.isEmpty(), "tooltip troppo lunghi:\n" + String.join("\n", tooLong));
	}

	@Test
	void sameConfigKeysInBothLanguages() throws IOException {
		Set<String> en = configKeys(lang("en_us"));
		Set<String> it = configKeys(lang("it_it"));
		assertFalse(en.isEmpty());
		assertEquals(en, it);
	}

	@Test
	void removedEntriesHaveNoKeys() throws IOException {
		for (String file : List.of("en_us", "it_it")) {
			for (String key : configKeys(lang(file))) {
				for (String removed : REMOVED) {
					String p = PREFIX + removed;
					assertFalse(key.equals(p) || key.startsWith(p + "."), file + ": chiave di una voce tolta: " + key);
				}
			}
		}
	}

	@Test
	void flightModeLabelsAreJustTheName() throws IOException {
		for (String file : List.of("en_us", "it_it")) {
			JsonObject j = lang(file);
			assertEquals("Legit", j.get(PREFIX + "elytra.flight_mode.legit").getAsString(), file);
			assertEquals("Vanilla", j.get(PREFIX + "elytra.flight_mode.vanilla").getAsString(), file);
			assertEquals("Packet", j.get(PREFIX + "elytra.flight_mode.packet").getAsString(), file);
		}
	}

	/** Lunghezza di un testo come compare nella schermata, con ogni {@code %s} lungo {@value #PLACEHOLDER_CHARS}. */
	static int displayLength(String text) {
		return text.replace("%s", "0".repeat(PLACEHOLDER_CHARS)).length();
	}

	private static void check(JsonObject json, String file, int max, List<String> out) {
		int checked = 0;
		for (String key : json.keySet()) {
			if (key.startsWith(PREFIX) && (key.endsWith(".tooltip") || key.equals(PREFIX + "colors.note"))) {
				checked++;
				int n = displayLength(json.get(key).getAsString());
				if (n > max) {
					out.add(file + " " + key + ": " + n + " > " + max);
				}
			}
		}
		assertTrue(checked > 20, file + ": trovati solo " + checked + " tooltip");
	}

	private static Set<String> configKeys(JsonObject json) {
		Set<String> out = new TreeSet<>();
		for (String key : json.keySet()) {
			if (key.startsWith(PREFIX)) {
				out.add(key);
			}
		}
		return out;
	}

	private static JsonObject lang(String name) throws IOException {
		String path = "assets/teoe_map/lang/" + name + ".json";
		String text;
		try (InputStream in = ConfigTooltipLengthTest.class.getResourceAsStream("/" + path)) {
			if (in != null) {
				text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
			} else {
				Path file = Path.of("src/main/resources").resolve(path);
				assertTrue(Files.exists(file), "file di lingua non trovato: " + path);
				text = Files.readString(file, StandardCharsets.UTF_8);
			}
		}
		JsonObject json = JsonParser.parseString(text).getAsJsonObject();
		assertNotNull(json);
		return json;
	}
}
