package com.teoe.map.nav;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * La coda delle azioni di navigazione di una dimensione di un mondo (SPEC §15.1, WP-20): FIFO di {@link NavTask}, tutte
 * della dimensione {@link #dim()}; la prima è la testa e il suo goal corrente è quello da raggiungere. Le code di un
 * mondo (Overworld, Nether, End) stanno in {@link NavQueues}. Java puro: la esegue {@link NavRunner} (solo quella della
 * dimensione del giocatore), la salva {@link NavQueueStore}.
 * <p>
 * <b>Nessuno stato di pausa per coda</b> (WP-28): se la navigazione è attiva o in pausa lo dice {@link NavQueues#isRunning()},
 * uno stato solo per mondo. Accodare, avanzare, saltare o annullare cambiano solo le azioni; quando la coda della
 * dimensione del giocatore si svuota è {@link NavRunner} a mettere in pausa la navigazione.
 * <p>
 * <b>Thread:</b> le modifiche e i listener stanno sul main thread. La lista è immutabile e si sostituisce a ogni
 * modifica, quindi {@link #tasks()}, {@link #head()} e {@link #isEmpty()} si possono leggere da qualsiasi thread (il
 * render thread del WP-16).
 */
public final class NavQueue {
	private final DimKey dim;
	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	/** Chiamato prima dei listener a ogni modifica: il salvataggio di {@link NavQueueStore}. */
	private final Runnable persister;
	private final List<Consumer<NavTask>> addedListeners = new CopyOnWriteArrayList<>();
	private volatile List<NavTask> tasks = List.of();

	/** Una coda vuota della dimensione {@code dim}, senza persistenza (per i test e per chi la salva da sé). */
	public NavQueue(DimKey dim) {
		this(dim, () -> {
		});
	}

	NavQueue(DimKey dim, Runnable persister) {
		this.dim = Objects.requireNonNull(dim, "dim");
		this.persister = Objects.requireNonNull(persister, "persister");
	}

	// ------------------------------------------------------------------ lettura (qualsiasi thread)

	/** La dimensione delle azioni di questa coda. */
	public DimKey dim() {
		return dim;
	}

	/** Le azioni in ordine di esecuzione. Lista immutabile. */
	public List<NavTask> tasks() {
		return tasks;
	}

	/** L'azione in testa (quella da eseguire); {@code null} se la coda è vuota. */
	public @Nullable NavTask head() {
		List<NavTask> t = tasks;
		return t.isEmpty() ? null : t.getFirst();
	}

	/** Il goal corrente della testa; {@code null} se la coda è vuota. */
	public @Nullable BlockXZ currentGoal() {
		NavTask h = head();
		return h == null ? null : h.currentGoal();
	}

	public boolean isEmpty() {
		return tasks.isEmpty();
	}

	/** L'azione con questo id, se è in coda. */
	public @Nullable NavTask get(UUID id) {
		for (NavTask t : tasks) {
			if (t.id().equals(id)) {
				return t;
			}
		}
		return null;
	}

	/** La posizione dell'azione con questo id nella coda, da 1; 0 se non c'è. */
	public int positionOf(UUID taskId) {
		List<NavTask> t = tasks;
		for (int i = 0; i < t.size(); i++) {
			if (t.get(i).id().equals(taskId)) {
				return i + 1;
			}
		}
		return 0;
	}

	// ------------------------------------------------------------------ goal (WP-16)

	/**
	 * Un goal non ancora raggiunto di un'azione in coda (WP-16): il {@code Checkpoint} sintetico del {@code NavLayer}
	 * porta il suo {@link #id()}, che {@link #goalFor} riconosce.
	 *
	 * @param task  l'azione così com'era nella coda quando il goal è stato cercato
	 * @param index l'indice del goal nei waypoint di {@code task}, {@code >= task.index()}
	 */
	public record GoalRef(NavTask task, int index) {
		public GoalRef {
			Objects.requireNonNull(task, "task");
			Objects.checkIndex(index, task.waypoints().size());
		}

		public BlockXZ pos() {
			return task.waypoints().get(index);
		}

		/** {@code true} se è il goal corrente della sua azione. */
		public boolean isCurrent() {
			return index == task.index();
		}

		/** L'id del goal, {@link #goalId}. */
		public UUID id() {
			return goalId(task, index);
		}
	}

	/**
	 * L'id stabile del goal {@code index} di {@code task}: dipende dall'id dell'azione, dalle coordinate del goal e da
	 * quanti goal precedenti dell'azione hanno le stesse coordinate. Non cambia quando la coda avanza o quando si
	 * tolgono altri goal (salvo un goal precedente con le stesse coordinate).
	 */
	public static UUID goalId(NavTask task, int index) {
		BlockXZ pos = task.waypoints().get(index);
		int occurrence = 0;
		for (int i = 0; i < index; i++) {
			if (task.waypoints().get(i).equals(pos)) {
				occurrence++;
			}
		}
		return goalId(task.id(), pos, occurrence);
	}

	private static UUID goalId(UUID taskId, BlockXZ pos, int occurrence) {
		ByteBuffer b = ByteBuffer.allocate(28);
		b.putLong(taskId.getMostSignificantBits()).putLong(taskId.getLeastSignificantBits());
		b.putInt(pos.x()).putInt(pos.z()).putInt(occurrence);
		return UUID.nameUUIDFromBytes(b.array());
	}

	/**
	 * Il goal non ancora raggiunto con questo id ({@link #goalId}), in qualsiasi azione della coda; {@code null} se non
	 * c'è (raggiunto, saltato, azione annullata, oppure un id che non è di un goal, come quello di un checkpoint vero).
	 * Qualsiasi thread. Per cercare in tutte le code c'è {@link NavQueues#goalFor}.
	 */
	public @Nullable GoalRef goalFor(UUID goalId) {
		for (NavTask t : tasks) {
			Map<BlockXZ, Integer> seen = new HashMap<>();
			List<BlockXZ> wp = t.waypoints();
			for (int i = 0; i < wp.size(); i++) {
				BlockXZ pos = wp.get(i);
				int occurrence = seen.merge(pos, 1, Integer::sum) - 1;
				if (i >= t.index() && goalId(t.id(), pos, occurrence).equals(goalId)) {
					return new GoalRef(t, i);
				}
			}
		}
		return null;
	}

	/**
	 * Il goal che chi comanda da un'altra istanza vedeva all'indice {@code index} dell'azione {@code taskId}, in
	 * {@code pos} (WP-147): quello con quell'indice se ha quelle coordinate; altrimenti, perché intanto se ne sono tolti
	 * altri, il più vicino nella lista con le stesse coordinate non ancora raggiunto (a pari distanza il precedente).
	 *
	 * @return {@code null} se non c'è più: raggiunto, tolto o azione finita
	 */
	public @Nullable GoalRef goalNear(UUID taskId, int index, BlockXZ pos) {
		NavTask t = get(taskId);
		if (t == null) {
			return null;
		}
		List<BlockXZ> wp = t.waypoints();
		if (index >= 0 && index < wp.size() && wp.get(index).equals(pos)) {
			return index < t.index() ? null : new GoalRef(t, index);
		}
		int best = -1;
		for (int i = t.index(); i < wp.size(); i++) {
			if (wp.get(i).equals(pos)
					&& (best < 0 || Math.abs((long) i - index) < Math.abs((long) best - index))) {
				best = i;
			}
		}
		return best < 0 ? null : new GoalRef(t, best);
	}

	// ------------------------------------------------------------------ modifiche (main thread)

	/**
	 * Accoda {@code task} in fondo. Parte subito solo se la navigazione è attiva e questa è la coda della dimensione del
	 * giocatore (WP-28, {@link NavRunner}). Un'azione senza colore riceve quello di {@link #pickColor}; una che ha già
	 * un colore lo tiene (il goal nuovo del trail follower, WP-74).
	 *
	 * @return la posizione dell'azione nella coda, da 1
	 * @throws IllegalArgumentException se l'azione non è della dimensione della coda, è già finita o c'è già un'azione
	 *                                  con lo stesso id
	 */
	public int enqueue(NavTask task) {
		checkNew(task);
		List<NavTask> list = new ArrayList<>(tasks);
		list.add(colored(task, list));
		replace(list);
		fireAdded(task);
		return list.size();
	}

	/**
	 * Come {@link #enqueue}, ma subito dopo l'azione {@code after} (WP-144). Il colore è quello che prenderebbe in fondo
	 * ({@link #pickColor} su tutta la coda).
	 *
	 * @param after l'id dell'azione che la precede; {@code null} = all'inizio; un id che non è in coda = in fondo
	 * @return la posizione dell'azione nella coda, da 1
	 * @throws IllegalArgumentException come {@link #enqueue}
	 */
	public int insert(NavTask task, @Nullable UUID after) {
		checkNew(task);
		List<NavTask> list = new ArrayList<>(tasks);
		int at = indexAfter(list, after);
		list.add(at, colored(task, list));
		replace(list);
		fireAdded(task);
		return at + 1;
	}

	/**
	 * Sposta l'azione {@code taskId} subito dopo l'azione {@code after} (WP-144): cambia solo la posizione, l'azione resta
	 * la stessa (goal corrente, id, colore).
	 *
	 * @param after come in {@link #insert}; se è {@code taskId} stesso l'azione resta dov'è
	 * @return {@code false} se non cambia niente (azione non in coda o già in quel posto): nessuna notifica
	 */
	public boolean move(UUID taskId, @Nullable UUID after) {
		if (taskId.equals(after)) {
			return false;
		}
		List<NavTask> list = new ArrayList<>(tasks);
		int from = positionOf(taskId) - 1;
		if (from < 0) {
			return false;
		}
		NavTask task = list.remove(from);
		int to = indexAfter(list, after);
		if (to == from) {
			return false;
		}
		list.add(to, task);
		replace(list);
		return true;
	}

	/** L'esito di {@link #moveBetween}. */
	public enum Moved {
		MOVED,
		/** L'azione era già in quel posto. */
		SAME,
		/** L'azione non è in coda, o non c'è più nessuna delle due vicine. */
		MISSING
	}

	/**
	 * Sposta l'azione {@code taskId} dopo {@code prev} o, se {@code prev} non c'è, prima di {@code next} (WP-147): le due
	 * vicine che chi comanda da un'altra istanza vedeva, e che intanto possono essere finite. Senza nessuna delle due non
	 * si sposta nulla.
	 */
	public Moved moveBetween(UUID taskId, @Nullable UUID prev, @Nullable UUID next) {
		if (get(taskId) == null) {
			return Moved.MISSING;
		}
		UUID after = prev != null && get(prev) != null ? prev : null;
		if (after == null) {
			if (next == null || get(next) == null) {
				return Moved.MISSING;
			}
			for (NavTask t : tasks) {
				if (t.id().equals(next)) {
					break;
				}
				if (!t.id().equals(taskId)) {
					after = t.id();
				}
			}
		}
		return move(taskId, after) ? Moved.MOVED : Moved.SAME;
	}

	/**
	 * Quello che ha tolto {@link #removeGoals}.
	 *
	 * @param goals i goal tolti
	 * @param tasks le azioni che ne hanno perso almeno uno
	 */
	public record Removed(int goals, int tasks) {
		public static final Removed NONE = new Removed(0, 0);

		public Removed plus(Removed o) {
			return new Removed(goals + o.goals, tasks + o.tasks);
		}
	}

	/**
	 * Toglie in <b>una</b> modifica tutti i goal non ancora raggiunti che soddisfano {@code remove}, in blocchi della
	 * dimensione della coda, e le azioni che restano senza goal (WP-144): una notifica e una scrittura sole, qualunque sia
	 * il numero di goal; nessuna se non si toglie nulla.
	 */
	public Removed removeGoals(Predicate<BlockXZ> remove) {
		List<NavTask> list = new ArrayList<>();
		int goals = 0;
		int changed = 0;
		for (NavTask t : tasks) {
			NavTask rest = t.withoutGoals(remove);
			if (rest != t) {
				changed++;
				goals += t.remainingGoals() - (rest == null ? 0 : rest.remainingGoals());
			}
			if (rest != null) {
				list.add(rest);
			}
		}
		if (changed == 0) {
			return Removed.NONE;
		}
		replace(list);
		return new Removed(goals, changed);
	}

	/** L'indice in {@code list} subito dopo l'azione {@code after}: 0 con {@code null}, la fine se non c'è. */
	private static int indexAfter(List<NavTask> list, @Nullable UUID after) {
		if (after == null) {
			return 0;
		}
		for (int i = 0; i < list.size(); i++) {
			if (list.get(i).id().equals(after)) {
				return i + 1;
			}
		}
		return list.size();
	}

	private static NavTask colored(NavTask task, List<NavTask> list) {
		return task.hasColor() ? task : task.withColor(pickColor(list));
	}

	/** I controlli di un'azione che entra in coda ({@link #enqueue}). */
	private void checkNew(NavTask task) {
		Objects.requireNonNull(task, "task");
		if (!task.dim().equals(dim)) {
			throw new IllegalArgumentException("NavTask di " + task.dim().id() + " nella coda di " + dim.id());
		}
		if (task.finished()) {
			throw new IllegalArgumentException("NavTask già finita: " + task.id());
		}
		if (get(task.id()) != null) {
			throw new IllegalArgumentException("NavTask già in coda: " + task.id());
		}
	}

	/**
	 * Il colore di un'azione accodata in fondo a {@code tasks} (WP-74, regola del primo libero): con la coda vuota 0;
	 * altrimenti, partendo dal colore dopo quello dell'ultima azione (ciclico), il primo che nessuna azione usa; con
	 * tutti i colori usati il successivo a quello dell'ultima. Le azioni senza colore non contano.
	 */
	public static int pickColor(List<NavTask> tasks) {
		boolean[] used = new boolean[NavTask.COLORS];
		int last = -1;
		for (NavTask t : tasks) {
			if (t.hasColor()) {
				used[t.color()] = true;
				last = t.color();
			}
		}
		int start = (last + 1) % NavTask.COLORS;
		for (int i = 0; i < NavTask.COLORS; i++) {
			int c = (start + i) % NavTask.COLORS;
			if (!used[c]) {
				return c;
			}
		}
		return start;
	}

	/**
	 * {@code list} con un colore per ogni azione che non ce l'ha (WP-74: file scritti prima del colore o con un valore
	 * non valido), assegnato con {@link #pickColor} nell'ordine della coda; le altre restano come sono.
	 */
	static List<NavTask> withMissingColors(List<NavTask> list) {
		List<NavTask> out = new ArrayList<>(list.size());
		for (NavTask t : list) {
			out.add(t.hasColor() ? t : t.withColor(pickColor(out)));
		}
		return out;
	}

	/**
	 * La testa ha raggiunto il goal corrente: si passa al successivo; se era l'ultimo l'azione si toglie e parte la
	 * successiva. Su una coda vuota non fa nulla.
	 */
	public void advance() {
		NavTask h = head();
		if (h == null) {
			return;
		}
		List<NavTask> list = new ArrayList<>(tasks);
		NavTask next = h.withIndex(h.index() + 1);
		if (next.finished()) {
			list.removeFirst();
		} else {
			list.set(0, next);
		}
		replace(list);
	}

	/** Salta il goal corrente della testa (come se fosse stato raggiunto). Su una coda vuota non fa nulla. */
	public void skipGoal() {
		advance();
	}

	/** Annulla l'azione in testa; la successiva diventa la testa. Su una coda vuota non fa nulla. */
	public void cancelHead() {
		NavTask h = head();
		if (h != null) {
			cancelTask(h.id());
		}
	}

	/** Annulla l'azione con questo id, ovunque sia nella coda. Se non c'è, non fa nulla. */
	public void cancelTask(UUID taskId) {
		List<NavTask> list = new ArrayList<>(tasks);
		if (list.removeIf(t -> t.id().equals(taskId))) {
			replace(list);
		}
	}

	/**
	 * Toglie il goal {@code index} (indice nei waypoint, non relativo al goal corrente) dall'azione {@code taskId}. Se
	 * era il goal corrente si passa al successivo; se l'azione resta senza goal da raggiungere si toglie. Se l'azione
	 * non c'è o l'indice non è valido, non fa nulla.
	 */
	public void removeGoal(UUID taskId, int index) {
		List<NavTask> list = new ArrayList<>(tasks);
		for (int i = 0; i < list.size(); i++) {
			NavTask t = list.get(i);
			if (t.id().equals(taskId)) {
				if (index < 0 || index >= t.waypoints().size()) {
					return;
				}
				NavTask rest = t.withoutGoal(index);
				if (rest == null || rest.finished()) {
					list.remove(i);
				} else {
					list.set(i, rest);
				}
				replace(list);
				return;
			}
		}
	}

	/** Svuota la coda. Se era già vuota, non fa nulla. */
	public void clear() {
		if (!tasks.isEmpty()) {
			replace(List.of());
		}
	}

	/**
	 * Registra {@code r}, che viene chiamato sul main thread con lo stesso contratto di
	 * {@code CheckpointStore.addListener} (WP-13):
	 * <ul>
	 * <li>una volta per ogni modifica che ha effetto (accodamento, inserimento, spostamento, avanzamento, annullamento, svuotamento…), subito,
	 * dentro la chiamata; le chiamate senza effetto non notificano;</li>
	 * <li>con una coda di {@link NavQueueStore}, una volta alla fine del caricamento, anche se il file era vuoto o
	 * mancante, <b>prima</b> che {@link NavQueueStore#loaded()} si completi.</li>
	 * </ul>
	 */
	public void addListener(Runnable r) {
		listeners.add(Objects.requireNonNull(r));
	}

	/**
	 * {@code l} riceve sul main thread ogni azione che entra nella coda con {@link #enqueue} o {@link #insert} (WP-157, le
	 * statistiche), dopo i listener di {@link #addListener}. Il caricamento dal file e gli spostamenti non lo chiamano.
	 */
	void addTaskAddedListener(Consumer<NavTask> l) {
		addedListeners.add(Objects.requireNonNull(l));
	}

	// ------------------------------------------------------------------ interno

	private void fireAdded(NavTask task) {
		for (Consumer<NavTask> l : addedListeners) {
			try {
				l.accept(task);
			} catch (RuntimeException e) {
				TeoeMapClient.LOGGER.error("Errore in un listener delle azioni accodate", e);
			}
		}
	}

	/**
	 * {@link NavQueueStore}, main thread: sostituisce il contenuto con quello unito al file e notifica una volta (anche
	 * senza differenze), senza passare dal persister.
	 */
	void load(List<NavTask> list) {
		this.tasks = List.copyOf(list);
		fireListeners();
	}

	private void replace(List<NavTask> list) {
		tasks = List.copyOf(list);
		changed();
	}

	private void changed() {
		try {
			persister.run();
		} catch (RuntimeException e) {
			TeoeMapClient.LOGGER.error("Impossibile salvare la coda di navigazione", e);
		}
		fireListeners();
	}

	private void fireListeners() {
		for (Runnable l : listeners) {
			try {
				l.run();
			} catch (RuntimeException e) {
				TeoeMapClient.LOGGER.error("Errore in un listener della coda di navigazione", e);
			}
		}
	}
}
