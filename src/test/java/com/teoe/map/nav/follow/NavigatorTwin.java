package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Il registro e il contesto della mod accanto alla cache e al contesto del prototipo di riferimento
 * ({@link ReferenceNavigators}), alimentati con gli stessi arrivi e con lo stesso giocatore: per confrontare i goal.
 */
final class NavigatorTwin {
	/** I valori che il prototipo conosce: {@code BOTH} (WP-63) non ha un riferimento. */
	static final List<GoalSelector.TrailType> PROTOTYPE_TYPES = List.of(GoalSelector.TrailType.OLD,
			GoalSelector.TrailType.OLD_GEN);

	final TrailChunkLog log;
	final NavContext ctx = new NavContext();
	final ReferenceNavigators.ChunkCache cache;
	final ReferenceNavigators.NavContext ref = new ReferenceNavigators.NavContext();
	final LongOpenHashSet excluded = new LongOpenHashSet();
	final Set<Long> refExcluded = new HashSet<>();
	private final TrailScenes.Walk walk;
	/** {@code BOTH} accanto al prototipo: nella sua cache un {@code OLD_GEN} entra come {@code OLD}, in una coda sola. */
	private final boolean both;
	private int fed;

	NavigatorTwin(TrailScenes.Walk walk, int capacity, GoalSelector.TrailType type, int window, int reachRadius) {
		this.walk = walk;
		both = type == GoalSelector.TrailType.BOTH;
		log = new TrailChunkLog(capacity);
		cache = new ReferenceNavigators.ChunkCache(capacity);
		ctx.log = log;
		ctx.trailType = type;
		ctx.directionWindow = window;
		ctx.reachRadius = reachRadius;
		ctx.excludedGoals = excluded;
		ref.cache = cache;
		ref.trailType = both ? GoalSelector.TrailType.OLD : type;
		ref.pcaWindow = window;
		ref.reachRadius = reachRadius;
		ref.excludedGoals = refExcluded;
	}

	/** Gli arrivi fino al passo {@code s} e il giocatore al centro del chunk di quel passo. */
	void stepTo(int s) {
		for (; fed < walk.arrivalsAt()[s]; fed++) {
			TrailScenes.Arrival a = walk.arrivals().get(fed);
			log.add(a.state(), a.cx(), a.cz());
			cache.add(both && a.state() == CellState.OLD_GEN ? CellState.OLD : a.state(),
					new ReferenceNavigators.Pos(a.cx(), a.cz()));
		}
		int[] p = walk.positions()[s];
		ctx.playerChunkX = ref.playerChunkX = p[0];
		ctx.playerChunkZ = ref.playerChunkZ = p[1];
		ctx.playerX = ref.playerX = p[0] * 16 + 8.25;
		ctx.playerZ = ref.playerZ = p[1] * 16 + 7.75;
	}

	void exclude(GoalSelector.Goal g) {
		excluded.add(TrailChunkLog.pack(g.chunkX(), g.chunkZ()));
		refExcluded.add(TrailChunkLog.pack(g.chunkX(), g.chunkZ()));
	}

	/** Stesso goal (o entrambi nessuno), stesso punteggio e stessa qualità. */
	static void assertSameGoal(ReferenceNavigators.Goal expected, GoalSelector.Goal actual, String what) {
		if (expected == null || actual == null) {
			assertEquals(expected == null, actual == null, what + ": " + actual);
			return;
		}
		assertEquals(expected.chunkX, actual.chunkX(), what + " x");
		assertEquals(expected.chunkZ, actual.chunkZ(), what + " z");
		assertEquals(expected.score, actual.score(), 0, what + " punteggio");
		assertEquals(expected.quality, actual.quality(), 0, what + " qualità");
	}
}
