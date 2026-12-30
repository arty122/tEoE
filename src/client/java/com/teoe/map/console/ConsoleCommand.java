package com.teoe.map.console;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.teoe.map.core.DimKey;
import com.teoe.map.link.GoalMessage;

/**
 * Un comando della pagina (WP-150, guida §7.2): il JSON di {@code POST /api/command} → {@link GoalMessage.Order}, lo stesso
 * che si mandano le istanze dal Goal Manager. Le azioni sono un elenco fisso. Java puro.
 *
 * @param player {@link ConsoleState.Player#id}
 */
record ConsoleCommand(String player, GoalMessage.Order order) {
	/**
	 * @throws RuntimeException se il JSON non è un comando valido: azione sconosciuta, campo mancante o del tipo sbagliato,
	 *                          valore fuori dai limiti di {@link GoalMessage}
	 */
	static ConsoleCommand parse(JsonObject o) {
		String action = string(o, "action");
		GoalMessage.Order order = switch (action) {
			case "pause" -> new GoalMessage.Pause();
			case "resume" -> new GoalMessage.Resume();
			default -> throw new IllegalArgumentException("azione sconosciuta");
		};
		return new ConsoleCommand(string(o, "player"), order);
	}

	static String string(JsonObject o, String key) {
		JsonPrimitive p = o.getAsJsonPrimitive(key);
		if (!p.isString()) {
			throw new IllegalArgumentException(key);
		}
		return p.getAsString();
	}

	static int integer(JsonObject o, String key) {
		JsonPrimitive p = o.getAsJsonPrimitive(key);
		if (!p.isNumber()) {
			throw new IllegalArgumentException(key);
		}
		return p.getAsBigDecimal().intValueExact();
	}

	/** La vista del campo {@code key}: {@code overlay} o l'id di una dimensione mostrata. */
	static GoalMessage.Space space(JsonObject o, String key) {
		String id = string(o, key);
		GoalMessage.Space s = id.equals("overlay") ? GoalMessage.Space.OVERLAY : GoalMessage.Space.of(new DimKey(id));
		if (s == null) {
			throw new IllegalArgumentException("vista sconosciuta");
		}
		return s;
	}
}
