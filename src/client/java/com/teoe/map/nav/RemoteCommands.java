package com.teoe.map.nav;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.PointContext;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.core.WorldId;
import com.teoe.map.link.GoalMessage;
import com.teoe.map.link.GoalMessage.Order;
import com.teoe.map.link.GoalMessage.Result;
import com.teoe.map.link.GoalMessage.Space;
import com.teoe.map.link.LinkClient.Answer;
import com.teoe.map.link.QueueShare;
import com.teoe.map.nav.NavActions.FinishAction;
import com.teoe.map.nav.NavActions.GotoAction;
import com.teoe.map.nav.NavActions.Queued;
import com.teoe.map.nav.NavActions.SpiralAction;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.nav.plan.RowSweepPlanner;
import com.teoe.map.session.MapSession;

import net.minecraft.client.Minecraft;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Un comando del Goal Manager di un'altra istanza → un'azione nelle code di questa e l'esito (WP-146, guida §16.5). Le
 * azioni sono quelle del menu, nel punto della coda richiesto; coda, conversioni, partenza dei piani e opzioni delle trail
 * dipendono da questo giocatore, giri e distanze da chi comanda.
 * <p>
 * Di chi manda non ci si fida: ogni valore si controlla qui, e i limiti d'area si calcolano prima del percorso, perché un
 * comando non deve fermare il main thread (misure in GUIDE §18). Main thread; Java puro, tranne {@link InGame}.
 */
public final class RemoteCommands {
	/**
	 * Goal al massimo di <i>Carica l'area</i> da un'altra istanza, come per le trail: dal menu non c'è un limite, ma lì
	 * chi sceglie l'area è il giocatore stesso.
	 */
	static final int MAX_AREA_GOALS = TrailScanJob.MAX_WAYPOINTS;
	/**
	 * Lato corto al massimo, in chunk, di un poligono così sottile che nessuna riga ha chunk dentro: lì
	 * {@link RowSweepPlanner} ne cerca uno su tutto il lato.
	 */
	static final int MAX_THIN_ACROSS = 20_000;
	/**
	 * Goal e azioni nelle code oltre cui non si accettano comandi: quelli che la condivisione fa vedere a chi comanda.
	 * Le code si scrivono in {@code nav-queue.json} per intero a ogni modifica, sul main thread fino al JSON.
	 */
	static final int MAX_QUEUED_GOALS = QueueShare.MAX_GOALS;
	static final int MAX_QUEUED_TASKS = QueueShare.MAX_TASKS;

	/** Il gioco di questa istanza, letto a ogni chiamata: tra i due esiti di una scansione può cambiare. */
	interface Game {
		/** Le code del mondo {@code world}; {@code null} finché non sono caricate o se non è più quello. */
		@Nullable NavQueues queues(WorldId world);

		/** La dimensione del giocatore; {@code null} finché il mondo non è caricato. */
		@Nullable DimKey playerDim();

		@Nullable BlockXZ playerPos();

		/** {@link Navigation#tryStartFollow}. */
		TrailFollower.@Nullable Start follow(PointContext point);

		/** {@link NavActions#scanNetherTrails}. @return {@code false} senza sessione */
		boolean scanTrails(ChunkRect netherRect, TrailGridReader.@Nullable Mask mask, int gapChunks, BlockXZ start,
				InsertPoint at, TrailScanJob.Listener listener);
	}

	private RemoteCommands() {
	}

	/**
	 * Esegue {@code order} in gioco.
	 *
	 * @param world  il mondo della sessione di adesso
	 * @param queued riceve l'azione messa in coda, prima dell'esito
	 * @param reply  riceve l'esito; per le trail del Nether {@code PLANNING} e più tardi quello definitivo
	 */
	public static void run(Order order, WorldId world, Consumer<NavTask> queued, Consumer<Answer> reply) {
		run(order, world, new InGame(), queued, reply);
	}

	static void run(Order order, WorldId world, Game game, Consumer<NavTask> queued, Consumer<Answer> reply) {
		Answer a;
		try {
			a = new Command(order, world, game, queued, reply).run();
		} catch (RuntimeException e) { // un'azione che non sta nelle coordinate, un poligono senza chunk
			TeoeMapClient.LOGGER.warn("Comando di un'altra istanza rifiutato: {}", order, e);
			a = Answer.of(Result.REFUSED);
		}
		reply.accept(a);
	}

	private record Command(Order order, WorldId world, Game game, Consumer<NavTask> queued, Consumer<Answer> reply) {
		Answer run() {
			NavQueues queues = game.queues(world);
			DimKey playerDim = game.playerDim();
			if (queues == null || playerDim == null) {
				return Answer.of(Result.NOT_READY);
			}
			if (full(queues)) {
				return Answer.of(Result.TOO_LARGE);
			}
			InsertPoint at = insertPoint(order.at());
			return switch (order.action()) {
				case GoalMessage.GoTo g -> point(g.x(), g.z(), queues, playerDim,
						(p, dim) -> GotoAction.enqueue(p, queues, dim, at));
				case GoalMessage.Finish f -> point(f.x(), f.z(), queues, playerDim,
						(p, dim) -> FinishAction.enqueue(p, queues, dim, at));
				case GoalMessage.Spiral s -> !validTurns(s.turns()) || !validGap(s.gap()) ? Answer.of(Result.REFUSED)
						: point(s.x(), s.z(), queues, playerDim, (p, dim) -> SpiralAction.enqueue(queues, dim,
								SpiralAction.center(p, dim), s.turns(), s.gap(), at));
				case GoalMessage.Follow f -> follow(RemoteGoals.point(world, order.view(), f.x(), f.z()), playerDim);
				case GoalMessage.ScanArea s -> validGap(s.gap()) ? area(s.shape(), s.gap(), queues, playerDim, at)
						: Answer.of(Result.REFUSED);
				case GoalMessage.ScanTrails s -> validGap(s.gap()) ? trails(s.shape(), s.gap(), queues, playerDim, at)
						: Answer.of(Result.REFUSED);
			};
		}

		private interface Enqueue {
			Queued in(PointContext point, DimKey dim);
		}

		private Answer point(int x, int z, NavQueues queues, DimKey playerDim, Enqueue enqueue) {
			PointContext p = RemoteGoals.point(world, order.view(), x, z);
			DimKey dim = NavActions.destination(p, playerDim).dim();
			return dim == null ? Answer.of(Result.WRONG_DIM) : added(enqueue.in(p, dim), queues, playerDim);
		}

		private Answer follow(PointContext p, DimKey playerDim) {
			TrailFollower.Start s = game.follow(p);
			NavQueues queues = game.queues(world);
			if (s == null || queues == null) {
				return Answer.of(Result.NOT_READY);
			}
			if (s.error() != null) {
				return Answer.of(switch (s.error()) {
					case WRONG_DIM, WRONG_VIEW -> Result.WRONG_DIM;
					case ALREADY_FOLLOWING -> Result.ALREADY_FOLLOWING;
					case NOT_LOADED -> Result.NOT_READY;
					case QUEUE_NOT_EMPTY, WARMUP, NO_TRAIL -> Result.REFUSED; // solo senza punto
				});
			}
			return added(new Queued(Objects.requireNonNull(s.queue()), Objects.requireNonNull(s.task()), s.position()),
					queues, playerDim);
		}

		private Answer area(ChunkShape shape, int gap, NavQueues queues, DimKey playerDim, InsertPoint at) {
			if (tooLarge(shape, gap)) {
				return Answer.of(Result.TOO_LARGE);
			}
			DimKey dim = order.view().dim();
			NavQueue queue = Objects.requireNonNull(queues.get(dim), "nessuna coda");
			BlockXZ start = NavActions.areaScanStart(shape.bounds(), dim, queue, at, playerDim, game.playerPos());
			NavTask task = NavActions.areaScanTask(dim, shape, gap, start);
			return added(new Queued(queue, task, at.add(queue, task)), queues, playerDim);
		}

		private Answer trails(ChunkShape shape, int gap, NavQueues queues, DimKey playerDim, InsertPoint at) {
			if (order.view() != Space.OVERLAY) {
				return Answer.of(Result.REFUSED); // come nel menu: solo dall'overlay (WP-123)
			}
			ChunkRect r = shape.bounds();
			ChunkRect nether = new ChunkRect(DimTransform.overworldToNether(r.minX()),
					DimTransform.overworldToNether(r.minZ()), DimTransform.overworldToNether(r.maxX()),
					DimTransform.overworldToNether(r.maxZ()));
			TrailGridReader.Mask mask = shape.isRect() ? null : new TrailGridReader.Mask(shape, 3);
			BlockXZ start = NavActions.trailScanStart(nether, queues.get(DimKey.OVERWORLD), at, playerDim,
					game.playerPos());
			ScanReply scan = new ScanReply();
			if (!game.scanTrails(nether, mask, gap, start, at, scan)) {
				return Answer.of(Result.NOT_READY);
			}
			return scan.started();
		}

		/** L'azione è in coda: la navigazione riparte se richiesto, solo adesso che c'è qualcosa da fare. */
		private Answer added(Queued q, NavQueues queues, @Nullable DimKey playerDim) {
			if (order.start()) {
				queues.resume(playerDim);
			}
			queued.accept(q.task());
			return new Answer(RemoteGoals.added(q, queues, playerDim), q.task().id());
		}

		/** La scansione risponde da sé quando finisce; un rifiuto durante l'avvio è già l'esito definitivo. */
		private final class ScanReply implements TrailScanJob.Listener {
			private boolean started;
			private @Nullable Answer early;

			Answer started() {
				started = true;
				return early != null ? early : Answer.of(Result.PLANNING);
			}

			@Override
			public void queued(Queued q) {
				NavQueues queues = game.queues(world);
				finish(queues == null ? Answer.of(Result.NOT_READY) : added(q, queues, game.playerDim()));
			}

			@Override
			public void refused(TrailScanJob.Refusal r) {
				TeoeMapClient.LOGGER.info("Trail del Nether per un'altra istanza: {}", r.text());
				finish(Answer.of(switch (r.reason()) {
					case BUSY -> Result.BUSY;
					case AREA_TOO_LARGE, TOO_MANY -> Result.TOO_LARGE;
					case NO_TRAIL -> Result.NO_TRAIL;
					case NO_SESSION -> Result.NOT_READY;
				}));
			}

			@Override
			public void failed(Throwable cause) { // già nel log
				finish(Answer.of(Result.REFUSED));
			}

			private void finish(Answer a) {
				if (started) {
					reply.accept(a);
				} else {
					early = a;
				}
			}
		}
	}

	private static InsertPoint insertPoint(GoalMessage.Place p) {
		return p.after() != null ? InsertPoint.after(p.after()) : p.first() ? InsertPoint.START : InsertPoint.END;
	}

	private static boolean validTurns(int turns) {
		return turns >= TeoeMapConfig.MIN_NAV_SPIRAL_TURNS && turns <= TeoeMapConfig.MAX_NAV_SPIRAL_TURNS;
	}

	private static boolean validGap(int gap) {
		return gap >= TeoeMapConfig.MIN_NAV_GAP && gap <= TeoeMapConfig.MAX_NAV_GAP;
	}

	/** Le code hanno già tanto quanto la condivisione può far vedere. */
	private static boolean full(NavQueues queues) {
		long goals = 0;
		for (NavQueue q : queues.all()) {
			for (NavTask t : q.tasks()) {
				goals += t.waypoints().size();
			}
		}
		return goals >= MAX_QUEUED_GOALS || queues.taskCount() >= MAX_QUEUED_TASKS;
	}

	/**
	 * Prima di calcolare il percorso. Con più di mezzo limite di righe non si contano nemmeno: due goal l'una sarebbero già
	 * troppi (per un rettangolo largo un chunk, con un goal per riga, il limite è quindi la metà).
	 */
	private static boolean tooLarge(ChunkShape shape, int gap) {
		int across = Math.min(shape.bounds().width(), shape.bounds().height());
		if (2L * (across / gap) > MAX_AREA_GOALS) {
			return true;
		}
		int goals = RowSweepPlanner.countGoals(shape, gap, MAX_AREA_GOALS);
		return goals > MAX_AREA_GOALS || goals == 0 && across > MAX_THIN_ACROSS;
	}

	/** Il gioco vero. */
	private static final class InGame implements Game {
		@Override
		public @Nullable NavQueues queues(WorldId world) {
			NavQueueStore store = Navigation.current();
			return store == null || !store.isLoaded() ? null
					: NavActions.queuesOf(world, MapSession.current().map(MapSession::worldId).orElse(null), store.queues());
		}

		@Override
		public @Nullable DimKey playerDim() {
			return NavActions.playerDim();
		}

		@Override
		public @Nullable BlockXZ playerPos() {
			return NavActions.playerPos();
		}

		@Override
		public TrailFollower.@Nullable Start follow(PointContext point) {
			return Navigation.tryStartFollow(point);
		}

		/** {@link TrailScanJob.Listener#failed} arriva da un altro thread. */
		@Override
		public boolean scanTrails(ChunkRect netherRect, TrailGridReader.@Nullable Mask mask, int gapChunks, BlockXZ start,
				InsertPoint at, TrailScanJob.Listener listener) {
			return NavActions.scanNetherTrails(netherRect, mask, gapChunks, start, at, new TrailScanJob.Listener() {
				@Override
				public void queued(Queued q) {
					listener.queued(q);
				}

				@Override
				public void refused(TrailScanJob.Refusal r) {
					listener.refused(r);
				}

				@Override
				public void failed(Throwable cause) {
					Minecraft.getInstance().execute(() -> listener.failed(cause));
				}
			});
		}
	}
}
