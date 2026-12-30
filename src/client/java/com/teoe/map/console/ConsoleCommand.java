package com.teoe.map.console;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.link.GoalMessage;

import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Un comando della pagina (WP-150, guida §7.2): il JSON di {@code POST /api/command} → {@link GoalMessage.Order}, lo stesso
 * che si mandano le istanze dal Goal Manager. Le azioni sono un elenco fisso. Java puro.
 * <p>
 * Oltre a {@code player} e {@code action}, ogni azione ha esattamente questi campi:
 * <ul>
 *   <li>{@code goto}, {@code finish}: {@code space, x, z, at}; {@code spiral} anche {@code turns, gap}; {@code follow}:
 *   {@code space, x, z}, perché va sempre in fondo;</li>
 *   <li>{@code remove_goal}: {@code task, index, x, z}; {@code cancel}: {@code task}; {@code move}: {@code task, prev,
 *   next}, gli ultimi due {@code null} se non c'è un'azione prima o dopo;</li>
 *   <li>{@code clear}: {@code dim}; {@code pause}, {@code resume}: nessuno;</li>
 *   <li>{@code scan_area}, {@code scan_trails}: {@code space, x1, z1, x2, z2, at, gap}; {@code delete_area}: {@code space,
 *   x1, z1, x2, z2} (WP-151).</li>
 * </ul>
 * {@code space} è una vista ({@link #space}), {@code at} un punto della coda ({@link #place}), {@code task}, {@code prev} e
 * {@code next} UUID di azioni.
 *
 * @param player {@link ConsoleState.Player#id}
 */
record ConsoleCommand(String player, GoalMessage.Order order) {
	/**
	 * @throws RuntimeException se il JSON non è un comando valido: azione sconosciuta, campo mancante, di troppo o
	 *                          del tipo sbagliato, valore fuori dai limiti di {@link GoalMessage}
	 */
	static ConsoleCommand parse(JsonObject o) {
		String action = string(o, "action");
		GoalMessage.Order order = switch (action) {
			case "goto" -> {
				only(o, "space", "x", "z", "at");
				yield add(o, place(o, "at"), new GoalMessage.GoTo(integer(o, "x"), integer(o, "z")));
			}
			case "finish" -> {
				only(o, "space", "x", "z", "at");
				yield add(o, place(o, "at"), new GoalMessage.Finish(integer(o, "x"), integer(o, "z")));
			}
			case "spiral" -> {
				only(o, "space", "x", "z", "at", "turns", "gap");
				yield add(o, place(o, "at"), new GoalMessage.Spiral(integer(o, "x"), integer(o, "z"), integer(o, "turns"),
						integer(o, "gap")));
			}
			case "follow" -> {
				only(o, "space", "x", "z");
				yield add(o, GoalMessage.Place.END, new GoalMessage.Follow(integer(o, "x"), integer(o, "z")));
			}
			case "remove_goal" -> {
				only(o, "task", "index", "x", "z");
				yield new GoalMessage.RemoveGoal(uuid(string(o, "task")), integer(o, "index"), integer(o, "x"),
						integer(o, "z"));
			}
			case "cancel" -> {
				only(o, "task");
				yield new GoalMessage.CancelTask(uuid(string(o, "task")));
			}
			case "move" -> {
				only(o, "task", "prev", "next");
				yield new GoalMessage.MoveTask(uuid(string(o, "task")), uuidOrNull(o, "prev"), uuidOrNull(o, "next"));
			}
			case "clear" -> {
				only(o, "dim");
				yield new GoalMessage.ClearQueue(new DimKey(string(o, "dim")));
			}
			case "pause" -> {
				only(o);
				yield new GoalMessage.Pause();
			}
			case "resume" -> {
				only(o);
				yield new GoalMessage.Resume();
			}
			case "scan_area", "scan_trails", "delete_area" -> area(action, o);
			default -> throw new IllegalArgumentException("azione sconosciuta");
		};
		return new ConsoleCommand(string(o, "player"), order);
	}

	// ------------------------------------------------------------------ aree (WP-151)

	/**
	 * Un comando su un rettangolo: {@code space} e due angoli opposti in chunk della vista, estremi compresi e in ogni
	 * ordine; per le scansioni anche {@code gap}, la distanza tra le righe, e il punto della coda
	 * {@code at}. Quanto può essere grande l'area lo decide chi riceve ({@code nav.RemoteCommands}), con la sua mappa.
	 */
	private static GoalMessage.Order area(String action, JsonObject o) {
		boolean scan = !action.equals("delete_area");
		if (scan) {
			only(o, "space", "x1", "z1", "x2", "z2", "at", "gap");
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
			return new GoalMessage.Add(view, place(o, "at"), new GoalMessage.ScanArea(shape, gap));
		}
		if (view != GoalMessage.Space.OVERLAY) {
			throw new IllegalArgumentException("le trail del Nether si caricano solo dall'overlay");
		}
		return new GoalMessage.Add(view, place(o, "at"), new GoalMessage.ScanTrails(shape, gap));
	}

	/** L'azione {@code action} nella vista del campo {@code space}. */
	private static GoalMessage.Order add(JsonObject o, GoalMessage.Place at, GoalMessage.Action action) {
		return new GoalMessage.Add(space(o, "space"), at, action);
	}

	/** I campi sono {@code player}, {@code action} e quelli in {@code names}: nessuno manca e nessuno è di troppo. */
	static void only(JsonObject o, String... names) {
		Set<String> expected = new HashSet<>(List.of(names));
		expected.add("player");
		expected.add("action");
		if (!o.keySet().equals(expected)) {
			throw new IllegalArgumentException("campi: " + o.keySet());
		}
	}

	/** Il punto della coda nel campo {@code key}: {@code "end"}, {@code "start"} o l'UUID dell'azione che precede. */
	static GoalMessage.Place place(JsonObject o, String key) {
		String at = string(o, key);
		return switch (at) {
			case "end" -> GoalMessage.Place.END;
			case "start" -> GoalMessage.Place.START;
			default -> GoalMessage.Place.after(uuid(at));
		};
	}

	/** {@link UUID#fromString} accetta anche forme abbreviate: qui solo quella che la pagina ha ricevuto. */
	static UUID uuid(String s) {
		UUID id = UUID.fromString(s);
		if (!id.toString().equals(s)) {
			throw new IllegalArgumentException("UUID: " + s);
		}
		return id;
	}

	private static @Nullable UUID uuidOrNull(JsonObject o, String key) {
		return o.get(key).isJsonNull() ? null : uuid(string(o, key));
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
