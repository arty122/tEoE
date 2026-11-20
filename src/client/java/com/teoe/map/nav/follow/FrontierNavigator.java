package com.teoe.map.nav.follow;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * The original heuristic behind the {@link TrailNavigator} interface: score every frontier trail chunk on recency +
 * direction alignment - proximity to avoided chunks, and fly to the winner. The logic lives in {@link GoalSelector}.
 * <p>
 * Portato dal prototipo dell'operatore ({@code FrontierNavigator.java}); l'arrivo usa il raggio del runner
 * ({@link NavContext#arrived}) al posto di {@code goal-reach-distance}.
 *
 * <p>Works well when chunk data keeps up with the player. Its weakness in the laggy nether is structural: a frontier
 * chunk is one with an unknown cardinal neighbour, and since the log only ever grows, the unknown region begins
 * roughly one server view-distance ahead of the player. So candidates cluster on a short arc that moves with the bot,
 * which is what produces closely spaced goals. {@link PredictiveNavigator} exists for that case.
 */
public final class FrontierNavigator implements TrailNavigator {

	private final GoalSelector selector = new GoalSelector();

	@Override
	public String name() {
		return "Frontier";
	}

	@Override
	public GoalSelector.@Nullable Goal nextGoal(NavContext ctx) {
		GoalSelector.Goal goal = selector.selectNextGoal(
				ctx.log,
				ctx.playerChunkX, ctx.playerChunkZ,
				ctx.directionWindow,
				ctx.w1, ctx.w2, ctx.w3,
				ctx.trailType,
				ctx.constraints());

		if (goal != null) {
			return goal;
		}

		// Distance bounds and abandoned goals can both starve the candidate set, so retry
		// unconstrained before concluding the trail has ended.
		return selector.selectNextGoal(
				ctx.log,
				ctx.playerChunkX, ctx.playerChunkZ,
				ctx.directionWindow,
				ctx.w1, ctx.w2, ctx.w3,
				ctx.trailType,
				null);
	}

	@Override
	public boolean isGoalReached(NavContext ctx, GoalSelector.Goal current) {
		return ctx.arrived(current.chunkX(), current.chunkZ());
	}

	@Override
	public List<GoalSelector.Candidate> debugCandidates() {
		return selector.candidates();
	}
}
