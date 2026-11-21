package com.teoe.map.nav.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** La scansione a righe di un'area (SPEC §15.5, WP-18). */
class RowSweepPlannerTest {
	private static final BlockXZ ORIGIN = new BlockXZ(0, 0);

	/** Il centro del chunk {@code c} in blocchi. */
	private static int c(int chunk) {
		return chunk * 16 + 8;
	}

	/** Le righe del piano: coppie di waypoint (una riga di un solo chunk ha un solo waypoint, ripetuto qui). */
	private static List<BlockXZ[]> rows(ChunkRect rect, List<BlockXZ> goals) {
		boolean singleChunkRows = (RowSweepPlanner.alongX(rect) ? rect.width() : rect.height()) == 1;
		List<BlockXZ[]> rows = new ArrayList<>();
		for (int i = 0; i < goals.size(); i += singleChunkRows ? 1 : 2) {
			rows.add(new BlockXZ[] {goals.get(i), goals.get(singleChunkRows ? i : i + 1)});
		}
		return rows;
	}

	@Test
	void exampleWithTwoRows() {
		// 40 × 25 chunk, gap 12: righe lungo X a 6 chunk dai bordi (z = 6 e 18), partenza dall'angolo in basso a sinistra
		assertEquals(List.of(
				new BlockXZ(c(0), c(6)), new BlockXZ(c(39), c(6)),
				new BlockXZ(c(39), c(18)), new BlockXZ(c(0), c(18))),
				RowSweepPlanner.plan(new ChunkRect(0, 0, 39, 24), 12, ORIGIN));
	}

	@Test
	void wideRectanglesHaveRowsAlongX() {
		ChunkRect rect = new ChunkRect(-50, 10, 149, 69); // 200 × 60
		List<BlockXZ> goals = RowSweepPlanner.plan(rect, 12, ORIGIN);
		assertTrue(RowSweepPlanner.alongX(rect));
		for (BlockXZ[] row : rows(rect, goals)) {
			assertEquals(row[0].z(), row[1].z(), "riga parallela a X");
			assertEquals(List.of(c(-50), c(149)), List.of(Math.min(row[0].x(), row[1].x()),
					Math.max(row[0].x(), row[1].x())), "da un bordo all'altro");
		}
		assertEquals(RowSweepPlanner.rowCount(rect, 12), rows(rect, goals).size());
		assertEquals(5, RowSweepPlanner.rowCount(rect, 12)); // 60 chunk: 6 + 4 passi di 12 + 6
	}

	@Test
	void tallRectanglesHaveRowsAlongZ() {
		ChunkRect rect = new ChunkRect(10, -300, 69, -101); // 60 × 200
		List<BlockXZ> goals = RowSweepPlanner.plan(rect, 12, ORIGIN);
		assertTrue(!RowSweepPlanner.alongX(rect));
		for (BlockXZ[] row : rows(rect, goals)) {
			assertEquals(row[0].x(), row[1].x(), "riga parallela a Z");
			assertEquals(List.of(c(-300), c(-101)), List.of(Math.min(row[0].z(), row[1].z()),
					Math.max(row[0].z(), row[1].z())));
		}
		assertEquals(5, rows(rect, goals).size());
	}

	@Test
	void squaresHaveRowsAlongX() {
		assertTrue(RowSweepPlanner.alongX(new ChunkRect(0, 0, 29, 29)));
	}

	@Test
	void anAreaNarrowerThanTheGapHasOneCentralRow() {
		ChunkRect rect = new ChunkRect(0, 100, 99, 105); // 100 × 6, gap 12
		assertEquals(List.of(new BlockXZ(c(0), c(102)), new BlockXZ(c(99), c(102))),
				RowSweepPlanner.plan(rect, 12, ORIGIN));
		// fino a 2 × (gap / 2) + 1 chunk basta una riga: con gap 12, 13 chunk → riga al centro, a 6 dai bordi
		assertArrayEquals(new int[] {6}, RowSweepPlanner.rowOffsets(13, 12));
		assertArrayEquals(new int[] {6, 7}, RowSweepPlanner.rowOffsets(14, 12));
		assertArrayEquals(new int[] {0}, RowSweepPlanner.rowOffsets(1, 12));
		assertArrayEquals(new int[] {2}, RowSweepPlanner.rowOffsets(5, 5));
	}

	@Test
	void aOneByOneAreaIsASingleGoal() {
		assertEquals(List.of(new BlockXZ(c(7), c(-3))),
				RowSweepPlanner.plan(new ChunkRect(7, -3, 7, -3), 12, new BlockXZ(99999, 99999)));
		assertEquals(0, RowSweepPlanner.length(RowSweepPlanner.plan(new ChunkRect(7, -3, 7, -3), 12, ORIGIN)));
	}

	@Test
	void aOneChunkWideStripIsOneRow() {
		ChunkRect rect = new ChunkRect(5, 0, 5, 40); // 1 × 41: riga lungo Z
		assertEquals(List.of(new BlockXZ(c(5), c(40)), new BlockXZ(c(5), c(0))),
				RowSweepPlanner.plan(rect, 12, new BlockXZ(c(5), 10000)));
	}

	@Test
	void startsFromTheCornerNearestToTheStart() {
		ChunkRect rect = new ChunkRect(0, 0, 99, 49); // 100 × 50, gap 10: righe z = 5 .. 44
		int[] rows = RowSweepPlanner.rowOffsets(50, 10);
		int first = rows[0];
		int last = rows[rows.length - 1];
		assertEquals(5, first);
		assertEquals(44, last);
		BlockXZ[][] cases = {
				{new BlockXZ(-1000, -1000), new BlockXZ(c(0), c(first))},
				{new BlockXZ(5000, -1000), new BlockXZ(c(99), c(first))},
				{new BlockXZ(-1000, 5000), new BlockXZ(c(0), c(last))},
				{new BlockXZ(5000, 5000), new BlockXZ(c(99), c(last))},
				// dentro l'area, vicino a un angolo
				{new BlockXZ(c(90), c(40)), new BlockXZ(c(99), c(last))},
		};
		for (BlockXZ[] k : cases) {
			List<BlockXZ> goals = RowSweepPlanner.plan(rect, 10, k[0]);
			assertEquals(k[1], goals.getFirst(), "partenza da " + k[0]);
			// la prima riga va verso l'altro estremo, l'ultima riga è quella opposta
			assertEquals(k[1].z(), goals.get(1).z());
			assertNotEquals(k[1].x(), goals.get(1).x());
			int otherRow = k[1].z() == c(first) ? c(last) : c(first);
			assertEquals(otherRow, goals.getLast().z());
		}
	}

	@Test
	void startsFromTheNearestCornerAlsoWithRowsAlongZ() {
		ChunkRect rect = new ChunkRect(0, 0, 49, 99); // righe lungo Z, x = 5 .. 44
		assertEquals(new BlockXZ(c(44), c(99)), RowSweepPlanner.plan(rect, 10, new BlockXZ(5000, 5000)).getFirst());
		assertEquals(new BlockXZ(c(5), c(0)), RowSweepPlanner.plan(rect, 10, new BlockXZ(-5000, -5000)).getFirst());
		assertEquals(new BlockXZ(c(44), c(0)), RowSweepPlanner.plan(rect, 10, new BlockXZ(5000, -5000)).getFirst());
		assertEquals(new BlockXZ(c(5), c(99)), RowSweepPlanner.plan(rect, 10, new BlockXZ(-5000, 5000)).getFirst());
	}

	@Test
	void everyChunkIsWithinHalfTheGapFromARow() {
		for (int gap = 1; gap <= 20; gap++) {
			for (int across = 1; across <= 120; across++) {
				int[] rows = RowSweepPlanner.rowOffsets(across, gap);
				for (int i = 1; i < rows.length; i++) {
					assertTrue(rows[i] > rows[i - 1] && rows[i] - rows[i - 1] <= gap,
							"passo tra le righe ≤ gap (" + across + ", gap " + gap + ")");
				}
				if (rows.length > 1) {
					assertEquals(gap / 2, rows[0], "prima riga a gap/2 dal bordo");
					assertEquals(across - 1 - gap / 2, rows[rows.length - 1], "ultima riga a gap/2 dal bordo");
				}
				for (int chunk = 0; chunk < across; chunk++) {
					int best = Integer.MAX_VALUE;
					for (int r : rows) {
						best = Math.min(best, Math.abs(chunk - r));
					}
					assertTrue(best <= gap / 2, "chunk " + chunk + " di " + across + " a " + best + ", gap " + gap);
				}
			}
		}
	}

	@Test
	void everyChunkOfTheRectangleIsCoveredByThePlan() {
		ChunkRect rect = new ChunkRect(-37, 13, 63, 70); // 101 × 58
		int gap = 12;
		List<BlockXZ> goals = RowSweepPlanner.plan(rect, gap, new BlockXZ(123, 456));
		List<BlockXZ[]> rows = rows(rect, goals);
		for (int cx = rect.minX(); cx <= rect.maxX(); cx++) {
			for (int cz = rect.minZ(); cz <= rect.maxZ(); cz++) {
				boolean covered = false;
				for (BlockXZ[] row : rows) {
					int minX = Math.min(row[0].x(), row[1].x());
					int maxX = Math.max(row[0].x(), row[1].x());
					covered |= c(cx) >= minX && c(cx) <= maxX && Math.abs(c(cz) - row[0].z()) <= gap / 2 * 16;
				}
				assertTrue(covered, "chunk " + cx + " " + cz);
			}
		}
	}

	@Test
	void serpentine() {
		ChunkRect rect = new ChunkRect(0, 0, 199, 99);
		List<BlockXZ[]> rows = rows(rect, RowSweepPlanner.plan(rect, 8, new BlockXZ(5000, 5000)));
		assertEquals(RowSweepPlanner.rowCount(rect, 8), rows.size());
		assertTrue(rows.size() > 3);
		for (int i = 1; i < rows.size(); i++) {
			BlockXZ[] prev = rows.get(i - 1);
			BlockXZ[] row = rows.get(i);
			assertEquals(Integer.signum(prev[1].x() - prev[0].x()), -Integer.signum(row[1].x() - row[0].x()),
					"righe consecutive in verso opposto");
			assertEquals(prev[1].x(), row[0].x(), "si scende alla riga successiva dallo stesso lato");
			assertTrue(row[0].z() < prev[0].z(), "partendo dall'ultima riga si sale riga per riga");
		}
	}

	@Test
	void lengthIsTheSumOfTheSegments() {
		List<BlockXZ> goals = RowSweepPlanner.plan(new ChunkRect(0, 0, 39, 24), 12, ORIGIN);
		assertEquals(2 * 39 * 16 + 12 * 16, RowSweepPlanner.length(goals));
		assertEquals(5, RowSweepPlanner.length(List.of(new BlockXZ(0, 0), new BlockXZ(3, 4))));
	}

	@Test
	void invalidArgumentsAreRejected() {
		assertThrows(IllegalArgumentException.class, () -> RowSweepPlanner.plan(new ChunkRect(0, 0, 9, 9), 0, ORIGIN));
		assertThrows(IllegalArgumentException.class, () -> RowSweepPlanner.rowOffsets(0, 12));
		assertThrows(NullPointerException.class, () -> RowSweepPlanner.plan((ChunkRect) null, 12, ORIGIN));
	}

	// ------------------------------------------------------------------ forma (WP-84)

	private static ChunkShape.Polygon poly(int... xz) {
		int[] xs = new int[xz.length / 2];
		int[] zs = new int[xz.length / 2];
		for (int i = 0; i < xs.length; i++) {
			xs[i] = xz[2 * i];
			zs[i] = xz[2 * i + 1];
		}
		return ChunkShape.polygon(xs, zs);
	}

	/** Il chunk del waypoint {@code b} (al centro del chunk). */
	private static boolean inside(ChunkShape s, BlockXZ b) {
		return s.contains(Math.floorDiv(b.x(), 16), Math.floorDiv(b.z(), 16));
	}

	@Test
	void theRectangleShapeGivesThePlanOfTheRectangle() {
		Random rnd = new Random(84);
		for (int i = 0; i < 200; i++) {
			int x = rnd.nextInt(400) - 200;
			int z = rnd.nextInt(400) - 200;
			ChunkRect r = new ChunkRect(x, z, x + rnd.nextInt(80), z + rnd.nextInt(80));
			BlockXZ start = new BlockXZ(rnd.nextInt(8000) - 4000, rnd.nextInt(8000) - 4000);
			int gap = 1 + rnd.nextInt(20);
			assertEquals(RowSweepPlanner.plan(r, gap, start), RowSweepPlanner.plan(ChunkShape.rect(r), gap, start));
			assertEquals(RowSweepPlanner.rowCount(r, gap), RowSweepPlanner.rowCount(ChunkShape.rect(r), gap));
		}
	}

	@Test
	void theRowsOfAConcaveUAreCutOnTheArms() {
		// U di 40 × 20: braccia di 10 chunk (x 0..9 e 30..39) per z 0..13, fondo pieno per z 14..19
		ChunkShape.Polygon u = poly(0, 0, 10, 0, 10, 14, 30, 14, 30, 0, 40, 0, 40, 20, 0, 20);
		assertTrue(RowSweepPlanner.alongX(u.bounds()));
		List<BlockXZ> goals = RowSweepPlanner.plan(u, 4, ORIGIN);
		int[] offsets = RowSweepPlanner.rowOffsets(20, 4);
		int arms = 0;
		for (int off : offsets) {
			arms += off < 14 ? 1 : 0;
		}
		assertEquals(4 * arms + 2 * (offsets.length - arms), goals.size());
		for (BlockXZ g : goals) {
			assertTrue(inside(u, g), "waypoint nel poligono " + g);
		}
		// la prima riga dalla partenza (0, 0): da sinistra, braccio sinistro poi destro
		int z0 = c(offsets[0]);
		assertEquals(List.of(new BlockXZ(c(0), z0), new BlockXZ(c(9), z0), new BlockXZ(c(30), z0),
				new BlockXZ(c(39), z0)), goals.subList(0, 4));
		// la riga dopo al contrario
		int z1 = c(offsets[1]);
		assertEquals(List.of(new BlockXZ(c(39), z1), new BlockXZ(c(30), z1), new BlockXZ(c(9), z1),
				new BlockXZ(c(0), z1)), goals.subList(4, 8));
		assertEquals(offsets.length, RowSweepPlanner.rowCount(u, 4));
	}

	@Test
	void waypointsStayInsideRandomPolygonsAlongBothAxes() {
		Random rnd = new Random(5);
		int tested = 0;
		for (int i = 0; i < 300; i++) {
			int n = 3 + rnd.nextInt(10);
			int[] xs = new int[n];
			int[] zs = new int[n];
			int w = 5 + rnd.nextInt(120);
			int h = 5 + rnd.nextInt(120);
			for (int k = 0; k < n; k++) {
				xs[k] = rnd.nextInt(w) - 50;
				zs[k] = rnd.nextInt(h) - 50;
			}
			ChunkShape.Polygon p;
			try {
				p = ChunkShape.polygon(xs, zs);
			} catch (IllegalArgumentException e) {
				continue;
			}
			if (p.chunkCount() == 0) {
				assertThrows(IllegalArgumentException.class, () -> RowSweepPlanner.plan(p, 12, ORIGIN));
				continue;
			}
			tested++;
			int gap = 1 + rnd.nextInt(15);
			List<BlockXZ> goals = RowSweepPlanner.plan(p, gap, new BlockXZ(rnd.nextInt(4000) - 2000, 0));
			assertFalse(goals.isEmpty());
			for (BlockXZ g : goals) {
				assertTrue(inside(p, g), p + " gap " + gap + ": " + g);
			}
		}
		assertTrue(tested > 100);
	}

	@Test
	void aSliverWithoutChunksOnTheRowsStillGetsOneRow() {
		// triangolo sottilissimo: le righe della scansione (gap 30) non hanno chunk dentro
		ChunkShape.Polygon sliver = poly(0, 0, 1, 0, 60, 30);
		assertTrue(sliver.chunkCount() > 0);
		List<BlockXZ> goals = RowSweepPlanner.plan(sliver, 30, ORIGIN);
		assertEquals(1, goals.size());
		assertTrue(inside(sliver, goals.get(0)));
		assertEquals(1, RowSweepPlanner.rowCount(sliver, 30));
	}
}
