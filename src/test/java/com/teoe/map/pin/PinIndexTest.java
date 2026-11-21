package com.teoe.map.pin;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.teoe.map.core.DimKey;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** L'indice spaziale dei pin (WP-79): query per rettangolo, bordi delle celle, negativi, ordine, rettangoli enormi. */
class PinIndexTest {
	private static Pin at(DimKey dim, int x, int z) {
		return Pin.ofPlayer(dim, x, z, 0);
	}

	/** La query senza indice: tutti i pin di {@code dim} nel rettangolo di chunk, nell'ordine della lista. */
	private static int[] brute(List<Pin> pins, DimKey dim, int minCx, int minCz, int maxCx, int maxCz) {
		List<Integer> out = new ArrayList<>();
		for (int i = 0; i < pins.size(); i++) {
			Pin p = pins.get(i);
			if (p.dim().equals(dim) && p.chunkX() >= minCx && p.chunkX() <= maxCx && p.chunkZ() >= minCz
					&& p.chunkZ() <= maxCz) {
				out.add(i);
			}
		}
		return out.stream().mapToInt(Integer::intValue).toArray();
	}

	@Test
	void queryReturnsThePinsInTheRectangleOfTheDimensionInOrder() {
		Pin a = at(DimKey.OVERWORLD, 0, 0); // chunk (0, 0)
		Pin b = at(DimKey.NETHER, 0, 0);
		Pin c = at(DimKey.OVERWORLD, 15, 15); // chunk (0, 0)
		Pin d = at(DimKey.OVERWORLD, 16, 0); // chunk (1, 0)
		Pin e = at(DimKey.OVERWORLD, -1, -1); // chunk (-1, -1)
		PinIndex index = PinIndex.of(List.of(a, b, c, d, e));
		assertEquals(5, index.size());
		assertEquals(List.of(a, c), index.pinsIn(DimKey.OVERWORLD, 0, 0, 0, 0));
		assertEquals(List.of(b), index.pinsIn(DimKey.NETHER, -10, -10, 10, 10));
		assertEquals(List.of(a, c, d, e), index.pinsIn(DimKey.OVERWORLD, -1, -1, 1, 0));
		assertEquals(List.of(e), index.pinsIn(DimKey.OVERWORLD, -1, -1, -1, -1));
		assertEquals(List.of(), index.pinsIn(DimKey.END, -100, -100, 100, 100));
		assertEquals(List.of(), index.pinsIn(DimKey.OVERWORLD, 1, 1, 0, 0), "rettangolo vuoto");
		assertArrayEquals(new int[] {0, 2, 3, 4}, index.query(DimKey.OVERWORLD, -1, -1, 1, 0));
		assertEquals(0, PinIndex.of(List.of()).size());
	}

	@Test
	void cellBordersAndNegativeCoordinates() {
		int cell = PinIndex.INDEX_CELL;
		// Chunk ai bordi delle celle: 63 | 64, -1 | 0, -64 | -65.
		Pin p63 = at(DimKey.OVERWORLD, 63 * 16 + 15, 0);
		Pin p64 = at(DimKey.OVERWORLD, 64 * 16, 0);
		Pin pm1 = at(DimKey.OVERWORLD, -1, 0);
		Pin p0 = at(DimKey.OVERWORLD, 0, 0);
		Pin pm64 = at(DimKey.OVERWORLD, -64 * 16, -64 * 16);
		Pin pm65 = at(DimKey.OVERWORLD, -64 * 16 - 1, -64 * 16 - 1);
		PinIndex index = PinIndex.of(List.of(p63, p64, pm1, p0, pm64, pm65));
		assertEquals(5, index.cellCount(DimKey.OVERWORLD), "p63 e p0 nella stessa cella");
		assertEquals(List.of(p63), index.pinsIn(DimKey.OVERWORLD, 63, 0, 63, 0));
		assertEquals(List.of(p64), index.pinsIn(DimKey.OVERWORLD, cell, 0, cell, 0));
		assertEquals(List.of(p63, p64), index.pinsIn(DimKey.OVERWORLD, 63, 0, 64, 0));
		assertEquals(List.of(pm1, p0), index.pinsIn(DimKey.OVERWORLD, -1, 0, 0, 0));
		assertEquals(List.of(pm64), index.pinsIn(DimKey.OVERWORLD, -64, -64, -64, -64));
		assertEquals(List.of(pm65), index.pinsIn(DimKey.OVERWORLD, -65, -65, -65, -65));
		assertEquals(List.of(pm64, pm65), index.pinsIn(DimKey.OVERWORLD, -65, -65, -64, -64));
		// Estremi compresi, rettangolo che taglia una cella a metà.
		assertEquals(List.of(p63, pm1, p0), index.pinsIn(DimKey.OVERWORLD, -1, 0, 63, 0));
	}

	@Test
	void randomQueriesMatchTheBruteForceAlsoForHugeRectangles() {
		Random rnd = new Random(42);
		List<Pin> pins = new ArrayList<>();
		for (int i = 0; i < 5000; i++) {
			DimKey dim = rnd.nextInt(4) == 0 ? DimKey.NETHER : DimKey.OVERWORLD;
			pins.add(at(dim, rnd.nextInt(400_001) - 200_000, rnd.nextInt(400_001) - 200_000));
		}
		PinIndex index = PinIndex.of(pins);
		for (int q = 0; q < 300; q++) {
			int span = q % 3 == 0 ? 50 : q % 3 == 1 ? 3000 : 2_000_000; // l'ultimo: più celle che celle non vuote
			int x0 = rnd.nextInt(30_001) - 15_000;
			int z0 = rnd.nextInt(30_001) - 15_000;
			int x1 = x0 + rnd.nextInt(span);
			int z1 = z0 + rnd.nextInt(span);
			for (DimKey dim : List.of(DimKey.OVERWORLD, DimKey.NETHER)) {
				assertArrayEquals(brute(pins, dim, x0, z0, x1, z1), index.query(dim, x0, z0, x1, z1));
			}
		}
		assertArrayEquals(brute(pins, DimKey.OVERWORLD, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE,
				Integer.MAX_VALUE), index.query(DimKey.OVERWORLD, Integer.MIN_VALUE, Integer.MIN_VALUE,
						Integer.MAX_VALUE, Integer.MAX_VALUE));
	}
}
