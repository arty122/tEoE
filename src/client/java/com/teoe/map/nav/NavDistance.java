package com.teoe.map.nav;

import com.teoe.map.core.BlockXZ;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * La distanza che manca a finire un'azione o una coda di navigazione (WP-67), per il tooltip dei goal e la riga di
 * stato del {@link NavLayer}. Java puro.
 * <p>
 * <b>Misura:</b> linea retta in XZ tra i goal (il volo reale nel Nether è più lungo: non si usa il percorso del pilota),
 * in blocchi della dimensione della coda (una coda del Nether non si moltiplica per 8, nemmeno nell'overlay).
 * <ul>
 * <li><i>Resto dei goal di un'azione</i> ({@link #taskRemaining}): somma dei tratti dal goal corrente all'ultimo; 0 con
 * un goal solo.</li>
 * <li><i>Resto dei goal di una coda</i> ({@link #queueRemaining}): somma dei resti delle azioni più i tratti tra l'ultimo
 * goal di un'azione e il goal corrente della successiva. Con un {@code TRAIL_FOLLOW} la lunghezza non si conosce: conta
 * solo il suo goal corrente e il numero è un minimo ({@link Remaining#minimum()}).</li>
 * <li><i>Tratto dal giocatore</i> ({@link #fromPlayer}): dalla posizione del giocatore al goal corrente della testa; lo
 * aggiunge chi chiama, solo per la coda in esecuzione.</li>
 * </ul>
 * <b>Formato:</b> km con un decimale, sempre ({@code 0,8 km}); {@link #tenths} arrotonda ai decimi prima della divisione
 * tra km interi e decimo, così 999,96 km dà {@code 1000,0} e non {@code 999,10}. Il separatore decimale sta nella
 * traduzione ({@code teoe_map.nav.distance.km}).
 * <p>
 * <b>Prestazioni:</b> un'azione può avere decine di migliaia di goal e la riga di stato si disegna a ogni frame: il resto
 * dei goal si tiene in {@link QueueMemo} e {@link TaskMemo}, che ricalcolano solo quando cambia la lista delle azioni
 * (immutabile e sostituita a ogni modifica di {@link NavQueue}, quindi basta l'identità) o l'azione. A ogni frame resta
 * solo il tratto dal giocatore.
 */
public final class NavDistance {
	/** Blocchi in un decimo di km. */
	private static final double BLOCKS_PER_TENTH = 100;

	private NavDistance() {
	}

	/**
	 * Il resto dei goal di una coda.
	 *
	 * @param blocks  la somma, in blocchi della dimensione della coda
	 * @param minimum {@code true} se la coda ha un {@code TRAIL_FOLLOW}, di cui conta solo il goal corrente: la distanza
	 *                vera è almeno {@code blocks}
	 */
	public record Remaining(double blocks, boolean minimum) {
		public static final Remaining NONE = new Remaining(0, false);
	}

	/** Una posizione orizzontale in blocchi (il giocatore). */
	public record Pos(double x, double z) {
	}

	/** La distanza in linea retta tra due goal, in blocchi. */
	static double between(BlockXZ a, BlockXZ b) {
		return Math.hypot((double) b.x() - a.x(), (double) b.z() - a.z());
	}

	/**
	 * Il resto dei goal di {@code t}: la somma dei tratti dal goal corrente all'ultimo, 0 con un goal solo (o finita). Per
	 * un {@code TRAIL_FOLLOW} è 0: conta solo il goal corrente, la lunghezza della trail non si conosce.
	 */
	public static double taskRemaining(NavTask t) {
		if (t.kind() == NavTask.Kind.TRAIL_FOLLOW) {
			return 0;
		}
		List<BlockXZ> wp = t.waypoints();
		double sum = 0;
		for (int i = t.index() + 1; i < wp.size(); i++) {
			sum += between(wp.get(i - 1), wp.get(i));
		}
		return sum;
	}

	/**
	 * L'ultimo goal che conta di {@code t}, da cui parte il tratto verso l'azione successiva: l'ultimo waypoint, ma il
	 * goal corrente di un {@code TRAIL_FOLLOW} (coerente con {@link #taskRemaining}).
	 */
	private static BlockXZ endOf(NavTask t) {
		if (t.kind() == NavTask.Kind.TRAIL_FOLLOW) {
			return Objects.requireNonNull(t.currentGoal(), "TRAIL_FOLLOW finito in coda");
		}
		return t.waypoints().getLast();
	}

	/**
	 * Il resto dei goal della coda {@code tasks} (in ordine di esecuzione, nessuna finita): resti delle azioni più i
	 * tratti dall'ultimo goal di un'azione al goal corrente della successiva, senza il tratto dal giocatore.
	 */
	public static Remaining queueRemaining(List<NavTask> tasks) {
		double sum = 0;
		boolean minimum = false;
		BlockXZ prevEnd = null;
		for (NavTask t : tasks) {
			BlockXZ current = t.currentGoal();
			if (current == null) {
				continue; // una task finita non resta in coda (NavQueue): per sicurezza non conta
			}
			if (prevEnd != null) {
				sum += between(prevEnd, current);
			}
			sum += taskRemaining(t);
			minimum |= t.kind() == NavTask.Kind.TRAIL_FOLLOW;
			prevEnd = endOf(t);
		}
		return sum == 0 && !minimum ? Remaining.NONE : new Remaining(sum, minimum);
	}

	/**
	 * Il tratto dal giocatore in {@code player} al goal {@code goal}, in blocchi, misurato come il raggiungimento del
	 * runner ({@link NavRunner#horizontalDistance}: centro del blocco del goal).
	 */
	public static double fromPlayer(Pos player, BlockXZ goal) {
		return NavRunner.horizontalDistance(goal, player.x(), player.z());
	}

	/**
	 * La distanza {@code blocks} in decimi di km, arrotondata al decimo più vicino (metà per eccesso). Il testo è
	 * {@code tenths / 10} km interi, virgola, {@code tenths % 10}: si arrotonda prima di dividere, così 999.960 blocchi
	 * danno 10000 decimi ({@code 1000,0}).
	 */
	public static long tenths(double blocks) {
		return Math.round(Math.max(0, blocks) / BLOCKS_PER_TENTH);
	}

	/**
	 * {@code true} per i tipi di azione che nel tooltip dei goal hanno la riga della distanza rimanente (spirale,
	 * <i>Carica l'area</i>, <i>Trail del Nether</i>); {@code GOTO}, {@code FINISH} e {@code TRAIL_FOLLOW} no.
	 */
	public static boolean hasTooltipLine(NavTask.Kind kind) {
		return switch (kind) {
			case SPIRAL, AREA_SCAN, TRAIL_SCAN -> true;
			case GOTO, FINISH, TRAIL_FOLLOW -> false;
		};
	}

	/**
	 * Il resto dei goal di una coda, ricalcolato solo quando cambia la lista delle azioni (confronto per identità:
	 * {@link NavQueue#tasks()} è immutabile e si sostituisce a ogni modifica). Una per coda; non thread-safe (render
	 * thread).
	 */
	public static final class QueueMemo {
		private @Nullable List<NavTask> tasks;
		private Remaining value = Remaining.NONE;

		/** {@link #queueRemaining}{@code (tasks)}, dalla cache se la lista è la stessa dell'ultima chiamata. */
		public Remaining get(List<NavTask> tasks) {
			if (tasks != this.tasks) {
				value = queueRemaining(tasks);
				this.tasks = tasks;
			}
			return value;
		}
	}

	/**
	 * Il resto dei goal di un'azione, ricalcolato solo quando cambia l'azione (confronto per identità: {@link NavTask} è
	 * immutabile e l'avanzamento ne crea una copia). Una per il tooltip; non thread-safe (render thread).
	 */
	public static final class TaskMemo {
		private @Nullable NavTask task;
		private double value;

		/** {@link #taskRemaining}{@code (task)}, dalla cache se l'azione è la stessa dell'ultima chiamata. */
		public double get(NavTask task) {
			if (task != this.task) {
				value = taskRemaining(task);
				this.task = task;
			}
			return value;
		}
	}
}
