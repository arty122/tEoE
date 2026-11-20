package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.elytra.pathfinder.Chunk;
import com.teoe.map.elytra.pathfinder.NetherPathfinder;
import com.teoe.map.elytra.pathfinder.PathSegment;
import com.teoe.map.elytra.pathfinder.Raytracer;
import com.teoe.map.elytra.pathfinder.TestTerrain;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;

/**
 * Il controllo degli ostacoli del percorso (WP-38) su un {@link NetherPathfinder} vero: gli stessi raggi del gioco
 * ({@code CacheMiss.SOLID}: un chunk che non è arrivato dal gioco è pieno), blocchi e chunk veri.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class PathObstaclesTest {
	private static final double EYE_HEIGHT = 0.4;

	/** Il mondo del controllo come lo costruisce {@code ElytraBehavior.ObstacleWorld}, con {@code minY} 0. */
	private static final class TestWorld implements PathObstacles.World {
		final NetherPathfinder ctx;
		int rays;

		TestWorld(NetherPathfinder ctx) {
			this.ctx = ctx;
		}

		@Override
		public boolean clearView(Vec3 start, Vec3 dest) {
			return start.equals(dest) || ray(start, dest);
		}

		@Override
		public boolean hitboxClear(Vec3 start, Vec3 dest, double height) {
			if (!clearView(start, dest)) {
				return false;
			}
			// come hitboxGridClear: la griglia dell'hitbox spostata da start a dest
			double[] src = HitboxRays.surface(ElytraBehavior.flightBox(start, height));
			Vec3 offset = dest.subtract(start);
			for (int p = 0; p < src.length; p += 3) {
				Vec3 from = new Vec3(src[p], src[p + 1], src[p + 2]);
				if (!ray(from, from.add(offset))) {
					return false;
				}
			}
			return true;
		}

		/** Con l'hitbox in planata. */
		boolean hitboxClear(Vec3 start, Vec3 dest) {
			return hitboxClear(start, dest, FlightMode.GLIDING_HEIGHT);
		}

		private boolean ray(Vec3 a, Vec3 b) {
			this.rays++;
			return Raytracer.raytrace(this.ctx, a.x, a.y, a.z, b.x, b.y, b.z, NetherPathfinder.CacheMiss.SOLID) == null;
		}

		@Override
		public boolean isSolid(int x, int y, int z) {
			// come NetherPathfinderContext.passable: un chunk che manca è pieno
			return y >= 0 && y < Chunk.HEIGHT && this.ctx.getChunkOrDefault(x >> 4, z >> 4, true).isSolid(x & 15, y, z & 15);
		}

		@Override
		public boolean hasChunk(int chunkX, int chunkZ) {
			return this.ctx.hasChunkFromCaller(chunkX, chunkZ);
		}

		void solid(int x, int y, int z) {
			this.ctx.getChunk(x >> 4, z >> 4).setBlock(x & 15, y, z & 15, true);
		}
	}

	private static NetherPathfinder empty(int cx0, int cz0, int cx1, int cz1) {
		NetherPathfinder ctx = new NetherPathfinder(1, NetherPathfinder.Dimension.NETHER, 128);
		for (int cx = cx0; cx <= cx1; cx++) {
			for (int cz = cz0; cz <= cz1; cz++) {
				ctx.allocateAndInsertChunk(cx, cz);
			}
		}
		return ctx;
	}

	/** Il giocatore con i piedi su {@code feet}, senza contatori. */
	private static PathObstacles.Player at(Vec3 feet) {
		return at(feet, 0, 0);
	}

	private static PathObstacles.Player at(Vec3 feet, int ticksNearUnchanged, int blockedHoverTicks) {
		return new PathObstacles.Player(feet, feet.add(0, EYE_HEIGHT, 0), BlockPos.containing(feet), false,
				ticksNearUnchanged, blockedHoverTicks, false, FlightMode.GLIDING_HEIGHT);
	}

	/** WP-48: il giocatore dei voli {@code PACKET}, con l'hitbox in piedi. */
	private static PathObstacles.Player standingAt(Vec3 feet) {
		return new PathObstacles.Player(feet, feet.add(0, 1.62, 0), BlockPos.containing(feet), false, 0, 0, false,
				FlightMode.STANDING_HEIGHT);
	}

	private static Vec3 vec(BlockPos p) {
		return PathObstacles.vec(p);
	}

	private static List<BlockPos> nodes(int... xyz) {
		List<BlockPos> path = new ArrayList<>();
		for (int i = 0; i < xyz.length; i += 3) {
			path.add(new BlockPos(xyz[i], xyz[i + 1], xyz[i + 2]));
		}
		return path;
	}

	private static final BlockPos FAR_EAST = new BlockPos(1000, 64, 8);

	// ------------------------------------------------------------------ nodo nel muro

	/**
	 * Lo scenario dell'operatore: il terreno comincia a x = 24 (chunk (1, 0) arrivato dopo il calcolo), il nodo B
	 * (24, 72, 8) è sulla sua faccia, C sta nel chunk (2, 0) che non è ancora arrivato. Il giocatore è fermo davanti
	 * alla faccia e B è il nodo vicino: prima del WP nessuna azione (B non è {@code passable} e il controllo usciva).
	 */
	@Test
	void aNearNodeOnTheFaceOfTheTerrainRecalculates() {
		NetherPathfinder ctx = empty(0, 0, 1, 0);
		Chunk chunk = ctx.getChunk(1, 0);
		for (int x = 8; x < 16; x++) {
			for (int y = 0; y < 128; y++) {
				for (int z = 0; z < 16; z++) {
					chunk.setBlock(x, y, z, true);
				}
			}
		}
		TestWorld world = new TestWorld(ctx);
		List<BlockPos> path = nodes(8, 72, 8, 24, 72, 8, 40, 72, 8);
		BlockPos a = path.get(0), b = path.get(1);

		// il raggio solo A → B arriva sulla faccia e risulta libero: non lo vedeva nemmeno arrivando
		assertTrue(world.clearView(vec(a), vec(b)));
		assertFalse(world.hitboxClear(vec(a), vec(b)), "l'hitbox entra nel terreno");

		PathObstacles obstacles = new PathObstacles(world);
		PathObstacles.Action fromA = obstacles.check(path, 0, FAR_EAST, at(vec(a)), false, 0);
		assertEquals(PathObstacles.Reason.OBSTACLE, fromA.reason());
		assertEquals(OptionalInt.of(1), fromA.upToIncl());
		assertEquals(a, fromA.blockage());

		PathObstacles.Action atB = obstacles.check(path, 1, FAR_EAST, at(new Vec3(23.6, 72, 8)), false, 0);
		assertEquals(PathObstacles.Reason.IN_WALL, atB.reason());
		assertEquals(OptionalInt.of(1), atB.upToIncl(), "fino all'ultimo nodo nei chunk veri");
		assertEquals(b, atB.blockage());
	}

	@Test
	void aNodeInAWallRecalculatesAtMostEveryInterval() {
		NetherPathfinder ctx = empty(0, 0, 0, 0);
		TestWorld world = new TestWorld(ctx);
		world.solid(7, 70, 7); // uno dei quattro blocchi sopra lo spigolo (8, 70, 8), non quello di passable
		List<BlockPos> path = nodes(8, 70, 8, 12, 70, 8, 14, 70, 8);
		PathObstacles obstacles = new PathObstacles(world);
		Vec3 feet = new Vec3(8.5, 70, 8.5);

		assertEquals(PathObstacles.Reason.NONE, obstacles.check(path, 0, FAR_EAST, at(feet), true, 100).reason(),
				"ricalcolo già in corso");
		assertEquals(PathObstacles.Reason.IN_WALL, obstacles.check(path, 0, FAR_EAST, at(feet), false, 100).reason());
		assertEquals(PathObstacles.Reason.NONE, obstacles.check(path, 0, FAR_EAST, at(feet), false, 101).reason());
		assertEquals(PathObstacles.Reason.NONE, obstacles.check(path, 0, FAR_EAST, at(feet), false,
				100 + PathObstacles.IN_WALL_RECALC_INTERVAL - 1).reason());
		assertEquals(PathObstacles.Reason.IN_WALL, obstacles.check(path, 0, FAR_EAST, at(feet), false,
				100 + PathObstacles.IN_WALL_RECALC_INTERVAL).reason());

		// la regola dei tick senza progressi non si salta più
		assertEquals(PathObstacles.Reason.NO_PROGRESS, obstacles.check(path, 0, FAR_EAST,
				at(feet, PathObstacles.NO_PROGRESS_TICKS + 1, 0), false, 101).reason());
	}

	@Test
	void theBlocksUnderTheNodeAreNotAWall() {
		NetherPathfinder ctx = empty(0, 0, 0, 0);
		TestWorld world = new TestWorld(ctx);
		PathObstacles obstacles = new PathObstacles(world);
		BlockPos node = new BlockPos(8, 70, 8);
		for (int x = 7; x <= 8; x++) {
			for (int z = 7; z <= 8; z++) {
				world.solid(x, 69, z); // il pavimento: l'hitbox lo tocca solo con la faccia
				world.solid(x, 71, z); // sopra l'hitbox (alta 0,6)
			}
		}
		assertFalse(obstacles.inWall(node, FlightMode.GLIDING_HEIGHT));
		assertTrue(obstacles.inWall(node, FlightMode.STANDING_HEIGHT), "WP-48: in piedi l'hitbox arriva a 71,8");
		for (int x = 7; x <= 8; x++) {
			for (int z = 7; z <= 8; z++) {
				NetherPathfinder one = empty(0, 0, 0, 0);
				TestWorld w = new TestWorld(one);
				w.solid(x, 70, z);
				assertTrue(new PathObstacles(w).inWall(node, FlightMode.GLIDING_HEIGHT), x + ", 70, " + z);
			}
		}
	}

	// ------------------------------------------------------------------ ostacoli tra i nodi

	/** Un blocco solo a metà del tratto da {@code path[0]} a {@code path[1]} → l'azione del controllo dal nodo 0. */
	private static PathObstacles.Action withBlock(List<BlockPos> path, int x, int y, int z) {
		NetherPathfinder ctx = empty(0, 0, 0, 0);
		TestWorld world = new TestWorld(ctx);
		world.solid(x, y, z);
		return new PathObstacles(world).check(path, 0, FAR_EAST, at(vec(path.get(0))), false, 0);
	}

	private static boolean singleRaySees(List<BlockPos> path, int x, int y, int z) {
		NetherPathfinder ctx = empty(0, 0, 0, 0);
		TestWorld world = new TestWorld(ctx);
		world.solid(x, y, z);
		return !world.clearView(vec(path.get(0)), vec(path.get(1)));
	}

	@Test
	void aBlockTouchingTheHitboxAlongAnEdgeRecalculates() {
		// lungo X a y = 70, z = 6: l'hitbox (z 5,7..6,3, y 70..70,6) tocca (8, 70, 5) e (8, 70, 6); il raggio vede solo il secondo
		List<BlockPos> alongX = nodes(2, 70, 6, 14, 70, 6, 14, 70, 10);
		assertFalse(singleRaySees(alongX, 8, 70, 5));
		assertEquals(PathObstacles.Reason.OBSTACLE, withBlock(alongX, 8, 70, 5).reason());
		assertEquals(PathObstacles.Reason.OBSTACLE, withBlock(alongX, 8, 70, 6).reason());
		// sotto lo spigolo: la faccia superiore, l'hitbox non la attraversa
		assertEquals(PathObstacles.Reason.NONE, withBlock(alongX, 8, 69, 5).reason());
		assertEquals(PathObstacles.Reason.NONE, withBlock(alongX, 8, 69, 6).reason());

		// lungo Z a x = 6
		List<BlockPos> alongZ = nodes(6, 70, 2, 6, 70, 14, 10, 70, 14);
		assertFalse(singleRaySees(alongZ, 5, 70, 8));
		assertEquals(PathObstacles.Reason.OBSTACLE, withBlock(alongZ, 5, 70, 8).reason());
		assertEquals(PathObstacles.Reason.NONE, withBlock(alongZ, 5, 69, 8).reason());

		// lungo Y: l'hitbox tocca le quattro colonne attorno allo spigolo, il raggio solo (6, y, 6)
		List<BlockPos> alongY = nodes(6, 62, 6, 6, 76, 6, 10, 76, 6);
		int[][] unseen = {{5, 5}, {5, 6}, {6, 5}};
		for (int[] q : unseen) {
			assertFalse(singleRaySees(alongY, q[0], 68, q[1]), q[0] + ", " + q[1]);
			assertEquals(PathObstacles.Reason.OBSTACLE, withBlock(alongY, q[0], 68, q[1]).reason(), q[0] + ", " + q[1]);
		}
		assertEquals(PathObstacles.Reason.OBSTACLE, withBlock(alongY, 6, 68, 6).reason());
		assertEquals(PathObstacles.Reason.NONE, withBlock(alongY, 7, 68, 6).reason(), "fuori dall'hitbox");
	}

	/**
	 * WP-48: un blocco all'altezza della testa del giocatore in piedi (y 71, sopra il tratto a y 70): con l'hitbox in
	 * planata (fino a 70,6) il tratto passa, con quella in piedi dei voli {@code PACKET} (fino a 71,8) no.
	 */
	@Test
	void aBlockAtHeadHeightBlocksOnlyTheStandingHitbox() {
		List<BlockPos> path = nodes(2, 70, 6, 14, 70, 6, 14, 70, 10);
		NetherPathfinder ctx = empty(0, 0, 0, 0);
		TestWorld world = new TestWorld(ctx);
		world.solid(8, 71, 6);
		PathObstacles obstacles = new PathObstacles(world);
		Vec3 feet = vec(path.get(0));
		assertEquals(PathObstacles.Reason.NONE, obstacles.check(path, 0, FAR_EAST, at(feet), false, 0).reason());
		PathObstacles.Action standing = obstacles.check(path, 0, FAR_EAST, standingAt(feet), false, 0);
		assertEquals(PathObstacles.Reason.OBSTACLE, standing.reason());
		assertEquals(path.get(0), standing.blockage());
	}

	@Test
	void aLargeBacktrackRecalculatesToTheDestination() {
		List<BlockPos> path = nodes(2, 70, 6, 14, 70, 6, 14, 70, 10);
		// la meta è dietro il giocatore: l'ultimo nodo nei chunk veri è più lontano dalla meta del giocatore
		NetherPathfinder ctx = empty(0, 0, 0, 0);
		TestWorld world = new TestWorld(ctx);
		world.solid(8, 70, 6);
		PathObstacles obstacles = new PathObstacles(world);
		PathObstacles.Action back = obstacles.check(path, 0, new BlockPos(-500, 70, 6), at(vec(path.get(0))), false, 0);
		assertEquals(PathObstacles.Reason.OBSTACLE, back.reason());
		assertEquals(OptionalInt.empty(), back.upToIncl());
		PathObstacles.Action ahead = obstacles.check(path, 0, FAR_EAST, at(vec(path.get(0))), false, 0);
		assertEquals(OptionalInt.of(2), ahead.upToIncl());
	}

	@Test
	void noVisibleNodeRecalculatesToTheEndOfTheRealChunks() {
		NetherPathfinder ctx = empty(0, 0, 0, 0);
		TestWorld world = new TestWorld(ctx);
		world.solid(2, 90, 2);
		world.solid(2, 91, 2);
		List<BlockPos> path = nodes(6, 70, 6, 10, 70, 6, 14, 70, 6, 14, 70, 10, 30, 70, 10);
		// piedi e occhi dentro un blocco: nessun raggio arriva ai nodi; l'ultimo nodo è nel chunk (1, 0), che manca
		PathObstacles.Action a = new PathObstacles(world).check(path, 0, FAR_EAST, at(new Vec3(2.5, 90.2, 2.5)), false, 0);
		assertEquals(PathObstacles.Reason.NOT_VISIBLE, a.reason());
		assertEquals(OptionalInt.of(3), a.upToIncl());
	}

	/**
	 * WP-42, dal dump dell'operatore: un ricalcolo non finito attaccato al resto del percorso lasciava un salto di 166
	 * blocchi tra il nodo nei chunk veri e il successivo, che i ricalcoli dopo si portavano dietro. Un salto fino al
	 * tratto che esce dai chunk veri si ricalcola fino alla meta, al massimo ogni {@code IN_WALL_RECALC_INTERVAL} tick.
	 */
	@Test
	void aBrokenPathRecalculatesToTheDestination() {
		NetherPathfinder ctx = empty(0, 0, 0, 0);
		PathObstacles obstacles = new PathObstacles(new TestWorld(ctx));
		List<BlockPos> path = nodes(6, 70, 6, 10, 70, 6, 14, 70, 6, 180, 70, 6, 184, 70, 6, 188, 70, 6);
		Vec3 feet = vec(path.get(0));
		PathObstacles.Action broken = obstacles.check(path, 0, FAR_EAST, at(feet), false, 100);
		assertEquals(PathObstacles.Reason.BROKEN, broken.reason());
		assertEquals(OptionalInt.empty(), broken.upToIncl(), "fino alla meta: il resto del percorso è quello rotto");
		assertEquals(new BlockPos(14, 70, 6), broken.blockage());
		assertEquals(PathObstacles.Reason.NONE, obstacles.check(path, 0, FAR_EAST, at(feet), false, 110).reason(),
				"non a ogni tick");
		assertEquals(PathObstacles.Reason.BROKEN, obstacles.check(path, 0, FAR_EAST, at(feet), false,
				100 + PathObstacles.IN_WALL_RECALC_INTERVAL).reason());
	}

	/** WP-42: l'ultimo tratto può essere lungo (destinazione dell'atterraggio aggiunta dopo un raggio libero). */
	@Test
	void aLongLastTractIsNotABrokenPath() {
		NetherPathfinder ctx = empty(0, 0, 0, 0);
		List<BlockPos> path = nodes(6, 70, 6, 10, 70, 6, 80, 70, 6);
		assertEquals(PathObstacles.Reason.NONE,
				new PathObstacles(new TestWorld(ctx)).check(path, 0, FAR_EAST, at(vec(path.get(0))), false, 0).reason());
	}

	/**
	 * WP-42: dentro le liane (solide per il pathfinder, senza collisione nel gioco) nessun raggio arriva ai nodi, ma il
	 * volo usa i raggi del level e ne esce: niente ricalcolo per i nodi non visibili. Le altre regole restano.
	 */
	@Test
	void insideANonCollidingBlockTheNodesNeedNotBeVisible() {
		NetherPathfinder ctx = empty(0, 0, 0, 0);
		TestWorld world = new TestWorld(ctx);
		world.solid(2, 90, 2);
		world.solid(2, 91, 2);
		List<BlockPos> path = nodes(6, 70, 6, 10, 70, 6, 14, 70, 6, 14, 70, 10, 30, 70, 10);
		Vec3 feet = new Vec3(2.5, 90.2, 2.5);
		PathObstacles obstacles = new PathObstacles(world);
		PathObstacles.Player inVines = new PathObstacles.Player(feet, feet.add(0, EYE_HEIGHT, 0),
				BlockPos.containing(feet), false, 0, 0, true, FlightMode.GLIDING_HEIGHT);
		assertEquals(PathObstacles.Reason.NONE, obstacles.check(path, 0, FAR_EAST, inVines, false, 0).reason());

		PathObstacles.Player hovering = new PathObstacles.Player(feet, feet.add(0, EYE_HEIGHT, 0),
				BlockPos.containing(feet), false, 0, PathObstacles.HOVER_RECALC_TICKS, true, FlightMode.GLIDING_HEIGHT);
		assertEquals(PathObstacles.Reason.HOVER, obstacles.check(path, 0, FAR_EAST, hovering, false, 0).reason(),
				"fermo in aria anche con i raggi del level: si ricalcola");
	}

	@Test
	void noProgressAndHoverRecalculate() {
		NetherPathfinder ctx = empty(0, 0, 0, 0);
		List<BlockPos> path = nodes(6, 70, 6, 10, 70, 6, 14, 70, 6);
		PathObstacles obstacles = new PathObstacles(new TestWorld(ctx));
		Vec3 feet = vec(path.get(0));
		assertEquals(PathObstacles.Reason.NONE, obstacles.check(path, 0, FAR_EAST, at(feet), false, 0).reason());
		assertEquals(PathObstacles.Reason.NONE, obstacles.check(path, 0, FAR_EAST,
				at(feet, PathObstacles.NO_PROGRESS_TICKS, PathObstacles.HOVER_RECALC_TICKS - 1), false, 0).reason());

		PathObstacles.Action noProgress = obstacles.check(path, 0, FAR_EAST,
				at(feet, PathObstacles.NO_PROGRESS_TICKS + 1, 0), false, 0);
		assertEquals(PathObstacles.Reason.NO_PROGRESS, noProgress.reason());
		assertEquals(OptionalInt.of(2), noProgress.upToIncl());
		PathObstacles.Player landing = new PathObstacles.Player(feet, feet.add(0, EYE_HEIGHT, 0),
				BlockPos.containing(feet), true, PathObstacles.NO_PROGRESS_TICKS + 1, 0, false, FlightMode.GLIDING_HEIGHT);
		assertEquals(PathObstacles.Reason.NONE, obstacles.check(path, 0, FAR_EAST, landing, false, 0).reason(),
				"atterrando non conta");

		PathObstacles.Action hover = obstacles.check(path, 0, FAR_EAST,
				at(feet, 0, PathObstacles.HOVER_RECALC_TICKS), false, 0);
		assertEquals(PathObstacles.Reason.HOVER, hover.reason());
		assertEquals(OptionalInt.of(2), hover.upToIncl());
	}

	@Test
	void nothingIsCheckedBeforeTheChunksArrive() {
		NetherPathfinder ctx = new NetherPathfinder(1, NetherPathfinder.Dimension.NETHER, 128);
		List<BlockPos> path = nodes(6, 70, 6, 10, 70, 6, 14, 70, 6);
		assertEquals(PathObstacles.Action.NONE, new PathObstacles(new TestWorld(ctx)).check(path, 0, FAR_EAST,
				at(vec(path.get(0)), 500, 500), false, 0));
	}

	// ------------------------------------------------------------------ nessun falso positivo

	/** Percorsi dell'A* su terreno generato, tutto in chunk veri: nessun nodo nel muro, nessun tratto bloccato. */
	@Test
	void freshPathsOnGeneratedTerrainPass() {
		long[] seeds = {146008555100680L, 1L, -4172144997902289642L};
		int[][] trips = {{8, 64, 8, 300, 64, 40}, {8, 40, 8, 40, 90, 300}, {300, 100, 300, 8, 30, 20},
				{150, 70, 0, 150, 70, 330}, {330, 50, 160, -20, 80, 160}};
		int paths = 0;
		int tratti = 0;
		for (long seed : seeds) {
			NetherPathfinder ctx = new NetherPathfinder(seed, NetherPathfinder.Dimension.NETHER, 128);
			TestTerrain.generateReal(ctx, seed, -2, -2, 21, 21);
			TestWorld world = new TestWorld(ctx);
			PathObstacles obstacles = new PathObstacles(world);
			for (int[] t : trips) {
				PathSegment segment = ctx.pathFind(t[0], t[1], t[2], t[3], t[4], t[5], true, false, 20_000, true, 8);
				if (segment == null) {
					// la ricerca non è arrivata da nessuna parte (partenza chiusa nel terreno): niente da controllare
					continue;
				}
				List<BlockPos> path = segment.blocks;
				String where = "seme " + seed + " da " + path.getFirst();
				for (int i = 0; i < path.size(); i++) {
					// fuori dalla regione il percorso passa per chunk sconosciuti (aria per la ricerca, pieni per i raggi)
					if (!real(world, path.get(i))) {
						continue;
					}
					// WP-48: anche con l'hitbox in piedi dei voli PACKET (i cubi dell'A* hanno lato ≥ 4)
					for (double height : new double[]{FlightMode.GLIDING_HEIGHT, FlightMode.STANDING_HEIGHT}) {
						assertFalse(obstacles.inWall(path.get(i), height), where + ": nodo nel muro " + path.get(i)
								+ " (altezza " + height + ")");
						if (i + 1 < path.size() && real(world, path.get(i + 1))) {
							assertTrue(world.hitboxClear(vec(path.get(i)), vec(path.get(i + 1)), height),
									where + ": tratto " + path.get(i) + " → " + path.get(i + 1) + " (altezza " + height + ")");
							tratti++;
						}
					}
				}
				for (int near = 0; near < path.size(); near += 25) {
					Vec3 feet = vec(path.get(near));
					PathObstacles.Action a = obstacles.check(path, near, path.getLast(), at(feet), false, 0);
					assertEquals(PathObstacles.Action.NONE, a, where + ", nodo vicino " + near);
					a = obstacles.check(path, near, path.getLast(), standingAt(feet), false, 0);
					assertEquals(PathObstacles.Action.NONE, a, where + ", nodo vicino " + near + " in piedi");
				}
				paths++;
			}
		}
		System.out.printf("PathObstaclesTest: %d percorsi, %d tratti controllati%n", paths, tratti);
		assertTrue(paths >= seeds.length * trips.length - 3, "percorsi " + paths);
		assertTrue(tratti > 100, "tratti " + tratti);
	}

	private static boolean real(TestWorld world, BlockPos p) {
		return world.hasChunk(p.getX() >> 4, p.getZ() >> 4);
	}

	// ------------------------------------------------------------------ costo

	/**
	 * Il costo del controllo con un percorso lungo, tutti i chunk veri: ns per tick con l'hitbox per i primi
	 * {@link PathObstacles#HITBOX_NODES} tratti e il raggio solo oltre.
	 */
	@Test
	@Tag("bench")
	void costOfALongPath() {
		long seed = 146008555100680L;
		NetherPathfinder ctx = new NetherPathfinder(seed, NetherPathfinder.Dimension.NETHER, 128);
		TestTerrain.generateReal(ctx, seed, -2, -10, 130, 10);
		TestWorld world = new TestWorld(ctx);
		PathObstacles obstacles = new PathObstacles(world);
		PathSegment segment = ctx.pathFind(8, 64, 8, 2050, 64, 8, true, false, 60_000, true, 8);
		assertNotNull(segment);
		List<BlockPos> path = segment.blocks;
		Vec3 feet = vec(path.getFirst());
		for (int i = 0; i < 200; i++) {
			assertEquals(PathObstacles.Action.NONE, obstacles.check(path, 0, path.getLast(), at(feet), false, 0));
		}
		int runs = 2000;
		world.rays = 0;
		long start = System.nanoTime();
		for (int i = 0; i < runs; i++) {
			obstacles.check(path, 0, path.getLast(), at(feet), false, 0);
		}
		long ns = (System.nanoTime() - start) / runs;
		int raysPerTick = world.rays / runs;
		// WP-48: con l'hitbox in piedi dei voli PACKET (griglia di 12 punti invece di 8)
		for (int i = 0; i < 200; i++) {
			assertEquals(PathObstacles.Action.NONE, obstacles.check(path, 0, path.getLast(), standingAt(feet), false, 0));
		}
		world.rays = 0;
		start = System.nanoTime();
		for (int i = 0; i < runs; i++) {
			obstacles.check(path, 0, path.getLast(), standingAt(feet), false, 0);
		}
		long standingNs = (System.nanoTime() - start) / runs;
		int standingRays = world.rays / runs;

		// lo stesso percorso tutto con l'hitbox e tutto con il raggio solo, per confronto
		long hitboxAll = time(() -> {
			for (int i = 0; i + 1 < path.size(); i++) {
				world.hitboxClear(vec(path.get(i)), vec(path.get(i + 1)));
			}
		}, runs);
		long singleAll = time(() -> {
			for (int i = 0; i + 1 < path.size(); i++) {
				world.clearView(vec(path.get(i)), vec(path.get(i + 1)));
			}
		}, runs);
		System.out.printf("PathObstacles: %d nodi, %d blocchi; controllo %d ns/tick (%d raggi/tick), in piedi %d ns/tick (%d raggi/tick); tutto hitbox %d ns, tutto raggio solo %d ns%n",
				path.size(), (int) Math.sqrt(path.getFirst().distSqr(path.getLast())), ns, raysPerTick, standingNs,
				standingRays, hitboxAll, singleAll);
	}

	private static long time(Runnable r, int runs) {
		for (int i = 0; i < 100; i++) {
			r.run();
		}
		long start = System.nanoTime();
		for (int i = 0; i < runs; i++) {
			r.run();
		}
		return (System.nanoTime() - start) / runs;
	}
}
