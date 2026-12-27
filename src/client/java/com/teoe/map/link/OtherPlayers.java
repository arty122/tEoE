package com.teoe.map.link;

import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Le posizioni degli altri giocatori della stanza (WP-118, guida §7.1): id dell'istanza → ultima posizione ricevuta e
 * istante. Java puro, orologio passato da chi chiama (millisecondi monotoni).
 * <ul>
 *   <li><b>Membri:</b> si tengono solo le posizioni delle istanze dell'ultimo {@code MEMBERS} della stanza
 *   ({@link #members}); un'istanza che esce sparisce subito, e una posizione di chi non è (o non è ancora) nella stanza
 *   si scarta. {@link #clear()} (uscita dalla stanza, connessione persa) toglie tutto, membri compresi, così le
 *   posizioni della stanza di prima ancora in viaggio non entrano.</li>
 *   <li><b>Scadenza:</b> una posizione senza aggiornamenti da {@value #EXPIRE_MILLIS} ms non si mostra più
 *   ({@link #players}) e si toglie alla scrittura successiva.</li>
 *   <li><b>Scivolata:</b> una posizione nuova non salta: si va dalla posizione mostrata in quel momento a quella nuova in
 *   {@value #GLIDE_MILLIS} ms (l'intervallo minimo di {@link PositionSender}), lo yaw per l'angolo più corto; oltre
 *   {@value #SNAP_BLOCKS} blocchi o in un'altra dimensione si salta (teletrasporto).</li>
 * </ul>
 * <b>Thread:</b> le scritture arrivano dal thread di rete e dal main thread (sotto il monitor dell'oggetto); la lettura
 * ({@link #players}, render thread) prende senza lock l'istantanea immutabile pubblicata in un campo {@code volatile}.
 */
public final class OtherPlayers {
	/** Dopo quanto senza aggiornamenti una posizione sparisce. */
	public static final long EXPIRE_MILLIS = 5_000;
	/** Durata della scivolata verso una posizione nuova. */
	public static final long GLIDE_MILLIS = PositionSender.MIN_INTERVAL_MILLIS;
	/** Oltre questa distanza in blocchi la freccia salta invece di scivolare. */
	static final double SNAP_BLOCKS = 256;

	/**
	 * Un giocatore come si disegna in un istante: posizione in blocchi della sua dimensione, yaw in gradi.
	 *
	 * @param activity l'ultima attività ricevuta (WP-135, per la console web), {@code null} se sconosciuta
	 */
	public record Player(long id, String name, DimKey dim, double x, double z, float yaw,
			@Nullable PlayerActivity activity) {
		/** Un giocatore con l'attività sconosciuta. */
		public Player(long id, String name, DimKey dim, double x, double z, float yaw) {
			this(id, name, dim, x, z, yaw, null);
		}
	}

	/** Una posizione ricevuta: si scivola da {@code from*} a {@code to} a partire da {@code receivedAt}. */
	private record Entry(long id, PlayerPosition to, double fromX, double fromZ, float fromYaw, long receivedAt) {
		Player at(long now) {
			double t = Math.clamp((double) (now - receivedAt) / GLIDE_MILLIS, 0, 1);
			float turn = PlayerPosition.wrapDegrees(to.yaw() - fromYaw);
			return new Player(id, to.playerName(), to.dim(), fromX + (to.x() - fromX) * t, fromZ + (to.z() - fromZ) * t,
					PlayerPosition.wrapDegrees(fromYaw + (float) (turn * t)), to.activity());
		}

		boolean expired(long now) {
			return now - receivedAt >= EXPIRE_MILLIS;
		}
	}

	// Protetti dal monitor dell'oggetto.
	private final Map<Long, Entry> entries = new LinkedHashMap<>();
	private Set<Long> members = Set.of();
	/** L'istantanea per chi legge: si sostituisce, mai si modifica. */
	private volatile List<Entry> snapshot = List.of();

	/** Una posizione ricevuta dall'istanza {@code id}; si scarta se {@code id} non è nella stanza. */
	public synchronized void update(long id, PlayerPosition p, long now) {
		if (!members.contains(id)) {
			return;
		}
		Entry prev = entries.get(id);
		Entry next;
		if (prev != null && !prev.expired(now) && prev.to.dim().equals(p.dim())) {
			Player shown = prev.at(now);
			double dx = p.x() - shown.x();
			double dz = p.z() - shown.z();
			next = dx * dx + dz * dz <= SNAP_BLOCKS * SNAP_BLOCKS
					? new Entry(id, p, shown.x(), shown.z(), shown.yaw(), now)
					: new Entry(id, p, p.x(), p.z(), p.yaw(), now);
		} else {
			next = new Entry(id, p, p.x(), p.z(), p.yaw(), now);
		}
		entries.put(id, next);
		entries.values().removeIf(e -> e.expired(now));
		publish();
	}

	/** I membri della stanza (ultimo {@code MEMBERS}): le posizioni degli altri si tolgono. */
	public synchronized void members(Set<Long> ids) {
		members = Set.copyOf(ids);
		if (entries.keySet().retainAll(members)) {
			publish();
		}
	}

	/** Fuori dalla stanza: niente membri né posizioni. */
	public synchronized void clear() {
		members = Set.of();
		if (!entries.isEmpty()) {
			entries.clear();
			publish();
		}
	}

	/**
	 * I giocatori da mostrare all'istante {@code now}, senza quelli scaduti, in una lista che non si modifica. Da
	 * qualunque thread, senza lock.
	 */
	public List<Player> players(long now) {
		List<Entry> s = snapshot;
		if (s.isEmpty()) {
			return List.of();
		}
		List<Player> out = new ArrayList<>(s.size());
		for (Entry e : s) {
			if (!e.expired(now)) {
				out.add(e.at(now));
			}
		}
		return Collections.unmodifiableList(out);
	}

	private void publish() {
		snapshot = List.copyOf(entries.values());
	}
}
