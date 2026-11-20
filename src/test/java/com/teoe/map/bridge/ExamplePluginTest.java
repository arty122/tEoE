package com.teoe.map.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.teoemap.ExamplePlugin;
import com.teoe.map.api.MapCheckpoint;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.NavAction;
import com.teoe.map.api.SessionInfo;
import com.teoe.map.api.TeoeMapApi;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.storage.IoExecutor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

/** L'esempio di {@code docs/API.md} ({@link ExamplePlugin}) sulla facciata pura, con un host finto (WP-49). */
class ExamplePluginTest {
	@TempDir
	Path root;

	@Test
	void examplePluginFromDocsWorks() throws Exception {
		try (IoExecutor io = new IoExecutor()) {
			FakeHost host = new FakeHost(io, root).open();
			ApiRuntime runtime = new ApiRuntime(host);
			TeoeMapApi api = new TeoeMapApiImpl("example", runtime);
			ExamplePlugin plugin = new ExamplePlugin();
			plugin.onInitialize(api);

			Object session = new Object();
			runtime.syncSession(session, new SessionInfo(FakeHost.WORLD.id()));
			List<MapCheckpoint> own = api.checkpoints().own();
			assertEquals(1, own.size());
			assertEquals("Spawn", own.getFirst().name());
			List<NavAction> ow = api.navigation().tasks(MapDimension.OVERWORLD);
			assertEquals(List.of("Torna allo spawn"), ow.stream().map(NavAction::label).toList());

			ChunkEvents.classified(DimKey.OVERWORLD, 1, 1, CellState.NEW, true);
			ChunkEvents.classified(DimKey.OVERWORLD, 2, 1, CellState.OLD, true);
			ChunkEvents.classified(DimKey.NETHER, 3, 1, CellState.NEW, false);
			assertEquals(2, plugin.newChunks());

			// Fuori e di nuovo dentro: niente doppioni.
			runtime.syncSession(null, null);
			ChunkEvents.classified(DimKey.OVERWORLD, 4, 1, CellState.NEW, true);
			assertEquals(2, plugin.newChunks(), "il conteggio si ferma all'uscita");
			runtime.syncSession(new Object(), new SessionInfo(FakeHost.WORLD.id()));
			assertEquals(1, api.checkpoints().own().size());
			assertEquals(1, api.navigation().tasks(MapDimension.OVERWORLD).size());
			runtime.syncSession(null, null);
			host.close();
		}
	}
}
