package com.teoe.map.nav.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * {@link TrailLinePlanner} (WP-23): linee orizzontali, cosa vede una linea (solo la riga che attraversa, niente
 * fascia), coppie e goal singoli, coordinate ai livelli ≥ 1, determinismo e limite dei goal. L'ordine (WP-30): mai più
 * lungo del nearest-neighbour con le coppie inseparabili (un'implementazione di riferimento O(n²)) né della serpentina,
 * coppie sempre consecutive, il tratto lasciato indietro dal nearest-neighbour, scarto dall'ottimo (programmazione
 * dinamica sui sottoinsiemi) su istanze piccole e guadagno sulle trail reali delle immagini del WP-27. Le linee
 * perpendicolari (WP-65): i casi qui sopra sono l'angolo 90°, identico alle linee orizzontali; agli altri angoli linee
 * ortogonali alla trail, celle attraversate contro un riferimento senza percorso nella griglia, incroci, limite dei goal,
 * coppie consecutive, determinismo e arrotondamento ai blocchi.
 */
class TrailLinePlannerTest {
	static final int GAP = 12;
	/** Lato di una cella a L0 in blocchi dell'Overworld: un chunk del Nether = 8 chunk OW = 128 blocchi. */
	static final int CELL = 128;
	/** L'impronta di {@link #horizontalFingerprint} presa dal planner di {@code main} prima del WP-65. */
	private static final long GOLDEN_HORIZONTAL = 2917979491397440786L;

	private static BlockXZ p(int x, int z) {
		return new BlockXZ(x, z);
	}

	/** Il centro della cella {@code c} (relativa a un'origine 0) a L0, in blocchi OW. */
	private static int c0(int c) {
		return c * CELL + CELL / 2;
	}

	// ------------------------------------------------------------------ forme

	@Test
	void aHorizontalTrailOneCellWideGivesOnePairAtItsEnds() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 100, 30);
		for (int x = 5; x <= 80; x++) {
			grid.set(x, 10);
		}
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, p(0, 0));
		assertEquals(List.of(p(c0(5), c0(10)), p(c0(80), c0(10))), plan.waypoints());
		assertEquals(1, plan.lines());
		assertEquals(1, plan.segments());
		assertEquals(2, plan.goals());
		// dal lato opposto la coppia si percorre al contrario
		TrailLinePlanner.Plan back = TrailLinePlanner.plan(grid, GAP, p(20_000, 0));
		assertEquals(List.of(p(c0(80), c0(10)), p(c0(5), c0(10))), back.waypoints());
	}

	@Test
	void aVerticalTrailOneCellWideGivesOneGoalPerLineInOrder() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 40, 60);
		for (int z = 0; z < 60; z++) {
			grid.set(20, z);
		}
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, p(0, 0));
		int lines = (60 * CELL - 1 - CELL / 2) / (GAP * 16) + 1;
		assertEquals(lines, plan.lines());
		assertEquals(lines, plan.waypoints().size(), "un goal per linea");
		for (int k = 0; k < lines; k++) {
			assertEquals(p(c0(20), CELL / 2 + k * GAP * 16), plan.waypoints().get(k));
		}
		// partendo dal fondo l'ordine si inverte
		TrailLinePlanner.Plan up = TrailLinePlanner.plan(grid, GAP, p(0, 100_000));
		assertEquals(plan.waypoints().reversed(), up.waypoints());
	}

	@Test
	void aDiagonalTrailGivesPairsOrSinglesPerLineWithPairsAlwaysConsecutive() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 300, 200);
		for (int z = 0; z < 200; z++) {
			int thick = z % 3 == 0 ? 1 : 3;
			for (int x = z; x < z + thick; x++) {
				grid.set(x, z);
			}
		}
		BlockXZ start = p(0, 0);
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, start);
		List<Stretch> stretches = stretches(grid, GAP);
		assertTrue(stretches.stream().anyMatch(s -> s.pair()) && stretches.stream().anyMatch(s -> !s.pair()),
				"coppie e singoli");
		assertStretchesConsecutive(stretches, plan.waypoints());
		assertNotLongerThanTheReferences(grid, GAP, start, plan);
		// lungo la diagonale: Z mai decrescente partendo dall'angolo in alto a sinistra
		for (int i = 1; i < plan.waypoints().size(); i++) {
			assertTrue(plan.waypoints().get(i).z() >= plan.waypoints().get(i - 1).z());
		}
	}

	@Test
	void aHorizontalTrailBetweenTwoLinesGivesNoGoal() {
		// gap 12: linee a Z 64, 256, 448 (righe 0, 2, 3); la riga 1 non la attraversa nessuna linea
		TrailGrid grid = new TrailGrid(0, 0, 0, 100, 4);
		grid.set(0, 0);
		for (int x = 10; x <= 50; x++) {
			grid.set(x, 1); // trail orizzontale larga un chunk del Nether tra due linee
		}
		grid.set(0, 3);
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, p(0, 0));
		assertEquals(3, plan.lines());
		assertEquals(List.of(p(c0(0), 64), p(c0(0), 448)), plan.waypoints(),
				"nessun goal dalla riga 1 (limite accettato, niente fascia)");
		// da sola, la stessa trail ha la sua linea al centro della riga: una coppia
		TrailGrid alone = new TrailGrid(0, 0, 0, 100, 4);
		for (int x = 10; x <= 50; x++) {
			alone.set(x, 1);
		}
		assertEquals(List.of(p(c0(10), c0(1)), p(c0(50), c0(1))),
				TrailLinePlanner.plan(alone, GAP, p(0, 0)).waypoints());
	}

	@Test
	void aLineSeesOnlyTheRowItCrosses() {
		// linee a Z 64 (riga 0) e 256 (riga 2): i bersagli della riga 1, vicina a entrambe, non entrano
		TrailGrid grid = new TrailGrid(0, 0, 0, 60, 3);
		grid.set(0, 0);
		for (int x = 30; x <= 40; x++) {
			grid.set(x, 1);
		}
		for (int x = 10; x <= 20; x++) {
			grid.set(x, 2);
		}
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, p(0, 0));
		assertEquals(2, plan.lines());
		assertEquals(List.of(p(c0(0), 64), p(c0(10), 256), p(c0(20), 256)), plan.waypoints());
		for (BlockXZ w : plan.waypoints()) {
			assertFalse(w.x() >= 30 * CELL && w.x() < 41 * CELL, "goal della riga non attraversata: " + w);
		}
	}

	@Test
	void anIsolatedCellGivesOneGoalWithoutNoiseFilter() {
		TrailGrid grid = new TrailGrid(-5, 7, 0, 10, 10);
		grid.set(2, 3);
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, p(0, 0));
		assertEquals(List.of(p((-5 + 2) * CELL + 64, (7 + 3) * CELL + 64)), plan.waypoints());
		assertEquals(1, plan.lines());
		assertEquals(1, plan.segments());
	}

	@Test
	void theFirstLineIsAtTheCenterOfTheTopRowAndTheStepIsGapTimes16() {
		int gap = 5;
		TrailGrid grid = new TrailGrid(0, 0, 0, 10, 50);
		for (int z = 7; z <= 30; z++) {
			grid.set(3, z);
		}
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, gap, p(0, 0));
		int z0 = 7 * CELL + CELL / 2;
		int lines = (31 * CELL - 1 - z0) / (gap * 16) + 1;
		assertEquals(lines, plan.lines());
		List<Integer> zs = plan.waypoints().stream().map(BlockXZ::z).toList();
		List<Integer> expected = new ArrayList<>();
		for (int k = 0; k < lines; k++) {
			expected.add(z0 + k * gap * 16);
		}
		assertEquals(expected, zs);
		assertTrue(zs.getLast() < 31 * CELL, "l'ultima linea è ancora sulla riga 30");
	}

	@Test
	void coarseLevelsUseCellsOf2PowLNetherChunks() {
		// L2: una cella = 4 × 4 chunk del Nether = 512 blocchi OW; origine (3, -2) in celle → (1536, -1024) blocchi
		TrailGrid grid = new TrailGrid(3, -2, 2, 10, 1);
		grid.set(1, 0);
		for (int x = 4; x <= 6; x++) {
			grid.set(x, 0);
		}
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, p(2304, -768));
		// la riga 0 (512 blocchi) è attraversata da due linee: Z relative 256 e 448 → -768 e -576
		assertEquals(2, plan.lines());
		assertEquals(4, plan.segments());
		assertEquals(List.of(p(2304, -768), p(2304, -576), p(3840, -576), p(4864, -576), p(4864, -768),
				p(3840, -768)), plan.waypoints());
		// e L1 (celle di 256 blocchi), origine negativa
		TrailGrid l1 = new TrailGrid(-4, 0, 1, 8, 2);
		l1.set(0, 1);
		TrailLinePlanner.Plan one = TrailLinePlanner.plan(l1, GAP, p(0, 0));
		assertEquals(List.of(p(-4 * 256 + 128, 256 + 128)), one.waypoints());
	}

	// ------------------------------------------------------------------ ordine

	@Test
	void theBaselineIsTheNearestNeighbourAndTheOrderIsNotLonger() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 60, 40);
		// tre trail orizzontali su righe attraversate (Z 64 → riga 0, 448 → riga 3, 1024 → riga 8) e due celle
		for (int x = 10; x <= 30; x++) {
			grid.set(x, 0);
		}
		for (int x = 40; x <= 55; x++) {
			grid.set(x, 3);
		}
		for (int x = 0; x <= 5; x++) {
			grid.set(x, 8);
		}
		grid.set(58, 0);
		grid.set(2, 3);
		BlockXZ start = p(c0(45), 300);
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, start);
		assertEquals(length(start, reference(grid, GAP, start)), plan.baselineLength(), 1e-6,
				"il confronto è con il nearest-neighbour del WP-23");
		assertEquals(length(start, plan.waypoints()), plan.length(), 1e-6);
		assertTrue(plan.length() < plan.baselineLength(), "qui il nearest-neighbour lascia indietro la riga 0");
		assertTrue(plan.gainPercent() > 0);
		assertStretchesConsecutive(stretches(grid, GAP), plan.waypoints());
	}

	@Test
	void aStretchLeftBehindByTheNearestNeighbourIsTakenOnTheWay() {
		// linea a Z 64: un goal singolo S (colonna 0) e la coppia A..B (colonne 10..20); linea a Z 448: la coppia C..D
		// (colonne 22..40). Partendo da A il nearest-neighbour fa A, B, C, D e torna a S (~9,2 km); meglio S, A, B, C, D
		TrailGrid grid = new TrailGrid(0, 0, 0, 50, 4);
		grid.set(0, 0);
		for (int x = 10; x <= 20; x++) {
			grid.set(x, 0);
		}
		for (int x = 22; x <= 40; x++) {
			grid.set(x, 3);
		}
		BlockXZ start = p(c0(10), 64);
		List<BlockXZ> nearest = reference(grid, GAP, start);
		assertEquals(List.of(p(c0(10), 64), p(c0(20), 64), p(c0(22), 448), p(c0(40), 448), p(c0(0), 64)), nearest);
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, start);
		assertEquals(List.of(p(c0(0), 64), p(c0(10), 64), p(c0(20), 64), p(c0(22), 448), p(c0(40), 448)),
				plan.waypoints());
		assertTrue(plan.length() < 0.75 * plan.baselineLength(), plan.length() + " su " + plan.baselineLength());
	}

	@Test
	void smallInstancesAreCloseToTheOptimum() {
		Random rnd = new Random(30);
		int cases = 0;
		int optimal = 0;
		double sumGap = 0;
		double maxGap = 0;
		while (cases < 300) {
			TrailGrid grid = new TrailGrid(0, 0, 0, 10 + rnd.nextInt(40), 5 + rnd.nextInt(30));
			int cells = 1 + rnd.nextInt(40);
			for (int c = 0; c < cells; c++) {
				int x = rnd.nextInt(grid.width());
				int z = rnd.nextInt(grid.height());
				int len = rnd.nextInt(4) == 0 ? 1 + rnd.nextInt(8) : 1;
				for (int k = 0; k < len && x + k < grid.width(); k++) {
					grid.set(x + k, z);
				}
			}
			int gap = 1 + rnd.nextInt(12);
			List<Stretch> stretches = stretches(grid, gap);
			if (stretches.size() < 2 || stretches.size() > 10) {
				continue;
			}
			cases++;
			BlockXZ start = p(rnd.nextInt(8_000) - 2_000, rnd.nextInt(8_000) - 2_000);
			TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, gap, start);
			assertStretchesConsecutive(stretches, plan.waypoints());
			assertNotLongerThanTheReferences(grid, gap, start, plan);
			double best = optimum(stretches, start);
			assertTrue(plan.length() >= best - 1e-6, "non può battere l'ottimo");
			double g = (plan.length() - best) / best;
			optimal += g < 1e-9 ? 1 : 0;
			sumGap += g;
			maxGap = Math.max(maxGap, g);
		}
		System.out.printf(Locale.ROOT, "[WP-30] %d istanze da 2..10 tratti: %d all'ottimo, scarto medio %.3f%%, "
				+ "massimo %.2f%%%n", cases, optimal, 100 * sumGap / cases, 100 * maxGap);
		assertTrue(sumGap / cases < 0.005, "scarto medio dall'ottimo: " + 100 * sumGap / cases + "%");
	}

	@Test
	void realTrailsFromTheWp27ImagesGetShorter() throws IOException {
		for (int image = 1; image <= 4; image++) {
			BufferedImage img = TrailGapFillerTest.image(image + "output.png");
			TrailGrid grid = new TrailGrid(0, 0, 0, img.getWidth(), img.getHeight(), 1);
			for (int z = 0; z < img.getHeight(); z++) {
				for (int x = 0; x < img.getWidth(); x++) {
					byte c = TrailGapFillerTest.classOf(img.getRGB(x, z));
					if (c == TrailGapFiller.OLD) {
						grid.set(x, z);
					} else if (c == TrailGapFiller.NEW) {
						grid.setNew(x, z);
					}
				}
			}
			grid.excludeNearNew(1);
			// la lunghezza interna delle coppie è fissa: il guadagno vero è sui trasferimenti
			double inner = stretches(grid, GAP).stream().mapToDouble(s -> Math.abs(s.a().x() - s.b().x())).sum();
			for (BlockXZ start : List.of(p(0, 0), p(img.getWidth() * CELL / 2, img.getHeight() * CELL / 2))) {
				TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, start);
				assertStretchesConsecutive(stretches(grid, GAP), plan.waypoints());
				assertNotLongerThanTheReferences(grid, GAP, start, plan);
				assertTrue(plan.length() < plan.baselineLength(), "immagine " + image);
				double before = plan.baselineLength() - inner;
				double after = plan.length() - inner;
				System.out.printf(Locale.ROOT, "[WP-30] immagine %d (%d×%d), partenza %s: %d tratti, "
								+ "nearest-neighbour %.1f km, finale %.1f km (-%.1f%%); trasferimenti %.1f → %.1f km "
								+ "(-%.1f%%)%n", image, img.getWidth(), img.getHeight(), start, plan.segments(),
						plan.baselineLength() / 1000, plan.length() / 1000, plan.gainPercent(), before / 1000,
						after / 1000, 100 * (before - after) / before);
			}
		}
	}

	@Test
	void randomGridsAreNotLongerThanTheReferencesAndAreDeterministic() {
		Random rnd = new Random(23);
		double sumGain = 0;
		for (int t = 0; t < 40; t++) {
			int level = t % 3;
			TrailGrid grid = new TrailGrid(rnd.nextInt(200) - 100, rnd.nextInt(200) - 100, level,
					20 + rnd.nextInt(80), 10 + rnd.nextInt(60));
			double density = 0.02 + rnd.nextDouble() * 0.3;
			for (int z = 0; z < grid.height(); z++) {
				for (int x = 0; x < grid.width(); x++) {
					if (rnd.nextDouble() < density) {
						grid.set(x, z);
					}
				}
			}
			int gap = 1 + rnd.nextInt(30);
			BlockXZ start = p(rnd.nextInt(40_000) - 20_000, rnd.nextInt(40_000) - 20_000);
			TrailLinePlanner.Plan a = TrailLinePlanner.plan(grid, gap, start);
			TrailLinePlanner.Plan b = TrailLinePlanner.plan(grid, gap, start);
			assertEquals(a, b, "deterministico");
			List<Stretch> stretches = stretches(grid, gap);
			assertEquals(stretches.size(), a.segments());
			assertEquals(stretches.stream().mapToInt(s -> s.pair() ? 2 : 1).sum(), a.goals());
			assertStretchesConsecutive(stretches, a.waypoints());
			assertNotLongerThanTheReferences(grid, gap, start, a);
			sumGain += a.gainPercent();
		}
		System.out.printf(Locale.ROOT, "[WP-30] 40 griglie casuali: guadagno medio sul nearest-neighbour %.1f%%%n",
				sumGain / 40);
	}

	@Test
	void tiesAreBrokenByZThenX() {
		// due celle isolate alla stessa distanza dalla partenza: vince la Z minore; a pari Z, la X minore
		TrailGrid grid = new TrailGrid(0, 0, 0, 20, 4);
		grid.set(2, 0); // (320, 64)
		grid.set(2, 3); // (320, 448)
		BlockXZ mid = p(320, 256);
		assertEquals(List.of(p(320, 64), p(320, 448)), TrailLinePlanner.plan(grid, GAP, mid).waypoints());
		TrailGrid row = new TrailGrid(0, 0, 0, 20, 1);
		row.set(2, 0);
		row.set(6, 0);
		assertEquals(List.of(p(c0(2), 64), p(c0(6), 64)), TrailLinePlanner.plan(row, GAP, p(c0(4), 64)).waypoints());
	}

	// ------------------------------------------------------------------ limiti

	@Test
	void tooManyGoalsAreCountedButNotOrdered() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 1000, 1);
		for (int x = 0; x < 1000; x += 2) {
			grid.set(x, 0);
		}
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, p(0, 0), 499);
		assertTrue(plan.tooMany());
		assertFalse(plan.isEmpty());
		assertEquals(500, plan.goals());
		assertTrue(plan.waypoints().isEmpty(), "si rinuncia prima dell'ordinamento");
		TrailLinePlanner.Plan ok = TrailLinePlanner.plan(grid, GAP, p(0, 0), 500);
		assertFalse(ok.tooMany());
		assertEquals(500, ok.waypoints().size());
	}

	@Test
	void anEmptyGridGivesNothingAndABadGapIsRejected() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 50, 50);
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, p(0, 0));
		assertTrue(plan.isEmpty());
		assertFalse(plan.tooMany());
		assertEquals(0, plan.lines());
		assertThrows(IllegalArgumentException.class, () -> TrailLinePlanner.plan(grid, 0, p(0, 0)));
	}

	// ------------------------------------------------------------------ riferimento

	/** Un tratto: una coppia ({@code a} → {@code b}) oppure un goal singolo ({@code a == b}). */
	record Stretch(BlockXZ a, BlockXZ b) {
		boolean pair() {
			return !a.equals(b);
		}
	}

	// ------------------------------------------------------------------ linee perpendicolari (WP-65)

	/** Lo scarto massimo di un goal dalla sua linea: mezzo blocco per asse, in diagonale. */
	private static final double ROUNDING = Math.sqrt(0.5) + 1e-9;

	private static double sin(int degrees) {
		return degrees == 0 ? 0 : degrees == 90 ? 1 : StrictMath.sin(StrictMath.toRadians(degrees));
	}

	private static double cos(int degrees) {
		return degrees == 0 ? 1 : degrees == 90 ? 0 : StrictMath.cos(StrictMath.toRadians(degrees));
	}

	/** La posizione di {@code (x, z)} lungo la trail: costante su una linea. */
	private static double along(double x, double z, int degrees) {
		return sin(degrees) * z - cos(degrees) * x;
	}

	/** La {@code v} minima dei centri dei bersagli, cella per cella. */
	private static double firstLine(TrailGrid grid, int degrees) {
		double cell = 128L << grid.level();
		double min = Double.POSITIVE_INFINITY;
		for (int z = 0; z < grid.height(); z++) {
			for (int x = 0; x < grid.width(); x++) {
				if (grid.get(x, z)) {
					min = Math.min(min, along((grid.originX() + x + 0.5) * cell, (grid.originZ() + z + 0.5) * cell,
							degrees));
				}
			}
		}
		return min;
	}

	/**
	 * Una trail dritta all'angolo {@code degrees} per il centro di una griglia {@code w × h}, larga {@code 2 × half}
	 * celle, con tutto il resto NEW.
	 */
	static TrailGrid straightTrail(int degrees, int w, int h, double half) {
		TrailGrid grid = new TrailGrid(0, 0, 0, w, h);
		double dx = cos(degrees);
		double dz = -sin(degrees);
		for (int z = 0; z < h; z++) {
			for (int x = 0; x < w; x++) {
				double rx = x - (w - 1) / 2.0;
				double rz = z - (h - 1) / 2.0;
				if (Math.abs(rx * dz - rz * dx) <= half) {
					grid.set(x, z);
				} else {
					grid.setSeenNew(x, z);
				}
			}
		}
		return grid;
	}

	/**
	 * Ogni goal sta su una linea, cioè a un multiplo di {@code gap × 16} blocchi dalla prima lungo la trail, entro
	 * l'arrotondamento; i due estremi di ogni coppia stanno sulla stessa linea, ortogonale alla direzione
	 * {@code (cos θ, −sin θ)} della trail.
	 *
	 * @return le linee con goal
	 */
	private static Set<Long> assertOnOrthogonalLines(TrailGrid grid, TrailLinePlanner.Plan plan, int degrees, int gap) {
		double v0 = firstLine(grid, degrees);
		double step = gap * 16.0;
		Set<Long> lines = new HashSet<>();
		long previous = Long.MIN_VALUE;
		BlockXZ last = null;
		for (BlockXZ w : plan.waypoints()) {
			double v = along(w.x(), w.z(), degrees) - v0;
			long k = Math.round(v / step);
			assertEquals(k * step, v, ROUNDING, "goal fuori dalle linee: " + w);
			lines.add(k);
			if (k == previous) {
				double dx = w.x() - last.x();
				double dz = w.z() - last.z();
				assertEquals(0, dx * cos(degrees) - dz * sin(degrees), 2 * ROUNDING, "non ortogonale: " + last + " " + w);
			}
			previous = k;
			last = w;
		}
		return lines;
	}

	@ParameterizedTest
	@ValueSource(ints = {0, 45, 90, 135})
	void straightTrailsGiveLinesOrthogonalToTheirAngle(int degrees) {
		TrailGrid grid = straightTrail(degrees, 120, 120, 5);
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, p(0, 0), Integer.MAX_VALUE, degrees);
		Set<Long> lines = assertOnOrthogonalLines(grid, plan, degrees, GAP);
		assertTrue(lines.size() >= plan.lines() - 1, lines.size() + " linee con goal su " + plan.lines());
		// lungo la trail le linee distano 192 blocchi: tante quante ne stanno, e ognuna la attraversa una volta sola
		double span = (Math.abs(sin(degrees)) + Math.abs(cos(degrees))) * 120 * CELL;
		assertTrue(plan.lines() <= span / (GAP * 16) + 1, plan.lines() + " linee");
		assertTrue(plan.segments() <= plan.lines() + 1, plan.segments() + " tratti su " + plan.lines() + " linee");
		double inner = 0;
		for (int i = 0; i + 1 < plan.waypoints().size(); i += 2) {
			BlockXZ a = plan.waypoints().get(i);
			BlockXZ b = plan.waypoints().get(i + 1);
			inner = Math.max(inner, Math.hypot(a.x() - b.x(), a.z() - b.z()));
		}
		assertTrue(inner <= (2 * 5 + 2) * Math.sqrt(2) * CELL, "un tratto attraversa la trail, non la percorre: " + inner);
	}

	@Test
	void aHorizontalTrailBetweenTwoHorizontalLinesIsCrossedByPerpendicularOnes() {
		// la stessa trail di aHorizontalTrailBetweenTwoLinesGivesNoGoal: a 90° la riga 1 cade tra due linee
		TrailGrid grid = new TrailGrid(0, 0, 0, 30, 3);
		grid.set(0, 0);
		grid.set(0, 2);
		for (int x = 10; x <= 20; x++) {
			grid.set(x, 1);
		}
		assertTrue(TrailLinePlanner.plan(grid, GAP, p(0, 0), Integer.MAX_VALUE, 90).waypoints().stream()
				.noneMatch(w -> w.x() >= 10 * CELL), "a 90° la trail non dà goal");
		List<BlockXZ> goals = TrailLinePlanner.plan(grid, GAP, p(0, 0), Integer.MAX_VALUE, 0).waypoints();
		long onTheTrail = goals.stream().filter(w -> w.x() >= 10 * CELL && w.x() < 21 * CELL && w.z() == c0(1)).count();
		assertEquals(8, onTheTrail, "dal centro della cella 20 verso sinistra ogni 192 blocchi, fino alla cella 10");
	}

	@Test
	void anAngleOutOfRangeIsRejected() {
		TrailGrid grid = new TrailGrid(0, 0, 0, 3, 3);
		assertThrows(IllegalArgumentException.class, () -> TrailLinePlanner.plan(grid, GAP, p(0, 0), 10, -1));
		assertThrows(IllegalArgumentException.class, () -> TrailLinePlanner.plan(grid, GAP, p(0, 0), 10, 180));
	}

	/** A 90° e a L0 il piano è quello delle linee orizzontali di {@code main} prima del WP-65, goal per goal. */
	@Test
	void atNinetyDegreesThePlanIsTheOneOfTheHorizontalLines() {
		assertEquals(GOLDEN_HORIZONTAL, horizontalFingerprint());
	}

	/** L'impronta dei piani a 90° su griglie casuali a L0; {@link #GOLDEN_HORIZONTAL} è stata presa da {@code main}. */
	private static long horizontalFingerprint() {
		Random rnd = new Random(65);
		long hash = 0;
		for (int t = 0; t < 40; t++) {
			TrailGrid grid = new TrailGrid(rnd.nextInt(200) - 100, rnd.nextInt(200) - 100, 0, 20 + rnd.nextInt(80),
					10 + rnd.nextInt(60));
			double density = 0.02 + rnd.nextDouble() * 0.3;
			for (int z = 0; z < grid.height(); z++) {
				for (int x = 0; x < grid.width(); x++) {
					if (rnd.nextDouble() < density) {
						grid.set(x, z);
					}
				}
			}
			int gap = 1 + rnd.nextInt(30);
			BlockXZ start = p(rnd.nextInt(40_000) - 20_000, rnd.nextInt(40_000) - 20_000);
			TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, gap, start, Integer.MAX_VALUE, 90);
			hash = 31 * hash + plan.lines();
			hash = 31 * hash + plan.segments();
			hash = 31 * hash + plan.waypoints().hashCode();
			hash = 31 * hash + Double.hashCode(plan.length());
			hash = 31 * hash + Double.hashCode(plan.baselineLength());
		}
		return hash;
	}

	/**
	 * I tratti secondo la specifica senza percorrere la griglia: per ogni linea l'intervallo di ogni cella, per {@code u}
	 * crescente; le celle vicine sulla linea sono contigue. Non per gli angoli sugli assi e sulle diagonali: qui una linea
	 * non passa mai esattamente per un lato o per un incrocio.
	 */
	static List<Stretch> crossed(TrailGrid grid, int gap, int degrees) {
		double cell = 128L << grid.level();
		double sin = sin(degrees);
		double cos = cos(degrees);
		double ox = grid.originX() * cell;
		double oz = grid.originZ() * cell;
		double first = firstLine(grid, degrees);
		double end = Double.NEGATIVE_INFINITY;
		for (int z = 0; z < grid.height(); z++) {
			for (int x = 0; x < grid.width(); x++) {
				if (grid.get(x, z)) {
					end = Math.max(end, along(ox + (x + 0.5) * cell, oz + (z + 0.5) * cell, degrees)
							+ cell / 2 * (Math.abs(sin) + Math.abs(cos)));
				}
			}
		}
		List<Stretch> out = new ArrayList<>();
		for (double v = first; v < end; v += gap * 16.0) {
			List<double[]> cells = new ArrayList<>(); // u d'ingresso, u d'uscita, 1 se bersaglio
			for (int z = 0; z < grid.height(); z++) {
				for (int x = 0; x < grid.width(); x++) {
					// i punti della linea sono (sin·u − cos·v, cos·u + sin·v)
					double a = (ox + x * cell + cos * v) / sin;
					double b = (ox + (x + 1) * cell + cos * v) / sin;
					double c = (oz + z * cell - sin * v) / cos;
					double d = (oz + (z + 1) * cell - sin * v) / cos;
					double in = Math.max(Math.min(a, b), Math.min(c, d));
					double exit = Math.min(Math.max(a, b), Math.max(c, d));
					if (in < exit) {
						cells.add(new double[] {in, exit, grid.get(x, z) ? 1 : 0});
					}
				}
			}
			cells.sort(java.util.Comparator.comparingDouble(s -> s[0]));
			double[] from = null;
			double[] to = null;
			for (double[] s : cells) {
				if (s[2] == 1) {
					from = from == null ? s : from;
					to = s;
				} else if (from != null) {
					out.add(stretch(from, to, v, sin, cos));
					from = null;
				}
			}
			if (from != null) {
				out.add(stretch(from, to, v, sin, cos));
			}
		}
		return out;
	}

	private static Stretch stretch(double[] from, double[] to, double v, double sin, double cos) {
		return new Stretch(goal((from[0] + from[1]) / 2, v, sin, cos), goal((to[0] + to[1]) / 2, v, sin, cos));
	}

	private static BlockXZ goal(double u, double v, double sin, double cos) {
		return p((int) Math.round(sin * u - cos * v), (int) Math.round(cos * u + sin * v));
	}

	@Test
	void aLineSeesExactlyTheCellsItCrossesAndPairsStayConsecutive() {
		Random rnd = new Random(65);
		int[] angles = {5, 20, 30, 40, 50, 60, 75, 85, 95, 110, 120, 130, 140, 155, 175};
		for (int t = 0; t < 60; t++) {
			int degrees = angles[t % angles.length];
			TrailGrid grid = new TrailGrid(rnd.nextInt(200) - 100, rnd.nextInt(200) - 100, t % 3, 10 + rnd.nextInt(50),
					10 + rnd.nextInt(40));
			double density = 0.05 + rnd.nextDouble() * 0.6;
			for (int z = 0; z < grid.height(); z++) {
				for (int x = 0; x < grid.width(); x++) {
					if (rnd.nextDouble() < density) {
						grid.set(x, z);
					}
				}
			}
			int gap = 4 + rnd.nextInt(30);
			BlockXZ start = p(rnd.nextInt(40_000) - 20_000, rnd.nextInt(40_000) - 20_000);
			TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, gap, start, Integer.MAX_VALUE, degrees);
			assertEquals(plan, TrailLinePlanner.plan(grid, gap, start, Integer.MAX_VALUE, degrees), "deterministico");
			List<Stretch> stretches = crossed(grid, gap, degrees);
			assertEquals(stretches.size(), plan.segments(), degrees + "°");
			assertEquals(stretches.stream().mapToInt(s -> s.pair() ? 2 : 1).sum(), plan.goals(), degrees + "°");
			assertStretchesConsecutive(stretches, plan.waypoints());
			assertOnOrthogonalLines(grid, plan, degrees, gap);
			assertTrue(plan.length() <= plan.baselineLength(), "mai più lungo del nearest-neighbour");
		}
	}

	@Test
	void aLineThroughACornerPassesFromSideToSideAndDoesNotJoinDiagonalCells() {
		// a 45° le linee sono "\": la prima passa per i centri e per gli incroci della diagonale
		TrailGrid grid = new TrailGrid(0, 0, 0, 8, 8);
		for (int i = 0; i < 8; i++) {
			grid.set(i, i);
		}
		TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, p(0, 0), Integer.MAX_VALUE, 45);
		assertEquals(1, plan.lines());
		assertEquals(8, plan.segments(), "celle in diagonale, non contigue: un goal ciascuna");
		assertEquals(8, plan.goals());
		for (int i = 0; i < 8; i++) {
			assertEquals(p(c0(i), c0(i)), plan.waypoints().get(i));
		}
		// a 135° le linee sono "/": dall'incrocio si passa prima alla cella a lato in X, che unisce le due in diagonale
		TrailGrid side = new TrailGrid(0, 0, 0, 8, 8);
		side.set(3, 4);
		side.set(4, 3);
		assertEquals(2, TrailLinePlanner.plan(side, GAP, p(0, 0), Integer.MAX_VALUE, 135).segments());
		side.set(4, 4);
		TrailLinePlanner.Plan pair = TrailLinePlanner.plan(side, GAP, p(0, 0), Integer.MAX_VALUE, 135);
		assertEquals(1, pair.lines());
		assertEquals(1, pair.segments());
		assertEquals(Set.of(p(c0(3), c0(4)), p(c0(4), c0(3))), Set.copyOf(pair.waypoints()));
	}

	@Test
	void tooManyGoalsAtAnAngleAreCountedButNotOrdered() {
		TrailGrid grid = straightTrail(135, 200, 200, 3);
		TrailLinePlanner.Plan all = TrailLinePlanner.plan(grid, 4, p(0, 0), Integer.MAX_VALUE, 135);
		assertFalse(all.tooMany());
		TrailLinePlanner.Plan exact = TrailLinePlanner.plan(grid, 4, p(0, 0), (int) all.goals(), 135);
		assertEquals(all, exact, "al limite si ordina");
		TrailLinePlanner.Plan over = TrailLinePlanner.plan(grid, 4, p(0, 0), (int) all.goals() - 1, 135);
		assertTrue(over.tooMany());
		assertTrue(over.waypoints().isEmpty());
		assertEquals(all.goals(), over.goals());
		assertEquals(all.segments(), over.segments());
		assertEquals(all.lines(), over.lines());
	}

	/**
	 * L'arrotondamento ai blocchi dopo la rotazione (WP-65) sulle immagini del WP-27: ogni goal resta sulla sua linea entro
	 * mezzo blocco per asse e la lunghezza dei waypoint differisce da {@link TrailLinePlanner.Plan#length}, misurata nel
	 * sistema ruotato, di meno di un blocco per goal.
	 */
	@Test
	void roundingToBlocksAfterTheRotationIsNegligible() throws IOException {
		double worstRelative = 0;
		double worstPerGoal = 0;
		for (int image = 1; image <= 4; image++) {
			BufferedImage img = TrailGapFillerTest.image(image + "output.png");
			TrailGrid grid = new TrailGrid(0, 0, 0, img.getWidth(), img.getHeight(), 1);
			for (int z = 0; z < img.getHeight(); z++) {
				for (int x = 0; x < img.getWidth(); x++) {
					byte c = TrailGapFillerTest.classOf(img.getRGB(x, z));
					if (c == TrailGapFiller.OLD) {
						grid.set(x, z);
					} else if (c == TrailGapFiller.NEW) {
						grid.setNew(x, z);
					}
				}
			}
			grid.excludeNearNew(1);
			for (int degrees : new int[] {0, 30, 45, 90, 135}) {
				BlockXZ start = p(1234, 567);
				TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, GAP, start, Integer.MAX_VALUE, degrees);
				assertOnOrthogonalLines(grid, plan, degrees, GAP);
				double real = length(start, plan.waypoints());
				double diff = Math.abs(real - plan.length());
				if (degrees % 90 == 0) {
					assertEquals(plan.length(), real, 1e-6, "sugli assi niente arrotondamenti");
				}
				assertTrue(diff < plan.goals(), diff + " blocchi su " + plan.goals() + " goal");
				worstRelative = Math.max(worstRelative, diff / plan.length());
				worstPerGoal = Math.max(worstPerGoal, diff / plan.goals());
				System.out.printf(Locale.ROOT, "[WP-65] immagine %d, %d°: %d linee, %d tratti, %d goal, finale %.1f km, "
								+ "waypoint arrotondati %+.1f blocchi%n", image, degrees, plan.lines(), plan.segments(),
						plan.goals(), plan.length() / 1000, real - plan.length());
			}
		}
		System.out.printf(Locale.ROOT, "[WP-65] arrotondamento: al massimo %.5f%% della lunghezza, %.3f blocchi per goal%n",
				100 * worstRelative, worstPerGoal);
	}

	/** I tratti secondo la specifica, cella per cella (senza {@code forEachRun}). */
	static List<Stretch> stretches(TrailGrid grid, int gap) {
		long cell = 128L << grid.level();
		long ox = grid.originX() * cell;
		long oz = grid.originZ() * cell;
		int first = -1;
		int last = -1;
		for (int z = 0; z < grid.height(); z++) {
			for (int x = 0; x < grid.width(); x++) {
				if (grid.get(x, z)) {
					if (first < 0) {
						first = z;
					}
					last = z;
				}
			}
		}
		List<Stretch> out = new ArrayList<>();
		if (first < 0) {
			return out;
		}
		for (long zRel = first * cell + cell / 2; zRel < (last + 1) * cell; zRel += gap * 16L) {
			int r = (int) (zRel / cell);
			int z = (int) (oz + zRel);
			int x = 0;
			while (x < grid.width()) {
				if (!grid.get(x, r)) {
					x++;
					continue;
				}
				int a = x;
				while (x + 1 < grid.width() && grid.get(x + 1, r)) {
					x++;
				}
				out.add(new Stretch(new BlockXZ((int) (ox + a * cell + cell / 2), z),
						new BlockXZ((int) (ox + x * cell + cell / 2), z)));
				x++;
			}
		}
		return out;
	}

	/** L'ordine di riferimento, O(n²): il goal libero più vicino all'ultimo (pari: Z, poi X), coppie inseparabili. */
	static List<BlockXZ> reference(TrailGrid grid, int gap, BlockXZ start) {
		List<Stretch> stretches = stretches(grid, gap);
		boolean[] used = new boolean[stretches.size()];
		List<BlockXZ> out = new ArrayList<>();
		BlockXZ cur = start;
		for (int n = 0; n < stretches.size(); n++) {
			int best = -1;
			boolean bestB = false;
			BlockXZ bestP = null;
			long bestD = Long.MAX_VALUE;
			for (int i = 0; i < stretches.size(); i++) {
				if (used[i]) {
					continue;
				}
				for (int e = 0; e < 2; e++) {
					BlockXZ q = e == 0 ? stretches.get(i).a() : stretches.get(i).b();
					long dx = (long) q.x() - cur.x();
					long dz = (long) q.z() - cur.z();
					long d = dx * dx + dz * dz;
					if (d < bestD || d == bestD && (q.z() < bestP.z() || q.z() == bestP.z() && q.x() < bestP.x())) {
						best = i;
						bestB = e == 1;
						bestP = q;
						bestD = d;
					}
				}
			}
			used[best] = true;
			Stretch s = stretches.get(best);
			out.add(bestP);
			if (s.pair()) {
				out.add(bestB ? s.a() : s.b());
			}
			cur = out.getLast();
		}
		return out;
	}

	/** La lunghezza in blocchi di {@code w} partendo da {@code start}. */
	static double length(BlockXZ start, List<BlockXZ> w) {
		double sum = 0;
		BlockXZ prev = start;
		for (BlockXZ q : w) {
			sum += Math.hypot((double) q.x() - prev.x(), (double) q.z() - prev.z());
			prev = q;
		}
		return sum;
	}

	/** La serpentina per linee di riferimento, nelle quattro varianti: la lunghezza più corta. */
	static double serpentine(List<Stretch> stretches, BlockXZ start) {
		java.util.TreeMap<Integer, List<BlockXZ>> byLine = new java.util.TreeMap<>();
		for (Stretch s : stretches) {
			List<BlockXZ> line = byLine.computeIfAbsent(s.a().z(), k -> new ArrayList<>());
			line.add(s.a());
			if (s.pair()) {
				line.add(s.b());
			}
		}
		double best = Double.MAX_VALUE;
		for (int v = 0; v < 4; v++) {
			List<List<BlockXZ>> lines = new ArrayList<>(byLine.values());
			if ((v & 1) != 0) {
				lines = lines.reversed();
			}
			List<BlockXZ> w = new ArrayList<>();
			boolean toRight = (v & 2) == 0;
			for (List<BlockXZ> line : lines) {
				w.addAll(toRight ? line : line.reversed());
				toRight = !toRight;
			}
			best = Math.min(best, length(start, w));
		}
		return best;
	}

	/**
	 * Il piano ha la lunghezza dei suoi waypoint, il riferimento nearest-neighbour come base e non è più lungo né di
	 * quello né della serpentina.
	 */
	static void assertNotLongerThanTheReferences(TrailGrid grid, int gap, BlockXZ start, TrailLinePlanner.Plan plan) {
		List<Stretch> stretches = stretches(grid, gap);
		double nearest = length(start, reference(grid, gap, start));
		assertEquals(length(start, plan.waypoints()), plan.length(), 1e-6 * Math.max(1, plan.length()));
		assertEquals(nearest, plan.baselineLength(), 1e-6 * Math.max(1, nearest));
		assertTrue(plan.length() <= nearest + 1e-6, plan.length() + " > nearest-neighbour " + nearest);
		double serp = serpentine(stretches, start);
		assertTrue(plan.length() <= serp + 1e-6, plan.length() + " > serpentina " + serp);
	}

	/**
	 * Il percorso aperto più corto dalla partenza, con le coppie inseparabili percorse nei due versi: programmazione
	 * dinamica sui sottoinsiemi dei tratti (stato: tratti fatti, ultimo tratto, verso).
	 */
	static double optimum(List<Stretch> stretches, BlockXZ start) {
		int n = stretches.size();
		double[][] dp = new double[1 << n][2 * n];
		for (double[] row : dp) {
			java.util.Arrays.fill(row, Double.MAX_VALUE);
		}
		for (int t = 0; t < n; t++) {
			Stretch s = stretches.get(t);
			double inner = Math.hypot((double) s.a().x() - s.b().x(), (double) s.a().z() - s.b().z());
			dp[1 << t][2 * t] = length(start, List.of(s.a())) + inner; // si esce da b
			dp[1 << t][2 * t + 1] = length(start, List.of(s.b())) + inner; // si esce da a
		}
		for (int mask = 1; mask < 1 << n; mask++) {
			for (int e = 0; e < 2 * n; e++) {
				double d = dp[mask][e];
				if (d == Double.MAX_VALUE) {
					continue;
				}
				Stretch last = stretches.get(e / 2);
				BlockXZ out = e % 2 == 0 ? last.b() : last.a();
				for (int t = 0; t < n; t++) {
					if ((mask & 1 << t) != 0) {
						continue;
					}
					Stretch s = stretches.get(t);
					double inner = Math.hypot((double) s.a().x() - s.b().x(), (double) s.a().z() - s.b().z());
					int next = mask | 1 << t;
					dp[next][2 * t] = Math.min(dp[next][2 * t], d + length(out, List.of(s.a())) + inner);
					dp[next][2 * t + 1] = Math.min(dp[next][2 * t + 1], d + length(out, List.of(s.b())) + inner);
				}
			}
		}
		double best = Double.MAX_VALUE;
		for (double d : dp[(1 << n) - 1]) {
			best = Math.min(best, d);
		}
		return best;
	}

	/** Ogni goal compare una volta e i due estremi di ogni coppia sono consecutivi. */
	static void assertStretchesConsecutive(List<Stretch> stretches, List<BlockXZ> w) {
		Set<BlockXZ> seen = new HashSet<>(w);
		assertEquals(w.size(), seen.size(), "goal ripetuti");
		java.util.Map<BlockXZ, BlockXZ> partner = new java.util.HashMap<>();
		int goals = 0;
		for (Stretch s : stretches) {
			partner.put(s.a(), s.b());
			partner.put(s.b(), s.a());
			goals += s.pair() ? 2 : 1;
		}
		assertEquals(goals, w.size());
		int i = 0;
		while (i < w.size()) {
			BlockXZ q = w.get(i);
			BlockXZ other = partner.get(q);
			if (other == null) {
				throw new AssertionError("goal estraneo: " + q);
			}
			if (other.equals(q)) {
				i++;
			} else {
				assertEquals(other, w.get(i + 1), "coppia spezzata in " + i);
				i += 2;
			}
		}
	}

	/** WP-66: tratti e ordine separati danno il piano di {@link TrailLinePlanner#plan}, anche oltre il limite dei goal. */
	@Test
	void stretchesAndOrderGiveThePlan() {
		Random random = new Random(66);
		BlockXZ start = new BlockXZ(-300, 900);
		for (int degrees : new int[] {0, 30, 45, 90, 135}) {
			TrailGrid grid = new TrailGrid(-10, 5, 0, 50, 50);
			for (int i = 0; i < 700; i++) {
				grid.set(random.nextInt(50), random.nextInt(50));
			}
			TrailLinePlanner.Plan plan = TrailLinePlanner.plan(grid, 12, start, Integer.MAX_VALUE, degrees);
			TrailLinePlanner.Stretches s = TrailLinePlanner.stretches(grid, 12, Integer.MAX_VALUE, degrees);
			assertEquals(plan, TrailLinePlanner.order(s, start));
			assertEquals(plan.lines(), s.lines());
			assertEquals(plan.segments(), s.segments());
			assertEquals(plan.goals(), s.goals());

			int limit = (int) plan.goals() - 1;
			TrailLinePlanner.Stretches few = TrailLinePlanner.stretches(grid, 12, limit, degrees);
			assertTrue(few.tooMany());
			assertEquals(plan.goals(), few.goals());
			assertEquals(0, few.length());
			assertEquals(TrailLinePlanner.plan(grid, 12, start, limit, degrees), TrailLinePlanner.order(few, start));
		}
		TrailLinePlanner.Stretches none = TrailLinePlanner.stretches(new TrailGrid(0, 0, 0, 5, 5), 12, 10, 90);
		assertTrue(none.isEmpty());
		assertFalse(none.tooMany());
		assertEquals(new TrailLinePlanner.Plan(List.of(), 0, 0, 0, 0, 0), TrailLinePlanner.order(none, start));
	}
}
