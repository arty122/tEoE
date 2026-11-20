package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

import com.teoe.map.elytra.pathfinder.NetherPathfinder;
import com.teoe.map.elytra.pathfinder.Raytracer;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;

/** La griglia dei raggi dell'hitbox (WP-48). */
class HitboxRaysTest {
	private static final double EPS = 1e-9;

	private static AABB box(Vec3 feet, double height) {
		return ElytraBehavior.flightBox(feet, height);
	}

	@Test
	void theGlidingBoxWithoutMarginIsTheEightCorners() {
		AABB box = box(new Vec3(8, 70, 8), FlightMode.GLIDING_HEIGHT);
		double[] points = HitboxRays.surface(box);
		assertEquals(8 * 3, points.length);
		Set<Vec3> corners = new HashSet<>();
		for (int i = 0; i < 8; i++) {
			corners.add(new Vec3((i & 4) == 0 ? box.minX : box.maxX, (i & 2) == 0 ? box.minY : box.maxY,
					(i & 1) == 0 ? box.minZ : box.maxZ));
		}
		Set<Vec3> got = new HashSet<>();
		for (int p = 0; p < points.length; p += 3) {
			got.add(new Vec3(points[p], points[p + 1], points[p + 2]));
		}
		assertEquals(corners, got);
	}

	/** Hitbox in piedi con il margine più grande del volo (0,4): passo ≤ 0,9 per asse, punti solo sulla superficie. */
	@Test
	void theStandingBoxWithMarginIsAFineSurfaceGrid() {
		AABB box = box(new Vec3(0.5, 64.39, 0.3), FlightMode.STANDING_HEIGHT)
				.inflate(2 * FlightSettings.MINIMUM_AVOIDANCE);
		double[] points = HitboxRays.surface(box);
		// 1,4 × 2,6 × 1,4: 3 × 4 × 3 valori, senza i 2 interni
		assertEquals((3 * 4 * 3 - 2) * 3, points.length);
		TreeSet<Double>[] values = new TreeSet[]{new TreeSet<>(), new TreeSet<>(), new TreeSet<>()};
		for (int p = 0; p < points.length; p += 3) {
			boolean onFace = false;
			double[] min = {box.minX, box.minY, box.minZ};
			double[] max = {box.maxX, box.maxY, box.maxZ};
			for (int a = 0; a < 3; a++) {
				double v = points[p + a];
				values[a].add(v);
				assertTrue(v >= min[a] - EPS && v <= max[a] + EPS);
				onFace |= Math.abs(v - min[a]) < EPS || Math.abs(v - max[a]) < EPS;
			}
			assertTrue(onFace, "punto interno");
		}
		for (TreeSet<Double> axis : values) {
			Double previous = null;
			for (double v : axis) {
				if (previous != null) {
					assertTrue(v - previous <= HitboxRays.MAX_GAP + EPS, "passo " + (v - previous));
				}
				previous = v;
			}
		}
	}

	/**
	 * Un blocco all'altezza della testa (y 71..72) con i piedi a 70,5: tra il raggio dei piedi e gli angoli in alto
	 * (72,3). Gli 8 angoli non lo vedono, la griglia sì.
	 */
	@Test
	void aBlockAtHeadHeightIsSeenByTheGridNotByTheCorners() {
		NetherPathfinder ctx = new NetherPathfinder(1, NetherPathfinder.Dimension.NETHER, 128);
		ctx.allocateAndInsertChunk(0, 0);
		ctx.getChunk(0, 0).setBlock(8, 71, 6, true);
		Vec3 start = new Vec3(2, 70.5, 6.5);
		Vec3 dest = new Vec3(14, 70.5, 6.5);
		AABB box = box(start, FlightMode.STANDING_HEIGHT);

		assertTrue(ray(ctx, start, dest), "il raggio dei piedi passa sotto");
		boolean corners = true;
		for (int i = 0; i < 8; i++) {
			Vec3 c = new Vec3((i & 4) == 0 ? box.minX : box.maxX, (i & 2) == 0 ? box.minY : box.maxY,
					(i & 1) == 0 ? box.minZ : box.maxZ);
			corners &= ray(ctx, c, c.add(dest.subtract(start)));
		}
		assertTrue(corners, "gli 8 angoli passano sopra e sotto");

		double[] src = HitboxRays.surface(box);
		double[] dst = HitboxRays.moved(src, dest.x - start.x, dest.y - start.y, dest.z - start.z);
		boolean grid = true;
		for (int p = 0; p < src.length; p += 3) {
			grid &= ray(ctx, new Vec3(src[p], src[p + 1], src[p + 2]), new Vec3(dst[p], dst[p + 1], dst[p + 2]));
		}
		assertFalse(grid, "la griglia vede il blocco");
	}

	private static boolean ray(NetherPathfinder ctx, Vec3 a, Vec3 b) {
		return Raytracer.raytrace(ctx, a.x, a.y, a.z, b.x, b.y, b.z, NetherPathfinder.CacheMiss.SOLID) == null;
	}
}
