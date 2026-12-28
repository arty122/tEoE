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
	 * @param accept    l'opzione {@code linkAcceptGoals}: spenta non si tocca nulla
	 * @param queues    le code del mondo, {@code null} senza sessione o finché non sono caricate
	 * @param playerDim la dimensione del giocatore, {@code null} finché il mondo non è caricato
	 */
	public static Added add(boolean accept, WorldId world, @Nullable NavQueues queues, @Nullable DimKey playerDim,
			Goal goal) {
		if (!accept) {
			return refused(Result.DISABLED);
		}
		if (queues == null || playerDim == null) {
			return refused(Result.NOT_READY);
		}
		DimKey view = goal.space().dim();
		Set<DimKey> shown = goal.space() == Space.OVERLAY ? Set.of(DimKey.OVERWORLD, DimKey.NETHER) : Set.of(view);
		PointContext point = new PointContext(world, view, shown, goal.x(), goal.z(), CellState.EMPTY, null);
		DimKey dim = NavActions.destination(point, playerDim).dim();
		if (dim == null) {
			return refused(Result.WRONG_DIM);
		}
		Queued q = GotoAction.enqueue(point, queues, dim);
		if (goal.start()) {
			queues.resume(playerDim);
		}
		// Al prossimo tick il follower si toglie, perché non è più l'ultima azione (TrailFollower): non conta nella posizione.
		int followers = (int) q.queue().tasks().stream().filter(t -> t.kind() == NavTask.Kind.TRAIL_FOLLOW).count();
		When when = switch (NavActions.startOf(queues.isRunning(), dim, playerDim)) {
			case NOW -> When.NOW;
			case ON_ENTER -> When.ON_ENTER;
			case ON_KEY -> When.PAUSED;
		};
		return new Added(new Outcome(Result.ADDED, dim, q.position() - followers, when, followers > 0), q.task());
	}

	private static Added refused(Result result) {
		return new Added(Outcome.of(result), null);
	}
}
