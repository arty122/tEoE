package com.teoe.map.nav;

import com.teoe.map.action.PointContext;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.link.GoalMessage.Goal;
import com.teoe.map.link.GoalMessage.Outcome;
import com.teoe.map.link.GoalMessage.Result;
import com.teoe.map.link.GoalMessage.Space;
import com.teoe.map.link.GoalMessage.When;
import com.teoe.map.nav.NavActions.GotoAction;
import com.teoe.map.nav.NavActions.Queued;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;

/**
 * Un goal arrivato dalla console web → la coda di questa istanza (WP-139, guida §16.5), con le regole di <i>Vai qui</i>:
 * stessa coda ({@link NavActions#destination}), stessa conversione, stessa azione. Java puro, main thread.
 */
public final class RemoteGoals {
	/** @param task l'azione accodata, {@code null} con un rifiuto */
	public record Added(Outcome outcome, @Nullable NavTask task) {
	}

	private RemoteGoals() {
	}

	/**
	 * Con {@code goal.start()} riprende anche la navigazione, se la coda della dimensione del giocatore non è vuota
	 * ({@link NavQueues#resume}).
	 *
	 * @param queues    le code del mondo, {@code null} senza sessione o finché non sono caricate
	 * @param playerDim la dimensione del giocatore, {@code null} finché il mondo non è caricato
	 */
	public static Added add(WorldId world, @Nullable NavQueues queues, @Nullable DimKey playerDim, Goal goal) {
		if (queues == null || playerDim == null) {
			return refused(Result.NOT_READY);
		}
		PointContext point = point(world, goal.space(), goal.x(), goal.z());
		DimKey dim = NavActions.destination(point, playerDim).dim();
		if (dim == null) {
			return refused(Result.WRONG_DIM);
		}
		Queued q = GotoAction.enqueue(point, queues, dim);
		if (goal.start()) {
			queues.resume(playerDim);
		}
		return new Added(added(q, queues, playerDim), q.task());
	}

	/** Il punto {@code (x, z)} scelto nella vista {@code view} di un'altra istanza, in blocchi delle sue coordinate. */
	static PointContext point(WorldId world, Space view, int x, int z) {
		DimKey dim = view.dim();
		Set<DimKey> shown = view == Space.OVERLAY ? Set.of(DimKey.OVERWORLD, DimKey.NETHER) : Set.of(dim);
		return new PointContext(world, dim, shown, x, z, CellState.EMPTY, null);
	}

	/** L'esito dell'azione {@code q} appena messa in coda; {@code playerDim} è la dimensione di questo giocatore. */
	static Outcome added(Queued q, NavQueues queues, @Nullable DimKey playerDim) {
		Dropped dropped = droppedFollowers(q.queue(), q.position());
		DimKey dim = q.queue().dim();
		When when = switch (NavActions.startOf(queues.isRunning(), dim, playerDim)) {
			case NOW -> When.NOW;
			case ON_ENTER -> When.ON_ENTER;
			case ON_KEY -> When.PAUSED;
		};
		return new Outcome(Result.ADDED, dim, q.position() - dropped.before(), when, dropped.any());
	}

	/**
	 * I follower che al prossimo tick si tolgono perché hanno un'azione dopo di loro ({@code TrailFollower}).
	 *
	 * @param before quanti stanno prima di una certa posizione, che quindi scala
	 */
	record Dropped(boolean any, int before) {
	}

	/** @param position una posizione in {@code queue}, da 1 */
	static Dropped droppedFollowers(NavQueue queue, int position) {
		List<NavTask> tasks = queue.tasks();
		boolean any = false;
		int before = 0;
		for (int i = 0; i < tasks.size() - 1; i++) {
			if (tasks.get(i).kind() == NavTask.Kind.TRAIL_FOLLOW) {
				any = true;
				if (i < position - 1) {
					before++;
				}
			}
		}
		return new Dropped(any, before);
	}

	private static Added refused(Result result) {
		return new Added(Outcome.of(result), null);
	}
}
