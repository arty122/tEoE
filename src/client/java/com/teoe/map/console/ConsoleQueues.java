package com.teoe.map.console;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonWriter;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.DimKey;
import com.teoe.map.link.QueueShare;
import com.teoe.map.nav.NavLayer;
import com.teoe.map.nav.NavTask;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Le code di un giocatore per la pagina della console (WP-149, guida §7.2). Viaggiano a due velocità, perché tutte
 * insieme possono pesare circa 1 MB: {@code /api/state} dice ogni secondo solo la versione e, per coda, l'azione in testa
 * col suo goal corrente ({@link #progress}); {@code /api/queues} le dà intere ({@link #json(HiddenFilter)}) e la pagina le
 * chiede solo per il giocatore scelto, quando la versione cambia. Java puro, immutabile.
 *
 * @param version cambia con le azioni e i goal, <b>non</b> quando avanza il goal corrente o finiscono azioni in testa:
 *                quello la pagina lo ricava da {@link #progress}
 */
public record ConsoleQueues(long version, QueueShare.Queues queues) {
	/**
	 * Assegna le versioni. Un solo thread. Confronta per identità le liste dei goal, che sono immutabili
	 * ({@link com.teoe.map.link.OtherQueues} tiene gli stessi oggetti per quello che non cambia): il costo dipende da
	 * quante azioni ci sono, non da quanti goal.
	 */
	public static final class Versions {
		private final Map<String, ConsoleQueues> last = new HashMap<>();
		private long version;

		/** @param first da dove partono i numeri: diverso per ogni console, così quelli di un'altra non valgono mai qui */
		public Versions(long first) {
			version = first;
		}

		/** Le code di adesso del giocatore {@code id}; {@code null} se non si conoscono. */
		public @Nullable ConsoleQueues of(String id, QueueShare.@Nullable Queues now) {
			if (now == null) {
				last.remove(id);
				return null;
			}
			ConsoleQueues old = last.get(id);
			if (old == null || old.queues() != now) {
				old = new ConsoleQueues(old != null && advanced(old.queues(), now) ? old.version() : ++version, now);
				last.put(id, old);
			}
			return old;
		}

		/** Dimentica i giocatori che non ci sono più. */
		public void retain(Set<String> ids) {
			last.keySet().retainAll(ids);
		}

		/** È cambiato che cosa si nasconde: le code già mandate non valgono più. */
		public void reset() {
			last.clear();
		}
	}

	/** {@code true} se da {@code a} a {@code b} sono solo avanzati i goal correnti o finite azioni in testa. */
	private static boolean advanced(QueueShare.Queues a, QueueShare.Queues b) {
		if (a.omitted() != b.omitted() || a.queues().size() != b.queues().size()) {
			return false;
		}
		for (int q = 0; q < b.queues().size(); q++) {
			List<QueueShare.Task> old = a.queues().get(q).tasks();
			List<QueueShare.Task> now = b.queues().get(q).tasks();
			int gone = old.size() - now.size();
			if (gone < 0 || !a.queues().get(q).dim().equals(b.queues().get(q).dim())) {
				return false;
			}
			for (int i = 0; i < now.size(); i++) {
				if (!same(old.get(gone + i), now.get(i), i == 0)) {
					return false;
				}
			}
		}
		return true;
	}

	/** @param head solo la prima azione può essere avanzata: delle altre {@link #progress} non dice nulla */
	private static boolean same(QueueShare.Task a, QueueShare.Task b, boolean head) {
		return a == b || a.id().equals(b.id()) && a.goals() == b.goals() && a.kind() == b.kind() && a.color() == b.color()
				&& a.label().equals(b.label()) && (a.index() == b.index() || head && b.index() > a.index());
	}

	/** La coda di {@code dim} ha azioni. */
	boolean has(DimKey dim) {
		return queues.queues().stream().anyMatch(q -> q.dim().equals(dim) && !q.tasks().isEmpty());
	}

	/** Per {@code /api/state}: versione, navigazione attiva e, per ogni coda non vuota, azione in testa e goal corrente. */
	JsonObject progress() {
		JsonObject heads = new JsonObject();
		for (QueueShare.Queue q : queues.queues()) {
			if (!q.tasks().isEmpty()) {
				QueueShare.Task t = q.tasks().getFirst();
				JsonArray head = new JsonArray();
				head.add(t.id().toString());
				head.add(t.index());
				heads.add(q.dim().id(), head);
			}
		}
		JsonObject o = new JsonObject();
		o.addProperty("version", version);
		o.addProperty("running", queues.running());
		o.add("heads", heads);
		return o;
	}

	/**
	 * Le code intere, dal goal corrente in poi. {@code index} è l'indice del primo goal mandato; {@code goals} una lista di
	 * X e Z, con due {@code null} per un goal in un'area nascosta: gli indici degli altri non cambiano. Un'etichetta che dice
	 * un punto nascosto manca. Thread del server: con molti goal costa decine di ms.
	 */
	String json(HiddenFilter filter) {
		StringWriter out = new StringWriter(1 << 14);
		try (JsonWriter w = new JsonWriter(out)) {
			w.beginObject();
			w.name("version").value(version);
			w.name("omitted").value(queues.omitted());
			w.name("queues").beginArray();
			for (QueueShare.Queue q : queues.queues()) {
				w.beginObject();
				w.name("dim").value(q.dim().id());
				w.name("tasks").beginArray();
				for (QueueShare.Task t : q.tasks()) {
					task(w, filter, q.dim(), t);
				}
				w.endArray();
				w.endObject();
			}
			w.endArray();
			w.endObject();
		} catch (IOException e) {
			throw new UncheckedIOException(e); // uno StringWriter non ne dà
		}
		return out.toString();
	}

	private static void task(JsonWriter w, HiddenFilter filter, DimKey dim, QueueShare.Task t) throws IOException {
		w.beginObject();
		w.name("id").value(t.id().toString());
		w.name("kind").value(t.kind().name().toLowerCase(Locale.ROOT));
		w.name("color").value(String.format("#%06x", NavLayer.PALETTE[Math.max(t.color(), 0)] & 0xFFFFFF));
		if (!filter.hidesLabel(dim, t.kind(), t.label())) {
			w.name("label").value(label(t));
		}
		w.name("index").value(t.index());
		w.name("goals").beginArray();
		List<BlockXZ> goals = t.goals();
		for (int i = t.index(); i < goals.size(); i++) {
			BlockXZ g = goals.get(i);
			if (filter.hides(dim, g.x(), g.z())) {
				w.nullValue().nullValue();
			} else {
				w.value(g.x()).value(g.z());
			}
		}
		w.endArray();
		w.endObject();
	}

	/** Come la mostra la mappa, col punto delle migliaia; un tipo sconosciuto vale un {@code GOTO}, come nel Goal Manager. */
	private static String label(QueueShare.Task t) {
		NavTask.Kind kind = switch (t.kind()) {
			case GOTO, OTHER -> NavTask.Kind.GOTO;
			case FINISH -> NavTask.Kind.FINISH;
			case SPIRAL -> NavTask.Kind.SPIRAL;
			case AREA_SCAN, TRAIL_SCAN, TRAIL_FOLLOW -> null;
		};
		return kind == null ? t.label() : CoordText.label(kind, t.label(), false);
	}
}
