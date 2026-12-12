package com.teoe.map.highway;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.teoe.map.TeoeMapClient;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.storage.AtomicFiles;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Il file delle highway (WP-94), {@code config/teoe_map_highways.json}: lo scrive a mano il giocatore per aggiungere le
 * highway secondarie; se manca si crea con le quattro di default ({@link #defaults()}: i due assi e le due diagonali).
 * Java puro (solo Gson e la cartella passata).
 * <p>
 * Formato: {@code {"version": 1, "highways": [...]}}, una highway per riga; voce
 * {@code {"name"?, "dims"?, "points": [[x, z], [x, z], ...], "color"?}}: {@code points} sono almeno due vertici di una
 * spezzata in blocchi dell'Overworld se la highway vale anche lì (nel Nether ÷8, WP-109), altrimenti della dimensione
 * in cui si disegna, {@code dims} gli id delle dimensioni (assente = tutte; senza namespace vale
 * {@code minecraft:}, es. {@code "the_nether"}), {@code color}
 * {@code "#AARRGGBB"} o {@code "#RRGGBB"} (assente = il colore della config, {@code highwayColor}), {@code name} solo
 * per chi legge.
 * <p>
 * Una voce non valida si scarta con un warning; un colore non valido vale come assente, con un warning. Un file
 * malformato o di un'altra versione <b>non si tocca</b> (niente {@code .corrupt}, diversamente dai file che scrive la
 * mod: è il giocatore a correggerlo) e non dà nessuna highway.
 */
public final class HighwayFile {
	public static final String FILE_NAME = TeoeMapClient.MOD_ID + "_highways.json";
	public static final int FORMAT_VERSION = 1;
	/** Metà della lunghezza delle highway di default, in blocchi: fino al bordo del mondo. */
	public static final int DEFAULT_REACH = 30_000_000;
	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

	private HighwayFile() {
	}

	/** Esito di {@link #load}. */
	public enum Status {
		/** Letto (anche vuoto o con voci scartate). */
		LOADED,
		/** Mancava: creato con i default. */
		CREATED,
		/** Malformato o di un'altra versione: nessuna highway, il file resta com'è. */
		MALFORMED,
		/** Errore di lettura: nessuna highway. */
		UNREADABLE
	}

	/**
	 * @param highways  le highway valide, nell'ordine del file
	 * @param status    l'esito
	 * @param discarded voci scartate perché non valide
	 */
	public record Loaded(List<Highway> highways, Status status, int discarded) {
		public Loaded {
			highways = List.copyOf(highways);
		}
	}

	/**
	 * Le highway di default: asse X, asse Z e le due diagonali, da bordo a bordo, in tutte le dimensioni, senza colore
	 * (quello della config).
	 */
	public static List<Highway> defaults() {
		int r = DEFAULT_REACH;
		return List.of(
				line("Asse X", -r, 0, r, 0),
				line("Asse Z", 0, -r, 0, r),
				line("Diagonale -X -Z / +X +Z", -r, -r, r, r),
				line("Diagonale +X -Z / -X +Z", r, -r, -r, r));
	}

	private static Highway line(String name, int x0, int z0, int x1, int z1) {
		return new Highway(name, List.of(), List.of(new BlockXZ(x0, z0), new BlockXZ(x1, z1)), null);
	}

	/**
	 * Legge {@code file}; se manca lo crea con {@link #defaults()} (una scrittura fallita lascia comunque i default).
	 * Non lancia mai. Dal thread di IO.
	 */
	public static Loaded load(Path file) {
		String json;
		try {
			json = Files.readString(file, StandardCharsets.UTF_8);
		} catch (NoSuchFileException e) {
			List<Highway> d = defaults();
			try {
				AtomicFiles.write(file, toJson(d).getBytes(StandardCharsets.UTF_8));
			} catch (IOException writeError) {
				TeoeMapClient.LOGGER.warn("Impossibile creare {}", file, writeError);
			}
			return new Loaded(d, Status.CREATED, 0);
		} catch (IOException e) {
			TeoeMapClient.LOGGER.warn("Impossibile leggere {}: nessuna highway", file, e);
			return new Loaded(List.of(), Status.UNREADABLE, 0);
		}
		try {
			return parse(json);
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.warn("{} malformato ({}): nessuna highway, il file non è stato toccato", file,
					e.getMessage());
			return new Loaded(List.of(), Status.MALFORMED, 0);
		}
	}

	/**
	 * Le highway di un JSON; le voci non valide si scartano con un warning.
	 *
	 * @throws JsonParseException se il JSON non è un oggetto con {@code version} = {@value #FORMAT_VERSION} e l'array
	 *                            {@code highways}
	 */
	public static Loaded parse(String json) {
		JsonElement root = JsonParser.parseString(json);
		if (!root.isJsonObject()) {
			throw new JsonParseException("non è un oggetto");
		}
		JsonObject o = root.getAsJsonObject();
		if (!o.has("version") || !isInt(o.get("version")) || o.get("version").getAsInt() != FORMAT_VERSION) {
			throw new JsonParseException("versione diversa da " + FORMAT_VERSION);
		}
		if (!o.has("highways") || !o.get("highways").isJsonArray()) {
			throw new JsonParseException("manca l'array \"highways\"");
		}
		List<Highway> out = new ArrayList<>();
		int discarded = 0;
		JsonArray arr = o.getAsJsonArray("highways");
		for (int i = 0; i < arr.size(); i++) {
			try {
				out.add(entry(arr.get(i)));
			} catch (IllegalArgumentException | IllegalStateException e) {
				discarded++;
				TeoeMapClient.LOGGER.warn("Highway n. {} scartata: {}", i + 1, e.getMessage());
			}
		}
		return new Loaded(out, Status.LOADED, discarded);
	}

	private static Highway entry(JsonElement e) {
		if (!e.isJsonObject()) {
			throw new IllegalArgumentException("non è un oggetto");
		}
		JsonObject o = e.getAsJsonObject();
		String name = null;
		if (o.has("name") && !o.get("name").isJsonNull()) {
			name = string(o.get("name"), "name");
		}
		List<DimKey> dims = new ArrayList<>();
		if (o.has("dims") && !o.get("dims").isJsonNull()) {
			if (!o.get("dims").isJsonArray()) {
				throw new IllegalArgumentException("\"dims\" non è un array");
			}
			for (JsonElement d : o.getAsJsonArray("dims")) {
				String id = string(d, "dims");
				dims.add(new DimKey(id.indexOf(':') < 0 ? "minecraft:" + id : id));
			}
		}
		if (!o.has("points") || !o.get("points").isJsonArray()) {
			throw new IllegalArgumentException("manca l'array \"points\"");
		}
		List<BlockXZ> points = new ArrayList<>();
		for (JsonElement p : o.getAsJsonArray("points")) {
			if (!p.isJsonArray() || p.getAsJsonArray().size() != 2 || !isInt(p.getAsJsonArray().get(0))
					|| !isInt(p.getAsJsonArray().get(1))) {
				throw new IllegalArgumentException("un punto non è [x, z] intero");
			}
			points.add(new BlockXZ(p.getAsJsonArray().get(0).getAsInt(), p.getAsJsonArray().get(1).getAsInt()));
		}
		if (points.size() < 2) {
			throw new IllegalArgumentException("meno di due punti");
		}
		Integer color = null;
		if (o.has("color") && !o.get("color").isJsonNull()) {
			color = o.get("color").isJsonPrimitive() ? TeoeMapConfig.parseColor(o.get("color").getAsString()) : null;
			if (color == null) {
				TeoeMapClient.LOGGER.warn("Highway {}: colore {} non valido, uso quello della config", name,
						o.get("color"));
			}
		}
		return new Highway(name, dims, points, color);
	}

	private static String string(JsonElement e, String field) {
		if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString() || e.getAsString().isBlank()) {
			throw new IllegalArgumentException("\"" + field + "\" non è un testo");
		}
		return e.getAsString();
	}

	/** Un numero intero dentro gli {@code int}. */
	private static boolean isInt(@Nullable JsonElement e) {
		if (e == null || !e.isJsonPrimitive() || !((JsonPrimitive) e).isNumber()) {
			return false;
		}
		double v = e.getAsDouble();
		return v == Math.rint(v) && v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE;
	}

	/** Il JSON del file, una highway per riga (leggibile e facile da copiare per aggiungerne una). */
	public static String toJson(List<Highway> list) {
		StringBuilder sb = new StringBuilder(64 + list.size() * 120);
		sb.append("{\n  \"version\": ").append(FORMAT_VERSION).append(",\n  \"highways\": [");
		for (int i = 0; i < list.size(); i++) {
			Highway h = list.get(i);
			JsonObject o = new JsonObject();
			if (h.name() != null) {
				o.addProperty("name", h.name());
			}
			if (!h.dims().isEmpty()) {
				JsonArray dims = new JsonArray();
				h.dims().forEach(d -> dims.add(d.id()));
				o.add("dims", dims);
			}
			JsonArray points = new JsonArray();
			for (BlockXZ p : h.points()) {
				JsonArray xz = new JsonArray();
				xz.add(p.x());
				xz.add(p.z());
				points.add(xz);
			}
			o.add("points", points);
			if (h.color() != null) {
				o.addProperty("color", TeoeMapConfig.formatColor(h.color()));
			}
			sb.append(i == 0 ? "\n    " : ",\n    ").append(GSON.toJson(o));
		}
		sb.append(list.isEmpty() ? "]\n}\n" : "\n  ]\n}\n");
		return sb.toString();
	}
}
