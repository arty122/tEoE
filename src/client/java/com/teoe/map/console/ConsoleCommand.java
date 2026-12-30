package com.teoe.map.console;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.link.GoalMessage;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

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
			case "scan_area", "scan_trails", "delete_area" -> area(action, o);
			default -> throw new IllegalArgumentException("azione sconosciuta");
		};
		return new ConsoleCommand(string(o, "player"), order);
	}

	// ------------------------------------------------------------------ aree (WP-151)

	/**
	 * Un comando su un rettangolo: {@code space} e due angoli opposti in chunk della vista, estremi compresi e in ogni
	 * ordine; per le scansioni anche {@code gap}, la distanza tra le righe. Quanto può essere grande l'area lo decide chi
	 * riceve ({@code nav.RemoteCommands}), con la sua mappa.
	 */
	private static GoalMessage.Order area(String action, JsonObject o) {
		boolean scan = !action.equals("delete_area");
		if (scan) {
			only(o, "space", "x1", "z1", "x2", "z2", "gap");
		} else {
			only(o, "space", "x1", "z1", "x2", "z2");
		}
		GoalMessage.Space view = space(o, "space");
		ChunkShape shape = ChunkShape.rect(ChunkRect.normalized(integer(o, "x1"), integer(o, "z1"), integer(o, "x2"),
				integer(o, "z2")));
		if (!scan) {
			return new GoalMessage.DeleteArea(view, shape);
		}
		int gap = integer(o, "gap");
		if (action.equals("scan_area")) {
			return new GoalMessage.Add(view, GoalMessage.Place.END, new GoalMessage.ScanArea(shape, gap));
		}
		if (view != GoalMessage.Space.OVERLAY) {
			throw new IllegalArgumentException("le trail del Nether si caricano solo dall'overlay");
		}
		return new GoalMessage.Add(view, GoalMessage.Place.END, new GoalMessage.ScanTrails(shape, gap));
	}

	/** PROVVISORIO WP-150, che ha lo stesso metodo: i campi sono {@code player}, {@code action} e {@code names}. */
	static void only(JsonObject o, String... names) {
		Set<String> expected = new HashSet<>(List.of(names));
		expected.add("player");
		expected.add("action");
		if (!o.keySet().equals(expected)) {
			throw new IllegalArgumentException("campi: " + o.keySet());
		}
	}

	// ------------------------------------------------------------------ campi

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
