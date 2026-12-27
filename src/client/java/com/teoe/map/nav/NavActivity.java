package com.teoe.map.nav;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.DimKey;
import com.teoe.map.link.PlayerActivity;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Le code di navigazione → l'attività da mandare alle altre istanze e alla console web (WP-135). Java puro.
 * <p>
 * <b>Stato</b> come nella riga di stato ({@link NavLayer#stateKey}), ma uno solo per il giocatore: in esecuzione con la
 * navigazione attiva e azioni nella sua dimensione, in attesa se ne ha solo in altre, altrimenti in pausa; nessuna azione
 * con tutte le code vuote. Distanza e tempo si misurano come lì ({@link NavDistance}, {@link NavEta}).
 * <p>
 * <b>Prestazioni:</b> si chiama a ogni tick; quello che dipende solo dalle azioni si ricalcola quando cambia la loro
 * lista (immutabile, sostituita a ogni modifica: basta l'identità). Un oggetto solo, dal main thread.
 */
public final class NavActivity {
	private final NavDistance.QueueMemo remaining = new NavDistance.QueueMemo();
	private @Nullable List<NavTask> tasks;
	private PlayerActivity.@Nullable Task task;

	/**
	 * @param dim   la dimensione del giocatore
	 * @param x     la sua posizione in blocchi, come {@code z}
	 * @param speed la velocità misurata verso il goal in blocchi/s ({@link NavEta#speed()}), {@code NaN} senza stima
	 */
	public PlayerActivity of(@Nullable NavQueues queues, DimKey dim, double x, double z, double speed) {
		if (queues == null || queues.taskCount() == 0) {
			return PlayerActivity.IDLE;
		}
		NavQueue queue = queues.get(dim);
		PlayerActivity.Task head = queue == null || queue.isEmpty() ? null : task(queue.tasks());
		if (!queues.isRunning()) {
			return new PlayerActivity(PlayerActivity.State.PAUSED, head, null);
		}
		if (head == null) {
			return new PlayerActivity(PlayerActivity.State.WAITING, null, null);
		}
		NavDistance.Remaining rest = remaining.get(queue.tasks());
		double blocks = rest.blocks()
				+ NavDistance.fromPlayer(new NavDistance.Pos(x, z), new BlockXZ(head.goalX(), head.goalZ()));
		return new PlayerActivity(PlayerActivity.State.RUNNING, head,
				new PlayerActivity.Progress(blocks, rest.minimum(), NavEta.seconds(blocks, speed)));
	}

	private PlayerActivity.@Nullable Task task(List<NavTask> now) {
		if (now != tasks) {
			task = describe(now);
			tasks = now;
		}
		return task;
	}

	private static PlayerActivity.@Nullable Task describe(List<NavTask> tasks) {
		NavTask head = tasks.getFirst();
		BlockXZ goal = head.currentGoal();
		if (goal == null) {
			return null; // una task finita non resta in coda (NavQueue)
		}
		long goals = 0;
		for (NavTask t : tasks) {
			goals += t.waypoints().size() - t.index();
		}
		return new PlayerActivity.Task(kind(head.kind()), mode(head.mode()),
				CoordText.label(head.kind(), head.label(), false), clamp(goal.x()), clamp(goal.z()),
				(int) Math.min(goals, Integer.MAX_VALUE), tasks.size());
	}

	/** Un goal accodato da un'altra mod può stare ovunque: mai un'eccezione nel tick. */
	private static int clamp(int v) {
		return Math.clamp(v, -PlayerActivity.MAX_GOAL, PlayerActivity.MAX_GOAL);
	}

	private static PlayerActivity.Kind kind(NavTask.Kind kind) {
		return switch (kind) {
			case GOTO -> PlayerActivity.Kind.GOTO;
			case SPIRAL -> PlayerActivity.Kind.SPIRAL;
			case AREA_SCAN -> PlayerActivity.Kind.AREA_SCAN;
			case TRAIL_SCAN -> PlayerActivity.Kind.TRAIL_SCAN;
			case FINISH -> PlayerActivity.Kind.FINISH;
			case TRAIL_FOLLOW -> PlayerActivity.Kind.TRAIL_FOLLOW;
		};
	}

	private static PlayerActivity.Mode mode(NavTask.Mode mode) {
		return switch (mode) {
			case ELYTRA -> PlayerActivity.Mode.ELYTRA;
			case LOOK -> PlayerActivity.Mode.LOOK;
		};
	}
}
