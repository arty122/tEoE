package com.teoe.map.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.ChunkShape;
import com.teoe.map.view.PolygonSelection.Click;

import org.junit.jupiter.api.Test;

/**
 * La costruzione del poligono (WP-84): aggiunta, chiusura sul primo vertice, doppio click, meno di 3 vertici non chiude,
 * ultimo vertice tolto, annullamento, 64 vertici, vertice uguale al precedente ignorato.
 */
class PolygonSelectionTest {
	private static final long MS = 1_000_000L;
	private final PolygonSelection p = new PolygonSelection();
	private long now;

	/** Un click sul vertice {@code (vx, vz)}, a schermo 10 px per chunk, col primo vertice dove lo mette la scala. */
	private Click click(int vx, int vz) {
		now += 1000 * MS; // abbastanza lontano dal click prima: niente doppio click
		return clickAt(vx, vz, now);
	}

	private Click clickAt(int vx, int vz, long t) {
		double fx = p.active() ? p.x(0) * 10.0 : 0;
		double fy = p.active() ? p.z(0) * 10.0 : 0;
		return p.click(vx, vz, vx * 10.0, vz * 10.0, fx, fy, t);
	}

	@Test
	void theFirstClickStartsThePolygonAndTheOthersAddVertices() {
		assertFalse(p.active());
		assertEquals(Click.ADDED, click(0, 0));
		assertTrue(p.active());
		assertEquals(Click.ADDED, click(10, 0));
		assertEquals(Click.ADDED, click(10, 10));
		assertEquals(3, p.size());
		assertEquals(10, p.x(2));
		assertEquals(10, p.z(2));
	}

	@Test
	void aClickOnTheFirstVertexClosesWithThreeVertices() {
		click(0, 0);
		click(10, 0);
		click(10, 10);
		assertTrue(p.closesAt(3, 4, 0, 0), "entro 6 px");
		assertFalse(p.closesAt(5, 5, 0, 0), "oltre 6 px");
		now += 1000 * MS;
		assertEquals(Click.CLOSED, p.click(0, 0, 3, 4, 0, 0, now)); // 5 px dal primo vertice
		assertFalse(p.active());
		ChunkShape.Polygon shape = p.closed();
		assertNotNull(shape);
		assertEquals(3, shape.size());
		assertEquals(55, shape.chunkCount()); // il triangolo: i chunk con cz ≤ cx in 0..9
	}

	@Test
	void withLessThanThreeVerticesTheFirstVertexDoesNotClose() {
		click(0, 0);
		click(10, 0);
		assertFalse(p.closesAt(0, 0, 0, 0));
		assertEquals(Click.ADDED, click(0, 1)); // vicino al primo ma diverso: un vertice in più
		assertEquals(3, p.size());
	}

	@Test
	void aDoubleClickClosesWithThreeVertices() {
		click(0, 0);
		click(10, 0);
		long t = now + 1000 * MS;
		assertEquals(Click.ADDED, clickAt(10, 10, t));
		// secondo click entro 400 ms e 3 px: chiude senza aggiungere un vertice
		assertEquals(Click.CLOSED, p.click(10, 10, 102, 98, 0, 0, t + 399 * MS));
		assertNotNull(p.closed());
		assertEquals(3, p.closed().size());
	}

	@Test
	void aDoubleClickWithLessThanThreeVerticesIsIgnored() {
		long t = 1000 * MS;
		assertEquals(Click.ADDED, clickAt(0, 0, t));
		assertEquals(Click.ADDED, clickAt(10, 0, t + 1000 * MS));
		assertEquals(Click.IGNORED, p.click(10, 0, 101, 1, 0, 0, t + 1100 * MS));
		assertTrue(p.active());
		assertEquals(2, p.size());
	}

	@Test
	void slowOrDistantSecondClicksAreNotADoubleClick() {
		click(0, 0);
		click(10, 0);
		long t = now + 1000 * MS;
		clickAt(10, 10, t);
		assertEquals(Click.ADDED, p.click(11, 10, 104, 100, 0, 0, t + 100 * MS), "4 px: un vertice");
		assertEquals(Click.ADDED, p.click(12, 10, 120, 100, 0, 0, t + 900 * MS), "dopo 400 ms: un vertice");
		assertEquals(5, p.size());
	}

	@Test
	void aVertexEqualToThePreviousIsIgnored() {
		click(0, 0);
		click(10, 0);
		assertEquals(Click.IGNORED, click(10, 0));
		assertEquals(2, p.size());
	}

	@Test
	void removeLastAndCancel() {
		click(0, 0);
		click(10, 0);
		click(10, 10);
		assertTrue(p.removeLast());
		assertEquals(2, p.size());
		assertTrue(p.removeLast());
		assertFalse(p.removeLast(), "senza vertici il poligono è annullato");
		assertFalse(p.active());
		assertFalse(p.removeLast());

		click(0, 0);
		click(5, 5);
		p.cancel();
		assertFalse(p.active());
		assertEquals(0, p.size());
		assertEquals(Click.ADDED, click(3, 3), "dopo l'annullamento un click inizia un poligono nuovo");
		assertEquals(1, p.size());
	}

	@Test
	void theSixtyFourthVertexClosesThePolygon() {
		for (int i = 0; i < ChunkShape.MAX_VERTICES - 1; i++) {
			double a = 2 * Math.PI * i / ChunkShape.MAX_VERTICES;
			assertEquals(Click.ADDED, click((int) Math.round(1000 * Math.cos(a)), (int) Math.round(1000 * Math.sin(a))));
		}
		double a = 2 * Math.PI * (ChunkShape.MAX_VERTICES - 1) / ChunkShape.MAX_VERTICES;
		assertEquals(Click.CLOSED, click((int) Math.round(1000 * Math.cos(a)), (int) Math.round(1000 * Math.sin(a))));
		assertFalse(p.active());
		assertEquals(ChunkShape.MAX_VERTICES, p.closed().size());
	}

	@Test
	void alignedVerticesCloseWithoutAShape() {
		click(0, 0);
		click(5, 0);
		click(9, 0);
		now += 1000 * MS;
		assertEquals(Click.CLOSED, p.click(0, 0, 0, 0, 0, 0, now));
		assertNull(p.closed());
		assertFalse(p.active());
	}
}
