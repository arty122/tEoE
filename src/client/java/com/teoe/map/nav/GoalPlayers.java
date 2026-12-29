package com.teoe.map.nav;

import com.teoe.map.core.DimKey;
import com.teoe.map.link.LinkProtocol.Member;
import com.teoe.map.link.OtherPlayers.Player;
import com.teoe.map.link.PlayerActivity;
import com.teoe.map.link.QueueShare;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * I giocatori del Goal Manager e quello scelto (WP-146, guida §9): <i>Tu</i> e le altre istanze della stanza. La lista
 * viene dai membri e non dalle posizioni, che scadono dopo pochi secondi. Java puro, render thread.
 */
final class GoalPlayers {
	/** Dov'è un giocatore, in blocchi della sua dimensione. */
	record Position(DimKey dim, double x, double z) {
	}

	/**
	 * Una riga della lista.
	 *
	 * @param id        l'istanza; {@code null} per <i>Tu</i>
	 * @param state     lo stato della navigazione; {@code null} se non si sa
	 * @param goalsLeft i goal rimasti nella coda della sua dimensione
	 * @param position  {@code null} se non si sa
	 */
	record Row(@Nullable Long id, String name, PlayerActivity.@Nullable State state, int goalsLeft,
			@Nullable Position position) {
		static Row of(@Nullable Long id, String name, @Nullable PlayerActivity a, @Nullable Position position) {
			PlayerActivity.State state = a == null || a.state() == PlayerActivity.State.OTHER ? null : a.state();
			return new Row(id, name, state, a == null || a.task() == null ? 0 : a.task().goalsLeft(), position);
		}
	}

	/**
	 * L'altro giocatore scelto.
	 *
	 * @param position l'ultima conosciuta: resta anche se le posizioni smettono di arrivare
	 * @param queues   le sue code, da non modificare; {@code null} se non sono arrivate
	 * @param omitted  quante azioni mancano in {@code queues}
	 */
	record Other(long id, String name, @Nullable Position position, @Nullable NavQueues queues, int omitted) {
		@Nullable DimKey dim() {
			return position == null ? null : position.dim();
		}
	}

	private List<Row> rows = List.of();
	private @Nullable Other chosen;
	private MirroredQueues mirror = new MirroredQueues();
	/** La spunta di <i>Avvia la navigazione</i> toccata a mano; {@code null} = quella di partenza. */
	private @Nullable Boolean start;

	/**
	 * Aggiorna la lista.
	 *
	 * @param you     la riga di questo giocatore
	 * @param members le altre istanze della stanza
	 * @param players le posizioni che si conoscono
	 * @param queues  le code che si conoscono
	 * @return il nome del giocatore scelto se è uscito dalla stanza, e allora si torna a <i>Tu</i>; altrimenti
	 *         {@code null}
	 */
	@Nullable String update(Row you, List<Member> members, List<Player> players, Map<Long, QueueShare.Queues> queues) {
		if (members.isEmpty()) {
			rows = List.of();
		} else {
			List<Row> out = new ArrayList<>(members.size() + 1);
			out.add(you);
			for (Member m : members) {
				Player p = find(players, m.id());
				out.add(Row.of(m.id(), m.playerName(), p == null ? null : p.activity(),
						p == null ? null : new Position(p.dim(), p.x(), p.z())));
			}
			rows = List.copyOf(out);
		}
		Other was = chosen;
		if (was == null) {
			return null;
		}
		Row row = row(was.id());
		if (row == null) {
			choose(null);
			return was.name();
		}
		refresh(row, was.position(), queues.get(was.id()));
		return null;
	}

	private static @Nullable Player find(List<Player> players, long id) {
		for (Player p : players) {
			if (p.id() == id) {
				return p;
			}
		}
		return null;
	}

	private @Nullable Row row(long id) {
		for (Row r : rows) {
			if (r.id() != null && r.id() == id) {
				return r;
			}
		}
		return null;
	}

	private void refresh(Row row, @Nullable Position last, QueueShare.@Nullable Queues q) {
		if (q != null) {
			mirror.update(q);
		}
		chosen = new Other(row.id(), row.name(), row.position() != null ? row.position() : last,
				q == null ? null : mirror.queues(), q == null ? 0 : mirror.omitted());
		if (startDefault() == null) {
			start = null; // la navigazione è ripartita: la prossima pausa si decide da capo
		}
	}

	/** Le righe, prima <i>Tu</i>; vuota senza altre istanze. */
	List<Row> rows() {
		return rows;
	}

	/** Il giocatore scelto; {@code null} = <i>Tu</i>. */
	@Nullable Other chosen() {
		return chosen;
	}

	/**
	 * Sceglie la riga {@code row}, {@code null} per <i>Tu</i>; le code arrivano al prossimo {@link #update}.
	 *
	 * @return {@code true} se la scelta è cambiata
	 */
	boolean choose(@Nullable Row row) {
		Long id = row == null ? null : row.id();
		if (chosen == null ? id == null : id != null && id == chosen.id()) {
			return false;
		}
		mirror = new MirroredQueues();
		start = null;
		chosen = id == null ? null : new Other(id, row.name(), row.position(), null, 0);
		return true;
	}

	/** Dimentica tutto (modalità spenta). */
	void clear() {
		choose(null);
		rows = List.of();
	}

	// ------------------------------------------------------------------ Avvia la navigazione

	/**
	 * La spunta di partenza, con la regola della console: accesa se il giocatore scelto non ha azioni, spenta se ne ha.
	 * {@code null} se la casella non c'è: navigazione attiva, code non arrivate o <i>Tu</i>.
	 */
	private @Nullable Boolean startDefault() {
		NavQueues q = chosen == null ? null : chosen.queues();
		return q == null || q.isRunning() ? null : q.taskCount() == 0 && chosen.omitted() == 0;
	}

	boolean hasStartBox() {
		return startDefault() != null;
	}

	/** Se i comandi al giocatore scelto riprendono anche la navigazione. */
	boolean startChecked() {
		Boolean d = startDefault();
		return d != null && (start != null ? start : d);
	}

	void toggleStart() {
		if (hasStartBox()) {
			start = !startChecked();
		}
	}
}
