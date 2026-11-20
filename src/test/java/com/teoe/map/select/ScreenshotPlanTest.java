package com.teoe.map.select;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.WorldId;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

/** Scelta del livello di uno screenshot (SPEC §10) e nome del file. */
class ScreenshotPlanTest {
	private static final int DEFAULT_MAX = 16384;

	@Test
	void hugeAreaUsesLowestLevelWithinMaxPxAndIsSignalled() {
		// 100k × 100k chunk: 100000 >> 2 = 25000 > 16384, 100000 >> 3 = 12500 ≤ 16384 → L3.
		ChunkRect area = new ChunkRect(-50_000, -50_000, 49_999, 49_999);
		ScreenshotPlan plan = ScreenshotPlan.of(area, DEFAULT_MAX);
		assertNotNull(plan);
		assertEquals(3, plan.level());
		assertTrue(plan.width() <= DEFAULT_MAX && plan.height() <= DEFAULT_MAX);
		assertEquals(12_500, plan.width());
		assertEquals(-50_000 >> 3, plan.cellMinX());
		assertTrue(plan.reduced());
		assertEquals(8, plan.chunksPerPixel());
		// Il livello precedente non rispetterebbe il limite.
		assertTrue((100_000 >> 2) > DEFAULT_MAX);

		// Il toast lo segnala: messaggio con il livello.
		Component msg = ScreenshotJob.sizeMessage(plan);
		TranslatableContents tc = (TranslatableContents) msg.getContents();
		assertEquals("teoe_map.screenshot.size.reduced", tc.getKey());
		assertEquals(3, tc.getArgs()[2]);

		// Con un limite più basso il livello sale.
		ScreenshotPlan small = ScreenshotPlan.of(area, 1024);
		assertNotNull(small);
		assertEquals(7, small.level()); // 100000 >> 6 = 1562 > 1024, >> 7 = 781
		assertTrue(small.width() <= 1024);
	}

	@Test
	void areaWithinMaxPxStaysAtLevelZero() {
		ScreenshotPlan plan = ScreenshotPlan.of(new ChunkRect(-10, 5, 16_373, 300), DEFAULT_MAX);
		assertNotNull(plan);
		assertEquals(0, plan.level());
		assertEquals(16_384, plan.width());
		assertEquals(296, plan.height());
		assertFalse(plan.reduced());
		assertEquals("teoe_map.screenshot.size",
				((TranslatableContents) ScreenshotJob.sizeMessage(plan).getContents()).getKey());
	}

	/** WP-45: pixel massimi costanti, 32768 per lato (il doppio del vecchio default). */
	@Test
	void maxPxConstantAccepts32768CellsAtLevelZero() {
		assertEquals(32_768, ScreenshotPlan.MAX_PX);
		ScreenshotPlan fits = ScreenshotPlan.of(new ChunkRect(-16_384, 0, 16_383, 32_767));
		assertNotNull(fits);
		assertEquals(0, fits.level());
		assertEquals(32_768, fits.width());
		assertEquals(32_768, fits.height());
		ScreenshotPlan over = ScreenshotPlan.of(new ChunkRect(0, 0, 32_768, 10));
		assertNotNull(over);
		assertEquals(1, over.level(), "32769 celle per lato non stanno al livello 0");
		ScreenshotPlan tall = ScreenshotPlan.of(new ChunkRect(0, 0, 10, 32_768));
		assertNotNull(tall);
		assertEquals(1, tall.level());
	}

	@Test
	void unalignedAreaCountsTheExtraCell() {
		// 512 chunk da 1 a 512: al livello 1 toccano le celle 0..256 (257 > 256), al livello 2 le celle 0..128.
		ScreenshotPlan plan = ScreenshotPlan.of(new ChunkRect(1, 0, 512, 0), 256);
		assertNotNull(plan);
		assertEquals(2, plan.level());
		assertEquals(129, plan.width());
		assertEquals(1, plan.height());
		// Allineata, la stessa larghezza sta al livello 1.
		assertEquals(1, ScreenshotPlan.of(new ChunkRect(0, 0, 511, 0), 256).level());
	}

	@Test
	void areaTooLargeEvenAtMaxLevel() {
		// 256 px × 256 chunk per pixel = 65536 chunk al massimo.
		assertNull(ScreenshotPlan.of(new ChunkRect(0, 0, 100_000, 10), 256));
		assertNotNull(ScreenshotPlan.of(new ChunkRect(0, 0, 65_535, 10), 256));
	}

	@Test
	void fileNameFollowsSpec() {
		LocalDateTime t = LocalDateTime.of(2026, 10, 10, 9, 5, 7);
		WorldId sp = WorldId.ofSingleplayer("New World");
		assertEquals(sp.id() + "_overworld_20261010-090507.png", ScreenshotJob.fileName(sp, "teoe_map:minecraft:overworld", t));
		assertEquals(sp.id() + "_overlay_20261010-090507.png", ScreenshotJob.fileName(sp, "teoe_map:overlay", t));
		assertEquals("the_nether", ScreenshotJob.viewName("teoe_map:minecraft:the_nether"));
		assertEquals("mymod_dim", ScreenshotJob.viewName("teoe_map:mymod:dim"));
	}
}
