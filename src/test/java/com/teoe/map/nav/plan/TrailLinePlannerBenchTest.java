package com.teoe.map.nav.plan;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.Lod;
import com.teoe.map.debug.SyntheticPattern;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Locale;

/**
 * Tempo di {@link TrailLinePlanner} (WP-23, ordine del WP-30) su 20.000 × 20.000 chunk del Nether con le trail
 * sintetiche di {@code /teoemap fill trails} (WP-12, densità 5%; bersaglio solo le trail OLD e OLD_GEN, come
 * {@code navTrailStates} di default), gap 12, con l'esclusione del bordo di default. La griglia si costruisce in memoria
 * (niente disco). Tre misure: il piano completo senza limite dei goal (ordinamento di tutti i goal,
 * molti più dei 20.000 ammessi in coda: oltre {@link TrailLineTour#MAX_IMPROVE_STRETCHES} tratti solo la costruzione),
 * il piano con il limite di {@code TrailScanJob.MAX_WAYPOINTS}, che si ferma dopo il conteggio, e due riquadri dello
 * stesso mondo sotto il limite (il caso d'uso reale), con il guadagno sul nearest-neighbour. Migliore di tre esecuzioni
 * dopo un riscaldamento. Dal WP-65 ({@link #perpendicularLinesOnTheSameGrid}) la stessa griglia con le linee
 * perpendicolari: tempo di {@link TrailAngle#estimate} per limite delle sorgenti, planner agli angoli di prova e scarto
 * dell'arrotondamento ai blocchi. Dal WP-66 ({@link #skipLoadedCutOnTheSameGrid}) il taglio dei tratti sulle zone già
 * caricate. {@code @Tag("bench")}: gira con {@code ./gradlew benchTest}.
 */
@Tag("bench")
class TrailLinePlannerBenchTest {
	static final int SIDE = 20_000;
	/** Il limite del conteggio sull'area intera: dal WP-65 si percorre ogni cella attraversata, anche quelle vuote. */
	static final long MAX_MILLIS = 4_000;
	/** Il limite di un riquadro sotto il limite dei goal: costruzione, ricerca locale e perturbazioni (WP-30). */
	static final long MAX_MILLIS_ORDER = 1_500;
	/**
	 * Il limite per l'ordinamento di tutti i goal dell'area intera (milioni, oltre 100 volte il limite della coda):
	 * solo contro le regressioni (un ordinamento O(n²) durerebbe ore).
	 */
	static final long MAX_MILLIS_UNLIMITED = 10_000;
	/** Il limite di un taglio dei tratti di tutta l'area (WP-66), solo contro le regressioni. */
	static final long MAX_MILLIS_CUT = 120_000;
	/** Il limite dei goal di {@code TrailScanJob} (package {@code nav}). */
	static final int MAX_WAYPOINTS = 20_000;
	/** I limiti delle sorgenti di {@link TrailAngle#estimate} messi a confronto (WP-65). */
	static final int[] SOURCE_LIMITS = {4_096, 16_384, 65_536, 262_144, 1_048_576};
	/** Gli angoli delle prove del WP-65: gli assi, le diagonali e un angolo qualsiasi. */
	static final int[] ANGLES = {0, 30, 45, 90, 135};

	@Test
	void linePlannerOn20kSquareNetherChunksOfSyntheticTrailsIsFast() {
		ChunkRect rect = new ChunkRect(-SIDE / 2, -SIDE / 2, SIDE / 2 - 1, SIDE / 2 - 1);
		TrailGrid grid = syntheticTrails(rect, 0.05, 12345L, 1);
		long removed = grid.excludeNearNew(1);
		System.out.printf("[WP-30] griglia %d×%d: %d chunk bersaglio dopo l'esclusione (%d tolti)%n", grid.width(),
				grid.height(), grid.count(), removed);
		BlockXZ start = new BlockXZ(0, 0);

		TrailLinePlanner.Plan plan = null;
		long best = Long.MAX_VALUE;
		for (int run = 0; run < 4; run++) {
			plan = null;
			long s = System.nanoTime();
			plan = TrailLinePlanner.plan(grid, 12, start);
			long ms = (System.nanoTime() - s) / 1_000_000;
			System.out.printf("[WP-30] planner a linee senza limite, esecuzione %d: %d ms%n", run, ms);
			if (run > 0) {
				best = Math.min(best, ms);
			}
		}
		assertFalse(plan.isEmpty());
		assertFalse(plan.tooMany());
		System.out.printf("[WP-30] planner a linee su %d×%d chunk del Nether: %d ms (migliore di 3), %d linee, "
				+ "%d tratti, %d goal ordinati, -%.1f%% sul nearest-neighbour (solo costruzione)%n", SIDE, SIDE, best,
				plan.lines(), plan.segments(), plan.waypoints().size(), plan.gainPercent());
		assertTrue(best < MAX_MILLIS_UNLIMITED, "planner a linee: " + best + " ms");

		long bestLimited = Long.MAX_VALUE;
		TrailLinePlanner.Plan limited = null;
		for (int run = 0; run < 4; run++) {
			long s = System.nanoTime();
			limited = TrailLinePlanner.plan(grid, 12, start, MAX_WAYPOINTS);
			long ms = (System.nanoTime() - s) / 1_000_000;
			if (run > 0) {
				bestLimited = Math.min(bestLimited, ms);
			}
		}
		assertTrue(limited.tooMany(), "l'area intera supera il limite dei goal");
		System.out.printf("[WP-30] con il limite di %d goal: %d ms (migliore di 3), %d goal contati, nessun "
				+ "ordinamento%n", MAX_WAYPOINTS, bestLimited, limited.goals());
		assertTrue(bestLimited < MAX_MILLIS, "conteggio: " + bestLimited + " ms");

		// riquadri dello stesso mondo sotto il limite: il caso d'uso reale (1.200 × 1.200 ≈ 19.500 goal)
		for (int side : new int[] {1000, 1200}) {
			ChunkRect small = new ChunkRect(-side / 2, -side / 2, side / 2 - 1, side / 2 - 1);
			TrailGrid part = syntheticTrails(small, 0.05, 12345L, 1);
			part.excludeNearNew(1);
			long bestSmall = Long.MAX_VALUE;
			TrailLinePlanner.Plan smallPlan = null;
			for (int run = 0; run < 4; run++) {
				long s = System.nanoTime();
				smallPlan = TrailLinePlanner.plan(part, 12, start, MAX_WAYPOINTS);
				long ms = (System.nanoTime() - s) / 1_000_000;
				if (run > 0) {
					bestSmall = Math.min(bestSmall, ms);
				}
			}
			assertFalse(smallPlan.tooMany(), "riquadro " + side + " sotto il limite");
			System.out.printf("[WP-30] riquadro %d×%d: %d ms (migliore di 3), %d tratti, %d goal, nearest-neighbour "
							+ "%.1f km, finale %.1f km (-%.1f%%)%n", small.width(), small.height(), bestSmall,
					smallPlan.segments(), smallPlan.goals(), smallPlan.baselineLength() / 1000,
					smallPlan.length() / 1000, smallPlan.gainPercent());
			assertTrue(smallPlan.length() < smallPlan.baselineLength());
			assertTrue(bestSmall < MAX_MILLIS_ORDER, "riquadro: " + bestSmall + " ms");
		}
	}

	/**
	 * WP-65: sulla stessa griglia, il costo della stima dell'angolo al variare del limite delle sorgenti, con l'angolo che
	 * ne esce, poi il planner agli angoli di prova (il conteggio col limite dei goal sull'area intera, il piano completo
	 * sui riquadri) con la differenza tra {@link TrailLinePlanner.Plan#length} e la lunghezza dei waypoint arrotondati.
	 */
	@Test
	void perpendicularLinesOnTheSameGrid() {
		ChunkRect rect = new ChunkRect(-SIDE / 2, -SIDE / 2, SIDE / 2 - 1, SIDE / 2 - 1);
		TrailGrid grid = syntheticTrails(rect, 0.05, 12345L, 1);
		grid.excludeNearNew(1);
		System.out.printf("[WP-65] griglia %d×%d: %d bersagli%n", grid.width(), grid.height(), grid.count());
		for (int limit : SOURCE_LIMITS) {
			estimateTimes("area intera", grid, limit);
		}
		BlockXZ start = new BlockXZ(0, 0);
		for (int degrees : ANGLES) {
			long best = Long.MAX_VALUE;
			TrailLinePlanner.Plan plan = null;
			for (int run = 0; run < 4; run++) {
				long s = System.nanoTime();
				plan = TrailLinePlanner.plan(grid, 12, start, MAX_WAYPOINTS, degrees);
				long ms = (System.nanoTime() - s) / 1_000_000;
				if (run > 0) {
					best = Math.min(best, ms);
				}
			}
			assertTrue(plan.tooMany(), "l'area intera supera il limite dei goal");
			System.out.printf("[WP-65] %d°, con il limite di %d goal: %d ms (migliore di 3), %d linee, %d goal contati%n",
					degrees, MAX_WAYPOINTS, best, plan.lines(), plan.goals());
			assertTrue(best < MAX_MILLIS, "conteggio a " + degrees + "°: " + best + " ms");
		}
		for (int side : new int[] {1000, 1200}) {
			ChunkRect small = new ChunkRect(-side / 2, -side / 2, side / 2 - 1, side / 2 - 1);
			TrailGrid part = syntheticTrails(small, 0.05, 12345L, 1);
			part.excludeNearNew(1);
			estimateTimes("riquadro " + side, part, SOURCE_LIMITS[SOURCE_LIMITS.length - 1]);
			for (int degrees : ANGLES) {
				long best = Long.MAX_VALUE;
				TrailLinePlanner.Plan plan = null;
				for (int run = 0; run < 4; run++) {
					long s = System.nanoTime();
					plan = TrailLinePlanner.plan(part, 12, start, Integer.MAX_VALUE, degrees);
					long ms = (System.nanoTime() - s) / 1_000_000;
					if (run > 0) {
						best = Math.min(best, ms);
					}
				}
				double real = TrailLinePlannerTest.length(start, plan.waypoints());
				System.out.printf(Locale.ROOT, "[WP-65] riquadro %d, %d°: %d ms (migliore di 3), %d linee, %d tratti, "
								+ "%d goal, finale %.1f km (-%.1f%%), waypoint arrotondati %+.1f blocchi (%+.5f%%)%n", side,
						degrees, best, plan.lines(), plan.segments(), plan.goals(), plan.length() / 1000,
						plan.gainPercent(), real - plan.length(), 100 * (real - plan.length()) / plan.length());
				if (plan.goals() <= MAX_WAYPOINTS) {
					assertTrue(best < MAX_MILLIS_ORDER, "riquadro a " + degrees + "°: " + best + " ms");
				}
			}
		}
	}

	/** Migliore di tre esecuzioni di campione e stima su {@code grid}, con l'angolo che esce. */
	private static void estimateTimes(String what, TrailGrid grid, int limit) {
		long best = Long.MAX_VALUE;
		long sampling = Long.MAX_VALUE;
		TrailGapFiller.Angle angle = null;
		TrailGrid.Sample sample = null;
		for (int run = 0; run < 4; run++) {
			long s = System.nanoTime();
			sample = grid.sampleTargets(limit);
			long m = System.nanoTime();
			TrailGrid.Sample t = sample;
			angle = TrailAngle.estimate(t.xs(), t.zs(), t.count(), grid::angleClass);
			long e = System.nanoTime();
			if (run > 0) {
				sampling = Math.min(sampling, (m - s) / 1_000_000);
				best = Math.min(best, (e - s) / 1_000_000);
			}
		}
		System.out.printf(Locale.ROOT, "[WP-65] stima dell'angolo, %s, limite %d: %d ms (campione %d ms, migliore di 3), "
						+ "%d sorgenti su %d bersagli, angolo %d° (continuità %.3f su %d coppie)%n", what, limit, best,
				sampling, sample.count(), sample.targets(), angle.degrees(), angle.continuity(), angle.pairs());
	}

	/**
	 * WP-66: tratti, tile da leggere e taglio sulla stessa griglia, per fissare {@code TrailScanJob.MAX_CUT_GOALS}. Tre
	 * Overworld: vuoto, tutto caricato e il caso peggiore del conteggio, ogni riga di ogni disco caricata poco sopra la
	 * soglia (un chunk su otto), dove l'esito si decide tardi. I tile pieni sono lo stesso array, così la prova non chiede gigabyte.
	 */
	@Test
	void skipLoadedCutOnTheSameGrid() {
		ChunkRect rect = new ChunkRect(-SIDE / 2, -SIDE / 2, SIDE / 2 - 1, SIDE / 2 - 1);
		TrailGrid grid = syntheticTrails(rect, 0.05, 12345L, 1);
		grid.excludeNearNew(1);
		for (int degrees : new int[] {90, 45}) {
			TrailLinePlanner.Stretches s = null;
			long stretches = Long.MAX_VALUE;
			for (int run = 0; run < 3; run++) {
				long t = System.nanoTime();
				s = TrailLinePlanner.stretches(grid, 12, Integer.MAX_VALUE, degrees);
				stretches = Math.min(stretches, (System.nanoTime() - t) / 1_000_000);
			}
			double points = s.length() / 16 + s.goals();
			System.out.printf("[WP-66] %d°: %d tratti, %d goal (%.1f MB), ~%.1f milioni di punti, tratti in %d ms%n", degrees,
					s.segments(), s.goals(), s.goals() * 17 / 1e6, points / 1e6, stretches);
			for (int radius : new int[] {6, 32}) {
				long t = System.nanoTime();
				int tiles = TrailLoadedFilter.tiles(s, radius, key -> true).size();
				System.out.printf("[WP-66] %d°, raggio %d: %d tile attorno ai tratti in %d ms%n", degrees, radius, tiles,
						(System.nanoTime() - t) / 1_000_000);
				measureCut(s, radius, "vuoto", new TrailLoadedFilter.Chunks());
				measureCut(s, radius, "tutto caricato", world(rect, -1L));
				measureCut(s, radius, "un chunk su otto", world(rect, 0x0101_0101_0101_0101L));
			}
		}
	}

	private static void measureCut(TrailLinePlanner.Stretches s, int radius, String name, TrailLoadedFilter.Chunks chunks) {
		TrailLinePlanner.Stretches after = null;
		long best = Long.MAX_VALUE;
		for (int run = 0; run < 3; run++) {
			long t = System.nanoTime();
			after = TrailLoadedFilter.cut(s, chunks, radius, 12, MAX_WAYPOINTS);
			best = Math.min(best, (System.nanoTime() - t) / 1_000_000);
		}
		System.out.printf("[WP-66]   %s: taglio in %d ms, da %d a %d goal%n", name, best, s.goals(), after.goals());
		assertTrue(best < MAX_MILLIS_CUT, name + ": " + best + " ms");
	}

	/** L'Overworld sotto {@code rect} (chunk del Nether, ×8), ogni parola di ogni tile uguale a {@code word}. */
	private static TrailLoadedFilter.Chunks world(ChunkRect rect, long word) {
		long[] tile = new long[TrailLoadedFilter.Chunks.TILE_WORDS];
		java.util.Arrays.fill(tile, word);
		TrailLoadedFilter.Chunks chunks = new TrailLoadedFilter.Chunks();
		int t0 = (rect.minX() * 8 >> Lod.TILE_SHIFT) - 1;
		int t1 = (rect.maxX() * 8 >> Lod.TILE_SHIFT) + 1;
		for (int tz = t0; tz <= t1; tz++) {
			for (int tx = t0; tx <= t1; tx++) {
				chunks.put(tx, tz, tile);
			}
		}
		return chunks;
	}

	/**
	 * Le trail di {@code fill trails} su {@code rect}, bersaglio solo OLD e OLD_GEN; con {@code margin > 0} anche i
	 * chunk NEW, nel rettangolo e nel margine.
	 */
	static TrailGrid syntheticTrails(ChunkRect rect, double density, long seed, int margin) {
		SyntheticPattern pattern = SyntheticPattern.create(SyntheticPattern.Kind.TRAILS, density, seed);
		TrailGrid grid = TrailGrid.covering(rect, 0, margin);
		ChunkRect clip = margin == 0 ? rect
				: new ChunkRect(rect.minX() - margin, rect.minZ() - margin, rect.maxX() + margin, rect.maxZ() + margin);
		byte[] tile = new byte[Lod.TILE_SIZE * Lod.TILE_SIZE];
		int old = CellState.OLD.id();
		int oldGen = CellState.OLD_GEN.id();
		int fresh = CellState.NEW.id();
		int superShift = SyntheticPattern.SUPER_SHIFT - Lod.TILE_SHIFT;
		int tx0 = clip.minX() >> Lod.TILE_SHIFT;
		int tx1 = clip.maxX() >> Lod.TILE_SHIFT;
		int tz0 = clip.minZ() >> Lod.TILE_SHIFT;
		int tz1 = clip.maxZ() >> Lod.TILE_SHIFT;
		// per superblocchi, come SyntheticFill: le trail di un superblocco si generano una volta sola
		for (int sz = tz0 >> superShift; sz <= tz1 >> superShift; sz++) {
			for (int sx = tx0 >> superShift; sx <= tx1 >> superShift; sx++) {
				for (int tz = Math.max(tz0, sz << superShift); tz <= Math.min(tz1, ((sz + 1) << superShift) - 1); tz++) {
					for (int tx = Math.max(tx0, sx << superShift); tx <= Math.min(tx1, ((sx + 1) << superShift) - 1);
							tx++) {
						java.util.Arrays.fill(tile, (byte) 0);
						pattern.fillTile(tx, tz, clip, tile);
						for (int i = 0; i < tile.length; i++) {
							int s = tile[i];
							if (s == 0) {
								continue;
							}
							int cx = (tx << Lod.TILE_SHIFT) + (i & (Lod.TILE_SIZE - 1));
							int cz = (tz << Lod.TILE_SHIFT) + (i >> Lod.TILE_SHIFT);
							if ((s == old || s == oldGen) && rect.contains(cx, cz)) {
								grid.set(cx - grid.originX(), cz - grid.originZ());
							} else if (s == fresh && margin > 0) {
								grid.setNew(cx - grid.originX(), cz - grid.originZ());
							}
						}
					}
				}
			}
		}
		return grid;
	}
}
