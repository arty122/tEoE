package com.teoe.map.nav.follow;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Trail navigator that aims past the frontier instead of at it.
 * <p>
 * Portato dal prototipo dell'operatore ({@code PredictiveNavigator.java}) con lo stesso risultato, salvo la direzione
 * ({@link GoalSelector#computeDirection} al posto della PCA) e l'arrivo, che usa il raggio del runner
 * ({@link NavContext#arrived}) al posto di {@code goal-reach-distance}. La chiusura al 60% della proiezione resta e di
 * solito scatta prima.
 *
 * <p>{@link FrontierNavigator} can only ever pick a chunk it has already seen, and since the log only grows, that
 * chunk sits roughly one view-distance ahead — so it produces short hops and constant goal churn. This strategy keeps
 * Frontier's scoring (it is the best available evidence of where the trail currently ends) but treats the winning
 * chunk as a waypoint rather than a destination, and projects the goal past it into chunks that have not loaded yet.
 * The elytra pathfinder predicts unloaded terrain from the seed, so a goal out there is still pathable.
 *
 * <h2>Where the goal comes from</h2>
 * Two independent estimates of the trail direction are averaged:
 * <ul>
 *   <li><b>Direction</b> over the last {@code navFollowDirectionWindow} trail chunks — long memory, smooth, slow to
 *       notice a bend.</li>
 *   <li><b>Candidate hop</b> — the step from the frontier chunk that produced the previous goal to the one that
 *       produced this goal. Short memory, reacts to bends immediately, noisy.</li>
 * </ul>
 * Each direction is projected {@code navFollowPredictDistance} blocks out from the current candidate, giving points A
 * (hop) and B (direction); the goal is their midpoint (dal WP-47 la media è pesata: {@code navFollowHopWeight} su A,
 * il resto su B; 0,5 = il punto medio del prototipo, 0 = solo la direzione, senza il salto). On the very first goal
 * there is no previous candidate, so only
 * B exists and the goal is B itself. If the two estimates point more than 90° apart there is no direction worth
 * extrapolating along at all, so the goal drops to the candidate chunk — the same behaviour as the
 * not-enough-new-chunks case below.
 *
 * <h2>When a goal is finished</h2>
 * A projected point is not meant to be arrived at, so arrival is not the test. The goal retires once the player has
 * closed {@link TrailFollower#PREDICT_REACH_FRACTION} of the distance the goal was projected over (candidate → goal,
 * not player → goal, so the threshold does not depend on how far behind the player happened to be when it was issued).
 * At that moment the trail must also have produced {@link TrailFollower#PREDICT_NEW_CHUNKS} new chunks, otherwise the
 * prediction that follows would be built on exactly the same evidence as the one just finished.
 *
 * <h2>Backing off</h2>
 * When that new-chunk test fails the strategy walks back towards known ground over
 * {@link TrailFollower#PREDICT_FALLBACK_STEPS} goals. The last step is always the current candidate itself — plain
 * {@link FrontierNavigator} behaviour — and the strategy stays there until enough new trail arrives to predict from
 * again. With the default of 1 that is the only step, so a failed prediction goes straight to the candidate. Higher
 * values first aim halfway between the current candidate and the point that just failed, halving the remaining gap on
 * each further failure, so the bot gives up on its prediction gradually instead of all at once.
 * Dal WP-58 i goal della scala si raggiungono con il raggio ridotto ({@link #reducedReach}, metà del raggio del
 * runner): il bot si avvicina di più al candidato prima del goal successivo.
 */
public final class PredictiveNavigator implements TrailNavigator {

	/** Shortest projection we will hand out, so a low setting never puts the goal underfoot. */
	private static final double MIN_PROJECTION = 16.0;

	/**
	 * Confidence multiplier for a goal derived from the direction alone. Two estimates that agree are better evidence
	 * than one, so a single-estimate goal gets a lower quality than one both directions voted for.
	 */
	private static final double SINGLE_ESTIMATE_CONFIDENCE = 0.75;

	/** Candidate selection is exactly Frontier's, reused rather than re-derived. */
	private final FrontierNavigator frontier = new FrontierNavigator();

	// ---- Candidate history ----

	private boolean hasCandidate;
	private int candidateX, candidateZ;
	private boolean hasPreviousCandidate;
	private int previousCandidateX, previousCandidateZ;

	// ---- Current goal ----

	private boolean hasGoal;
	private int goalChunkX, goalChunkZ;
	/** Block-space centre of the goal chunk — what the follower actually flies to. */
	private double goalX, goalZ;
	/** Candidate → goal distance in blocks when the goal was issued; the progress yardstick. */
	private double baselineDistance;
	/** Trail queues' total-add counter when the goal was issued (con due code, la somma). */
	private int trailCountAtIssue;

	/**
	 * How far down the back-off ladder we are: 0 while predictions are working, then one rung per goal that retired
	 * without new trail. Cleared by the first goal that does bring new chunks.
	 */
	private int fallbackStep;
	/**
	 * L'ultimo goal è un gradino della scala ({@code fallbackStep > 0}, WP-58): si raggiunge con il raggio ridotto
	 * ({@link #reducedReach}). Non lo è il candidato scelto perché {@link #project} non ha un punto.
	 */
	private boolean reducedReach;
	private GoalKind lastGoalKind = GoalKind.CANDIDATE;
	/** Agreement between the two direction estimates, [0, 1]. Feeds the goal's quality. */
	private double agreement = SINGLE_ESTIMATE_CONFIDENCE;

	/** Where the current goal came from. Debug output only. */
	private enum GoalKind {
		/** Projected past the candidate along the trail direction. */
		PREDICTED,
		/** A rung of the back-off ladder: between the candidate and the point that failed. */
		BACKED_OFF,
		/** The candidate chunk itself. */
		CANDIDATE
	}

	@Override
	public String name() {
		return "Predictive";
	}

	@Override
	public void reset() {
		hasCandidate = false;
		hasPreviousCandidate = false;
		hasGoal = false;
		baselineDistance = 0;
		trailCountAtIssue = 0;
		fallbackStep = 0;
		reducedReach = false;
		lastGoalKind = GoalKind.CANDIDATE;
		agreement = SINGLE_ESTIMATE_CONFIDENCE;
	}

	@Override
	public boolean reducedReach() {
		return reducedReach;
	}

	// ---- Goal generation ----

	@Override
	public GoalSelector.@Nullable Goal nextGoal(NavContext ctx) {
		GoalSelector.Goal candidate = frontier.nextGoal(ctx);
		if (candidate == null) {
			return null;
		}

		// The point that just failed, captured before issue() overwrites it.
		boolean hadGoal = hasGoal;
		double failedX = goalX;
		double failedZ = goalZ;

		trackCandidate(candidate);

		double centreX = candidateX * 16 + 8.0;
		double centreZ = candidateZ * 16 + 8.0;

		// WP-58: dopo una previsione fallita (o una rinuncia del watchdog) ci si avvicina di più al goal.
		reducedReach = fallbackStep > 0;

		if (fallbackStep > 0) {
			// Last rung, or nothing to bisect against: aim at the candidate. It is an observed
			// chunk, so it carries its own quality unmodified.
			if (!hadGoal || fallbackStep >= Math.max(1, ctx.prediction.fallbackSteps)) {
				lastGoalKind = GoalKind.CANDIDATE;
				return issue(ctx, candidate, centreX, centreZ, candidate.quality());
			}

			// Halfway back from the failed point towards the candidate. Bisecting rather than
			// stepping a fixed distance means the ladder always lands on the candidate on its
			// last rung, whatever the projection distance was.
			lastGoalKind = GoalKind.BACKED_OFF;
			return issue(ctx, candidate,
					(centreX + failedX) / 2.0, (centreZ + failedZ) / 2.0,
					candidate.quality() * agreement);
		}

		double[] point = project(ctx);

		if (point == null) {
			// The direction has nothing to say yet, or the two directions contradict each other.
			lastGoalKind = GoalKind.CANDIDATE;
			return issue(ctx, candidate, centreX, centreZ, candidate.quality());
		}

		lastGoalKind = GoalKind.PREDICTED;

		return issue(ctx, candidate, point[0], point[1], candidate.quality() * agreement);
	}

	/** Remember which frontier chunk produced which goal — the hop between them is direction. */
	private void trackCandidate(GoalSelector.Goal candidate) {
		if (hasCandidate && (candidate.chunkX() != candidateX || candidate.chunkZ() != candidateZ)) {
			previousCandidateX = candidateX;
			previousCandidateZ = candidateZ;
			hasPreviousCandidate = true;
		}

		candidateX = candidate.chunkX();
		candidateZ = candidate.chunkZ();
		hasCandidate = true;
	}

	/**
	 * Project the goal point ahead of the current candidate.
	 *
	 * @return block-space {@code {x, z}}, or null when the trail direction is unknown or the two estimates disagree —
	 *         in both cases there is nothing to extrapolate along and the caller should aim at the candidate instead
	 */
	private double @Nullable [] project(NavContext ctx) {
		double[] dir = GoalSelector.computeDirection(ctx.log, ctx.trailType, ctx.directionWindow);
		if (dir == null) {
			return null;
		}

		double distance = Math.max(MIN_PROJECTION, ctx.prediction.projectionDistance);
		double originX = candidateX * 16 + 8.0;
		double originZ = candidateZ * 16 + 8.0;

		double bx = originX + dir[0] * distance;
		double bz = originZ + dir[1] * distance;

		double hopWeight = Math.max(0.0, Math.min(1.0, ctx.prediction.hopWeight));
		// Peso 0: solo la direzione, come senza un candidato precedente (il salto non conta nemmeno se opposto).
		double[] hop = hopWeight > 0 ? candidateHopDirection() : null;
		if (hop == null) {
			agreement = SINGLE_ESTIMATE_CONFIDENCE;
			return new double[]{bx, bz};
		}

		// Map the dot product from [-1, 1] to [0, 1], the same normalization the scorer uses for
		// direction alignment.
		double dot = hop[0] * dir[0] + hop[1] * dir[1];
		agreement = (dot + 1.0) / 2.0;

		// Opposed estimates: the two readings of the trail contradict each other, so neither is
		// worth extrapolating along. Give up on predicting this time round and let the caller
		// aim at the candidate itself.
		if (dot <= 0) {
			return null;
		}

		double ax = originX + hop[0] * distance;
		double az = originZ + hop[1] * distance;

		// Media pesata tra A e B (WP-47); con 0,5 è esattamente il punto medio del prototipo.
		return new double[]{ax * hopWeight + bx * (1.0 - hopWeight), az * hopWeight + bz * (1.0 - hopWeight)};
	}

	/** Unit direction from the previous candidate to the current one, or null if there is none. */
	private double @Nullable [] candidateHopDirection() {
		if (!hasPreviousCandidate) {
			return null;
		}

		double dx = candidateX - previousCandidateX;
		double dz = candidateZ - previousCandidateZ;
		double len = Math.sqrt(dx * dx + dz * dz);

		if (len < 1e-6) {
			return null;
		}

		return new double[]{dx / len, dz / len};
	}

	/** Quantize the point to a chunk, record what the progress test needs, and hand it over. */
	private GoalSelector.Goal issue(NavContext ctx, GoalSelector.Goal candidate,
			double x, double z, double quality) {
		goalChunkX = (int) Math.floor(x / 16.0);
		goalChunkZ = (int) Math.floor(z / 16.0);

		// The follower flies to the centre of the goal chunk, so measure against that rather than
		// the raw projected point.
		goalX = goalChunkX * 16 + 8.0;
		goalZ = goalChunkZ * 16 + 8.0;

		double dx = goalX - (candidateX * 16 + 8.0);
		double dz = goalZ - (candidateZ * 16 + 8.0);
		baselineDistance = Math.sqrt(dx * dx + dz * dz);

		trailCountAtIssue = trailChunksSeen(ctx);
		hasGoal = true;

		return new GoalSelector.Goal(goalChunkX, goalChunkZ, candidate.score(),
				Math.max(0.0, Math.min(1.0, quality)));
	}

	// ---- Goal completion ----

	@Override
	public boolean isGoalReached(NavContext ctx, GoalSelector.Goal current) {
		// A goal we did not issue (state was reset under us) has no baseline to measure against.
		if (!hasGoal || current.chunkX() != goalChunkX || current.chunkZ() != goalChunkZ) {
			return ctx.arrived(current.chunkX(), current.chunkZ());
		}

		if (!closedEnough(ctx)) {
			return false;
		}

		// The distance is covered. Whether the next goal may be another prediction depends on
		// how much the trail has told us since this one was issued: new chunks mean the
		// prediction was going somewhere, so the ladder resets; nothing new means another rung.
		int newChunks = trailChunksSeen(ctx) - trailCountAtIssue;

		if (newChunks >= ctx.prediction.minNewChunks) {
			fallbackStep = 0;
		} else {
			fallbackStep++;
		}

		return true;
	}

	/**
	 * Has the player closed the configured fraction of the projection?
	 *
	 * <p>Arrival is folded in for the cases the fraction cannot cover: a goal that landed on the candidate has a zero
	 * baseline, and a 100% setting would otherwise demand the exact block.
	 */
	private boolean closedEnough(NavContext ctx) {
		double dx = ctx.playerX - goalX;
		double dz = ctx.playerZ - goalZ;
		double fraction = Math.max(0.0, Math.min(1.0, ctx.prediction.reachFraction));
		double remaining = baselineDistance * (1.0 - fraction);

		return dx * dx + dz * dz <= remaining * remaining || ctx.arrived(goalChunkX, goalChunkZ);
	}

	private static int trailChunksSeen(NavContext ctx) {
		return ctx.log.totalAdded(ctx.trailType);
	}

	/**
	 * The watchdog gave up, which means the projected point was not reachable. Re-projecting from an unchanged trail
	 * would hand back the same point, so take a rung off the back-off ladder: a point nearer the candidate is both
	 * closer to known ground and more likely to be pathable.
	 */
	@Override
	public void onGoalAbandoned(GoalSelector.Goal goal) {
		fallbackStep++;
	}

	// ---- Debug ----

	/** Every scored frontier chunk, same as Frontier: that is what picks the candidate. */
	@Override
	public List<GoalSelector.Candidate> debugCandidates() {
		return frontier.debugCandidates();
	}

	@Override
	public String status() {
		if (!hasCandidate) {
			return "no candidate";
		}

		String detail = switch (lastGoalKind) {
			case PREDICTED -> "predicted (agreement " + (Math.round(agreement * 100) / 100.0) + ")";
			case BACKED_OFF -> "backing off, step " + fallbackStep;
			case CANDIDATE -> "following candidate";
		};

		return "candidate " + candidateX + ", " + candidateZ + ", " + detail;
	}
}
