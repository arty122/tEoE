package com.teoe.map.console;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.teoe.map.core.DimKey;
import com.teoe.map.link.PlayerActivity;
import com.teoe.map.nav.NavDistance;
import com.teoe.map.nav.NavEta;
import com.teoe.map.render.ColorPalette;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;

/**
 * Lo stato del gioco per la console (WP-134): un'istantanea immutabile che il main thread pubblica e i thread del server
 * leggono. Tiene anche il filtro delle aree nascoste e i colori, così una risposta usa sempre dati dello stesso istante.
 *
 * @param server  il server in cui è l'istanza
 * @param ready   le aree nascoste sono caricate; prima non si manda nulla
 * @param overlay l'aspetto della vista overlay, dalla config (WP-138)
 * @param dims    le dimensioni con dati, tra quelle mostrate ({@link #SHOWN})
 * @param players tutti i giocatori, <b>anche nascosti</b>: li filtra {@link #json}
 */
public record ConsoleState(String server, boolean ready, HiddenFilter filter, ColorPalette palette, Overlay overlay,
		List<DimKey> dims, List<Player> players) {
	/** Le dimensioni che la pagina mostra. */
	public static final List<DimKey> SHOWN = List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END);

	/**
	 * Come {@code render.ChunkLayerStyle} nell'overlay del gioco: la pagina compone le due dimensioni da sola.
	 *
	 * @param alpha opacità del Nether, 0..1
	 * @param inset lato delle celle dell'Overworld rispetto al lato pieno, 0 < inset ≤ 1
	 */
	public record Overlay(float alpha, float inset) {
	}

	/**
	 * @param id   l'id dell'istanza (stabile finché è collegata)
	 * @param self il giocatore dell'istanza che risponde
	 * @param x    in blocchi della sua dimensione, come {@code z}
	 * @param activity che cosa sta facendo (WP-135), {@code null} se sconosciuto
	 */
	public record Player(String id, String name, boolean self, DimKey dim, double x, double z, float yaw,
			@Nullable PlayerActivity activity) {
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
		JsonObject look = new JsonObject();
		look.addProperty("alpha", overlay.alpha());
		look.addProperty("inset", overlay.inset());
		o.add("overlay", look);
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

	/**
	 * Di un giocatore in un'area nascosta solo il nome e il tipo di azione: niente dimensione, coordinate, direzione né,
	 * dell'attività, goal, etichetta, distanza e tempo (dal goal e dalla distanza si risalirebbe a dov'è).
	 */
	private JsonObject json(Player p) {
		JsonObject o = new JsonObject();
		o.addProperty("id", p.id());
		o.addProperty("name", p.name());
		o.addProperty("self", p.self());
		boolean hidden = filter.hides(p.dim(), p.x(), p.z());
		if (p.activity() != null) {
			o.add("activity", json(p.activity(), p.dim(), hidden));
		}
		if (hidden) {
			o.addProperty("hidden", true);
			return o;
		}
		o.addProperty("dim", p.dim().id());
		o.addProperty("x", Math.round(p.x() * 100) / 100.0);
		o.addProperty("z", Math.round(p.z() * 100) / 100.0);
		o.addProperty("yaw", Math.round(p.yaw() * 10) / 10.0);
		return o;
	}

	/** Con il goal in un'area nascosta ({@code goalHidden}) restano solo stato, tipo e quantità. */
	private JsonObject json(PlayerActivity a, DimKey dim, boolean playerHidden) {
		JsonObject o = new JsonObject();
		o.addProperty("state", a.state().name().toLowerCase(Locale.ROOT));
		PlayerActivity.Task t = a.task();
		if (t == null) {
			return o;
		}
		o.addProperty("kind", t.kind().name().toLowerCase(Locale.ROOT));
		o.addProperty("goals", t.goalsLeft());
		o.addProperty("tasks", t.tasks());
		boolean goalHidden = filter.hides(dim, t.goalX(), t.goalZ());
		if (playerHidden || goalHidden) {
			if (goalHidden && !playerHidden) {
				o.addProperty("goalHidden", true);
			}
			return o;
		}
		o.addProperty("goalX", t.goalX());
		o.addProperty("goalZ", t.goalZ());
		if (!filter.hidesLabel(dim, t)) {
			o.addProperty("label", t.label());
		}
		PlayerActivity.Progress p = a.progress();
		if (p != null) {
			o.addProperty("tenths", NavDistance.tenths(p.blocks()));
			o.addProperty("minimum", p.minimum());
			// come NavLayer.etaText: un minimo sotto il minuto si scrive "≥ 1 min"
			NavEta.Text eta = NavEta.format(p.minimum() ? Math.max(60, p.seconds()) : p.seconds());
			if (eta != null) {
				JsonArray e = new JsonArray();
				e.add(eta.key());
				eta.args().forEach(e::add);
				o.add("eta", e);
			}
		}
		return o;
	}
}
