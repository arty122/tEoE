package com.teoe.map.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.api.ChunkApi;
import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.ChunkGrid;
import com.teoe.map.api.ChunkState;
import com.teoe.map.api.MapDimension;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/** {@link ChunkApiImpl} (WP-49): {@code stateAt} dai dati in RAM, {@code query} dal disco. */
class ChunkApiTest {
	@TempDir
	Path root;
	private IoExecutor io;
	private FakeHost host;
	private ChunkApi chunks;

	@BeforeEach
	void setUp() throws Exception {
		io = new IoExecutor();
		host = new FakeHost(io, root).open();
		chunks = new TeoeMapApiImpl("mymod", new ApiRuntime(host)).chunks();
	}

	@AfterEach
	void tearDown() {
		host.close();
		io.close();
	}

	private DimensionStore nether() {
		return Objects.requireNonNull(host.storage).dimension(DimKey.NETHER);
	}

	@Test
	void stateAtIsEmptyUnknownOrTheState() throws Exception {
		assertEquals(Optional.empty(), chunks.stateAt(MapDimension.NETHER, 10, 10), "tile non in RAM");
		nether().reportInitial(10, 10, CellState.OLD);
		assertEquals(Optional.of(ChunkState.OLD), chunks.stateAt(MapDimension.NETHER, 10, 10));
		assertEquals(Optional.of(ChunkState.UNKNOWN), chunks.stateAt(MapDimension.NETHER, 11, 10));
		assertEquals(Optional.empty(), chunks.stateAt(MapDimension.OVERWORLD, 10, 10));
		host.close();
		assertEquals(Optional.empty(), chunks.stateAt(MapDimension.NETHER, 10, 10), "senza sessione");
	}

	@Test
	void queryReadsAcrossTiles() throws Exception {
		DimensionStore n = nether();
		n.reportInitial(-1, -1, CellState.NEW);
		n.reportInitial(0, 0, CellState.OLD);
		n.reportInitial(255, 3, CellState.OLD_GEN);
		n.reportInitial(256, 3, CellState.OLD);
		n.flush().get(5, TimeUnit.SECONDS);

		ChunkArea area = new ChunkArea(-2, -2, 300, 5);
		ChunkGrid grid = chunks.query(MapDimension.NETHER, area).get(5, TimeUnit.SECONDS);
		assertEquals(area, grid.area());
		assertEquals(ChunkState.NEW, grid.get(-1, -1));
		assertEquals(ChunkState.OLD, grid.get(0, 0));
		assertEquals(ChunkState.OLD_GEN, grid.get(255, 3));
		assertEquals(ChunkState.OLD, grid.get(256, 3));
		assertEquals(ChunkState.UNKNOWN, grid.get(1, 0));
		assertEquals(2, grid.count(ChunkState.OLD));
		assertEquals(area.chunkCount() - 4, grid.count(ChunkState.UNKNOWN));
		assertThrows(IndexOutOfBoundsException.class, () -> grid.get(301, 0));

		ChunkGrid empty = chunks.query(new MapDimension("mymod:mining"), ChunkArea.around(0, 0, 3))
				.get(5, TimeUnit.SECONDS);
		assertEquals(49, empty.count(ChunkState.UNKNOWN));
	}

	@Test
	void queryAreaIsLimited() {
		assertThrows(IllegalArgumentException.class, () -> chunks.query(MapDimension.NETHER,
				new ChunkArea(0, 0, ChunkApi.MAX_QUERY_SIDE, 0)));
		assertThrows(IllegalArgumentException.class, () -> chunks.query(MapDimension.NETHER,
				new ChunkArea(0, 0, 0, ChunkApi.MAX_QUERY_SIDE)));
		ChunkArea max = new ChunkArea(0, 0, ChunkApi.MAX_QUERY_SIDE - 1, ChunkApi.MAX_QUERY_SIDE - 1);
		assertEquals(max.chunkCount(), chunks.query(MapDimension.NETHER, max).join().count(ChunkState.UNKNOWN));
	}

	@Test
	void queryWithoutSessionOrAfterItFails() {
		MapStorage storage = host.storage;
		host.storage = null;
		CompletionException e = assertThrows(CompletionException.class,
				() -> chunks.query(MapDimension.NETHER, ChunkArea.around(0, 0, 1)).join());
		assertTrue(e.getCause() instanceof IllegalStateException);
		host.storage = storage;
	}
}
