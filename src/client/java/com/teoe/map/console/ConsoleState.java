package com.teoe.map.console;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.teoe.map.core.DimKey;
import com.teoe.map.render.ColorPalette;

import java.util.List;

/**
 * Lo stato del gioco per la console (WP-134): un'istantanea immutabile che il main thread pubblica e i thread del server
 * leggono. Tiene anche il filtro delle aree nascoste e i colori, così una risposta usa sempre dati dello stesso istante.
 *
 * @param server  il server in cui è l'istanza
 * @param ready   le aree nascoste sono caricate; prima non si manda nulla
 * @param dims    le dimensioni con dati, tra quelle mostrate ({@link #SHOWN})
 * @param players tutti i giocatori, <b>anche nascosti</b>: li filtra {@link #json}
 */
public record ConsoleState(String server, boolean ready, HiddenFilter filter, ColorPalette palette, List<DimKey> dims,
		List<Player> players) {
	/** Le viste della pagina. */
	public static final List<DimKey> SHOWN = List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END);

	/**
	 * @param id   l'id dell'istanza (stabile finché è collegata)
	 * @param self il giocatore dell'istanza che risponde
	 * @param x    in blocchi della sua dimensione, come {@code z}
	 */
	public record Player(String id, String name, boolean self, DimKey dim, double x, double z, float yaw) {
	}

	public ConsoleState {
		dims = List.copyOf(dims);
		players = List.copyOf(players);
	}

	/** La risposta di {@code /api/state}. */
	String json(TileChanges.Since changes) {
		JsonObject o = new JsonObject();
		o.addProperty("server", server);
		o.addProperty("ready", ready);
		o.addProperty("cursor", changes.cursor());
		o.addProperty("reload", changes.reload());
		JsonArray d = new JsonArray();
		dims.forEach(dim -> d.add(dim.id()));
		o.add("dims", d);
		JsonArray p = new JsonArray();
		JsonArray t = new JsonArray();
		if (ready) {
			players.forEach(player -> p.add(json(player)));
			for (TileRef tile : changes.tiles()) {
				JsonArray a = new JsonArray();
				a.add(tile.dim().id());
				a.add(tile.key().level());
				a.add(tile.key().x());
				a.add(tile.key().z());
				t.add(a);
			}
		}
		o.add("players", p);
		o.add("tiles", t);
		return o.toString();
	}

	/** Di un giocatore in un'area nascosta solo il nome: niente dimensione, coordinate né direzione. */
	private JsonObject json(Player p) {
		JsonObject o = new JsonObject();
		o.addProperty("id", p.id());
		o.addProperty("name", p.name());
		o.addProperty("self", p.self());
		if (filter.hides(p.dim(), p.x(), p.z())) {
			o.addProperty("hidden", true);
			return o;
		}
		o.addProperty("dim", p.dim().id());
		o.addProperty("x", Math.round(p.x() * 100) / 100.0);
		o.addProperty("z", Math.round(p.z() * 100) / 100.0);
		o.addProperty("yaw", Math.round(p.yaw() * 10) / 10.0);
		return o;
	}
}
