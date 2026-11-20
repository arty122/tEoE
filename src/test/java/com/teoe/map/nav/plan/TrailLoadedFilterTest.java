package com.teoe.map.nav.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.TileKey;
import com.teoe.map.nav.plan.TrailLinePlanner.Goals;
import com.teoe.map.nav.plan.TrailLinePlanner.Plan;
import com.teoe.map.nav.plan.TrailLinePlanner.Stretches;
import com.teoe.map.nav.plan.TrailLoadedFilter.Chunks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Il taglio dei tratti sulle zone già caricate in Overworld (WP-66): i casi della specifica su una linea orizzontale, il
 * confronto con un riferimento senza bit a ogni angolo e sui confini dei tile, limite dei goal, determinismo e tile da
 * leggere.
 */
class TrailLoadedFilterTest {
	private static final int GAP = 12;
	private static final int RADIUS = 6;
	private static final BlockXZ START = new BlockXZ(0, 0);
	/** La Z del chunk della linea di {@link #row}: la linea sta a Z 64. */
	private static final int LINE_CZ = 4;
	/** Con il raggio 6 e una zona piena un punto è coperto fino a questi chunk oltre il bordo. */
	private static final int REACH = 4;

	/** Una riga di {@code cells} celle del Nether: una linea orizzontale a Z 64, da X 64 a {@code cells × 128 − 64}. */
	private static Stretches row(int cells) {
		TrailGrid grid = new TrailGrid(0, 0, 0, cells, 1);
		for (int x = 0; x < cells; x++) {
			grid.set(x, 0);
		}
		return TrailLinePlanner.stretches(grid, GAP, Integer.MAX_VALUE, TrailLinePlanner.HORIZONTAL);
	}

	/** I chunk caricati da {@code fromCx} a {@code toCx}, in una striscia alta 2 × 9 + 1 chunk attorno alla linea. */
	private static void strip(Chunks chunks, int fromCx, int toCx) {
		for (int cx = fromCx; cx <= toCx; cx++) {
			for (int cz = LINE_CZ - 9; cz <= LINE_CZ + 9; cz++) {
				chunks.set(cx, cz);
			}
		}
	}

	private static Stretches cut(Stretches s, Chunks chunks) {
		return TrailLoadedFilter.cut(s, chunks, RADIUS, GAP, Integer.MAX_VALUE);
	}

	/** La {@code u} dei goal in ordine di linea e di {@code u}. */
	private static List<Double> goals(Stretches s) {
		List<Double> out = new ArrayList<>();
		for (int i = 0; i < s.g.n; i++) {
			out.add(s.g.exactU[i]);
		}
		return out;
	}

	/** Il raggio è metà di {@code navRowGap}, in tutto l'intervallo dell'opzione: mai fuori dai limiti del filtro. */
	@Test
	void theRadiusIsHalfTheRowGap() {
		assertEquals(RADIUS, TrailLoadedFilter.radiusFor(GAP));
		assertEquals(1, TrailLoadedFilter.radiusFor(1));
		assertEquals(1, TrailLoadedFilter.radiusFor(3));
		assertEquals(6, TrailLoadedFilter.radiusFor(13));
		assertEquals(TrailLoadedFilter.MAX_RADIUS, TrailLoadedFilter.radiusFor(64));
	}

	@Test
	void aStretchWithoutLoadedChunksStaysTheSame() {
		Stretches s = row(40);
		Stretches got = cut(s, new Chunks());
		assertEquals(goals(s), goals(got));
		assertEquals(s.segments(), got.segments());
		assertEquals(s.goals(), got.goals());
		assertEquals(s.length(), got.length());
		assertEquals(TrailLinePlanner.order(s, START), TrailLinePlanner.order(got, START));
	}

	@Test
	void everythingCoveredLeavesNoGoals() {
		Stretches s = row(10);
		Chunks chunks = new Chunks();
		strip(chunks, -20, 100);
		Stretches got = cut(s, chunks);
		assertTrue(got.isEmpty());
		assertEquals(0, got.segments());
		assertFalse(got.tooMany());
		assertEquals(s.lines(), got.lines());
		Plan plan = TrailLinePlanner.order(got, START);
		assertTrue(plan.isEmpty());
		assertTrue(plan.waypoints().isEmpty());
	}

	@Test
	void loadedEndsKeepTheMiddle() {
		Chunks chunks = new Chunks();
		strip(chunks, -20, 39);
		strip(chunks, 280, 340);
		Stretches got = cut(row(40), chunks);
		assertEquals(1, got.segments());
		assertEquals(2, got.goals());
		double first = got.g.exactU[0];
		double last = got.g.exactU[1];
		assertEquals((40 + REACH) * 16, first, 16, "il taglio è appena oltre il bordo della zona");
		assertEquals((280 - REACH) * 16, last, 2 * 16, "il taglio è appena oltre il bordo della zona");
	}

	@Test
	void aLoadedEndShortensTheStretch() {
		Stretches s = row(40);
		Chunks chunks = new Chunks();
		strip(chunks, -20, 99);
		Stretches got = cut(s, chunks);
		assertEquals(1, got.segments());
		assertEquals(s.g.exactU[1], got.g.exactU[1], "l'altro estremo non si muove");
		assertTrue(got.g.exactU[0] > 99 * 16);
		assertTrue(got.length() < s.length());
	}

	/** Il caso dell'operatore: una coppia percorsa fino a metà resta una coppia dal bordo della zona all'estremo. */
	@Test
	void aPairStoppedHalfwayStaysAPairOnTheRest() {
		Stretches s = row(40);
		double b = s.g.exactU[1];
		// fermo al chunk 150, con la distanza di rendering 9: caricato fino al chunk 159
		int stop = 150;
		Chunks chunks = new Chunks();
		strip(chunks, 4 - 9, stop + 9);
		Stretches got = cut(s, chunks);
		assertEquals(1, got.segments());
		assertEquals(2, got.goals(), "una coppia, non il goal singolo dell'estremo");
		assertEquals(TrailLinePlanner.FIRST, got.g.kind[0]);
		assertEquals(TrailLinePlanner.SECOND, got.g.kind[1]);
		assertEquals(b, got.g.exactU[1]);
		double m = got.g.exactU[0];
		assertTrue(m > stop * 16, "M sta davanti al punto di arresto: " + m);
		assertTrue(m < (stop + 9 + RADIUS) * 16, "M sta sul bordo della zona caricata: " + m);
	}

	@Test
	void aLoadedPartLeavingOneChunkGivesASingleGoal() {
		Stretches s = row(4);
		double b = s.g.exactU[1];
		// tutti i punti del tratto coperti tranne l'ultimo: si cerca il bordo che lascia un punto solo
		Stretches single = null;
		for (int edge = 0; edge < 60 && single == null; edge++) {
			Chunks chunks = new Chunks();
			strip(chunks, -20, edge);
			Stretches got = cut(s, chunks);
			if (got.goals() == 1) {
				single = got;
			}
		}
		assertTrue(single != null, "un bordo lascia un punto solo");
		assertEquals(1, single.segments());
		assertEquals(TrailLinePlanner.SINGLE, single.g.kind[0]);
		assertEquals(b, single.g.exactU[0]);
	}

	@Test
	void aShortLoadedPartAtAnEndIsCutAnyway() {
		Stretches s = row(40);
		Chunks chunks = new Chunks();
		strip(chunks, -20, 7); // la linea parte dal chunk 4: coperti pochi punti, meno di navRowGap
		Stretches got = cut(s, chunks);
		assertEquals(1, got.segments());
		assertTrue(got.g.exactU[0] > s.g.exactU[0], "il primo goal si sposta");
		assertTrue(got.g.exactU[0] - s.g.exactU[0] < GAP * 16, "la parte tagliata è corta");
	}

	/** Una zona caricata larga {@code covered} chunk: i punti coperti sono {@link #REACH} in più per lato. */
	private static Chunks middle(int from, int covered) {
		Chunks chunks = new Chunks();
		strip(chunks, from, from + covered - 1);
		return chunks;
	}

	@Test
	void aShortLoadedMiddleDoesNotCut() {
		Stretches s = row(40);
		Stretches got = cut(s, middle(100, GAP - 2 * REACH - 1));
		assertEquals(goals(s), goals(got), "il tratto resta intero");
		assertEquals(1, got.segments());
	}

	@Test
	void aLongLoadedMiddleGivesTwoStretches() {
		Stretches s = row(40);
		Stretches got = cut(s, middle(100, 60));
		assertEquals(2, got.segments());
		assertEquals(4, got.goals());
		assertEquals(s.g.exactU[0], got.g.exactU[0]);
		assertEquals(s.g.exactU[1], got.g.exactU[3]);
		assertTrue(got.g.exactU[1] < 100 * 16 + RADIUS * 16);
		assertTrue(got.g.exactU[2] > 159 * 16 - RADIUS * 16);
		assertEquals(TrailLinePlanner.SECOND, got.g.kind[1]);
		assertEquals(TrailLinePlanner.FIRST, got.g.kind[2]);
	}

	/** La parte coperta interna che taglia è quella di almeno {@code navRowGap} punti, non di più. */
	@Test
	void theLoadedMiddleCutsFromTheRowGap() {
		Stretches s = row(40);
		int shortest = -1;
		for (int covered = 1; covered < 60 && shortest < 0; covered++) {
			Stretches got = cut(s, middle(100, covered));
			if (got.segments() == 2) {
				shortest = covered;
				assertEquals(GAP * 16.0, got.g.exactU[2] - got.g.exactU[1] - 16, 16.0,
						"i punti coperti tra i due tratti sono navRowGap");
			}
		}
		assertEquals(GAP - 2 * REACH, shortest, "la zona più stretta che taglia");
		assertEquals(1, TrailLoadedFilter.cut(s, middle(100, shortest), RADIUS, GAP + 1, Integer.MAX_VALUE).segments(),
				"con una distanza maggiore la stessa parte non taglia");
	}

	@Test
	void anIsolatedChunkIsBelowTheThreshold() {
		Stretches s = row(40);
		Chunks chunks = new Chunks();
		chunks.set(100, LINE_CZ);
		assertEquals(goals(s), goals(cut(s, chunks)));
	}

	/** Il disco di raggio 6 ha 113 chunk: ne servono 12, cioè almeno il 10%. Con il raggio 1 ne basta uno su 5. */
	@Test
	void thePointIsCoveredFromTheThreshold() {
		assertEquals(10, TrailLoadedFilter.COVERED_PERCENT);
		TrailGrid grid = new TrailGrid(0, 0, 0, 1, 1);
		grid.set(0, 0);
		Stretches s = TrailLinePlanner.stretches(grid, GAP, Integer.MAX_VALUE, TrailLinePlanner.HORIZONTAL);
		assertEquals(1, s.goals());
		Chunks chunks = new Chunks();
		for (int cx = 4 - 5; cx <= 4 + 5; cx++) {
			chunks.set(cx, LINE_CZ);
		}
		assertEquals(1, TrailLoadedFilter.cut(s, chunks, RADIUS, GAP, Integer.MAX_VALUE).goals(), "11 su 113");
		chunks.set(4 + 6, LINE_CZ);
		assertEquals(0, TrailLoadedFilter.cut(s, chunks, RADIUS, GAP, Integer.MAX_VALUE).goals(),
				"12 su 113: goal singolo tolto");

		Chunks one = new Chunks();
		one.set(5, LINE_CZ);
		assertEquals(0, TrailLoadedFilter.cut(s, one, 1, GAP, Integer.MAX_VALUE).goals(), "1 su 5");
	}

	@Test
	void theGoalLimitHoldsAfterTheCut() {
		Stretches s = row(4000);
		// una serie di parti lunghe coperte: 4 goal in più ogni 100 chunk
		Chunks chunks = new Chunks();
		for (int cx = 100; cx < 4000 * 8 - 100; cx += 200) {
			strip(chunks, cx, cx + 99);
		}
		Stretches free = cut(s, chunks);
		assertTrue(free.goals() > 100, free.goals() + " goal");

		Stretches limited = TrailLoadedFilter.cut(s, chunks, RADIUS, GAP, 100);
		assertTrue(limited.tooMany());
		assertEquals(free.goals(), limited.goals(), "i goal si contano anche oltre il limite");
		assertEquals(free.segments(), limited.segments());
		Plan plan = TrailLinePlanner.order(limited, START);
		assertTrue(plan.tooMany());
		assertTrue(plan.waypoints().isEmpty());

		Stretches enough = TrailLoadedFilter.cut(s, chunks, RADIUS, GAP, (int) free.goals());
		assertFalse(enough.tooMany());
		assertEquals(goals(free), goals(enough));
	}

	@Test
	void theResultDependsOnlyOnTheInput() {
		TrailGrid grid = randomGrid(new Random(7), 60, 60);
		Stretches s = TrailLinePlanner.stretches(grid, GAP, Integer.MAX_VALUE, 30);
		Chunks chunks = randomChunks(new Random(8), s, 40);
		Plan a = TrailLinePlanner.order(cut(s, chunks), START);
		Plan b = TrailLinePlanner.order(cut(s, chunks), START);
		assertEquals(a, b);
		assertTrue(a.goals() > 0);
	}

	/** Il riordino lavora sui tratti rimasti: le coppie restano unite e tutti i goal tagliati sono nel percorso. */
	@Test
	void theOrderWorksOnTheStretchesLeft() {
		TrailGrid grid = randomGrid(new Random(11), 80, 80);
		Stretches s = TrailLinePlanner.stretches(grid, GAP, Integer.MAX_VALUE, 135);
		Stretches got = cut(s, randomChunks(new Random(12), s, 30));
		Plan plan = TrailLinePlanner.order(got, START);
		assertEquals(got.goals(), plan.waypoints().size());
		assertEquals(got.segments(), plan.segments());
		assertTrue(got.goals() < s.goals() || got.segments() >= s.segments());
	}

	@ParameterizedTest
	@CsvSource({"0, 6", "30, 6", "45, 1", "90, 6", "135, 32", "17, 32", "171, 3"})
	void linesAtAnyAngleMatchTheReference(int degrees, int radius) {
		for (int seed = 0; seed < 6; seed++) {
			Random random = new Random(seed * 31L + degrees);
			// un'origine negativa: i tile hanno indici negativi e il disco passa da un tile all'altro
			TrailGrid grid = new TrailGrid(-30, -30, 0, 60, 60);
			for (int i = 0; i < 2500; i++) {
				grid.set(random.nextInt(60), random.nextInt(60));
			}
			for (int z = 25; z < 35; z++) {
				for (int x = 0; x < 60; x++) {
					grid.set(x, z);
				}
			}
			Stretches s = TrailLinePlanner.stretches(grid, GAP, Integer.MAX_VALUE, degrees);
			Set<Long> loaded = new HashSet<>();
			Chunks chunks = new Chunks();
			fillBlobs(random, s, loaded, chunks);
			List<double[]> expected = reference(s, loaded, radius, GAP);
			Stretches got = TrailLoadedFilter.cut(s, chunks, radius, GAP, Integer.MAX_VALUE);
			assertEquals(expected.size(), got.segments(), "angolo " + degrees + ", seme " + seed);
			int i = 0;
			for (double[] e : expected) {
				assertEquals(e[0], got.g.exactU[i++], "angolo " + degrees + ", seme " + seed);
				if (e[1] != e[0]) {
					assertEquals(e[1], got.g.exactU[i++], "angolo " + degrees + ", seme " + seed);
				}
			}
			assertEquals(i, got.goals());
			assertTrue(got.goals() != s.goals() || !goals(got).equals(goals(s)) || loaded.isEmpty(), "il taglio agisce");
		}
	}

	/** Dischi di chunk caricati attorno a punti dei tratti, per avere confini netti e parti di ogni lunghezza. */
	private static void fillBlobs(Random random, Stretches s, Set<Long> loaded, Chunks chunks) {
		Goals g = s.g;
		for (int b = 0; b < 40; b++) {
			int i = random.nextInt(g.n);
			double v = g.lineV[g.lineOf[i]];
			int cx = (int) Math.floor(s.x(g.exactU[i], v) / 16) + random.nextInt(60) - 30;
			int cz = (int) Math.floor(s.z(g.exactU[i], v) / 16) + random.nextInt(60) - 30;
			int r = 8 + random.nextInt(40);
			for (int dz = -r; dz <= r; dz++) {
				for (int dx = -r; dx <= r; dx++) {
					if (dx * dx + dz * dz <= r * r) {
						chunks.set(cx + dx, cz + dz);
						loaded.add(key(cx + dx, cz + dz));
					}
				}
			}
		}
	}

	private static long key(int cx, int cz) {
		return (long) cx << 32 | cz & 0xFFFFFFFFL;
	}

	/** Il taglio scritto per punti, senza bit né tile: per ogni tratto rimasto {@code {first, last}}. */
	private static List<double[]> reference(Stretches s, Set<Long> loaded, int radius, int gap) {
		Goals g = s.g;
		List<double[]> out = new ArrayList<>();
		for (int k = 0; k < g.m; k++) {
			double v = g.lineV[k];
			for (int i = g.lineStart[k]; i < g.lineStart[k + 1]; i++) {
				boolean pair = g.kind[i] != TrailLinePlanner.SINGLE;
				double first = g.exactU[i];
				double last = pair ? g.exactU[++i] : first;
				int n = pair ? Math.max(2, (int) Math.ceil((last - first) / 16) + 1) : 1;
				double[] u = new double[n];
				boolean[] covered = new boolean[n];
				for (int p = 0; p < n; p++) {
					u[p] = p == n - 1 ? last : first + (last - first) * p / (n - 1);
					covered[p] = covered(s, loaded, radius, u[p], v);
				}
				// le parti coperte interne corte non contano
				int p = 0;
				while (p < n) {
					if (!covered[p]) {
						p++;
						continue;
					}
					int e = p;
					while (e < n && covered[e]) {
						e++;
					}
					if (p > 0 && e < n && e - p < gap) {
						for (int q = p; q < e; q++) {
							covered[q] = false;
						}
					}
					p = e;
				}
				p = 0;
				while (p < n) {
					if (covered[p]) {
						p++;
						continue;
					}
					int e = p;
					while (e + 1 < n && !covered[e + 1]) {
						e++;
					}
					out.add(new double[] {u[p], u[e]});
					p = e + 1;
				}
			}
		}
		return out;
	}

	private static boolean covered(Stretches s, Set<Long> loaded, int radius, double u, double v) {
		int cx = (int) Math.floor(s.x(u, v) / 16);
		int cz = (int) Math.floor(s.z(u, v) / 16);
		int cells = 0;
		int hit = 0;
		for (int dz = -radius; dz <= radius; dz++) {
			for (int dx = -radius; dx <= radius; dx++) {
				if (dx * dx + dz * dz <= radius * radius) {
					cells++;
					hit += loaded.contains(key(cx + dx, cz + dz)) ? 1 : 0;
				}
			}
		}
		return hit * 100 >= cells * TrailLoadedFilter.COVERED_PERCENT;
	}

	private static TrailGrid randomGrid(Random random, int width, int height) {
		TrailGrid grid = new TrailGrid(0, 0, 0, width, height);
		for (int z = 0; z < height; z++) {
			for (int x = 0; x < width; x++) {
				if (random.nextInt(3) != 0) {
					grid.set(x, z);
				}
			}
		}
		return grid;
	}

	/** {@code percent} dei tile 1×1 di 32 chunk attorno ai tratti pieni di chunk caricati. */
	private static Chunks randomChunks(Random random, Stretches s, int percent) {
		Chunks chunks = new Chunks();
		for (int bz = -40; bz < 80; bz++) {
			for (int bx = -40; bx < 80; bx++) {
				if (random.nextInt(100) < percent) {
					for (int z = 0; z < 32; z++) {
						for (int x = 0; x < 32; x++) {
							chunks.set(bx * 32 + x, bz * 32 + z);
						}
					}
				}
			}
		}
		return chunks;
	}

	@Test
	void theTilesToReadAreTheOnesNearTheStretches() {
		// una linea da X 64 a X 5056: chunk 4..316, tile 0 e 1, Z chunk 4
		Stretches s = row(40);
		Set<TileKey> asked = new HashSet<>();
		List<TileKey> got = TrailLoadedFilter.tiles(s, RADIUS, key -> {
			assertTrue(asked.add(key), "ogni tile si chiede una volta: " + key);
			return key.x() != 1 || key.z() != 0;
		});
		assertEquals(Set.of(new TileKey(0, -1, -1), new TileKey(0, 0, -1), new TileKey(0, 1, -1), new TileKey(0, -1, 0),
				new TileKey(0, 0, 0), new TileKey(0, 1, 0)), asked, "entro R dai punti, anche oltre il bordo dei tile");
		assertEquals(5, got.size(), "senza il tile assente");
		assertFalse(got.contains(new TileKey(0, 1, 0)));
		assertEquals(got.size(), new HashSet<>(got).size());
		assertTrue(TrailLoadedFilter.tiles(s, RADIUS, key -> false).isEmpty());
	}

	@Test
	void tooManyStretchesAndWrongArgumentsAreRefused() {
		Stretches few = row(4);
		TrailGrid grid = new TrailGrid(0, 0, 0, 40, 1);
		for (int x = 0; x < 40; x += 2) {
			grid.set(x, 0);
		}
		Stretches tooMany = TrailLinePlanner.stretches(grid, GAP, 3, TrailLinePlanner.HORIZONTAL);
		assertTrue(tooMany.tooMany());
		Chunks chunks = new Chunks();
		assertThrows(IllegalArgumentException.class, () -> cut(tooMany, chunks));
		assertThrows(IllegalArgumentException.class, () -> TrailLoadedFilter.tiles(tooMany, RADIUS, k -> true));
		assertThrows(IllegalArgumentException.class, () -> TrailLoadedFilter.cut(few, chunks, 0, GAP, 10));
		assertThrows(IllegalArgumentException.class, () -> TrailLoadedFilter.cut(few, chunks, 33, GAP, 10));
		assertThrows(IllegalArgumentException.class, () -> TrailLoadedFilter.cut(few, chunks, RADIUS, 0, 10));
		assertThrows(IllegalArgumentException.class, () -> chunks.put(0, 0, new long[3]));
	}
}
