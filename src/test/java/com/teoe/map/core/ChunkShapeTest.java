package com.teoe.map.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.Random;

/**
 * La forma di una selezione (WP-84): quadrato, triangolo, poligono concavo a "U", poligono che si incrocia (pari-dispari),
 * vertici negativi, intervalli coerenti con {@code contains} e con un riferimento su griglie casuali, conteggio dei
 * chunk, celle dei livelli, forma trasposta, rettangolo.
 */
class ChunkShapeTest {
	private static ChunkShape.Polygon poly(int... xz) {
		int[] xs = new int[xz.length / 2];
		int[] zs = new int[xz.length / 2];
		for (int i = 0; i < xs.length; i++) {
			xs[i] = xz[2 * i];
			zs[i] = xz[2 * i + 1];
		}
		return ChunkShape.polygon(xs, zs);
	}

	/**
	 * Il riferimento: il punto {@code (px, pz)} (in mezzi chunk, interi) dentro il poligono con la regola pari-dispari,
	 * contando dentro i punti sui lati; aritmetica esatta sugli interi.
	 */
	private static boolean reference(ChunkShape.Polygon p, long px, long pz) {
		int n = p.size();
		boolean inside = false;
		for (int i = 0, j = n - 1; i < n; j = i++) {
			long xi = 2L * p.x(i);
			long zi = 2L * p.z(i);
			long xj = 2L * p.x(j);
			long zj = 2L * p.z(j);
			long cross = (xj - xi) * (pz - zi) - (zj - zi) * (px - xi);
			if (cross == 0 && px >= Math.min(xi, xj) && px <= Math.max(xi, xj) && pz >= Math.min(zi, zj)
					&& pz <= Math.max(zi, zj)) {
				return true; // sul lato
			}
			if ((zi > pz) != (zj > pz)) {
				// x dell'intersezione > px ⇔ (xi − px)(zj − zi) + (pz − zi)(xj − xi) > 0, col segno di zj − zi
				long num = (xi - px) * (zj - zi) + (pz - zi) * (xj - xi);
				if (zj - zi > 0 ? num > 0 : num < 0) {
					inside = !inside;
				}
			}
		}
		return inside;
	}

	/** Il chunk {@code (cx, cz)} dentro secondo il riferimento (centro in {@code (cx + 0,5, cz + 0,5)}). */
	private static boolean referenceChunk(ChunkShape.Polygon p, int cx, int cz) {
		return reference(p, 2L * cx + 1, 2L * cz + 1);
	}

	private static long bruteCount(ChunkShape s) {
		ChunkRect b = s.bounds();
		long n = 0;
		for (int z = b.minZ(); z <= b.maxZ(); z++) {
			for (int x = b.minX(); x <= b.maxX(); x++) {
				n += s.contains(x, z) ? 1 : 0;
			}
		}
		return n;
	}

	/** Gli intervalli crescenti, separati (almeno una cella fuori tra due) e con {@code da ≤ a}. */
	private static void assertWellFormed(int[] s) {
		assertEquals(0, s.length % 2);
		for (int i = 0; i < s.length; i += 2) {
			assertTrue(s[i] <= s[i + 1], "da ≤ a");
			if (i > 0) {
				assertTrue(s[i] > s[i - 1] + 1, "intervalli separati");
			}
		}
	}

	private static boolean inSpans(int[] s, int x) {
		for (int i = 0; i < s.length; i += 2) {
			if (x >= s[i] && x <= s[i + 1]) {
				return true;
			}
		}
		return false;
	}

	@Test
	void square() {
		ChunkShape.Polygon p = poly(0, 0, 4, 0, 4, 4, 0, 4);
		assertEquals(new ChunkRect(0, 0, 3, 3), p.bounds());
		assertEquals(16, p.chunkCount());
		for (int z = 0; z < 4; z++) {
			assertArrayEquals(new int[] {0, 3}, p.spans(z));
		}
		assertArrayEquals(new int[0], p.spans(4));
		assertArrayEquals(new int[0], p.spans(-1));
		assertTrue(p.contains(0, 0));
		assertTrue(p.contains(3, 3));
		assertFalse(p.contains(4, 0));
		assertFalse(p.contains(-1, 2));
		assertFalse(p.isRect());
	}

	@Test
	void triangleCountsTheCentersOnTheDiagonalAsInside() {
		// x + z ≤ 10: il centro (cx + 0,5, cz + 0,5) è dentro se cx + cz ≤ 9 (sull'ipotenusa per cx + cz = 9)
		ChunkShape.Polygon p = poly(0, 0, 10, 0, 0, 10);
		assertEquals(new ChunkRect(0, 0, 9, 9), p.bounds());
		for (int z = 0; z < 10; z++) {
			assertArrayEquals(new int[] {0, 9 - z}, p.spans(z), "riga " + z);
		}
		assertEquals(55, p.chunkCount());
		assertTrue(p.contains(4, 5));
		assertFalse(p.contains(5, 5));
	}

	@Test
	void concaveUShapeHasTwoSpansPerRowInTheArms() {
		ChunkShape.Polygon u = poly(0, 0, 3, 0, 3, 7, 7, 7, 7, 0, 10, 0, 10, 10, 0, 10);
		for (int z = 0; z < 7; z++) {
			assertArrayEquals(new int[] {0, 2, 7, 9}, u.spans(z), "braccia, riga " + z);
		}
		for (int z = 7; z < 10; z++) {
			assertArrayEquals(new int[] {0, 9}, u.spans(z), "fondo, riga " + z);
		}
		assertEquals(7 * 6 + 3 * 10, u.chunkCount());
		assertFalse(u.contains(5, 3));
		assertTrue(u.contains(5, 8));
	}

	@Test
	void selfIntersectingPolygonUsesEvenOdd() {
		// pentagramma: il pentagono al centro è coperto due volte, quindi fuori
		int[] xs = new int[5];
		int[] zs = new int[5];
		for (int k = 0; k < 5; k++) {
			double a = Math.toRadians(-90 + 144 * k);
			xs[k] = (int) Math.round(50 + 40 * Math.cos(a));
			zs[k] = (int) Math.round(50 + 40 * Math.sin(a));
		}
		ChunkShape.Polygon star = ChunkShape.polygon(xs, zs);
		assertFalse(star.contains(50, 50), "centro del pentagramma");
		assertFalse(star.contains(49, 49));
		assertTrue(star.contains(50, 15), "punta in alto");
		ChunkRect b = star.bounds();
		for (int z = b.minZ(); z <= b.maxZ(); z++) {
			for (int x = b.minX(); x <= b.maxX(); x++) {
				assertEquals(referenceChunk(star, x, z), star.contains(x, z), x + "," + z);
			}
		}
		// un "otto" (farfalla): i due triangoli dentro, nessuno coperto due volte
		ChunkShape.Polygon bow = poly(0, 0, 10, 10, 10, 0, 0, 10);
		assertTrue(bow.contains(1, 5));
		assertTrue(bow.contains(8, 5));
		assertFalse(bow.contains(5, 1));
		assertEquals(bruteCount(bow), bow.chunkCount());
	}

	@Test
	void negativeVertices() {
		ChunkShape.Polygon p = poly(-5, -5, -1, -5, -1, -1, -5, -1);
		assertEquals(new ChunkRect(-5, -5, -2, -2), p.bounds());
		assertEquals(16, p.chunkCount());
		assertArrayEquals(new int[] {-5, -2}, p.spans(-3));
		assertTrue(p.contains(-5, -5));
		assertFalse(p.contains(-1, -1));
		ChunkShape.Polygon t = poly(-100, -30, 20, -70, 5, 40);
		ChunkRect b = t.bounds();
		for (int z = b.minZ(); z <= b.maxZ(); z++) {
			for (int x = b.minX(); x <= b.maxX(); x++) {
				assertEquals(referenceChunk(t, x, z), t.contains(x, z), x + "," + z);
			}
		}
	}

	@Test
	void spansMatchContainsAndTheReferenceOnRandomPolygons() {
		Random rnd = new Random(84);
		for (int iter = 0; iter < 300; iter++) {
			int n = 3 + rnd.nextInt(12);
			int[] xs = new int[n];
			int[] zs = new int[n];
			int ox = rnd.nextInt(2000) - 1000;
			int oz = rnd.nextInt(2000) - 1000;
			for (int i = 0; i < n; i++) {
				xs[i] = ox + rnd.nextInt(41) - 20;
				zs[i] = oz + rnd.nextInt(41) - 20;
			}
			ChunkShape.Polygon p;
			try {
				p = ChunkShape.polygon(xs, zs);
			} catch (IllegalArgumentException e) {
				continue; // vertici allineati
			}
			ChunkRect b = p.bounds();
			long count = 0;
			for (int z = b.minZ() - 1; z <= b.maxZ() + 1; z++) {
				int[] s = p.spans(z);
				assertWellFormed(s);
				for (int x = b.minX() - 1; x <= b.maxX() + 1; x++) {
					boolean in = p.contains(x, z);
					assertEquals(in, inSpans(s, x), "spans e contains " + p + " @ " + x + "," + z);
					assertEquals(referenceChunk(p, x, z), in, "riferimento " + p + " @ " + x + "," + z);
					if (in) {
						assertTrue(b.contains(x, z), "dentro i bounds");
						count++;
					}
				}
			}
			assertEquals(count, p.chunkCount(), p.toString());
		}
	}

	@Test
	void cellsOfHigherLevelsAreInsideByTheirCenter() {
		Random rnd = new Random(7);
		for (int iter = 0; iter < 100; iter++) {
			int n = 3 + rnd.nextInt(8);
			int[] xs = new int[n];
			int[] zs = new int[n];
			for (int i = 0; i < n; i++) {
				xs[i] = rnd.nextInt(201) - 100;
				zs[i] = rnd.nextInt(201) - 100;
			}
			ChunkShape.Polygon p;
			try {
				p = ChunkShape.polygon(xs, zs);
			} catch (IllegalArgumentException e) {
				continue;
			}
			for (int shift = 1; shift <= 4; shift++) {
				int s = 1 << shift;
				for (int cz = -110 / s - 1; cz <= 110 / s + 1; cz++) {
					int[] spans = p.cellSpans(cz, shift);
					assertWellFormed(spans);
					for (int cx = -110 / s - 1; cx <= 110 / s + 1; cx++) {
						// centro (c + 0,5) · s in mezzi chunk: (2c + 1) · s; sui lati orizzontali la regola è
						// semiaperta, quindi il riferimento vale solo fuori dalle righe dei vertici
						long pz = (2L * cz + 1) * s;
						if (pz % 2 == 0 && onVertexRow(p, pz / 2)) {
							continue;
						}
						boolean ref = reference(p, (2L * cx + 1) * s, pz);
						assertEquals(ref, inSpans(spans, cx), p + " shift " + shift + " @ " + cx + "," + cz);
						assertEquals(ref, p.cellContains(cx, cz, shift));
					}
				}
			}
		}
	}

	private static boolean onVertexRow(ChunkShape.Polygon p, long z) {
		for (int i = 0; i < p.size(); i++) {
			if (p.z(i) == z) {
				return true;
			}
		}
		return false;
	}

	@Test
	void transposedSwapsTheAxes() {
		Random rnd = new Random(3);
		for (int iter = 0; iter < 100; iter++) {
			int n = 3 + rnd.nextInt(10);
			int[] xs = new int[n];
			int[] zs = new int[n];
			for (int i = 0; i < n; i++) {
				xs[i] = rnd.nextInt(31) - 15;
				zs[i] = rnd.nextInt(31) - 15;
			}
			ChunkShape.Polygon p;
			try {
				p = ChunkShape.polygon(xs, zs);
			} catch (IllegalArgumentException e) {
				continue;
			}
			ChunkShape t = p.transposed();
			ChunkRect b = p.bounds();
			assertEquals(new ChunkRect(b.minZ(), b.minX(), b.maxZ(), b.maxX()), t.bounds());
			for (int z = -16; z <= 16; z++) {
				for (int x = -16; x <= 16; x++) {
					assertEquals(p.contains(x, z), t.contains(z, x), p + " @ " + x + "," + z);
				}
			}
			assertEquals(p.chunkCount(), t.chunkCount());
		}
	}

	@Test
	void rectangleShape() {
		ChunkRect r = new ChunkRect(-3, 2, 5, 7);
		ChunkShape.Rect s = ChunkShape.rect(r);
		assertTrue(s.isRect());
		assertEquals(r, s.bounds());
		assertEquals(54, s.chunkCount());
		assertArrayEquals(new int[] {-3, 5}, s.spans(2));
		assertArrayEquals(new int[] {-3, 5}, s.spans(7));
		assertArrayEquals(new int[0], s.spans(8));
		assertArrayEquals(new int[0], s.spans(1));
		assertEquals(bruteCount(s), s.chunkCount());
		assertEquals(new ChunkRect(2, -3, 7, 5), s.transposed().bounds());
		// il poligono con gli stessi angoli ha gli stessi chunk
		ChunkShape.Polygon p = poly(-3, 2, 6, 2, 6, 8, -3, 8);
		assertEquals(r, p.bounds());
		for (int z = 0; z <= 9; z++) {
			assertArrayEquals(s.spans(z), p.spans(z), "riga " + z);
		}
		// celle di 4 chunk: centro in [min, max + 1]
		for (int shift = 0; shift <= 3; shift++) {
			int c = 1 << shift;
			for (int cz = -4; cz <= 4; cz++) {
				for (int cx = -4; cx <= 4; cx++) {
					double x = (cx + 0.5) * c;
					double z = (cz + 0.5) * c;
					boolean in = x >= r.minX() && x <= r.maxX() + 1 && z >= r.minZ() && z <= r.maxZ() + 1;
					assertEquals(in, s.cellContains(cx, cz, shift), shift + " @ " + cx + "," + cz);
				}
			}
		}
	}

	@Test
	void verticesAreLimited() {
		assertThrows(IllegalArgumentException.class, () -> poly(0, 0, 4, 4));
		assertThrows(IllegalArgumentException.class, () -> poly(0, 0, 4, 0, 8, 0), "allineati su una riga");
		assertThrows(IllegalArgumentException.class, () -> poly(1, 0, 1, 4, 1, 9), "allineati su una colonna");
		int n = ChunkShape.MAX_VERTICES;
		int[] xs = new int[n + 1];
		int[] zs = new int[n + 1];
		for (int i = 0; i <= n; i++) {
			double a = 2 * Math.PI * i / (n + 1);
			xs[i] = (int) Math.round(100 * Math.cos(a));
			zs[i] = (int) Math.round(100 * Math.sin(a));
		}
		assertThrows(IllegalArgumentException.class, () -> ChunkShape.polygon(xs, zs));
		assertEquals(n, ChunkShape.polygon(java.util.Arrays.copyOf(xs, n), java.util.Arrays.copyOf(zs, n)).size());
		assertThrows(IllegalArgumentException.class, () -> ChunkShape.polygon(new int[3], new int[4]));
	}

	@Test
	void diagonalPolygonWithoutAreaHasOnlyTheChunksOnItsSide() {
		ChunkShape.Polygon p = poly(0, 0, 5, 5, 10, 10);
		assertEquals(new ChunkRect(0, 0, 9, 9), p.bounds());
		// i centri sulla diagonale stanno sul lato, che conta dentro: i 10 chunk della diagonale
		assertEquals(10, p.chunkCount());
		assertEquals(bruteCount(p), p.chunkCount());
		assertTrue(p.contains(3, 3));
		assertFalse(p.contains(3, 4));
		// un lato verticale senza area non ha centri di chunk sopra
		ChunkShape.Polygon thin = poly(0, 0, 0, 5, 3, 5, 0, 5);
		assertEquals(0, thin.chunkCount());
	}

	@Test
	void polygonIsImmutable() {
		int[] xs = {0, 4, 0};
		int[] zs = {0, 0, 4};
		ChunkShape.Polygon p = ChunkShape.polygon(xs, zs);
		xs[1] = 100;
		assertEquals(4, p.x(1));
		assertEquals(p, poly(0, 0, 4, 0, 0, 4));
		assertEquals(p.hashCode(), poly(0, 0, 4, 0, 0, 4).hashCode());
	}
}
