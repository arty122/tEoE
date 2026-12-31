package com.teoe.map.nav.follow;

import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavActions;
import com.teoe.map.nav.NavQueue;
import com.teoe.map.nav.NavQueues;
import com.teoe.map.nav.NavTask;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * Il trail follower (WP-47, GUIDE §16.7): produce le azioni {@link NavTask.Kind#TRAIL_FOLLOW} della coda della
 * dimensione del giocatore, una alla volta, con il navigatore scelto ({@link FollowNavigatorType}) sul registro
 * cronologico della dimensione ({@link TrailChunkLog}). Porta la parte del prototipo dell'operatore
 * ({@code TrailFollower.java}) che decide i goal e il watchdog ({@code handleProgress}); il movimento è quello della
 * coda: {@code NavRunner} invariato, con l'{@code ElytraDriver} nel Nether e il "guarda lì" in Overworld e, dal WP-92,
 * nell'End.
 * <p>
 * <b>Avvio</b> ({@link #start}): dal menu con il punto cliccato, in fondo alla coda della dimensione (WP-58: anche non
 * vuota, ma senza un altro {@code TRAIL_FOLLOW}); dall'API senza punto solo con la coda vuota, il registro caricato e
 * il warm-up raggiunto. <b>Tick</b> ({@link #tick}, prima del runner, con la navigazione attiva, il cancello a mondo
 * pronto aperto e un'azione {@code TRAIL_FOLLOW} in testa): quando il navigatore dice che il goal è finito calcola il
 * successivo <b>nello stesso tick</b>, accoda la nuova azione e toglie la vecchia; il follower agisce prima del runner e
 * con un raggio non più piccolo del suo (il runner chiede {@link #reachRadius} per l'azione seguita), quindi il runner
 * non vede mai l'ultimo goal raggiunto. <b>Sempre l'ultima</b> (WP-58): a ogni tick, anche in pausa, un'azione
 * {@code TRAIL_FOLLOW} che non è l'ultima della sua coda si toglie. <b>Arresto</b>: azione tolta da fuori (salta,
 * annulla, svuota, rimuovi) o un'altra azione accodata dopo. <b>Ripresa</b>: una testa {@code TRAIL_FOLLOW} che il
 * follower non conosce (riavvio, riconnessione, ritorno nella dimensione) si adotta con un navigatore azzerato; il goal
 * salvato resta e il successivo si calcola al suo arrivo.
 * <p>
 * Java puro, solo main thread. I messaggi passano dal {@link Feedback}.
 */
public final class TrailFollower {
	/** Distanza minima del candidato dal giocatore, in chunk ({@code min-goal-distance} del prototipo). */
	public static final int MIN_GOAL_DISTANCE = 8;
	/** Distanza massima del candidato dal giocatore, in chunk ({@code max-goal-distance}). */
	public static final int MAX_GOAL_DISTANCE = 64;
	/** Frazione della proiezione che chiude un goal di Predictive ({@code predict-reach-percent} 60). */
	public static final double PREDICT_REACH_FRACTION = 0.6;
	/** Chunk nuovi della trail per una nuova previsione ({@code predict-new-chunks}). */
	public static final int PREDICT_NEW_CHUNKS = 8;
	/** Goal per tornare al candidato dopo una previsione fallita ({@code predict-fallback-steps}). */
	public static final int PREDICT_FALLBACK_STEPS = 1;
	/** Tick senza avvicinarsi prima di rinunciare al goal ({@code abandon-timeout}), solo con l'elytra. */
	public static final int ABANDON_TIMEOUT_TICKS = 600;
	/** Goal esclusi ricordati al massimo; oltre si svuota. */
	public static final int MAX_ABANDONED_GOALS = 32;
	/** Chunks of closing distance that count as real progress rather than drift. */
	public static final double PROGRESS_EPSILON = 0.5;
	/**
	 * Frazione del raggio del runner per un goal a raggio ridotto ({@link TrailNavigator#reducedReach}, WP-58), per
	 * difetto: con il minimo della config, 16 blocchi, diventa 8.
	 */
	public static final double FALLBACK_REACH_FRACTION = 0.5;

	/**
	 * Le opzioni lette a ogni tick (config, GUIDE §14).
	 *
	 * @param hopWeight         peso del salto tra candidati nella media di Predictive
	 * @param elytraReachRadius {@code navBaritoneReachRadius}: raggio del runner nel Nether
	 * @param lookReachRadius   {@code navLookReachRadius}: raggio del runner in Overworld e nell'End
	 * @param viewRadius        la vista del giocatore in chunk ({@link NavContext#viewRadius}, WP-89), {@code 0} = non
	 *                          nota
	 * @param skeletonGoalMargin    {@code navFollowSkeletonGoalMargin}: margine del goal di Skeleton in blocchi
	 *                              ({@link NavContext#skeletonGoalMargin}, WP-90)
	 * @param skeletonTurnTolerance tolleranza del re-steering di Skeleton in gradi
	 *                              ({@link NavContext#skeletonTurnTolerance}, WP-90); in gioco sempre
	 *                              {@link SkeletonNavigator#NO_RESTEER} (WP-106)
	 */
	public record Settings(FollowNavigatorType navigator, GoalSelector.TrailType trail, int directionWindow,
			double predictDistance, double hopWeight, double recencyWeight, double directionWeight, double avoidWeight,
			int elytraReachRadius, int lookReachRadius, int viewRadius, int skeletonGoalMargin,
			int skeletonTurnTolerance) {
		public Settings {
			Objects.requireNonNull(navigator, "navigator");
			Objects.requireNonNull(trail, "trail");
		}

		/** Le opzioni con i default di Skeleton (margine e tolleranza), come prima del WP-90. */
		public Settings(FollowNavigatorType navigator, GoalSelector.TrailType trail, int directionWindow,
				double predictDistance, double hopWeight, double recencyWeight, double directionWeight,
				double avoidWeight, int elytraReachRadius, int lookReachRadius, int viewRadius) {
			this(navigator, trail, directionWindow, predictDistance, hopWeight, recencyWeight, directionWeight,
					avoidWeight, elytraReachRadius, lookReachRadius, viewRadius,
					TeoeMapConfig.DEFAULT_NAV_FOLLOW_SKELETON_GOAL_MARGIN,
					SkeletonNavigator.DEFAULT_TURN_TOLERANCE);
		}

		/** Le opzioni senza la vista ({@code viewRadius} 0, non nota), come prima del WP-89. */
		public Settings(FollowNavigatorType navigator, GoalSelector.TrailType trail, int directionWindow,
				double predictDistance, double hopWeight, double recencyWeight, double directionWeight,
				double avoidWeight, int elytraReachRadius, int lookReachRadius) {
			this(navigator, trail, directionWindow, predictDistance, hopWeight, recencyWeight, directionWeight,
					avoidWeight, elytraReachRadius, lookReachRadius, 0);
		}

		/** Il raggio di arrivo del runner per la modalità {@code mode}. */
		public int reachRadius(NavTask.Mode mode) {
			return mode == NavTask.Mode.ELYTRA ? elytraReachRadius : lookReachRadius;
		}
	}

	/** I messaggi del follower; in gioco li mostra {@code Navigation}. Main thread. */
	public interface Feedback {
		/** Un goal nuovo accodato al posto del precedente (solo log). */
		void newGoal(NavTask task, GoalSelector.Goal goal, String navigatorStatus);

		/** Il follower si è fermato ({@link Stop}); la sua azione non è più in coda. */
		void stopped(Stop reason);

		/**
		 * Il navigatore ha detto finito il goal corrente di {@code task} e l'azione non è più in coda (WP-157, le
		 * statistiche): non per i goal abbandonati dal watchdog. Una volta per azione.
		 */
		default void goalReached(NavTask task) {
		}

		/** Il watchdog ha rinunciato a {@code goal} dopo {@code ticks} tick senza avvicinarsi. */
		void goalAbandoned(GoalSelector.Goal goal, int ticks);

		/**
		 * Nessun goal: trail finita. La navigazione è già in pausa e l'azione tolta (come <i>Finisci qui</i>): chi
		 * riceve il callback disconnette dal mondo.
		 */
		void trailEnded(NavTask task);

		/** Al calcolo del goal il registro non ha il warm-up (perso o corrotto): azione tolta e navigazione in pausa. */
		void warmupLost(NavTask task, int needed, int have);
	}

	/** Perché il follower si è fermato. */
	public enum Stop {
		/** L'azione del follower è uscita dalla coda da fuori: salta, annulla, svuota, rimuovi, runner. */
		REMOVED,
		/** In coda c'è un'altra azione: il follower ha tolto la sua e la coda prosegue. */
		OTHER_ACTION
	}

	/** I rifiuti di {@link #start}. */
	public enum StartError {
		/**
		 * Giocatore fuori da Overworld, Nether ed End (dimensione custom o nessun level). L'API pubblica lo dà anche con
		 * il giocatore nell'End (WP-92: il controllo sta in {@code NavigationApiImpl}, non qui).
		 */
		WRONG_DIM,
		/**
		 * Dal menu (WP-92): il punto cliccato non è nella vista della dimensione del giocatore (vista End con il giocatore
		 * in Overworld o nel Nether, o viste Overworld, Nether e overlay con il giocatore nell'End). Lo dà
		 * {@code Navigation.tryStartFollow} prima di {@link #start}, con la regola di {@code NavActions.followPoint}.
		 */
		WRONG_VIEW,
		/** Senza punto (API): la coda della dimensione del giocatore non è vuota. */
		QUEUE_NOT_EMPTY,
		/** Con il punto (menu, WP-58): nella coda della dimensione del giocatore c'è già un'azione del follower. */
		ALREADY_FOLLOWING,
		/** Il registro della dimensione non è ancora caricato. */
		NOT_LOADED,
		/** Meno chunk della trail del warm-up ({@link Start#needed}, {@link Start#have}). */
		WARMUP,
		/** Il navigatore non ha un goal: nessuna trail vicina. */
		NO_TRAIL
	}

	/**
	 * L'esito di {@link #start}.
	 *
	 * @param task     l'azione accodata; {@code null} con un errore
	 * @param queue    la coda dell'azione; {@code null} con un errore
	 * @param position la posizione dell'azione nella coda, da 1
	 * @param error    il rifiuto; {@code null} se l'azione è accodata
	 * @param needed   con {@link StartError#WARMUP}: i chunk della trail che servono
	 * @param have     con {@link StartError#WARMUP}: i chunk della trail nel registro
	 */
	public record Start(@Nullable NavTask task, @Nullable NavQueue queue, int position, @Nullable StartError error,
			int needed, int have) {
		/** Un rifiuto, senza azione. */
		public static Start error(StartError e) {
			return new Start(null, null, 0, e, 0, 0);
		}
	}

	/**
	 * Lo stato per {@code /teoemap follow status}.
	 *
	 * @param task         l'azione seguita; {@code null} se il follower è fermo
	 * @param dim          la sua dimensione
	 * @param goal         il goal corrente in chunk
	 * @param abandoned    i goal esclusi dal watchdog
	 * @param candidates   i candidati della frontiera dell'ultimo calcolo
	 * @param noProgress   i tick senza avvicinarsi al goal
	 */
	public record Status(String navigator, String navigatorStatus, @Nullable UUID task, @Nullable DimKey dim,
			GoalSelector.@Nullable Goal goal, int abandoned, int candidates, int noProgress) {
	}

	/**
	 * La direzione stimata della trail al calcolo del goal corrente dell'azione {@code task} (WP-58, per la freccia di
	 * {@code NavLayer}), o quella del navigatore se ne ha una (WP-89, Skeleton): versore in blocchi della dimensione,
	 * fisso fino al goal successivo.
	 */
	public record GoalDirection(UUID task, double dx, double dz) {
	}

	private final Feedback feedback;
	private final Function<String, String> label;
	private final NavContext ctx = new NavContext();
	private final LongOpenHashSet abandoned = new LongOpenHashSet();

	private FollowNavigatorType navigatorType = FollowNavigatorType.PREDICTIVE;
	private TrailNavigator navigator = navigatorType.create();

	private @Nullable UUID trackedTask;
	private @Nullable DimKey trackedDim;
	/** Il goal dell'azione seguita, in chunk. */
	private GoalSelector.@Nullable Goal currentGoal;
	/** {@code true} se {@link #currentGoal} è del navigatore e si raggiunge con il raggio ridotto (WP-58). */
	private boolean currentReduced;
	/** La direzione della trail al calcolo di {@link #currentGoal}; {@code null} per un goal non del navigatore. */
	private @Nullable GoalDirection currentDirection;

	private double bestDistanceToGoal = Double.MAX_VALUE;
	private int ticksWithoutProgress;
	private long tickCounter;

	/**
	 * @param label l'etichetta delle azioni dal nome del navigatore ("Trail follower (Predictive, Vecchi)")
	 */
	public TrailFollower(Feedback feedback, Function<String, String> label) {
		this.feedback = Objects.requireNonNull(feedback, "feedback");
		this.label = Objects.requireNonNull(label, "label");
	}

	/** Il centro del chunk del goal, in blocchi della dimensione: quello che si accoda. */
	public static BlockXZ goalBlock(GoalSelector.Goal goal) {
		return new BlockXZ(goal.chunkX() * 16 + 8, goal.chunkZ() * 16 + 8);
	}

	/** Il goal del punto cliccato {@code point} (blocchi della dimensione): il suo chunk. */
	public static GoalSelector.Goal pointGoal(BlockXZ point) {
		return new GoalSelector.Goal(point.x() >> 4, point.z() >> 4, 0, 0);
	}

	/** {@code true} se l'azione è del trail follower. */
	public static boolean isFollow(@Nullable NavTask task) {
		return task != null && task.kind() == NavTask.Kind.TRAIL_FOLLOW;
	}

	// ------------------------------------------------------------------ avvio

	/**
	 * L'avvio senza punto (l'API pubblica, {@code NavigationApi.followTrail}): il primo goal lo calcola il navigatore
	 * ({@link #start(NavQueues, DimKey, double, double, TrailChunkLog, Settings, BlockXZ)} senza punto).
	 */
	public Start start(NavQueues queues, @Nullable DimKey playerDim, double x, double z, @Nullable TrailChunkLog log,
			Settings s) {
		return start(queues, playerDim, x, z, log, s, null);
	}

	/**
	 * Il rifiuto di {@link #start} con un punto, nella coda {@code q} della dimensione del giocatore (anche per
	 * l'ologramma del Goal Manager, WP-144); {@code null} se si può accodare.
	 */
	public static @Nullable StartError pointError(NavQueue q, boolean logLoaded) {
		if (q.tasks().stream().anyMatch(TrailFollower::isFollow)) {
			return StartError.ALREADY_FOLLOWING;
		}
		return logLoaded ? null : StartError.NOT_LOADED;
	}

	/**
	 * <i>Segui la trail</i>, nella coda della dimensione del giocatore. Rifiuti: dimensione senza registro, registro non
	 * caricato ({@code log == null}). Con {@code point} (la voce del menu, dopo il WP-47 su richiesta dell'operatore) il
	 * primo goal è il centro del chunk del punto cliccato, senza calcoli: il navigatore calcola il successivo al suo
	 * arrivo, come per un goal ripreso dopo un riavvio (il warm-up si controlla lì); dal WP-58 l'azione si accoda
	 * <b>in fondo</b> anche a una coda non vuota (rifiuto se c'è già un {@code TRAIL_FOLLOW}) e aspetta di arrivare in
	 * testa. Senza punto (l'API) solo con la coda vuota e il primo goal lo calcola il navigatore: rifiuti anche per
	 * warm-up non raggiunto e nessun goal. Accoda un'azione {@code TRAIL_FOLLOW} nella modalità della dimensione
	 * ({@link NavActions#modeFor}) e la segue.
	 *
	 * @param log   il registro della dimensione del giocatore, {@code null} se non è ancora caricato
	 * @param point il punto cliccato, in blocchi della dimensione del giocatore; {@code null} dall'API
	 */
	public Start start(NavQueues queues, @Nullable DimKey playerDim, double x, double z, @Nullable TrailChunkLog log,
			Settings s, @Nullable BlockXZ point) {
		NavQueue q = TrailLogs.tracks(playerDim) ? queues.get(playerDim) : null;
		if (q == null) {
			return Start.error(StartError.WRONG_DIM);
		}
		if (point == null && !q.isEmpty()) {
			return Start.error(StartError.QUEUE_NOT_EMPTY);
		}
		StartError pointError = point == null ? null : pointError(q, log != null);
		if (pointError != null) {
			return Start.error(pointError);
		}
		if (log == null) {
			return Start.error(StartError.NOT_LOADED);
		}
		forget();
		rebuild(s.navigator());
		NavTask.Mode mode = NavActions.modeFor(playerDim);
		if (point != null) {
			// Goal del giocatore: il navigatore resta azzerato e lo vede come un goal non suo (arrivo nel raggio).
			GoalSelector.Goal goal = pointGoal(point);
			NavTask task = task(playerDim, mode, goal);
			int position = q.enqueue(task);
			track(task, playerDim, goal);
			feedback.newGoal(task, goal, "goal scelto dal giocatore");
			return new Start(task, q, position, null, 0, 0);
		}
		// Senza punto la coda è vuota: l'azione è subito in testa.
		updateContext(log, mode, x, z, s);
		int needed = navigator.warmupChunks(ctx);
		int have = log.size(s.trail());
		if (have < needed) {
			return new Start(null, null, 0, StartError.WARMUP, needed, have);
		}
		GoalSelector.Goal goal = navigator.nextGoal(ctx);
		if (goal == null) {
			navigator.reset();
			return Start.error(StartError.NO_TRAIL);
		}
		NavTask task = task(playerDim, mode, goal);
		int position = q.enqueue(task);
		track(task, playerDim, goal);
		computed(task);
		feedback.newGoal(task, goal, navigator.status());
		return new Start(task, q, position, null, 0, 0);
	}

	// ------------------------------------------------------------------ tick

	/**
	 * Un tick, <b>prima</b> di {@code NavRunner.tick}. Sempre, anche in pausa o con il cancello chiuso: in tutte le code
	 * toglie le azioni {@code TRAIL_FOLLOW} che non sono le ultime della loro coda (WP-58) e riconosce l'azione seguita
	 * tolta da fuori. Lavora solo con la navigazione attiva, {@code gateOpen} (il cancello del runner si aprirebbe in
	 * questo tick) e un'azione {@code TRAIL_FOLLOW} in testa alla coda della dimensione del giocatore: finché l'azione
	 * aspetta dietro le altre non calcola goal né fa il watchdog.
	 *
	 * @param log il registro della dimensione del giocatore, {@code null} se non è ancora caricato (il follower aspetta)
	 */
	public void tick(NavQueues queues, @Nullable DimKey playerDim, boolean gateOpen, double x, double z,
			@Nullable TrailChunkLog log, Settings s) {
		for (NavQueue tq : queues.all()) {
			dropIfNotLast(tq);
		}
		if (trackedTask != null) {
			NavQueue tq = queues.get(trackedDim);
			if (tq == null || tq.get(trackedTask) == null) {
				forget();
				feedback.stopped(Stop.REMOVED);
			}
		}
		if (!queues.isRunning() || !gateOpen || !TrailLogs.tracks(playerDim)) {
			return;
		}
		NavQueue q = queues.get(playerDim);
		NavTask head = q == null ? null : q.head();
		if (!isFollow(head)) {
			// Nessun follower, o in attesa dietro le altre azioni. WP-144: un'azione può essere inserita prima di quella già
			// seguita, e allora il giocatore si allontana dal suo goal: il watchdog riparte quando torna in testa.
			resetProgress();
			return;
		}
		if (log == null) {
			return;
		}
		if (!head.id().equals(trackedTask)) {
			adopt(head, playerDim, s);
		} else if (navigatorType != s.navigator()) {
			rebuild(s.navigator()); // opzione cambiata: navigatore nuovo, il goal resta (come una ripresa)
			currentReduced = false; // non è più un goal del navigatore: raggio pieno
		}
		updateContext(log, head.mode(), x, z, s);
		navigator.onTick(ctx);
		GoalSelector.Goal current = Objects.requireNonNull(currentGoal);
		boolean next;
		boolean reached = navigator.isGoalReached(ctx, current);
		if (reached) {
			next = true;
			abandoned.clear(); // goal finished cleanly, previous dead ends no longer matter
		} else if (head.mode() == NavTask.Mode.ELYTRA) {
			int dx = ctx.playerChunkX - current.chunkX();
			int dz = ctx.playerChunkZ - current.chunkZ();
			next = handleProgress(Math.sqrt(dx * dx + dz * dz));
		} else {
			next = false; // "guarda lì": vola il giocatore, nessun watchdog
		}
		if (next) {
			replace(queues, q, head, playerDim, log, s);
		}
		// Se il navigatore ha ridato lo stesso goal l'azione è ancora in coda: non è raggiunto, e potrà farlo il runner.
		if (reached && q.get(head.id()) == null) {
			feedback.goalReached(head);
		}
	}

	/**
	 * Il follower deve restare l'ultima azione della coda (WP-58): un {@code TRAIL_FOLLOW} con altre azioni dopo (del
	 * giocatore, di una mod, di una scansione) si toglie; la coda prosegue. Il messaggio arriva anche per un'azione che
	 * il follower non seguiva ancora (ripresa dopo un riavvio, in attesa dietro le altre), perché sparisce dalla coda.
	 */
	private void dropIfNotLast(NavQueue q) {
		List<NavTask> tasks = q.tasks();
		for (int i = 0; i < tasks.size() - 1; i++) {
			NavTask t = tasks.get(i);
			if (!isFollow(t)) {
				continue;
			}
			q.cancelTask(t.id());
			if (t.id().equals(trackedTask)) {
				forget();
			}
			feedback.stopped(Stop.OTHER_ACTION);
		}
	}

	/** Calcola il goal successivo e lo mette al posto di {@code head}, oppure ferma il follower. */
	private void replace(NavQueues queues, NavQueue q, NavTask head, DimKey dim, TrailChunkLog log, Settings s) {
		int needed = navigator.warmupChunks(ctx);
		int have = log.size(s.trail());
		if (have < needed) {
			queues.pause();
			q.cancelTask(head.id());
			forget();
			feedback.warmupLost(head, needed, have);
			return;
		}
		GoalSelector.Goal goal = navigator.nextGoal(ctx);
		if (goal == null) {
			// No candidate at all — trail ended or area fully explored. Pausa prima di togliere l'azione.
			queues.pause();
			q.cancelTask(head.id());
			forget();
			feedback.trailEnded(head);
			return;
		}
		// The navigator is allowed to fall back past the exclusion set when it would
		// otherwise have nothing; if it did, the exclusions have outlived their use.
		if (abandoned.contains(TrailChunkLog.pack(goal.chunkX(), goal.chunkZ()))) {
			abandoned.clear();
		}
		resetProgress();
		GoalSelector.Goal current = Objects.requireNonNull(currentGoal);
		if (goal.chunkX() == current.chunkX() && goal.chunkZ() == current.chunkZ()) {
			// Stesso goal: l'azione resta (nessuna scrittura né ripartenza del pilota); raggio e freccia sono del calcolo nuovo.
			currentGoal = goal;
			computed(head);
			return;
		}
		// WP-74: il goal nuovo tiene il colore dell'azione che sostituisce (la freccia non cambia colore).
		NavTask task = task(dim, head.mode(), goal).withColor(head.color());
		q.enqueue(task);
		q.cancelTask(head.id());
		track(task, dim, goal);
		computed(task);
		feedback.newGoal(task, goal, navigator.status());
	}

	/**
	 * Dopo un goal calcolato dal navigatore per {@code task} (WP-58): il raggio ridotto e la direzione, fissa fino al
	 * goal successivo: quella del navigatore ({@link TrailNavigator#goalDirection}, WP-89) o, se non ne ha una, quella
	 * della trail del registro di questo momento ({@code computeDirection}, già memorizzata nel registro dal calcolo
	 * del goal).
	 */
	private void computed(NavTask task) {
		currentReduced = navigator.reducedReach();
		double[] dir = navigator.goalDirection();
		if (dir == null) {
			dir = GoalSelector.computeDirection(ctx.log, ctx.trailType, ctx.directionWindow);
		}
		currentDirection = dir == null ? null : new GoalDirection(task.id(), dir[0], dir[1]);
	}

	/**
	 * Watch progress towards the current goal and give up when it stops (portato da {@code handleProgress}, senza il
	 * nuovo invio dopo {@code stall-timeout}: i nuovi tentativi li fa già {@code ElytraDriver}).
	 *
	 * @return true if the goal should be abandoned and a new one picked
	 */
	private boolean handleProgress(double distanceToGoal) {
		if (distanceToGoal < bestDistanceToGoal - PROGRESS_EPSILON) {
			bestDistanceToGoal = distanceToGoal;
			ticksWithoutProgress = 0;
			return false;
		}

		ticksWithoutProgress++;

		if (ticksWithoutProgress >= ABANDON_TIMEOUT_TICKS) {
			GoalSelector.Goal goal = Objects.requireNonNull(currentGoal);
			feedback.goalAbandoned(goal, ticksWithoutProgress);
			rememberAbandonedGoal(goal);
			return true;
		}

		return false;
	}

	/**
	 * Keep a bounded list of goals we couldn't reach so the scorer doesn't hand back the same dead end on the very next
	 * selection.
	 */
	private void rememberAbandonedGoal(GoalSelector.Goal goal) {
		if (abandoned.size() >= MAX_ABANDONED_GOALS) {
			abandoned.clear();
		}

		abandoned.add(TrailChunkLog.pack(goal.chunkX(), goal.chunkZ()));

		// Excluding the position is enough for strategies that pick from a candidate set, but
		// one that derives its goal from a fit would recompute the same point next call.
		navigator.onGoalAbandoned(goal);
	}

	private void resetProgress() {
		bestDistanceToGoal = Double.MAX_VALUE;
		ticksWithoutProgress = 0;
	}

	// ------------------------------------------------------------------ stato

	/** L'azione seguita; {@code null} se il follower è fermo. */
	public @Nullable UUID trackedTask() {
		return trackedTask;
	}

	/**
	 * La direzione della trail stimata al calcolo del goal corrente dell'azione seguita (WP-58), o quella del
	 * navigatore (WP-89), per la freccia sulla mappa; {@code null} senza azione seguita o per un goal non calcolato dal navigatore (punto cliccato, azione
	 * adottata) o senza una stima. Main thread (nel client anche il render thread).
	 */
	public @Nullable GoalDirection goalDirection() {
		return currentDirection;
	}

	/**
	 * Il raggio di arrivo del runner per {@code task} (WP-58): per l'azione seguita con un goal a raggio ridotto
	 * {@link #reducedRadius}{@code (modeRadius)}, altrimenti {@code modeRadius}. Così il runner non chiude il goal prima
	 * del follower.
	 *
	 * @param modeRadius il raggio della modalità dell'azione, dalla config
	 */
	public int reachRadius(NavTask task, int modeRadius) {
		return currentReduced && task.id().equals(trackedTask) ? reducedRadius(modeRadius) : modeRadius;
	}

	/** Il raggio ridotto: {@link #FALLBACK_REACH_FRACTION} di {@code radius}, per difetto. */
	public static int reducedRadius(int radius) {
		return (int) Math.floor(radius * FALLBACK_REACH_FRACTION);
	}

	/** Lo stato per {@code /teoemap follow status}. */
	public Status status() {
		return new Status(navigator.name(), navigator.status(), trackedTask, trackedDim, currentGoal, abandoned.size(),
				navigator.debugCandidates().size(), ticksWithoutProgress);
	}

	/** Fine della sessione: il follower dimentica l'azione (la ritrova, se c'è, alla ripresa). */
	public void reset() {
		forget();
	}

	/** Una testa {@code TRAIL_FOLLOW} che il follower non seguiva: navigatore azzerato, il goal salvato resta. */
	private void adopt(NavTask head, DimKey dim, Settings s) {
		forget();
		rebuild(s.navigator());
		BlockXZ g = Objects.requireNonNull(head.currentGoal());
		track(head, dim, new GoalSelector.Goal(g.x() >> 4, g.z() >> 4, 0, 0));
	}

	/** Segue {@code task} con il goal {@code goal}, per ora non del navigatore (raggio pieno, nessuna direzione). */
	private void track(NavTask task, DimKey dim, GoalSelector.Goal goal) {
		trackedTask = task.id();
		trackedDim = dim;
		currentGoal = goal;
		currentReduced = false;
		currentDirection = null;
		resetProgress();
	}

	/** Il follower si ferma: nessuna azione seguita, navigatore azzerato, nessun goal escluso. */
	private void forget() {
		trackedTask = null;
		trackedDim = null;
		currentGoal = null;
		currentReduced = false;
		currentDirection = null;
		navigator.reset();
		abandoned.clear();
		resetProgress();
		tickCounter = 0;
	}

	private void rebuild(FollowNavigatorType type) {
		navigatorType = type;
		navigator = type.create();
		navigator.reset();
	}

	private NavTask task(DimKey dim, NavTask.Mode mode, GoalSelector.Goal goal) {
		return NavTask.create(NavTask.Kind.TRAIL_FOLLOW, dim, mode, label.apply(navigator.name()),
				List.of(goalBlock(goal)));
	}

	/** Il contesto dei navigatori, aggiornato a ogni tick; solo per i test (da trattare in sola lettura). */
	NavContext context() {
		return ctx;
	}

	/** Refresh the navigator's view of the world. Cheap enough to run every tick. */
	private void updateContext(TrailChunkLog log, NavTask.Mode mode, double x, double z, Settings s) {
		ctx.log = log;
		ctx.trailType = s.trail();
		ctx.playerX = x;
		ctx.playerZ = z;
		ctx.playerChunkX = (int) Math.floor(x) >> 4;
		ctx.playerChunkZ = (int) Math.floor(z) >> 4;
		ctx.tick = tickCounter++;
		ctx.directionWindow = s.directionWindow();
		ctx.w1 = s.recencyWeight();
		ctx.w2 = s.directionWeight();
		ctx.w3 = s.avoidWeight();
		ctx.minGoalDistance = MIN_GOAL_DISTANCE;
		ctx.maxGoalDistance = MAX_GOAL_DISTANCE;
		int radius = s.reachRadius(mode);
		ctx.reachRadius = currentReduced ? reducedRadius(radius) : radius;
		ctx.viewRadius = s.viewRadius();
		ctx.skeletonGoalMargin = s.skeletonGoalMargin();
		ctx.skeletonTurnTolerance = s.skeletonTurnTolerance();
		ctx.excludedGoals = abandoned;
		NavContext.Prediction p = ctx.prediction;
		p.projectionDistance = s.predictDistance();
		p.hopWeight = s.hopWeight();
		p.reachFraction = PREDICT_REACH_FRACTION;
		p.minNewChunks = PREDICT_NEW_CHUNKS;
		p.fallbackSteps = PREDICT_FALLBACK_STEPS;
	}
}
