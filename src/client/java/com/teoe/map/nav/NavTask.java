package com.teoe.map.nav;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Un'azione di navigazione nella coda (SPEC §15.1): una lista di goal da raggiungere uno alla volta, nella dimensione
 * {@code dim} e con la modalità {@code mode}. Immutabile: l'avanzamento crea una copia con un altro {@code index}.
 *
 * @param id        identificativo stabile (anche nel file e per il WP-16)
 * @param kind      il tipo di azione che l'ha creata
 * @param dim       la dimensione dei waypoint; l'azione si esegue solo se il giocatore è lì
 * @param mode      come si raggiungono i goal
 * @param label     testo per l'utente (es. "Vai a 1200 -340"), al massimo {@value #MAX_LABEL_LENGTH} caratteri
 * @param waypoints i goal in blocchi di {@code dim}; almeno uno
 * @param index     il goal corrente, {@code 0..waypoints.size()}; {@code waypoints.size()} vuol dire finita (una task
 *                  finita non resta in coda)
 * @param color     il colore dell'azione sulla mappa (WP-74): indice nella palette di {@code NavLayer},
 *                  {@code 0..}{@value #COLORS}{@code  - 1}, oppure {@link #NO_COLOR} finché non entra in una coda
 *                  ({@link NavQueue#enqueue}); resta lo stesso finché l'azione è in coda
 */
public record NavTask(UUID id, Kind kind, DimKey dim, Mode mode, String label, List<BlockXZ> waypoints, int index,
		int color) {
	public static final int MAX_LABEL_LENGTH = 128;
	/** Quanti colori ha la palette delle azioni (WP-74, i coloranti di Minecraft). */
	public static final int COLORS = 16;
	/** Colore non ancora assegnato: lo assegna {@link NavQueue#enqueue} (WP-74). */
	public static final int NO_COLOR = -1;

	/**
	 * Il tipo di azione (SPEC §15.4). {@link #FINISH} (WP-22, <i>Finisci qui</i>): un goal che, raggiunto, mette in
	 * pausa le code e disconnette dal mondo ({@link NavRunner}). {@link #TRAIL_FOLLOW} (WP-47): il goal del trail
	 * follower ({@code nav.follow.TrailFollower}), un goal come gli altri per il runner; una versione precedente della mod
	 * lo scarta con un warning.
	 */
	public enum Kind {
		GOTO, SPIRAL, AREA_SCAN, TRAIL_SCAN, FINISH, TRAIL_FOLLOW
	}

	/** Come si raggiungono i goal (SPEC §15.2). */
	public enum Mode {
		/**
		 * Elytra nel Nether con il pilota della mod ({@link ElytraDriver}). Su disco l'id resta {@code "BARITONE_ELYTRA"}
		 * (WP-35, {@link NavQueueStore}).
		 */
		ELYTRA,
		/** Yaw bloccato verso il goal; il giocatore vola da sé. */
		LOOK
	}

	public NavTask {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(kind, "kind");
		Objects.requireNonNull(dim, "dim");
		Objects.requireNonNull(mode, "mode");
		label = sanitizeLabel(Objects.requireNonNull(label, "label"));
		waypoints = List.copyOf(waypoints);
		if (waypoints.isEmpty()) {
			throw new IllegalArgumentException("NavTask senza waypoint");
		}
		if (index < 0 || index > waypoints.size()) {
			throw new IllegalArgumentException("index " + index + " fuori da 0.." + waypoints.size());
		}
		if (color < NO_COLOR || color >= COLORS) {
			throw new IllegalArgumentException("color " + color + " fuori da " + NO_COLOR + ".." + (COLORS - 1));
		}
	}

	/** Un'azione senza colore ({@link #NO_COLOR}): lo riceve entrando in una coda. */
	public NavTask(UUID id, Kind kind, DimKey dim, Mode mode, String label, List<BlockXZ> waypoints, int index) {
		this(id, kind, dim, mode, label, waypoints, index, NO_COLOR);
	}

	/** Una nuova azione, dal primo goal, con un id casuale e senza colore. */
	public static NavTask create(Kind kind, DimKey dim, Mode mode, String label, List<BlockXZ> waypoints) {
		return new NavTask(UUID.randomUUID(), kind, dim, mode, label, waypoints, 0);
	}

	/** {@code true} se l'azione ha già un colore. */
	public boolean hasColor() {
		return color != NO_COLOR;
	}

	/** Il goal corrente; {@code null} se l'azione è finita. */
	public @Nullable BlockXZ currentGoal() {
		return finished() ? null : waypoints.get(index);
	}

	/** {@code true} se tutti i goal sono stati raggiunti (o saltati). */
	public boolean finished() {
		return index >= waypoints.size();
	}

	/** {@code true} se il goal corrente è l'ultimo dell'azione. */
	public boolean onLastGoal() {
		return index == waypoints.size() - 1;
	}

	/** La stessa azione con il goal corrente {@code index}. */
	public NavTask withIndex(int index) {
		return new NavTask(id, kind, dim, mode, label, waypoints, index, color);
	}

	/** La stessa azione con il colore {@code color} (WP-74). */
	public NavTask withColor(int color) {
		return new NavTask(id, kind, dim, mode, label, waypoints, index, color);
	}

	/**
	 * La stessa azione senza il goal {@code i}; il goal corrente resta lo stesso se c'è ancora (se si toglie proprio
	 * quello, diventa il successivo).
	 *
	 * @return {@code null} se non resta nessun goal
	 * @throws IndexOutOfBoundsException se {@code i} non è un goal dell'azione
	 */
	public @Nullable NavTask withoutGoal(int i) {
		Objects.checkIndex(i, waypoints.size());
		if (waypoints.size() == 1) {
			return null;
		}
		List<BlockXZ> rest = new ArrayList<>(waypoints);
		rest.remove(i);
		int newIndex = i < index ? index - 1 : index;
		return new NavTask(id, kind, dim, mode, label, rest, newIndex, color);
	}

	/**
	 * La stessa azione senza i goal non ancora raggiunti che soddisfano {@code remove} (WP-144). I goal già raggiunti
	 * restano, qualunque cosa dica {@code remove}, quindi {@link #index()} non cambia: il goal corrente è il primo
	 * rimasto da lì in poi.
	 *
	 * @return questa stessa istanza se non si toglie nulla; {@code null} se non resta nessun goal da raggiungere
	 */
	public @Nullable NavTask withoutGoals(Predicate<BlockXZ> remove) {
		List<BlockXZ> rest = null;
		for (int i = index; i < waypoints.size(); i++) {
			BlockXZ goal = waypoints.get(i);
			if (remove.test(goal)) {
				if (rest == null) {
					rest = new ArrayList<>(waypoints.subList(0, i));
				}
			} else if (rest != null) {
				rest.add(goal);
			}
		}
		if (rest == null) {
			return this;
		}
		return rest.size() <= index ? null : new NavTask(id, kind, dim, mode, label, rest, index, color);
	}

	/** Quanti goal restano da raggiungere, compreso quello corrente. */
	public int remainingGoals() {
		return waypoints.size() - index;
	}

	/** Testo senza spazi ai lati e al massimo {@link #MAX_LABEL_LENGTH} caratteri. */
	public static String sanitizeLabel(String label) {
		String s = label.strip();
		return s.length() > MAX_LABEL_LENGTH ? s.substring(0, MAX_LABEL_LENGTH) : s;
	}
}
