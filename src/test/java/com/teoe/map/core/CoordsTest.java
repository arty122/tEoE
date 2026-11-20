package com.teoe.map.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class CoordsTest {
	/** Bordi del tile al livello 0, più valori grandi vicini al limite del mondo (±30M blocchi). */
	private static final int[] CHUNKS = {-1, 0, 255, 256, -256, -257, 1, 511, 512, -512, -513, 65535, 65536, -65536, -65537, 1_874_999, -1_875_000};

	@Test
	void roundTripChunkCellTile() {
		for (int level = 0; level <= Lod.MAX_LEVEL; level++) {
			for (int cx : CHUNKS) {
				for (int cz : CHUNKS) {
					TileKey key = TileKey.ofChunk(level, cx, cz);
					int idx = Lod.cellIndex(level, cx, cz);
					assertTrue(idx >= 0 && idx < Lod.TILE_SIZE * Lod.TILE_SIZE, "indice " + idx);

					int cellX = idx & 255;
					int cellZ = idx >>> 8;
					// Ricostruzione: il primo chunk della cella e l'intervallo che copre.
					int cellMinX = key.minChunkX() + (cellX << level);
					int cellMinZ = key.minChunkZ() + (cellZ << level);
					String ctx = "L" + level + " chunk " + cx + "," + cz;
					assertTrue(cx >= cellMinX && cx < cellMinX + (1 << level), ctx);
					assertTrue(cz >= cellMinZ && cz < cellMinZ + (1 << level), ctx);
					assertTrue(key.chunkRect().contains(cx, cz), ctx);
					assertEquals(Math.floorDiv(cx, 256 << level), key.x(), ctx);
					assertEquals(Math.floorDiv(cz, 256 << level), key.z(), ctx);
				}
			}
		}
	}

	@Test
	void negativeCoordinatesUseFloor() {
		assertEquals(new TileKey(0, -1, -1), TileKey.ofChunk(0, -1, -1));
		assertEquals(255 * 256 + 255, Lod.cellIndex(0, -1, -1));
		assertEquals(new TileKey(0, -2, 0), TileKey.ofChunk(0, -257, 0));
		assertEquals(255, Lod.cellIndex(0, -257, 0));
		assertEquals(new TileKey(1, -1, 0), TileKey.ofChunk(1, -512, 0));
		assertEquals(new TileKey(1, -2, 0), TileKey.ofChunk(1, -513, 0));
		assertEquals(0, Lod.cellIndex(1, -512, 0));
		assertEquals(255, Lod.cellIndex(1, -513, 0));
	}

	@Test
	void chunkSpanAndMinChunk() {
		for (int level = 0; level <= Lod.MAX_LEVEL; level++) {
			TileKey key = new TileKey(level, -3, 2);
			assertEquals(256 << level, key.chunkSpan());
			assertEquals(-3 * (256 << level), key.minChunkX());
			assertEquals(2 * (256 << level), key.minChunkZ());
		}
	}

	@Test
	void parentAndChildrenConsistentWithOfChunk() {
		for (int level = 0; level < Lod.MAX_LEVEL; level++) {
			for (int cx : CHUNKS) {
				for (int cz : CHUNKS) {
					TileKey key = TileKey.ofChunk(level, cx, cz);
					TileKey parent = key.parent();
					assertEquals(TileKey.ofChunk(level + 1, cx, cz), parent);
					assertTrue(parent.children().contains(key));
				}
			}
		}
	}

	@Test
	void childrenCoverParentExactly() {
		for (int level = 1; level <= Lod.MAX_LEVEL; level++) {
			TileKey parent = new TileKey(level, -1, 1);
			List<TileKey> children = parent.children();
			assertEquals(4, children.size());
			assertEquals(4, new HashSet<>(children).size());
			ChunkRect pr = parent.chunkRect();
			long area = 0;
			for (TileKey child : children) {
				assertEquals(level - 1, child.level());
				assertEquals(parent, child.parent());
				ChunkRect cr = child.chunkRect();
				assertTrue(pr.contains(cr.minX(), cr.minZ()) && pr.contains(cr.maxX(), cr.maxZ()));
				area += (long) cr.width() * cr.height();
				// Il chunk all'angolo del figlio ricade nel figlio stesso.
				assertEquals(child, TileKey.ofChunk(level - 1, cr.minX(), cr.minZ()));
			}
			assertEquals((long) pr.width() * pr.height(), area);
		}
	}

	@Test
	void levelBounds() {
		assertThrows(IllegalStateException.class, () -> new TileKey(Lod.MAX_LEVEL, 0, 0).parent());
		assertThrows(IllegalStateException.class, () -> new TileKey(0, 0, 0).children());
		assertThrows(IllegalArgumentException.class, () -> new TileKey(-1, 0, 0));
		assertThrows(IllegalArgumentException.class, () -> new TileKey(Lod.MAX_LEVEL + 1, 0, 0));
	}

	@Test
	void levelFor() {
		assertEquals(0, Lod.levelFor(0.01));
		assertEquals(0, Lod.levelFor(1.0));
		assertEquals(0, Lod.levelFor(1.99));
		assertEquals(1, Lod.levelFor(2.0));
		assertEquals(2, Lod.levelFor(4.0));
		assertEquals(2, Lod.levelFor(7.999));
		assertEquals(3, Lod.levelFor(8.0));
		assertEquals(8, Lod.levelFor(256.0));
		assertEquals(8, Lod.levelFor(1e9));
		assertEquals(8, Lod.levelFor(Double.POSITIVE_INFINITY));
		assertEquals(0, Lod.levelFor(Double.NaN));
		assertEquals(0, Lod.levelFor(-5));
		for (int l = 0; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(l, Lod.levelFor(1 << l));
		}
	}

	@Test
	void chunkRectBasics() {
		ChunkRect r = ChunkRect.normalized(5, -3, -2, 4);
		assertEquals(new ChunkRect(-2, -3, 5, 4), r);
		assertEquals(8, r.width());
		assertEquals(8, r.height());
		assertTrue(r.intersects(new ChunkRect(5, 4, 10, 10)));
		assertFalse(r.intersects(new ChunkRect(6, 4, 10, 10)));
		assertTrue(r.intersects(new ChunkRect(-100, -100, 100, 100)));
		assertThrows(IllegalArgumentException.class, () -> new ChunkRect(1, 0, 0, 0));
	}

	@Test
	void tilesAtCoversRect() {
		ChunkRect r = new ChunkRect(-257, -1, 256, 0);
		List<TileKey> tiles = new ArrayList<>();
		r.tilesAt(0).forEach(tiles::add);
		assertEquals(List.of(
				new TileKey(0, -2, -1), new TileKey(0, -1, -1), new TileKey(0, 0, -1), new TileKey(0, 1, -1),
				new TileKey(0, -2, 0), new TileKey(0, -1, 0), new TileKey(0, 0, 0), new TileKey(0, 1, 0)), tiles);

		List<TileKey> l1 = new ArrayList<>();
		r.tilesAt(1).forEach(l1::add);
		assertEquals(List.of(new TileKey(1, -1, -1), new TileKey(1, 0, -1), new TileKey(1, -1, 0), new TileKey(1, 0, 0)), l1);

		// Ogni tile intersecato compare una volta sola, e solo quelli.
		ChunkRect big = new ChunkRect(-100_000, -3, 100_000, 70_000);
		for (int level = 0; level <= Lod.MAX_LEVEL; level++) {
			Set<TileKey> seen = new HashSet<>();
			for (TileKey key : big.tilesAt(level)) {
				assertTrue(seen.add(key));
				assertTrue(key.chunkRect().intersects(big));
			}
			int nx = Lod.tileCoord(level, 100_000) - Lod.tileCoord(level, -100_000) + 1;
			int nz = Lod.tileCoord(level, 70_000) - Lod.tileCoord(level, -3) + 1;
			assertEquals(nx * nz, seen.size());
		}
	}

	@Test
	void netherOverworld() {
		assertEquals(new ChunkRect(-8, -8, -1, -1), DimTransform.netherToOverworldChunks(-1, -1));
		assertEquals(new ChunkRect(0, 0, 7, 7), DimTransform.netherToOverworldChunks(0, 0));
		assertEquals(new ChunkRect(24, -16, 31, -9), DimTransform.netherToOverworldChunks(3, -2));

		assertEquals(new ChunkXZ(-1, -1), DimTransform.overworldToNetherChunk(-8, -1));
		assertEquals(new ChunkXZ(-2, 0), DimTransform.overworldToNetherChunk(-9, 7));
		assertEquals(new ChunkXZ(1, 0), DimTransform.overworldToNetherChunk(8, 0));
		// Ogni chunk OW dentro il rettangolo torna al chunk Nether di partenza.
		for (int nx = -3; nx <= 3; nx++) {
			ChunkRect r = DimTransform.netherToOverworldChunks(nx, -nx);
			for (int x = r.minX(); x <= r.maxX(); x++) {
				for (int z = r.minZ(); z <= r.maxZ(); z++) {
					assertEquals(new ChunkXZ(nx, -nx), DimTransform.overworldToNetherChunk(x, z));
				}
			}
		}

		assertEquals(new BlockXZ(-8, 800), DimTransform.netherToOverworldBlock(-1, 100));
		assertEquals(new BlockXZ(-1, -2), DimTransform.overworldToNetherBlock(-1, -9));
		assertEquals(new BlockXZ(12, 0), DimTransform.overworldToNetherBlock(100, 7));
	}

	@Test
	void netherLevelAndScale() {
		int[] levels = {0, 0, 0, 0, 1, 2, 3, 4, 5};
		int[] scales = {8, 4, 2, 1, 1, 1, 1, 1, 1};
		for (int l = 0; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(levels[l], DimTransform.netherLevelFor(l), "L" + l);
			assertEquals(scales[l], DimTransform.netherCellScale(l), "L" + l);
		}
	}
}
