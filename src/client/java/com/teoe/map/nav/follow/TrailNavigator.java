package com.teoe.map.nav.follow;

import java.util.Collections;
import java.util.List;

import org.jetbrains.annotations.Nullable;

/**
 * Pluggable goal-generation strategy for {@link TrailFollower}.
 * <p>
 * Portato dal prototipo dell'operatore ({@code docs/reference/trailfollower/TrailNavigator.java}), senza
 * {@code HeadingNavigator} (WP-47: solo Frontier e Predictive). Commenti portati in inglese, nuovi in italiano.
 *
 * <p>Everything about <em>where the bot should go next</em> lives behind this interface, and nothing behind it may
 * touch the pilot, rotation, persistence or settings. The follower owns movement execution (the nav queue) and the
 * abandon watchdog; the navigator only answers two questions.
 *
 * <h2>isGoalReached is really "should I pick a new goal"</h2>
 * The two strategies disagree about what a goal <em>is</em>, so they must also disagree about when one is finished:
 * <ul>
 *   <li>{@link FrontierNavigator} treats a goal as a place to arrive at, so it is "reached" when the player is within
 *       the arrival radius of it (qui il raggio del runner, {@link NavContext#reachRadius}).</li>
 *   <li>{@link PredictiveNavigator} treats a goal as a point projected past the frontier, retired once most of the
 *       projection has been covered.</li>
 * </ul>
 * So the contract is: return true when the follower should call {@link #nextGoal}. Arrival is one reason among
 * several, not the definition.
 */
public interface TrailNavigator {

	/**
	 * How many chunks of the trail category must be cached before the module starts asking for goals. A direction over
	 * a long window is meaningless on a handful of points, so that is the default.
	 */
	default int warmupChunks(NavContext ctx) {
		return ctx.directionWindow;
	}

	/** Human readable name, used in chat output. */
	String name();

	/**
	 * Choose the next goal.
	 *
	 * @return the goal, or null if this strategy has nothing to offer — the follower treats that as "trail ended" and
	 *         applies the disconnect fallback
	 */
	GoalSelector.@Nullable Goal nextGoal(NavContext ctx);

	/**
	 * Whether the follower should replace {@code current} with a freshly selected goal. See the class javadoc — this is
	 * a "goal is finished" test, not strictly an arrival test.
	 *
	 * @param current the goal currently being flown to, never null
	 */
	boolean isGoalReached(NavContext ctx, GoalSelector.Goal current);

	/**
	 * {@code true} se l'ultimo goal restituito da {@link #nextGoal} si raggiunge con il raggio ridotto
	 * ({@link TrailFollower#FALLBACK_REACH_FRACTION} del raggio del runner, WP-58): Predictive dopo una previsione
	 * fallita, perché il goal è il candidato e conviene avvicinarsi di più prima del successivo. Vale solo per un goal
	 * del navigatore: il follower usa sempre il raggio pieno per un goal non suo (punto cliccato, azione adottata).
	 * Dopo {@link #reset} è {@code false}.
	 */
	default boolean reducedReach() {
		return false;
	}

	/**
	 * La direzione dell'ultimo goal restituito da {@link #nextGoal} (WP-89, per la freccia del goal): versore in
	 * blocchi della dimensione; {@code null} (il default) se il navigatore non ne ha una sua e il follower usa la stima
	 * della trail ({@link GoalSelector#computeDirection}). Skeleton dà la direzione con cui ha proiettato il goal.
	 */
	default double @Nullable [] goalDirection() {
		return null;
	}

	/** Per-tick bookkeeping, called before {@link #isGoalReached} every tick the follower runs. */
	default void onTick(NavContext ctx) {
	}

	/**
	 * The follower's watchdog gave up on {@code goal} after a long stretch without progress.
	 *
	 * <p>Strategies that <em>derive</em> a goal rather than pick one from a list need this: re-deriving from an
	 * unchanged trail estimate would hand back the same unreachable point forever. Strategies that select from a
	 * candidate set can ignore it, since the follower already excludes abandoned positions for them.
	 */
	default void onGoalAbandoned(GoalSelector.Goal goal) {
	}

	/** Drop all accumulated state. Called when the follower starts or resumes. */
	default void reset() {
	}

	/** The frontier candidates of the last selection (per {@code /teoemap follow status}). */
	default List<GoalSelector.Candidate> debugCandidates() {
		return Collections.emptyList();
	}

	/** One-line strategy state for chat/debug output. */
	default String status() {
		return "";
	}
}
