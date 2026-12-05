package com.teoe.map.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.TileKey;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link MapStorage#wipe} (WP12, {@code /teoemap wipe confirm}). */
class MapStorageWipeTest {
	@TempDir
	Path tmp;
	private IoExecutor io;
	private Path root;

	@BeforeEach
	void setUp() {
		io = new IoExecutor();
		root = tmp.resolve("sp_world");
	}

	@AfterEach
	void tearDown() {
		io.close();
	}

	@Test
	void wipeDeletesOnlyThatDimensionAndReopensEmpty() throws Exception {
		MapStorage storage = new MapStorage(root, io, StorageOptions.DEFAULT);
		DimensionStore ow = storage.dimension(DimKey.OVERWORLD);
		DimensionStore nether = storage.dimension(DimKey.NETHER);
		ow.reportInitial(5, 5, CellState.NEW);
		ow.reportInitial(1000, -1000, CellState.OLD);
		nether.reportInitial(5, 5, CellState.OLD);
		storage.flushAll().join();
		Path checkpoints = root.resolve("checkpoints.json");
		AtomicFiles.write(checkpoints, "{\"version\": 1, \"checkpoints\": []}".getBytes());
		ow.reportInitial(6, 6, CellState.NEW); // dirty al momento del wipe: il flush di chiusura non la deve salvare
		// WP-47: il registro della trail sta nella cartella della dimensione e sparisce con lei.
		Path trailLog = root.resolve(DimKey.OVERWORLD.folderName()).resolve("trail-log.bin");
		AtomicFiles.write(trailLog, new byte[]{1});

		storage.wipe(DimKey.OVERWORLD).join();

		assertFalse(Files.exists(root.resolve(DimKey.OVERWORLD.folderName())));
		assertFalse(Files.exists(trailLog));
		assertTrue(Files.exists(checkpoints), "checkpoints.json non va toccato");
		assertTrue(Files.exists(root.resolve(DimKey.NETHER.folderName()).resolve("index.bin")));
		assertThrows(IllegalStateException.class, () -> ow.reportInitial(7, 7, CellState.NEW));

		DimensionStore fresh = storage.dimension(DimKey.OVERWORLD);
		assertNotSame(ow, fresh);
		io.drain().join(); // indice letto (vuoto)
		assertFalse(fresh.hasTile(TileKey.ofChunk(0, 5, 5)));
		assertTrue(fresh.loadTile(TileKey.ofChunk(0, 5, 5)).join().isEmpty());
		assertTrue(fresh.reportInitial(5, 5, CellState.OLD)); // la cella è di nuovo libera
		storage.closeAsync().join();

		// Dopo la riapertura: l'Overworld ha solo la cella scritta dopo il wipe, il Nether è intatto.
		MapStorage reopened = new MapStorage(root, io, StorageOptions.forTests());
		assertEquals(CellState.OLD, reopened.dimension(DimKey.OVERWORLD).get(5, 5));
		assertEquals(CellState.EMPTY, reopened.dimension(DimKey.OVERWORLD).get(1000, -1000));
		assertEquals(CellState.EMPTY, reopened.dimension(DimKey.OVERWORLD).get(6, 6));
		assertEquals(CellState.OLD, reopened.dimension(DimKey.NETHER).get(5, 5));
		reopened.closeAsync().join();
	}

	/** WP-92: anche l'End ha {@code trail-log.bin} nella sua cartella; il wipe dell'End lo cancella e basta. */
	@Test
	void wipeOfTheEndDeletesItsTrailLog() throws Exception {
		MapStorage storage = new MapStorage(root, io, StorageOptions.DEFAULT);
		storage.dimension(DimKey.END).reportInitial(3, 3, CellState.OLD);
		storage.dimension(DimKey.OVERWORLD).reportInitial(3, 3, CellState.OLD);
		storage.flushAll().join();
		Path endLog = root.resolve(DimKey.END.folderName()).resolve("trail-log.bin");
		Path owLog = root.resolve(DimKey.OVERWORLD.folderName()).resolve("trail-log.bin");
		AtomicFiles.write(endLog, new byte[]{1});
		AtomicFiles.write(owLog, new byte[]{2});

		storage.wipe(DimKey.END).join();

		assertFalse(Files.exists(root.resolve(DimKey.END.folderName())));
		assertFalse(Files.exists(endLog));
		assertTrue(Files.exists(owLog), "il registro dell'Overworld resta");
		storage.closeAsync().join();
	}

	@Test
	void wipeOfAnUnopenedOrMissingDimensionIsHarmless() {
		MapStorage storage = new MapStorage(root, io, StorageOptions.DEFAULT);
		storage.wipe(DimKey.END).join();
		assertFalse(Files.exists(root.resolve(DimKey.END.folderName())));
		storage.closeAsync().join();
		assertThrows(IllegalStateException.class, () -> storage.wipe(DimKey.END));
	}
}
