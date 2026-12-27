package com.teoe.map.console;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** Le chiavi di traduzione che la pagina della console riceve (WP-134); in {@code app.js} si usano per intero. */
public final class ConsoleStrings {
	private static final String PAGE = "teoe_map.console.page.";

	public static final List<String> KEYS = List.of(
			PAGE + "title", PAGE + "token", PAGE + "token.hint", PAGE + "enter", PAGE + "error.token",
			PAGE + "error.blocked", PAGE + "error.network", PAGE + "error.browser", PAGE + "exit", PAGE + "players",
			PAGE + "you", PAGE + "hidden", PAGE + "follow", PAGE + "following", PAGE + "lost", PAGE + "loading",
			"teoe_map.view.overworld", "teoe_map.view.the_nether", "teoe_map.view.the_end");

	private ConsoleStrings() {
	}

	/** Chiave → testo, coi segnaposto {@code %s} ancora dentro. */
	public static Map<String, String> texts(UnaryOperator<String> language) {
		Map<String, String> out = new LinkedHashMap<>();
		for (String key : KEYS) {
			out.put(key, language.apply(key));
		}
		return out;
	}
}
