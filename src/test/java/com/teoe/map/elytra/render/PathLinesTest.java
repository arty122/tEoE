/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.teoe.map.elytra.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;

class PathLinesTest {
	/** Le linee di drawPath come coppie di indici [inizio, fine], scorrendo come LineRenderer.drawPath. */
	private static List<int[]> lines(List<BlockPos> p, int start, int end) {
		List<int[]> out = new ArrayList<>();
		for (int i = start, next; i < end - 1; i = next) {
			next = PathLines.mergedEnd(p, i, end);
			out.add(new int[] {i, next});
		}
		return out;
	}

	/** Copia di riferimento del ciclo di PathRenderer.drawPath di Baritone (fadeOut spento). */
	private static List<int[]> baritoneLines(List<BlockPos> positions, int startIndex) {
		List<int[]> out = new ArrayList<>();
		for (int i = startIndex, next; i < positions.size() - 1; i = next) {
			BlockPos start = positions.get(i);
			BlockPos end = positions.get(next = i + 1);
			int dirX = end.getX() - start.getX();
			int dirY = end.getY() - start.getY();
			int dirZ = end.getZ() - start.getZ();
			while (next + 1 < positions.size()
					&& (dirX == positions.get(next + 1).getX() - end.getX()
							&& dirY == positions.get(next + 1).getY() - end.getY()
							&& dirZ == positions.get(next + 1).getZ() - end.getZ())) {
				end = positions.get(++next);
			}
			out.add(new int[] {i, next});
		}
		return out;
	}

	private static void assertLines(List<int[]> expected, List<int[]> actual) {
		assertEquals(expected.size(), actual.size(), "numero di linee");
		for (int k = 0; k < expected.size(); k++) {
			assertEquals(expected.get(k)[0], actual.get(k)[0], "inizio della linea " + k);
			assertEquals(expected.get(k)[1], actual.get(k)[1], "fine della linea " + k);
		}
	}

	@Test
	void straightRunBecomesOneLine() {
		List<BlockPos> p = List.of(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0), new BlockPos(2, 64, 0),
				new BlockPos(3, 64, 0));
		assertLines(List.of(new int[] {0, 3}), lines(p, 0, p.size()));
	}

	@Test
	void directionChangeSplitsTheLine() {
		List<BlockPos> p = List.of(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0), new BlockPos(2, 64, 0),
				new BlockPos(2, 65, 1), new BlockPos(2, 66, 2), new BlockPos(5, 66, 2));
		assertLines(List.of(new int[] {0, 2}, new int[] {2, 4}, new int[] {4, 5}), lines(p, 0, p.size()));
	}

	@Test
	void sameDirectionDifferentStepIsNotMerged() {
		// (0→2) e (2→3) hanno la stessa direzione ma passi diversi: Baritone confronta il passo, non la direzione.
		List<BlockPos> p = List.of(new BlockPos(0, 0, 0), new BlockPos(2, 0, 0), new BlockPos(3, 0, 0));
		assertLines(List.of(new int[] {0, 1}, new int[] {1, 2}), lines(p, 0, p.size()));
	}

	@Test
	void matchesBaritoneOnAMixedPath() {
		List<BlockPos> p = new ArrayList<>();
		int x = 0;
		int y = 70;
		int z = 0;
		int[][] steps = {{1, 0, 0}, {1, 0, 0}, {1, 0, 0}, {0, 1, 1}, {0, 1, 1}, {4, 0, 0}, {4, 0, 0}, {1, 0, 0},
				{-1, -1, 0}, {0, 0, 1}, {0, 0, 1}, {0, 0, 1}, {3, 2, 1}, {3, 2, 1}, {3, 2, 1}};
		p.add(new BlockPos(x, y, z));
		for (int[] s : steps) {
			x += s[0];
			y += s[1];
			z += s[2];
			p.add(new BlockPos(x, y, z));
		}
		assertLines(baritoneLines(p, 0), lines(p, 0, p.size()));
	}

	@Test
	void exclusiveEndStopsTheMerge() {
		List<BlockPos> p = List.of(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0), new BlockPos(2, 64, 0),
				new BlockPos(3, 64, 0), new BlockPos(4, 64, 0));
		assertEquals(2, PathLines.mergedEnd(p, 0, 3));
		assertLines(List.of(new int[] {1, 3}), lines(p, 1, 4));
	}

	@Test
	void singleNodeOrEmptyPathDrawsNothing() {
		assertTrue(lines(List.of(new BlockPos(0, 0, 0)), 0, 1).isEmpty());
		assertTrue(lines(List.of(), 0, 0).isEmpty());
	}

	@Test
	void horizontalDistanceFromBlockCenter() {
		BlockPos p = new BlockPos(10, 120, 0);
		assertTrue(PathLines.within(p, 0.5, 0.5, 100.0)); // dx = 10, y ignorata
		assertFalse(PathLines.within(p, 0.5, 0.5, 99.9));
	}

	/** Un percorso dritto lungo X da 0 a n − 1 a y 64. */
	private static List<BlockPos> straight(int n) {
		List<BlockPos> p = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			p.add(new BlockPos(i, 64, 0));
		}
		return p;
	}

	@Test
	void previewKeepsOnlyNodesWithinDistance() {
		List<BlockPos> p = straight(100);
		// camera a x = 50,5: entro 10 blocchi i nodi 40..60
		long run = PathLines.nextRun(p, 0, 50.5, 0.5, 10.0 * 10.0, 2000);
		assertEquals(40, PathLines.runStart(run));
		assertEquals(61, PathLines.runEnd(run));
		assertEquals(PathLines.NO_RUN, PathLines.nextRun(p, 61, 50.5, 0.5, 100.0, 2000));
	}

	@Test
	void previewLeavingAndReenteringGivesTwoRuns() {
		List<BlockPos> p = new ArrayList<>(straight(10)); // 0..9 vicino alla camera
		for (int i = 0; i < 5; i++) {
			p.add(new BlockPos(9, 64, 100 + i)); // lontano
		}
		p.addAll(straight(5)); // di nuovo vicino: indici 15..19
		long first = PathLines.nextRun(p, 0, 0.5, 0.5, 20.0 * 20.0, 2000);
		assertEquals(0, PathLines.runStart(first));
		assertEquals(10, PathLines.runEnd(first));
		long second = PathLines.nextRun(p, PathLines.runEnd(first), 0.5, 0.5, 20.0 * 20.0, 2000);
		assertEquals(15, PathLines.runStart(second));
		assertEquals(20, PathLines.runEnd(second));
		assertEquals(PathLines.NO_RUN, PathLines.nextRun(p, 20, 0.5, 0.5, 400.0, 2000));
	}

	@Test
	void previewIsCutAtTheNodeCap() {
		List<BlockPos> p = straight(5000);
		double far = 1e12;
		int budget = 2000;
		int from = 0;
		int drawn = 0;
		long run;
		while ((run = PathLines.nextRun(p, from, 0, 0, far, budget)) != PathLines.NO_RUN) {
			int n = PathLines.runEnd(run) - PathLines.runStart(run);
			drawn += n;
			budget -= n;
			from = PathLines.runEnd(run);
		}
		assertEquals(2000, drawn);
		assertEquals(0, budget);
		assertEquals(PathLines.NO_RUN, PathLines.nextRun(p, 0, 0, 0, far, 0));
	}

	@Test
	void farPreviewDrawsNothing() {
		assertEquals(PathLines.NO_RUN, PathLines.nextRun(straight(50), 0, 10_000, 10_000, 100.0, 2000));
		assertEquals(PathLines.NO_RUN, PathLines.nextRun(List.of(), 0, 0, 0, 100.0, 2000));
	}
}
