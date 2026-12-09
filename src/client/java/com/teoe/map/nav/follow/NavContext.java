package com.teoe.map.nav.follow;

import com.teoe.map.config.TeoeMapConfig;

import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;

/**
 * Everything a {@link TrailNavigator} is allowed to see: the chunk log, where the player is, and the tuning values
 * behind the follower's settings.
 * <p>
 * Portato dal prototipo dell'operatore ({@code NavContext.java}) senza la parte {@code Heading} e senza lo yaw
 * (servivano solo a {@code HeadingNavigator}). Il raggio di arrivo è quello del runner, in blocchi
 * ({@link #reachRadius}), al posto di {@code goalReachDistance} in chunk; {@code pcaWindow} diventa
 * {@link #directionWindow} (sorgenti della direzione con i 5 gradi).
 *
 * <p>Deliberately a plain mutable holder that the follower refreshes in place each tick rather than a fresh object
 * per call — {@code isGoalReached} runs every tick and should not allocate. Navigators must treat it as read-only.
 */
public final class NavContext {

	// ---- World ----

	public TrailChunkLog log;
	public GoalSelector.TrailType trailType = GoalSelector.TrailType.OLD;

	// ---- Player ----

	public int playerChunkX;
	public int playerChunkZ;
	/** Block coordinates, for strategies that work in block space rather than on the chunk grid. */
	public double playerX;
	public double playerZ;
	/** Monotonic tick counter since the follower started. */
	public long tick;

	// ---- Shared tuning ----

	/** Gli ultimi chunk della trail usati come sorgenti della direzione ({@code navFollowDirectionWindow}). */
	public int directionWindow = 256;
	public double w1 = 1.0;
	public double w2 = 1.5;
	public double w3 = 0.5;
	public int minGoalDistance = TrailFollower.MIN_GOAL_DISTANCE;
	public int maxGoalDistance = TrailFollower.MAX_GOAL_DISTANCE;
	/** Il raggio di arrivo del runner per la modalità della coda, in blocchi (distanza orizzontale). */
	public int reachRadius = 80;
	/**
	 * La vista del giocatore in chunk (WP-89): in gioco la render distance effettiva, {@code min(client, server)};
	 * {@code 0} = non nota. La usa {@link SkeletonNavigator} per tenere i goal oltre la vista.
	 */
	public int viewRadius;
	/**
	 * Skeleton (WP-90, {@code navFollowSkeletonGoalMargin}): blocchi oltre la distanza minima (vista e raggio d'arrivo)
	 * a cui {@link SkeletonNavigator} mette il goal. Lo legge a ogni goal: un cambio vale dal goal successivo.
	 */
	public int skeletonGoalMargin = TeoeMapConfig.DEFAULT_NAV_FOLLOW_SKELETON_GOAL_MARGIN;
	/**
	 * Skeleton (WP-90): gradi di scarto della direzione voluta da quella del goal oltre cui {@link SkeletonNavigator}
	 * rinnova il goal nei tick di analisi. Per difetto il valore del simulatore; la mod passa sempre
	 * {@link SkeletonNavigator#NO_RESTEER} (WP-106: re-steering spento, non più un'opzione della config).
	 */
	public int skeletonTurnTolerance = SkeletonNavigator.DEFAULT_TURN_TOLERANCE;
	/** Goals the follower gave up on; strategies should avoid handing them back immediately. */
	public LongSet excludedGoals = LongSets.EMPTY_SET;

	// ---- Prediction tuning ----

	public final Prediction prediction = new Prediction();

	/**
	 * Tuning specific to {@link PredictiveNavigator}. The projection is in blocks because it is measured against the
	 * player's block position every tick; the chunk counter is in chunks because it counts log arrivals.
	 */
	public static final class Prediction {

		/**
		 * How far ahead of the winning frontier chunk, in blocks, the predicted goal sits. This is the whole point of
		 * the strategy: large enough that the goal lands in unloaded terrain, small enough that the direction estimate
		 * is still valid when we get there.
		 */
		public double projectionDistance = 300.0;

		/**
		 * Fraction of the candidate → goal distance the player must close before the goal retires. Measured from the
		 * candidate rather than the player so the threshold does not change with how far behind the player was when
		 * the goal was issued.
		 */
		public double reachFraction = TrailFollower.PREDICT_REACH_FRACTION;

		/**
		 * New trail chunks required since the goal was issued before another prediction is allowed. Below this the
		 * next goal is the candidate itself, because predicting again would extrapolate from evidence that has not
		 * changed.
		 */
		public int minNewChunks = TrailFollower.PREDICT_NEW_CHUNKS;

		/**
		 * How many goals it takes to walk back from a failed prediction to the candidate chunk. 1 goes there
		 * immediately; higher values bisect the gap between the candidate and the point that failed once per step,
		 * reaching the candidate on the last one.
		 */
		public int fallbackSteps = TrailFollower.PREDICT_FALLBACK_STEPS;

		/**
		 * Peso della direzione del salto tra candidati nella media con la direzione della trail ({@code
		 * navFollowHopWeight}, WP-47): 0,5 = punto medio del prototipo, 0 = solo la direzione della trail, 1 = solo il
		 * salto.
		 */
		public double hopWeight = 0.5;
	}

	/**
	 * {@code true} se il giocatore è nel raggio del runner dal goal del chunk {@code (chunkX, chunkZ)}: il goal è il
	 * centro del chunk ({@link TrailFollower#goalBlock}) e la distanza è quella orizzontale di {@code NavRunner.reached}
	 * (dal centro del blocco, raggio escluso). Così il follower vede finito un goal al più tardi quando lo vedrebbe il
	 * runner.
	 */
	public boolean arrived(int chunkX, int chunkZ) {
		double dx = chunkX * 16 + 8 + 0.5 - playerX;
		double dz = chunkZ * 16 + 8 + 0.5 - playerZ;
		return Math.hypot(dx, dz) < reachRadius;
	}

	/** The constraint set implied by the current settings. */
	public GoalSelector.Constraints constraints() {
		return new GoalSelector.Constraints(minGoalDistance, maxGoalDistance, excludedGoals);
	}
}
