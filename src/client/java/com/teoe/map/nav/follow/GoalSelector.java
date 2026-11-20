package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;
import com.teoe.map.nav.plan.TrailAngle;
import com.teoe.map.nav.plan.TrailGapFiller;

import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Modular, isolated goal-selection heuristic for chunk-trail following. Fully decoupled from the pilot, rotation,
 * movement and settings.
 * <p>
 * Portato dal prototipo dell'operatore ({@code GoalSelector.java}) con lo stesso risultato, salvo la direzione: al
 * posto della PCA ({@code computePCADirection}) la "continuità per direzione" dei 5 gradi del WP-27
 * ({@link TrailAngle}) per l'asse e l'ordine di arrivo per il verso ({@link #computeDirection}), decisione
 * dell'operatore (GUIDE §20). {@code candidates} (statico nel prototipo) è stato dell'istanza; il registro
 * ({@link TrailChunkLog}) sostituisce {@code ChunkCache}.
 *
 * <p>The algorithm:
 * <ol>
 * <li>Finds "frontier" trail chunks — trail chunks with at least one cardinal neighbor that is not in the log.</li>
 * <li>Computes the trail direction from recent trail chunk positions.</li>
 * <li>Scores each candidate with weighted recency + direction alignment - avoided-chunk proximity.</li>
 * <li>Returns the highest-scoring candidate as the next goal.</li>
 * </ol>
 */
public final class GoalSelector {

	/** The candidates of the last selection (debug). */
	private List<Candidate> candidates = Collections.emptyList();

	/**
	 * Which chunk category is treated as "the trail" the bot follows ({@code navFollowTrail}).
	 *
	 * <p>The two single modes are symmetric: the selected category drives the direction and supplies every candidate,
	 * and the other old category is treated exactly like a NEW chunk — never followed, and avoided via the proximity
	 * penalty. Following one trail therefore never leaks onto the other. {@code OLD_RECENT} counts as {@code OLD}
	 * (the log stores it in the {@code OLD} queue).
	 * <p>
	 * Con {@link #BOTH} (WP-63) le due code sono la stessa trail: le voci si leggono fuse per numero di arrivo
	 * ({@link TrailChunkLog#forEachFrontier}, {@link TrailChunkLog#lastEntries}) e si evitano solo i NEW. Nessun metodo
	 * sceglie "la" coda di un tipo: chi legge il registro passa il tipo intero.
	 */
	public enum TrailType {
		OLD(CellState.OLD), OLD_GEN(CellState.OLD_GEN), BOTH(CellState.OLD, CellState.OLD_GEN);

		private final List<CellState> states;
		/** Le code della trail ({@link TrailChunkLog#slotOf}), un bit per coda. */
		private final int slots;

		TrailType(CellState... states) {
			this.states = List.of(states);
			int bits = 0;
			for (CellState s : states) {
				bits |= 1 << TrailChunkLog.slotOf(s);
			}
			slots = bits;
		}

		/** Gli stati del registro che sono la trail: una o due code. */
		public List<CellState> states() {
			return states;
		}

		/** {@code true} se la coda {@code slot} ({@link TrailChunkLog#slotOf}) è della trail. */
		boolean follows(int slot) {
			return (slots >>> slot & 1) != 0;
		}

		/** Categories the bot steers away from, via the proximity penalty: everything known that is not the trail. */
		boolean avoids(@Nullable CellState t) {
			return t != null && !follows(TrailChunkLog.slotOf(t));
		}
	}

	/**
	 * Limits on which frontier chunks may be chosen as the next goal.
	 *
	 * <p>Distance bounds keep each hop inside a range the pilot can actually path: goals right on top of the player
	 * cause goal churn, and very distant goals routinely fail to compute a full pathfinder segment. Exclusions let the
	 * caller retire a goal it gave up on so the scorer doesn't immediately hand back the same one.
	 *
	 * @param minDistance minimum distance in chunks from the player. 0 disables the check.
	 * @param maxDistance maximum distance in chunks from the player. 0 disables the check.
	 * @param excluded    packed chunk positions ({@link TrailChunkLog#pack}) that may not be selected
	 */
	public record Constraints(int minDistance, int maxDistance, LongSet excluded) {
		public Constraints {
			excluded = excluded == null ? LongSets.EMPTY_SET : excluded;
		}

		boolean allows(int cx, int cz, int botChunkX, int botChunkZ) {
			if (!excluded.isEmpty() && excluded.contains(TrailChunkLog.pack(cx, cz))) {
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

	/**
	 * Represents a selected goal with its chunk coordinates and computed score.
	 *
	 * @param quality {@link #score} normalized into [0, 1] against the weights used to produce it
	 */
	public record Goal(int chunkX, int chunkZ, double score, double quality) {
		@Override
		public String toString() {
			return chunkX + ", " + chunkZ;
		}
	}

	/**
	 * A frontier candidate plus the queue position it came from, for recency scoring. Con {@link TrailType#BOTH} la
	 * posizione è il rango nella fusione delle due code.
	 */
	public record Candidate(int chunkX, int chunkZ, int queueIndex, int queueSize) {
	}

	/**
	 * How far (in chunks) the avoided-chunk proximity search looks before giving up. The penalty is 1/d², so anything
	 * past this radius contributes less than 2% and is not worth the lookups.
	 */
	static final int AVOID_SEARCH_RADIUS = 8;

	/** The candidates of the last {@link #selectNextGoal} (debug). */
	public List<Candidate> candidates() {
		return candidates;
	}

	/**
	 * Select the next goal chunk to follow along the trail.
	 *
	 * @param log         The chunk log with fast-lookup support
	 * @param botChunkX   Player's current chunk X coordinate
	 * @param botChunkZ   Player's current chunk Z coordinate
	 * @param windowSize  Number of recent trail chunks used for the direction
	 * @param w1          Weight for recency score
	 * @param w2          Weight for direction alignment score
	 * @param w3          Weight for the avoided-chunk proximity penalty
	 * @param trailType   Which chunk category is the trail
	 * @param constraints Distance bounds and exclusions, or null for none
	 * @return The best Goal, or null if no frontier candidate satisfies the constraints
	 */
	public @Nullable Goal selectNextGoal(
			TrailChunkLog log,
			int botChunkX, int botChunkZ,
			int windowSize,
			double w1, double w2, double w3,
			TrailType trailType,
			@Nullable Constraints constraints
	) {
		// Step 1: Candidate filtering — find frontier chunks in the trail categories
		candidates = findFrontierCandidates(log, trailType);

		if (candidates.isEmpty()) {
			return null;
		}

		// Step 2: Compute the direction vector from the trail queues only. L'ordine di arrivo è comune a tutte le code
		// (numero di arrivo, WP-63), quindi "oldest -> newest" vale anche sulla fusione di due code.
		double[] direction = computeDirection(log, trailType, windowSize);

		// Step 3: Score each candidate
		Goal bestGoal = null;
		double bestScore = Double.NEGATIVE_INFINITY;

		// Normalization span for the quality metric: score lives in [-w3, w1 + w2].
		double scoreSpan = w1 + w2 + w3;

		for (Candidate candidate : candidates) {
			int cx = candidate.chunkX;
			int cz = candidate.chunkZ;

			if (constraints != null && !constraints.allows(cx, cz, botChunkX, botChunkZ)) {
				continue;
			}

			// Recency score: normalized to [0, 1] within the trail (rango nella fusione), higher = more recent
			double recency = candidate.queueSize > 1
					? (double) candidate.queueIndex / (candidate.queueSize - 1)
					: 1.0;

			double avoidProximity = getDistanceCoeff(log, cx, cz, trailType);

			// Direction alignment score
			double alignment = 0.5; // Default neutral if no direction
			if (direction != null) {
				double dx = cx - botChunkX;
				double dz = cz - botChunkZ;
				double len = Math.sqrt(dx * dx + dz * dz);
				if (len > 0) {
					dx /= len;
					dz /= len;
					double dot = dx * direction[0] + dz * direction[1];
					// Map dot product from [-1, 1] to [0, 1]
					alignment = (dot + 1.0) / 2.0;
				}
			}

			double score = w1 * recency + w2 * alignment - w3 * avoidProximity;

			if (score > bestScore) {
				bestScore = score;
				double quality = scoreSpan > 0
						? Math.max(0.0, Math.min(1.0, (score + w3) / scoreSpan))
						: 0.5;
				bestGoal = new Goal(cx, cz, score, quality);
			}
		}

		return bestGoal;
	}

	/**
	 * Proximity penalty coefficient for a candidate: 1/d² against the nearest avoided chunk, or 0 if none is within
	 * {@link #AVOID_SEARCH_RADIUS}.
	 *
	 * <p>Searches outward ring by ring using the log's O(1) lookup instead of scanning the whole NEW queue per
	 * candidate, and bails as soon as no further ring could hold a closer chunk.
	 */
	private static double getDistanceCoeff(TrailChunkLog log, int cx, int cz, TrailType trailType) {
		double nearestSq = Double.MAX_VALUE;

		for (int r = 1; r <= AVOID_SEARCH_RADIUS; r++) {
			// Scan the square ring at Chebyshev distance r
			for (int dx = -r; dx <= r; dx++) {
				for (int dz = -r; dz <= r; dz++) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
						continue; // interior already done
					}

					if (!trailType.avoids(log.typeAt(cx + dx, cz + dz))) {
						continue;
					}

					double distSq = dx * dx + dz * dz;
					if (distSq < nearestSq) {
						nearestSq = distSq;
					}
				}
			}

			// Any chunk in ring r+1 or beyond is at least (r+1) away, so if we already
			// have something that close, no later ring can beat it.
			if (nearestSq <= (double) (r + 1) * (r + 1)) {
				break;
			}
		}

		if (nearestSq == Double.MAX_VALUE) {
			return 0.0;
		}

		return 1.0 / nearestSq;
	}

	/**
	 * Find all frontier trail chunks — chunks of the selected trail category with at least one cardinal neighbor (N, E,
	 * S, W) not known in any log category. Only the trail categories contribute, so recency indices are ranks in one
	 * arrival order and are directly comparable. Il controllo dei vicini lo fa il registro per tutta la trail in una volta
	 * ({@link TrailChunkLog#forEachFrontier}: stesso risultato, più veloce, GUIDE §18).
	 */
	private static List<Candidate> findFrontierCandidates(TrailChunkLog log, TrailType trailType) {
		List<Candidate> c = new ArrayList<>();

		int size = log.size(trailType);

		log.forEachFrontier(trailType, (pos, rank) ->
				c.add(new Candidate(TrailChunkLog.unpackX(pos), TrailChunkLog.unpackZ(pos), rank, size)));

		return c;
	}

	/**
	 * La direzione della trail (WP-47), al posto di {@code computePCADirection} del prototipo, in due passi:
	 * <ol>
	 * <li><b>asse</b> con la continuità per direzione ({@link TrailAngle#estimate}): sorgenti = gli ultimi
	 * {@code windowSize} chunk della trail (con {@link TrailType#BOTH} della fusione delle due code), celle cercate
	 * nell'indice di tutto il registro (trail = code della trail, altri stati = noti, il resto non conta); θ diventa il
	 * versore {@code (cos θ, −sin θ)};</li>
	 * <li><b>verso</b> dall'ordine di arrivo, con il codice del prototipo che risolve il segno della PCA: correlazione
	 * tra l'indice di arrivo nella finestra e la proiezione sull'asse; trend nullo → spostamento dal più vecchio al più
	 * nuovo; ancora nullo → nessuna direzione.</li>
	 * </ol>
	 * La PCA sbagliava di 90° quando la finestra copre un tratto più corto della larghezza della trail (GUIDE §20).
	 *
	 * @return il versore {@code [dx, dz]} verso cui va la trail; {@code null} senza coppie note o con un verso nullo
	 */
	public static double @Nullable [] computeDirection(TrailChunkLog log, TrailType trailType, int windowSize) {
		// Stesso registro, stesso tipo e stessa finestra → stessa direzione (Predictive la chiede due volte per goal).
		Object key = List.of(trailType, windowSize);
		if (log.directionChanges == log.changes() && key.equals(log.directionKey)) {
			return log.direction;
		}
		double[] dir = direction(log, trailType, windowSize);
		log.directionChanges = log.changes();
		log.directionKey = key;
		log.direction = dir;
		return dir;
	}

	private static double @Nullable [] direction(TrailChunkLog log, TrailType trailType, int windowSize) {
		long[] window = log.lastEntries(trailType, windowSize);
		int n = window.length;
		if (n == 0) {
			return null;
		}
		int[] xs = new int[n];
		int[] zs = new int[n];
		for (int i = 0; i < n; i++) {
			xs[i] = TrailChunkLog.unpackX(window[i]);
			zs[i] = TrailChunkLog.unpackZ(window[i]);
		}
		TrailGapFiller.Angle angle = TrailAngle.estimate(xs, zs, n, cells(log, trailType, xs, zs, n));
		if (angle == null) {
			return null;
		}
		double rad = Math.toRadians(angle.degrees());
		double evX = Math.cos(rad);
		double evZ = -Math.sin(rad);

		// Portato dal prototipo (computePCADirection), con i punti della finestra.
		double meanX = 0, meanZ = 0;
		for (int i = 0; i < n; i++) {
			meanX += xs[i];
			meanZ += zs[i];
		}
		meanX /= n;
		meanZ /= n;

		// Resolve sign: the axis is unsigned, so pick the end the trail is
		// travelling towards. Correlate each point's index in the window with its
		// projection onto the axis — a positive trend means the axis already points
		// "forward". Using every point instead of just the first and last keeps the sign
		// stable when the trail curves or when a couple of chunks arrive out of order.
		double meanIndex = (n - 1) / 2.0;
		double trend = 0;
		for (int i = 0; i < n; i++) {
			double projection = (xs[i] - meanX) * evX + (zs[i] - meanZ) * evZ;
			trend += (i - meanIndex) * projection;
		}

		if (Math.abs(trend) < 1e-9) {
			// Degenerate (e.g. the trail doubles back on itself perfectly). Fall back to
			// the raw oldest -> newest displacement before giving up.
			trend = evX * (xs[n - 1] - xs[0]) + evZ * (zs[n - 1] - zs[0]);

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

	/**
	 * Lo stato delle celle per la stima dell'angolo: trail (le code della trail), altro stato del registro (nota) o non
	 * nota. Le sorgenti leggono {@value TrailAngle#READS_PER_SOURCE} celle ciascuna entro
	 * {@value TrailAngle#MAX_DISTANCE} chunk: se il rettangolo che le contiene non è più grande delle letture, si copia
	 * una volta dall'indice in una griglia (letture molto più veloci, GUIDE §18); altrimenti si legge l'indice.
	 */
	private static TrailAngle.Cells cells(TrailChunkLog log, TrailType trailType, int[] xs, int[] zs, int n) {
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (int i = 0; i < n; i++) {
			minX = Math.min(minX, xs[i]);
			maxX = Math.max(maxX, xs[i]);
			minZ = Math.min(minZ, zs[i]);
			maxZ = Math.max(maxZ, zs[i]);
		}
		int m = TrailAngle.MAX_DISTANCE;
		long w = (long) maxX - minX + 1 + 2L * m;
		long h = (long) maxZ - minZ + 1 + 2L * m;
		if (w * h > (long) n * TrailAngle.READS_PER_SOURCE) {
			return (x, z) -> classOf(log.slotAt(x, z), trailType);
		}
		int x0 = minX - m;
		int z0 = minZ - m;
		int width = (int) w;
		byte[] grid = new byte[(int) (w * h)];
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < width; x++) {
				grid[z * width + x] = (byte) classOf(log.slotAt(x0 + x, z0 + z), trailType);
			}
		}
		return (x, z) -> grid[(z - z0) * width + (x - x0)];
	}

	private static int classOf(int slot, TrailType trailType) {
		return slot < 0 ? TrailAngle.UNKNOWN : trailType.follows(slot) ? TrailAngle.TRAIL : TrailAngle.OTHER;
	}
}
