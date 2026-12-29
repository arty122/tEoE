package com.teoe.map.link;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Le code di navigazione delle altre istanze della stanza (WP-145, guida §7.1): id dell'istanza → code. Java puro.
 * <ul>
 *   <li><b>Membri:</b> come {@link OtherPlayers}, solo le istanze dell'ultimo {@code MEMBERS} della stanza; {@link #clear()}
 *   toglie tutto, membri compresi.</li>
 *   <li><b>Nessuna scadenza</b>, a differenza delle posizioni: le code arrivano solo quando cambiano.</li>
 *   <li><b>Avanzamento:</b> vale solo sopra il completo con la stessa revisione e per un'azione che c'è; altrimenti si
 *   ignora, perché il completo che manca è già in viaggio.</li>
 * </ul>
 * <b>Thread:</b> le scritture arrivano dal thread di rete e dal main thread (sotto il monitor dell'oggetto); {@link #all()}
 * legge senza lock l'istantanea immutabile pubblicata in un campo {@code volatile}. Un avanzamento tiene gli stessi oggetti
 * per tutto quello che non cambia (code, azioni e liste dei goal), quindi chi disegna può riconoscerli per identità.
 */
public final class OtherQueues {
	private record Entry(long revision, QueueShare.Queues queues) {
	}

	// Protetti dal monitor dell'oggetto.
	private final Map<Long, Entry> entries = new HashMap<>();
	private Set<Long> members = Set.of();
	/** L'istantanea per chi legge: si sostituisce, mai si modifica. */
	private volatile Map<Long, QueueShare.Queues> snapshot = Map.of();

	/** Un messaggio dell'istanza {@code id}; si scarta se {@code id} non è nella stanza. */
	public synchronized void update(long id, QueueShare share) {
		if (!members.contains(id)) {
			return;
		}
		switch (share) {
			case QueueShare.Full f -> entries.put(id, new Entry(f.revision(), f.queues()));
			case QueueShare.Advance a -> {
				Entry e = entries.get(id);
				QueueShare.Queues next = e == null || e.revision() != a.revision() ? null : advance(e.queues(), a);
				if (next == null) {
					return;
				}
				entries.put(id, new Entry(e.revision(), next));
			}
		}
		publish();
	}

	/** I membri della stanza (ultimo {@code MEMBERS}): le code degli altri si tolgono. */
	public synchronized void members(Set<Long> ids) {
		members = Set.copyOf(ids);
		if (entries.keySet().retainAll(members)) {
			publish();
		}
	}

	/** Fuori dalla stanza: niente membri né code. */
	public synchronized void clear() {
		members = Set.of();
		if (!entries.isEmpty()) {
			entries.clear();
			publish();
		}
	}

	/** Le code di adesso, id dell'istanza → code: mappa e contenuto non si modificano mai. Da qualunque thread. */
	public Map<Long, QueueShare.Queues> all() {
		return snapshot;
	}

	private void publish() {
		Map<Long, QueueShare.Queues> out = new HashMap<>();
		entries.forEach((id, e) -> out.put(id, e.queues()));
		snapshot = Map.copyOf(out);
	}

	/** {@code null} se l'azione non c'è o il goal corrente non è suo. */
	private static QueueShare.@Nullable Queues advance(QueueShare.Queues all, QueueShare.Advance a) {
		List<QueueShare.Queue> out = new ArrayList<>(all.queues());
		for (int q = 0; q < out.size(); q++) {
			if (!out.get(q).dim().equals(a.dim())) {
				continue;
			}
			List<QueueShare.Task> tasks = out.get(q).tasks();
			for (int i = 0; i < tasks.size(); i++) {
				QueueShare.Task head = tasks.get(i);
				if (!head.id().equals(a.head())) {
					continue;
				}
				if (a.index() < 0 || a.index() >= head.goals().size()) {
					return null;
				}
				List<QueueShare.Task> rest = new ArrayList<>(tasks.subList(i, tasks.size()));
				rest.set(0, head.withIndex(a.index()));
				out.set(q, new QueueShare.Queue(a.dim(), rest));
				return new QueueShare.Queues(a.running(), all.omitted(), out);
			}
			return null;
		}
		return null;
	}
}
