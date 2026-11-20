package com.teoe.map.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.storage.StorageOptions;
import com.teoe.map.storage.TileSnapshot;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Geometria dell'overlay OW+Nether (SPEC §7.3, WP06): dove finiscono le celle del Nether nello spazio Overworld. */
class OverlayGeometryTest {
	private static final ChunkLayerStyle NETHER_IN_OW = new ChunkLayerStyle(0.45f, 1f, DimTransform.SCALE);
	private static final ChunkLayerStyle OW_TRACE = new ChunkLayerStyle(1f, 0.4f, 1);

	@TempDir
	Path tmp;

	@Test
	void dataLevelMatchesDimTransform() {
		for (int l = 0; l <= Lod.MAX_LEVEL; l++) {
			assertEquals(DimTransform.netherLevelFor(l), NETHER_IN_OW.dataLevel(l));
			assertEquals(l, OW_TRACE.dataLevel(l));
			assertEquals(l, ChunkLayerStyle.DEFAULT.dataLevel(l));
		}
	}

	@Test
	void netherCellCoversEightTimesEightOverworldChunks() {
		assertEquals(DimTransform.netherToOverworldChunks(-3, 5), NETHER_IN_OW.cellToViewRect(0, -3, 5));
		assertEquals(new ChunkRect(-24, 40, -17, 47), NETHER_IN_OW.cellToViewRect(0, -3, 5));
		// Sotto il livello OW 3 ogni cella Nether occupa 8 >> L celle Overworld di quel livello.
		for (int owLevel = 0; owLevel < 3; owLevel++) {
			ChunkRect r = NETHER_IN_OW.cellToViewRect(NETHER_IN_OW.dataLevel(owLevel), 1, 0);
			assertEquals(DimTransform.netherCellScale(owLevel), r.width() >> owLevel);
		}
		// Dal livello 3 in su una cella Nether è una cella Overworld.
		for (int owLevel = 3; owLevel <= Lod.MAX_LEVEL; owLevel++) {
			assertEquals(1 << owLevel, NETHER_IN_OW.cellToViewRect(NETHER_IN_OW.dataLevel(owLevel), 7, -2).width());
		}
	}

	@Test
	void tileRectsAreScaledAndAdjacent() {
		TileKey t = new TileKey(2, -1, 3);
		ChunkRect r = NETHER_IN_OW.toViewRect(t);
		assertEquals(-1024 * 8, r.minX());
		assertEquals(3 * 1024 * 8, r.minZ());
		assertEquals(1024 * 8, r.width());
		assertEquals(r.maxX() + 1, NETHER_IN_OW.toViewRect(new TileKey(2, 0, 3)).minX());
		assertEquals(t.chunkRect(), OW_TRACE.toViewRect(t));
	}

	@Test
	void dataRectCoversViewRect() {
		ChunkRect view = new ChunkRect(-17, -1, 15, 8007);
		ChunkRect data = NETHER_IN_OW.toDataRect(view);
		assertEquals(new ChunkRect(-3, -1, 1, 1000), data);
		assertEquals(view, OW_TRACE.toDataRect(view));
	}

	@Test
	void styleValidation() {
		assertThrows(IllegalArgumentException.class, () -> new ChunkLayerStyle(1f, 0f, 1));
		assertThrows(IllegalArgumentException.class, () -> new ChunkLayerStyle(1.5f, 1f, 1));
		assertThrows(IllegalArgumentException.class, () -> new ChunkLayerStyle(1f, 1f, 3));
	}

	/**
	 * Criterio di accettazione del WP06: un tunnel nel Nether da (0,0) a (0,1000) in chunk Nether appare nell'overlay da
	 * (0,0) a (0,8000) in chunk OW. Dati veri nello storage, pixel dei tile come li converte la cache, geometria del
	 * layer: a ogni livello OW si raccolgono le celle colorate dei tile visibili e se ne prende il rettangolo nello
	 * spazio OW.
	 */
	@Test
	void netherTunnelLandsOnOverworldCoordinates() {
		try (IoExecutor io = new IoExecutor();
				MapStorage storage = new MapStorage(tmp.resolve("w"), io, StorageOptions.forTests())) {
			DimensionStore nether = storage.dimension(DimKey.NETHER);
			for (int nz = 0; nz <= 1000; nz++) {
				nether.reportInitial(0, nz, CellState.NEW);
			}
			nether.flush().join();

			ColorPalette palette = ColorPalette.defaults();
			int[] pixels = new int[TilePixels.COUNT];
			// La finestra della vista OW che contiene il tunnel, con margine.
			ChunkRect owView = new ChunkRect(-100, -100, 100, 8100);
			for (int owLevel = 0; owLevel <= Lod.MAX_LEVEL; owLevel++) {
				int level = NETHER_IN_OW.dataLevel(owLevel);
				int minX = Integer.MAX_VALUE;
				int minZ = Integer.MAX_VALUE;
				int maxX = Integer.MIN_VALUE;
				int maxZ = Integer.MIN_VALUE;
				Set<Integer> columns = new HashSet<>();
				for (TileKey key : NETHER_IN_OW.toDataRect(owView).tilesAt(level)) {
					if (!nether.hasTile(key)) {
						continue;
					}
					TileSnapshot snap = nether.loadTile(key).join();
					TilePixels.fill(snap, DimKey.NETHER, palette, pixels);
					for (int i = 0; i < TilePixels.COUNT; i++) {
						if (pixels[i] == 0) {
							continue;
						}
						int cellX = (key.x() << Lod.TILE_SHIFT) + (i & (Lod.TILE_SIZE - 1));
						int cellZ = (key.z() << Lod.TILE_SHIFT) + (i >> Lod.TILE_SHIFT);
						ChunkRect r = NETHER_IN_OW.cellToViewRect(level, cellX, cellZ);
						minX = Math.min(minX, r.minX());
						minZ = Math.min(minZ, r.minZ());
						maxX = Math.max(maxX, r.maxX());
						maxZ = Math.max(maxZ, r.maxZ());
						columns.add(cellX);
					}
				}
				String at = "livello OW " + owLevel;
				assertEquals(1, columns.size(), at);
				assertEquals(0, minX, at);
				assertEquals(0, minZ, at);
				// Il chunk Nether 1000 copre i chunk OW 8000..8007; ai livelli alti la cella arrotonda per eccesso.
				int cell = Math.max(DimTransform.SCALE, 1 << owLevel);
				assertEquals(cell - 1, maxX, at);
				assertEquals(Math.ceilDiv(8008, cell) * cell - 1, maxZ, at);
				assertTrue(maxZ >= 8000, at);
			}
		}
	}
}
