package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.elytra.pathfinder.Chunk;
import com.teoe.map.elytra.pathfinder.NetherPathfinder;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * {@link NetherPathfinderContext} (WP-32) senza {@code Level}: altezza sotto il tetto, percorsi su chunk impacchettati,
 * block update, culling e chiusura. I chunk si scrivono con l'aggancio di test {@code queuePacked}.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class NetherPathfinderContextTest {
	private NetherPathfinderContext ctx;

	@AfterEach
	void destroy() {
		if (ctx != null) {
			ctx.destroy();
		}
	}

	private static NetherPathfinderContext context(boolean predictTerrain) {
		return new NetherPathfinderContext(ElytraSettings.of(ElytraSettings.DEFAULT_NETHER_SEED, predictTerrain),
				NetherPathfinder.Dimension.NETHER, 0, 256);
	}

	/** Un chunk pieno dal fondo al tetto (sezioni 0..7). */
	private static void solidToRoof(Chunk c) {
		for (int s = 0; s < NetherPathfinderContext.NETHER_ROOF_HEIGHT / 16; s++) {
			c.fillSection(s, true);
		}
	}

	@Test
	void theNetherStopsAtTheRoof() {
		ctx = context(false);
		assertEquals(128, ctx.getMaxHeight());
		NetherPathfinderContext ow = new NetherPathfinderContext(ElytraSettings.of(1, false),
				NetherPathfinder.Dimension.OVERWORLD, -64, 384);
		try {
			assertEquals(384, ow.getMaxHeight());
		} finally {
			ow.destroy();
		}
	}

	@Test
	void aPathThroughUnknownChunksReachesTheDestination() throws Exception {
		ctx = context(false);
		BlockPos dest = new BlockPos(300, 64, 0);
		UnpackedSegment segment = ctx.pathFindAsync(new BlockPos(0, 64, 0), dest).get(30, TimeUnit.SECONDS);
		List<BlockPos> path = segment.collect();
		assertTrue(segment.isFinished());
		assertTrue(path.size() >= 2);
		assertTrue(path.getLast().distSqr(dest) < 16 * 16, "fine " + path.getLast());
	}

	@Test
	void aPathGoesAroundAPackedWall() throws Exception {
		ctx = context(false);
		// muro dal fondo al tetto lungo x 96..111, z -48..63, in mezzo a chunk noti e vuoti (come i chunk caricati in
		// volo): tra chunk sconosciuti il pathfinder dopo 100 nodi restituisce un segmento parziale
		for (int cx = -2; cx <= 15; cx++) {
			for (int cz = -7; cz <= 7; cz++) {
				boolean wall = cx == 6 && cz >= -3 && cz <= 3;
				ctx.queuePacked(cx, cz, wall ? NetherPathfinderContextTest::solidToRoof : c -> {
				});
			}
		}
		ctx.flushWrites().get(10, TimeUnit.SECONDS);
		BlockPos dest = new BlockPos(200, 64, 8);
		UnpackedSegment segment = ctx.pathFindAsync(new BlockPos(0, 64, 8), dest).get(30, TimeUnit.SECONDS);
		List<BlockPos> path = segment.collect();
		assertTrue(segment.isFinished());
		assertTrue(path.getLast().distSqr(dest) < 16 * 16, "fine " + path.getLast());
		boolean around = false;
		for (BlockPos p : path) {
			assertTrue(ctx.passable(p.getX(), p.getY(), p.getZ()), "nodo nel muro: " + p);
			if (p.getX() >= 96 && p.getX() <= 111) {
				around |= p.getZ() < -48 || p.getZ() > 63;
			}
		}
		assertTrue(around, "il percorso passa attorno al muro");
	}

	@Test
	void blockUpdatesOpenAHoleThatRaysSee() throws Exception {
		ctx = context(false);
		ctx.queuePacked(5, 0, c -> {
		});
		ctx.queuePacked(6, 0, NetherPathfinderContextTest::solidToRoof);
		ctx.queuePacked(7, 0, c -> {
		});
		ctx.flushWrites().get(10, TimeUnit.SECONDS);
		Vec3 from = new Vec3(88.5, 65.5, 8.5);
		Vec3 to = new Vec3(120.5, 65.5, 8.5);
		assertFalse(ctx.raytrace(from, to), "il muro blocca il raggio");
		assertFalse(ctx.passable(100, 65, 8));

		List<BlockChanges.Change> hole = new ArrayList<>();
		for (int x = 96; x <= 111; x++) {
			for (int y = 64; y <= 66; y++) {
				for (int z = 7; z <= 9; z++) {
					hole.add(new BlockChanges.Change(new BlockPos(x, y, z), false));
				}
			}
		}
		ctx.queueBlockUpdate(new BlockChanges(6, 0, hole));
		ctx.flushWrites().get(10, TimeUnit.SECONDS);
		assertTrue(ctx.raytrace(from, to), "il buco lascia passare il raggio");
		assertTrue(ctx.passable(100, 65, 8));
		assertFalse(ctx.passable(100, 70, 8), "sopra il buco resta pieno");

		// un block update in un chunk che il contesto non ha si ignora
		ctx.queueBlockUpdate(new BlockChanges(50, 50, List.of(new BlockChanges.Change(new BlockPos(800, 64, 800), true))));
		ctx.flushWrites().get(10, TimeUnit.SECONDS);
		assertFalse(ctx.hasChunk(50, 50));
	}

	@Test
	void cullingDropsOnlyFarChunks() throws Exception {
		ctx = context(false);
		ctx.queuePacked(0, 0, c -> {
		});
		ctx.queuePacked(1000, 0, c -> {
		});
		ctx.flushWrites().get(10, TimeUnit.SECONDS);
		assertTrue(ctx.hasChunk(0, 0));
		assertTrue(ctx.hasChunk(1000, 0));
		ctx.queueCacheCulling(0, 0, ElytraSettings.DEFAULT_CACHE_CULL_DISTANCE);
		ctx.flushWrites().get(10, TimeUnit.SECONDS);
		assertTrue(ctx.hasChunk(0, 0));
		assertFalse(ctx.hasChunk(1000, 0), "16.000 blocchi sono oltre i 5000 del culling");
	}

	@Test
	void destroyReturnsQuicklyWhileASearchIsRunning() {
		NetherPathfinderContext c = context(true); // con la previsione la ricerca genera terreno e dura secondi
		c.pathFindAsync(new BlockPos(0, 64, 0), new BlockPos(100_000, 64, 0));
		assertTimeoutPreemptively(Duration.ofSeconds(5), c::destroy);
	}
}
