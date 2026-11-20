package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;
import com.teoe.map.nav.plan.TrailAngle;
import com.teoe.map.nav.plan.TrailGapFiller;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Il prototipo dell'operatore ({@code docs/reference/trailfollower/}) portato tale e quale come riferimento dei test
 * (WP-47): {@code CircularQueue}, {@code ChunkCache}, {@code GoalSelector}, {@code FrontierNavigator},
 * {@code PredictiveNavigator}, con queste sole modifiche:
 * <ul>
 * <li>{@code ChunkPos} sostituito da {@link Pos} e {@code ChunkScanResult.type} da {@link CellState};</li>
 * <li>{@code computePCADirection} sostituita dalla direzione nuova ({@link #direction}: asse con i 5 gradi sulla cache
 * del riferimento, verso con il codice della PCA); la PCA originale resta in {@link #pcaDirection};</li>
 * <li>l'arrivo usa il raggio del runner in blocchi, come la mod ({@code NavContext.arrived}).</li>
 * </ul>
 */
final class ReferenceNavigators {
	private ReferenceNavigators() {
	}

	record Pos(int x, int z) {
		long toLong() {
			return TrailChunkLog.pack(x, z);
		}
	}

	// ---------------------------------------------------------------------------------------------- CircularQueue

	static final class CircularQueue<T> {
		private final Object[] elements;
		private int totalNumberOfElements;
		private int front;
		private int rear;
		private int size;

		CircularQueue(int capacity) {
			elements = new Object[capacity];
		}

		@SuppressWarnings("unchecked")
		T add(T element) {
			T removed = null;
			if (size == elements.length) {
				removed = (T) elements[front];
				front = (front + 1) % elements.length;
				size--;
			}
			elements[rear] = element;
			rear = (rear + 1) % elements.length;
			totalNumberOfElements++;
			size++;
			return removed;
		}

		@SuppressWarnings("unchecked")
		T peek(int index) {
			if (index > size) {
				throw new IllegalArgumentException("Cannot query a index bigger than the size");
			}
			return (T) elements[(front + index) % elements.length];
		}

		int getTotalNumberOfElements() {
			return totalNumberOfElements;
		}

		int size() {
			return size;
		}
	}

	// ---------------------------------------------------------------------------------------------- ChunkCache

	static final class ChunkCache {
		private final EnumMap<CellState, CircularQueue<Pos>> cache = new EnumMap<>(CellState.class);
		private final Map<Long, CellState> lookupMap = new HashMap<>();

		ChunkCache(int dim) {
			for (CellState t : TrailChunkLog.STATES) {
				cache.put(t, new CircularQueue<>(dim));
			}
		}

		/** {@code OLD_RECENT} come {@code OLD}, come il registro della mod. */
		Pos add(CellState type, Pos pos) {
			CellState t = type == CellState.OLD_RECENT ? CellState.OLD : type;
			long packed = pos.toLong();
			if (lookupMap.containsKey(packed)) {
				return null;
			}
			Pos evicted = cache.get(t).add(pos);
			lookupMap.put(packed, t);
			if (evicted != null) {
				lookupMap.remove(evicted.toLong());
			}
			return evicted;
		}

		CircularQueue<Pos> get(CellState t) {
			return cache.get(t);
		}

		boolean isKnown(long packedPos) {
			return lookupMap.containsKey(packedPos);
		}

		CellState getType(long packedPos) {
			return lookupMap.get(packedPos);
		}
	}

	// ---------------------------------------------------------------------------------------------- NavContext

	static final class NavContext {
		ChunkCache cache;
		GoalSelector.TrailType trailType = GoalSelector.TrailType.OLD;
		int playerChunkX;
		int playerChunkZ;
		double playerX;
		double playerZ;
		int pcaWindow = 256;
		double w1 = 1.0;
		double w2 = 1.5;
		double w3 = 0.5;
		int minGoalDistance = 8;
		int maxGoalDistance = 64;
		/** Al posto di {@code goalReachDistance}: il raggio del runner in blocchi. */
		int reachRadius = 80;
		Set<Long> excludedGoals = Collections.emptySet();
		double projectionDistance = 300.0;
		double reachFraction = 0.6;
		int minNewChunks = 8;
		int fallbackSteps = 1;

		Constraints constraints() {
			return new Constraints(minGoalDistance, maxGoalDistance, excludedGoals);
		}

		boolean arrived(int chunkX, int chunkZ) {
			return Math.hypot(chunkX * 16 + 8 + 0.5 - playerX, chunkZ * 16 + 8 + 0.5 - playerZ) < reachRadius;
		}
	}

	// ---------------------------------------------------------------------------------------------- GoalSelector

	static List<Candidate> candidates = new ArrayList<>();

	static final class Constraints {
		final int minDistance;
		final int maxDistance;
		final Set<Long> excluded;

		Constraints(int minDistance, int maxDistance, Set<Long> excluded) {
			this.minDistance = minDistance;
			this.maxDistance = maxDistance;
			this.excluded = excluded == null ? Collections.emptySet() : excluded;
		}

		boolean allows(int cx, int cz, int botChunkX, int botChunkZ) {
			if (!excluded.isEmpty() && excluded.contains(new Pos(cx, cz).toLong())) {
				return false;
			}
			long dx = cx - botChunkX;
			long dz = cz - botChunkZ;
			long distSq = dx * dx + dz * dz;
			if (minDistance > 0 && distSq < (long) minDistance * minDistance) {
				return false;
			}
			if (maxDistance > 0 && distSq > (long) maxDistance * maxDistance) {
				return false;
			}
			return true;
		}
	}

	static final class Goal {
		final int chunkX;
		final int chunkZ;
		final double score;
		final double quality;

		Goal(int chunkX, int chunkZ, double score, double quality) {
			this.chunkX = chunkX;
			this.chunkZ = chunkZ;
			this.score = score;
			this.quality = quality;
		}
	}

	private static final int[][] CARDINAL_OFFSETS = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};

	/**
	 * La coda della trail del prototipo ({@code TrailType.primary()} fino al WP-63): il prototipo segue una coda sola, per
	 * il valore {@code BOTH} della mod non ha un riferimento.
	 */
	private static CellState primary(GoalSelector.TrailType trailType) {
		return switch (trailType) {
			case OLD -> CellState.OLD;
			case OLD_GEN -> CellState.OLD_GEN;
			case BOTH -> throw new IllegalArgumentException("il prototipo non ha BOTH");
		};
	}

	private static final int AVOID_SEARCH_RADIUS = 8;

	static Goal selectNextGoal(ChunkCache cache, int botChunkX, int botChunkZ, int pcaWindowSize, double w1,
			double w2, double w3, GoalSelector.TrailType trailType, Constraints constraints) {
		CellState primary = primary(trailType);
		candidates = findFrontierCandidates(cache, trailType);
		if (candidates.isEmpty()) {
			return null;
		}
		double[] direction = direction(cache, primary, pcaWindowSize);
		Goal bestGoal = null;
		double bestScore = Double.NEGATIVE_INFINITY;
		double scoreSpan = w1 + w2 + w3;
		for (Candidate candidate : candidates) {
			int cx = candidate.chunkX;
			int cz = candidate.chunkZ;
			if (constraints != null && !constraints.allows(cx, cz, botChunkX, botChunkZ)) {
				continue;
			}
			double recency = candidate.queueSize > 1 ? (double) candidate.queueIndex / (candidate.queueSize - 1) : 1.0;
			double avoidProximity = getDistanceCoeff(cache, cx, cz, trailType);
			double alignment = 0.5;
			if (direction != null) {
				double dx = cx - botChunkX;
				double dz = cz - botChunkZ;
				double len = Math.sqrt(dx * dx + dz * dz);
				if (len > 0) {
					dx /= len;
					dz /= len;
					double dot = dx * direction[0] + dz * direction[1];
					alignment = (dot + 1.0) / 2.0;
				}
			}
			double score = w1 * recency + w2 * alignment - w3 * avoidProximity;
			if (score > bestScore) {
				bestScore = score;
				double quality = scoreSpan > 0 ? Math.max(0.0, Math.min(1.0, (score + w3) / scoreSpan)) : 0.5;
				bestGoal = new Goal(cx, cz, score, quality);
			}
		}
		return bestGoal;
	}

	private static double getDistanceCoeff(ChunkCache cache, int cx, int cz, GoalSelector.TrailType trailType) {
		double nearestSq = Double.MAX_VALUE;
		for (int r = 1; r <= AVOID_SEARCH_RADIUS; r++) {
			for (int dx = -r; dx <= r; dx++) {
				for (int dz = -r; dz <= r; dz++) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
						continue;
					}
					CellState t = cache.getType(new Pos(cx + dx, cz + dz).toLong());
					if (t == null || !trailType.avoids(t)) {
						continue;
					}
					double distSq = dx * dx + dz * dz;
					if (distSq < nearestSq) {
						nearestSq = distSq;
					}
				}
			}
			if (nearestSq <= (double) (r + 1) * (r + 1)) {
				break;
			}
		}
		if (nearestSq == Double.MAX_VALUE) {
			return 0.0;
		}
		return 1.0 / nearestSq;
	}

	static final class Candidate {
		final int chunkX;
		final int chunkZ;
		final int queueIndex;
		final int queueSize;

		Candidate(int chunkX, int chunkZ, int queueIndex, int queueSize) {
			this.chunkX = chunkX;
			this.chunkZ = chunkZ;
			this.queueIndex = queueIndex;
			this.queueSize = queueSize;
		}
	}

	private static List<Candidate> findFrontierCandidates(ChunkCache cache, GoalSelector.TrailType trailType) {
		List<Candidate> c = new ArrayList<>();
		CircularQueue<Pos> queue = cache.get(primary(trailType));
		int size = queue.size();
		for (int i = 0; i < size; i++) {
			Pos pos = queue.peek(i);
			if (pos != null && isFrontier(cache, pos.x, pos.z)) {
				c.add(new Candidate(pos.x, pos.z, i, size));
			}
		}
		return c;
	}

	private static boolean isFrontier(ChunkCache cache, int cx, int cz) {
		for (int[] off : CARDINAL_OFFSETS) {
			if (!cache.isKnown(new Pos(cx + off[0], cz + off[1]).toLong())) {
				return true;
			}
		}
		return false;
	}

	/** La direzione nuova sulla cache del riferimento: asse con i 5 gradi, verso con il codice della PCA. */
	static double @Nullable [] direction(ChunkCache cache, CellState primary, int windowSize) {
		CircularQueue<Pos> trail = cache.get(primary);
		List<double[]> points = new ArrayList<>();
		int start = Math.max(0, trail.size() - windowSize);
		int[] xs = new int[trail.size() - start];
		int[] zs = new int[xs.length];
		for (int i = start; i < trail.size(); i++) {
			Pos p = trail.peek(i);
			points.add(new double[]{p.x, p.z});
			xs[i - start] = p.x;
			zs[i - start] = p.z;
		}
		TrailGapFiller.Angle angle = TrailAngle.estimate(xs, zs, xs.length, (x, z) -> {
			CellState t = cache.getType(new Pos(x, z).toLong());
			return t == null ? TrailAngle.UNKNOWN : t == primary ? TrailAngle.TRAIL : TrailAngle.OTHER;
		});
		if (angle == null) {
			return null;
		}
		double evX = Math.cos(Math.toRadians(angle.degrees()));
		double evZ = -Math.sin(Math.toRadians(angle.degrees()));
		return resolveSign(points, evX, evZ);
	}

	/** {@code computePCADirection} del prototipo, tale e quale (per mostrare dove sbaglia). */
	static double @Nullable [] pcaDirection(TrailChunkLog log, CellState primary, int windowSize) {
		List<double[]> points = new ArrayList<>();
		int start = Math.max(0, log.size(primary) - windowSize);
		for (int i = start; i < log.size(primary); i++) {
			long p = log.entry(primary, i);
			points.add(new double[]{TrailChunkLog.unpackX(p), TrailChunkLog.unpackZ(p)});
		}
		if (points.size() < 3) {
			return null;
		}
		double meanX = 0, meanZ = 0;
		for (double[] p : points) {
			meanX += p[0];
			meanZ += p[1];
		}
		meanX /= points.size();
		meanZ /= points.size();
		double covXX = 0, covXZ = 0, covZZ = 0;
		for (double[] p : points) {
			double dx = p[0] - meanX;
			double dz = p[1] - meanZ;
			covXX += dx * dx;
			covXZ += dx * dz;
			covZZ += dz * dz;
		}
		covXX /= points.size();
		covXZ /= points.size();
		covZZ /= points.size();
		double trace = covXX + covZZ;
		double det = covXX * covZZ - covXZ * covXZ;
		double discriminant = trace * trace - 4.0 * det;
		if (discriminant < 0) {
			discriminant = 0;
		}
		double lambda1 = (trace + Math.sqrt(discriminant)) / 2.0;
		double evX, evZ;
		if (Math.abs(covXZ) > 1e-10) {
			evX = covXZ;
			evZ = lambda1 - covXX;
		} else if (covXX >= covZZ) {
			evX = 1.0;
			evZ = 0.0;
		} else {
			evX = 0.0;
			evZ = 1.0;
		}
		double len = Math.sqrt(evX * evX + evZ * evZ);
		if (len < 1e-10) {
			return null;
		}
		return resolveSign(points, evX / len, evZ / len);
	}

	private static double @Nullable [] resolveSign(List<double[]> points, double evX, double evZ) {
		double meanX = 0, meanZ = 0;
		for (double[] p : points) {
			meanX += p[0];
			meanZ += p[1];
		}
		meanX /= points.size();
		meanZ /= points.size();
		double meanIndex = (points.size() - 1) / 2.0;
		double trend = 0;
		for (int i = 0; i < points.size(); i++) {
			double[] p = points.get(i);
			double projection = (p[0] - meanX) * evX + (p[1] - meanZ) * evZ;
			trend += (i - meanIndex) * projection;
		}
		if (Math.abs(trend) < 1e-9) {
			double[] oldest = points.get(0);
			double[] newest = points.get(points.size() - 1);
			trend = evX * (newest[0] - oldest[0]) + evZ * (newest[1] - oldest[1]);
			if (Math.abs(trend) < 1e-9) {
				return null;
			}
		}
		if (trend < 0) {
			evX = -evX;
			evZ = -evZ;
		}
		return new double[]{evX, evZ};
	}

	// ---------------------------------------------------------------------------------------------- Frontier

	static final class Frontier {
		Goal nextGoal(NavContext ctx) {
			Goal goal = selectNextGoal(ctx.cache, ctx.playerChunkX, ctx.playerChunkZ, ctx.pcaWindow, ctx.w1, ctx.w2,
					ctx.w3, ctx.trailType, ctx.constraints());
			if (goal != null) {
				return goal;
			}
			return selectNextGoal(ctx.cache, ctx.playerChunkX, ctx.playerChunkZ, ctx.pcaWindow, ctx.w1, ctx.w2,
					ctx.w3, ctx.trailType, null);
		}

		boolean isGoalReached(NavContext ctx, Goal current) {
			return ctx.arrived(current.chunkX, current.chunkZ);
		}
	}

	// ---------------------------------------------------------------------------------------------- Predictive

	static final class Predictive {
		private static final double MIN_PROJECTION = 16.0;
		private static final double SINGLE_ESTIMATE_CONFIDENCE = 0.75;
		private final Frontier frontier = new Frontier();
		private boolean hasCandidate;
		private int candidateX, candidateZ;
		private boolean hasPreviousCandidate;
		private int previousCandidateX, previousCandidateZ;
		private boolean hasGoal;
		private int goalChunkX, goalChunkZ;
		private double goalX, goalZ;
		private double baselineDistance;
		private int trailCountAtIssue;
		int fallbackStep;
		private double agreement = SINGLE_ESTIMATE_CONFIDENCE;

		Goal nextGoal(NavContext ctx) {
			Goal candidate = frontier.nextGoal(ctx);
			if (candidate == null) {
				return null;
			}
			boolean hadGoal = hasGoal;
			double failedX = goalX;
			double failedZ = goalZ;
			trackCandidate(candidate);
			double centreX = candidateX * 16 + 8.0;
			double centreZ = candidateZ * 16 + 8.0;
			if (fallbackStep > 0) {
				if (!hadGoal || fallbackStep >= Math.max(1, ctx.fallbackSteps)) {
					return issue(ctx, candidate, centreX, centreZ, candidate.quality);
				}
				return issue(ctx, candidate, (centreX + failedX) / 2.0, (centreZ + failedZ) / 2.0,
						candidate.quality * agreement);
			}
			double[] point = project(ctx);
			if (point == null) {
				return issue(ctx, candidate, centreX, centreZ, candidate.quality);
			}
			return issue(ctx, candidate, point[0], point[1], candidate.quality * agreement);
		}

		private void trackCandidate(Goal candidate) {
			if (hasCandidate && (candidate.chunkX != candidateX || candidate.chunkZ != candidateZ)) {
				previousCandidateX = candidateX;
				previousCandidateZ = candidateZ;
				hasPreviousCandidate = true;
			}
			candidateX = candidate.chunkX;
			candidateZ = candidate.chunkZ;
			hasCandidate = true;
		}

		private double[] project(NavContext ctx) {
			double[] pca = direction(ctx.cache, primary(ctx.trailType), ctx.pcaWindow);
			if (pca == null) {
				return null;
			}
			double distance = Math.max(MIN_PROJECTION, ctx.projectionDistance);
			double originX = candidateX * 16 + 8.0;
			double originZ = candidateZ * 16 + 8.0;
			double bx = originX + pca[0] * distance;
			double bz = originZ + pca[1] * distance;
			double[] hop = candidateHopDirection();
			if (hop == null) {
				agreement = SINGLE_ESTIMATE_CONFIDENCE;
				return new double[]{bx, bz};
			}
			double dot = hop[0] * pca[0] + hop[1] * pca[1];
			agreement = (dot + 1.0) / 2.0;
			if (dot <= 0) {
				return null;
			}
			double ax = originX + hop[0] * distance;
			double az = originZ + hop[1] * distance;
			return new double[]{(ax + bx) / 2.0, (az + bz) / 2.0};
		}

		private double[] candidateHopDirection() {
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

		private Goal issue(NavContext ctx, Goal candidate, double x, double z, double quality) {
			goalChunkX = (int) Math.floor(x / 16.0);
			goalChunkZ = (int) Math.floor(z / 16.0);
			goalX = goalChunkX * 16 + 8.0;
			goalZ = goalChunkZ * 16 + 8.0;
			double dx = goalX - (candidateX * 16 + 8.0);
			double dz = goalZ - (candidateZ * 16 + 8.0);
			baselineDistance = Math.sqrt(dx * dx + dz * dz);
			trailCountAtIssue = ctx.cache.get(primary(ctx.trailType)).getTotalNumberOfElements();
			hasGoal = true;
			return new Goal(goalChunkX, goalChunkZ, candidate.score, Math.max(0.0, Math.min(1.0, quality)));
		}

		boolean isGoalReached(NavContext ctx, Goal current) {
			if (!hasGoal || current.chunkX != goalChunkX || current.chunkZ != goalChunkZ) {
				return ctx.arrived(current.chunkX, current.chunkZ);
			}
			if (!closedEnough(ctx)) {
				return false;
			}
			int newChunks = ctx.cache.get(primary(ctx.trailType)).getTotalNumberOfElements() - trailCountAtIssue;
			if (newChunks >= ctx.minNewChunks) {
				fallbackStep = 0;
			} else {
				fallbackStep++;
			}
			return true;
		}

		private boolean closedEnough(NavContext ctx) {
			double dx = ctx.playerX - goalX;
			double dz = ctx.playerZ - goalZ;
			double fraction = Math.max(0.0, Math.min(1.0, ctx.reachFraction));
			double remaining = baselineDistance * (1.0 - fraction);
			return dx * dx + dz * dz <= remaining * remaining || ctx.arrived(goalChunkX, goalChunkZ);
		}

		void onGoalAbandoned() {
			fallbackStep++;
		}
	}
}
