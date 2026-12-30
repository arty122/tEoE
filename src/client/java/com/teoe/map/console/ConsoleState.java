package com.teoe.map.console;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.teoe.map.core.DimKey;
import com.teoe.map.link.GoalMessage;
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
 * @param defaults i valori da cui partono i campi dei comandi (WP-150)
 * @param dims    le dimensioni con dati, tra quelle mostrate ({@link #SHOWN})
 * @param players tutti i giocatori, <b>anche nascosti</b>: li filtra {@link #json}
 */
public record ConsoleState(String server, boolean ready, HiddenFilter filter, ColorPalette palette, Overlay overlay, Defaults defaults,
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
	 * Dalla config di questa istanza (WP-150): giri e distanze sono di chi comanda, come nel Goal Manager.
	 *
	 * @param turns     giri della spirale
	 * @param spiralGap distanza tra i giri, in chunk
	 * @param rowGap    distanza tra le righe delle scansioni, in chunk
	 */
	public record Defaults(int turns, int spiralGap, int rowGap) {
	}

	/**
	 * @param id   l'id dell'istanza (stabile finché è collegata)
	 * @param self il giocatore dell'istanza che risponde
	 * @param x    in blocchi della sua dimensione, come {@code z}
	 * @param activity che cosa sta facendo (WP-135), {@code null} se sconosciuto
	 * @param queues   le sue code (WP-149), {@code null} se non si conoscono
	 */
	public record Player(String id, String name, boolean self, DimKey dim, double x, double z, float yaw,
			@Nullable PlayerActivity activity, @Nullable ConsoleQueues queues) {
	}

	public ConsoleState {
		dims = List.copyOf(dims);
		players = List.copyOf(players);
	}

	/** Il giocatore con questo id, {@code null} se non c'è. */
	@Nullable Player player(String id) {
		return players.stream().filter(p -> p.id().equals(id)).findFirst().orElse(null);
	}

	/**
	 * {@code true} se l'esito del comando {@code order} mandato al giocatore {@code id} direbbe qualcosa che questo stato
	 * nasconde (WP-139): il giocatore è in un'area nascosta, non c'è più, o dall'esito risulta in una dimensione diversa da
	 * quella pubblicata, che può essere nascosta.
	 */
	boolean hides(String id, GoalMessage.Order order, GoalMessage.Outcome o) {
		Player p = player(id);
		if (p == null || filter.hides(p.dim(), p.x(), p.z())) {
			return true;
		}
		GoalMessage.Add add = order instanceof GoalMessage.Add a ? a : null;
		if (o.result() == GoalMessage.Result.WRONG_DIM) {
			// dalla vista End (solo Segui la trail) la dimensione giusta è l'End, da ogni altra Overworld e Nether
			return add != null && add.view() == GoalMessage.Space.END ? p.dim().equals(DimKey.END)
					: p.dim().equals(DimKey.OVERWORLD) || p.dim().equals(DimKey.NETHER);
		}
		if (o.result() == GoalMessage.Result.EMPTY) {
			return p.queues() != null && p.queues().has(p.dim()); // vuota è la coda di un'altra dimensione
		}
		// la coda è quella della dimensione del giocatore
		boolean here = add == null ? order instanceof GoalMessage.Pause || order instanceof GoalMessage.Resume
				: add.view() == GoalMessage.Space.OVERLAY && !(add.action() instanceof GoalMessage.ScanArea
						|| add.action() instanceof GoalMessage.ScanTrails) || add.action() instanceof GoalMessage.Follow;
		boolean inQueueDim = p.dim().equals(o.queue());
		return o.queue() != null && (here || o.when() == GoalMessage.When.NOW ? !inQueueDim
				: o.when() == GoalMessage.When.ON_ENTER && inQueueDim);
	}

	/**
	 * La risposta di {@code /api/command}. Con {@code hidden} solo l'esito, e {@code WRONG_DIM} ed {@code EMPTY} diventano un
	 * rifiuto generico: come coda e quando parte, direbbero in che dimensione è il giocatore.
	 */
	static String json(GoalMessage.Outcome o, boolean hidden) {
		GoalMessage.Result result = hidden && (o.result() == GoalMessage.Result.WRONG_DIM
				|| o.result() == GoalMessage.Result.EMPTY) ? GoalMessage.Result.REFUSED : o.result();
		JsonObject out = new JsonObject();
		out.addProperty("result", result.name().toLowerCase(Locale.ROOT));
		if (hidden) {
			return out.toString();
		}
		if (o.queue() != null) {
			out.addProperty("queue", o.queue().id());
			if (o.position() > 0) {
				out.addProperty("position", o.position());
			}
			if (o.when() != null) {
				out.addProperty("when", o.when().name().toLowerCase(Locale.ROOT));
			}
			out.addProperty("followerStopped", o.followerStopped());
		}
		if (o.result() == GoalMessage.Result.DONE) { // i conti di una modifica (WP-147)
			out.addProperty("goals", o.goals());
			out.addProperty("tasks", o.tasks());
		}
		return out.toString();
	}

	/**
	 * La risposta di {@code /api/queues} (WP-149): di un giocatore in un'area nascosta niente code, perché anche un goal
	 * fuori dall'area direbbe in che zona è. {@code null} se il giocatore o le sue code non ci sono.
	 */
	@Nullable String queuesJson(String id) {
		Player p = player(id);
		if (p == null) {
			return null;
		}
		if (filter.hides(p.dim(), p.x(), p.z())) {
			return "{\"hidden\":true}";
		}
		return p.queues() == null ? null : p.queues().json(filter);
	}

	/** Come {@link #json(GoalMessage.Outcome, boolean)}, a cui si può aggiungere altro (WP-151). */
	static JsonObject answer(GoalMessage.Outcome o, boolean hidden) {
		return JsonParser.parseString(json(o, hidden)).getAsJsonObject();
	}

	/** La risposta di {@code /api/state}. */
	String json(TileChanges.Since changes) {
		return json(changes, List.of());
	}

	/**
	 * @param late gli esiti definitivi arrivati per chi chiede (WP-151), ognuno con le regole delle aree nascoste di
	 *             questo stato: durante il calcolo il giocatore può esserci entrato
	 */
	String json(TileChanges.Since changes, List<LateOutcomes.Late> late) {
		JsonObject o = new JsonObject();
		o.addProperty("server", server);
		o.addProperty("ready", ready);
		o.addProperty("cursor", changes.cursor());
		o.addProperty("reload", changes.reload());
		JsonObject look = new JsonObject();
		look.addProperty("alpha", overlay.alpha());
		look.addProperty("inset", overlay.inset());
		o.add("overlay", look);
		JsonObject from = new JsonObject();
		from.addProperty("turns", defaults.turns());
		from.addProperty("spiralGap", defaults.spiralGap());
		from.addProperty("rowGap", defaults.rowGap());
		o.add("defaults", from);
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
		if (!late.isEmpty()) {
			JsonArray outcomes = new JsonArray();
			for (LateOutcomes.Late l : late) {
				JsonObject a = answer(l.outcome(), hides(l.player(), l.order(), l.outcome()));
				a.addProperty("id", l.id());
				a.addProperty("name", l.name());
				outcomes.add(a);
			}
			o.add("outcomes", outcomes);
		}
		return o.toString();
	}

	/**
	 * Di un giocatore in un'area nascosta solo il nome e il tipo di azione: niente dimensione, coordinate, direzione né,
	 * dell'attività e delle code, goal, etichetta, distanza e tempo (dal goal e dalla distanza si risalirebbe a dov'è).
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
		if (p.queues() != null) {
			o.add("queues", p.queues().progress());
		}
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
		if (!filter.hidesLabel(dim, t.kind(), t.label())) {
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
