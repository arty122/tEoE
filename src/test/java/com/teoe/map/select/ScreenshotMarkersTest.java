package com.teoe.map.select;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.pin.Pin;
import com.teoe.map.render.MapTheme;
import com.teoe.map.select.ScreenshotMarkers.Marker;
import com.teoe.map.select.ScreenshotMarkers.Sprite;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** I marker degli screenshot (WP-81): posizioni nell'immagine, area, overlay ×8, strisce, bordi, ordine e sprite. */
class ScreenshotMarkersTest {
	private static final Map<DimKey, Integer> OW = Map.of(DimKey.OVERWORLD, 0);
	private static final Map<DimKey, Integer> OVERLAY = Map.of(DimKey.NETHER, 3, DimKey.OVERWORLD, 0);

	/** Sprite di 1 px col colore del marker: si riconosce chi è disegnato sopra. */
	private static class Dots implements ScreenshotMarkers.Sprites {
		final List<Boolean> otherDims = new ArrayList<>();

		@Override
		public Sprite pin(Pin pin, boolean otherDim) {
			otherDims.add(otherDim);
			return new Sprite(1, 1, 0, 0, new int[] {0xFF000000 | (int) pin.createdAt()});
		}

		@Override
		public Sprite checkpoint(Checkpoint c, boolean otherDim) {
			otherDims.add(otherDim);
			return new Sprite(1, 1, 0, 0, new int[] {c.argb()});
		}
	}

	private static Pin pin(DimKey dim, int x, int z, int color) {
		return new Pin(UUID.randomUUID(), dim, x, z, color & 0xFFFFFF, null, null, null);
	}

	private static Checkpoint checkpoint(DimKey dim, int x, int z, int argb) {
		return new Checkpoint(UUID.randomUUID(), "c", argb, dim, x, z, 1);
	}

	private static ScreenshotPlan plan(ChunkRect area, int maxPx) {
		ScreenshotPlan plan = ScreenshotPlan.of(area, maxPx);
		assertNotNull(plan);
		return plan;
	}

	// ------------------------------------------------------------------ posizione

	@Test
	void pixelAtLevelZeroIsTheChunkOfTheBlock() {
		assertEquals(0, ScreenshotMarkers.pixel(0, 0, 0, 0));
		assertEquals(0, ScreenshotMarkers.pixel(15, 0, 0, 0));
		assertEquals(1, ScreenshotMarkers.pixel(16, 0, 0, 0));
		assertEquals(-1, ScreenshotMarkers.pixel(-1, 0, 0, 0), "floorDiv sui negativi");
		assertEquals(-1, ScreenshotMarkers.pixel(-16, 0, 0, 0));
		assertEquals(-2, ScreenshotMarkers.pixel(-17, 0, 0, 0));
		assertEquals(5, ScreenshotMarkers.pixel(-17, 0, 0, -7), "meno la prima cella del piano");
	}

	@Test
	void pixelAtAHighLevelIsTheCellOfTheChunk() {
		// L5: 32 chunk per pixel, 512 blocchi
		assertEquals(0, ScreenshotMarkers.pixel(511, 0, 5, 0));
		assertEquals(1, ScreenshotMarkers.pixel(512, 0, 5, 0));
		assertEquals(-1, ScreenshotMarkers.pixel(-1, 0, 5, 0));
		assertEquals(-1, ScreenshotMarkers.pixel(-512, 0, 5, 0));
		assertEquals(-2, ScreenshotMarkers.pixel(-513, 0, 5, 0));
		assertEquals(3, ScreenshotMarkers.pixel(-513, 0, 5, -5));
		// L8 con coordinate grandi: 30 milioni di blocchi
		assertEquals(Math.floorDiv(30_000_000 / 16, 256), ScreenshotMarkers.pixel(30_000_000, 0, 8, 0));
		assertEquals(Math.floorDiv(-30_000_000 / 16, 256), ScreenshotMarkers.pixel(-30_000_000, 0, 8, 0));
	}

	@Test
	void netherInTheOverlayIsTimesEight() {
		// il blocco del Nether b sta nel chunk OW floor(8b / 16) = floorDiv(b, 2)
		assertEquals(0, ScreenshotMarkers.pixel(1, 3, 0, 0));
		assertEquals(1, ScreenshotMarkers.pixel(2, 3, 0, 0));
		assertEquals(-1, ScreenshotMarkers.pixel(-1, 3, 0, 0));
		assertEquals(-2, ScreenshotMarkers.pixel(-3, 3, 0, 0));
		assertEquals(625, ScreenshotMarkers.pixel(1250, 3, 0, 0));
		assertEquals(Math.floorDiv(-1250, 2) >> 2, ScreenshotMarkers.pixel(-1250, 3, 2, 0));

		ChunkRect area = new ChunkRect(-100, -100, 99, 99);
		ScreenshotPlan plan = plan(area, 4096);
		Dots dots = new Dots();
		ScreenshotMarkers m = ScreenshotMarkers.of(plan, ChunkShape.rect(area), OVERLAY,
				List.of(pin(DimKey.NETHER, 10, -21, 1), pin(DimKey.OVERWORLD, 10, -21, 2)), List.of(), dots);
		assertEquals(List.of(new Marker(5 + 100, -11 + 100, m.markers().get(0).sprite()),
				new Marker(0 + 100, -2 + 100, m.markers().get(1).sprite())), m.markers());
		assertEquals(List.of(true, false), dots.otherDims, "otherDim solo per il Nether nell'overlay");
	}

	// ------------------------------------------------------------------ cosa entra

	@Test
	void markersOutsideTheAreaOrOfOtherDimensionsAreLeftOut() {
		ChunkRect area = new ChunkRect(-2, -2, 1, 1); // blocchi -32..31
		ScreenshotPlan plan = plan(area, 4096);
		List<Pin> pins = List.of(pin(DimKey.OVERWORLD, -32, 31, 1), pin(DimKey.OVERWORLD, -33, 0, 2),
				pin(DimKey.OVERWORLD, 0, 32, 3), pin(DimKey.NETHER, 0, 0, 4), pin(DimKey.END, 0, 0, 5));
		List<Checkpoint> cps = List.of(checkpoint(DimKey.OVERWORLD, 31, -32, 0xFF000006),
				checkpoint(DimKey.OVERWORLD, 32, 0, 0xFF000007), checkpoint(DimKey.NETHER, 0, 0, 0xFF000008));
		ScreenshotMarkers m = ScreenshotMarkers.of(plan, ChunkShape.rect(area), OW, pins, cps, new Dots());
		assertEquals(2, m.size());
		assertEquals(new Marker(0, 3, m.markers().get(0).sprite()), m.markers().get(0));
		assertEquals(new Marker(3, 0, m.markers().get(1).sprite()), m.markers().get(1));

		// overlay: il Nether entra se il suo chunk ×8 è dentro
		ScreenshotMarkers o = ScreenshotMarkers.of(plan, ChunkShape.rect(area), OVERLAY, pins, cps, new Dots());
		assertEquals(4, o.size());
	}

	@Test
	void polygonAreaKeepsOnlyTheChunksInside() {
		// triangolo x + z ≤ 6: il chunk (5, 3) è fuori, (1, 1) dentro
		ChunkShape.Polygon tri = ChunkShape.polygon(new int[] {0, 6, 0}, new int[] {0, 0, 6});
		ScreenshotPlan plan = plan(tri.bounds(), 4096);
		ScreenshotMarkers m = ScreenshotMarkers.of(plan, tri, OW,
				List.of(pin(DimKey.OVERWORLD, 5 * 16, 3 * 16, 1), pin(DimKey.OVERWORLD, 16, 16, 2)), List.of(),
				new Dots());
		assertEquals(1, m.size());
		assertEquals(1, m.markers().get(0).x());
	}

	@Test
	void spritesThatAreNullAreSkipped() {
		ChunkRect area = new ChunkRect(0, 0, 3, 3);
		ScreenshotMarkers m = ScreenshotMarkers.of(plan(area, 64), ChunkShape.rect(area), OW,
				List.of(pin(DimKey.OVERWORLD, 0, 0, 1)), List.of(), new MarkerSprites(null, Map.of()));
		assertSame(ScreenshotMarkers.EMPTY, m, "senza bandierina i pin non si disegnano");
	}

	// ------------------------------------------------------------------ disegno

	@Test
	void pinsAreBelowCheckpointsAndTheNewestIsOnTop() {
		ChunkRect area = new ChunkRect(0, 0, 3, 3);
		ScreenshotPlan plan = plan(area, 64);
		// stesso pixel per tutti: pin 1, pin 2, checkpoint 3, checkpoint 4
		List<Pin> pins = List.of(pin(DimKey.OVERWORLD, 20, 20, 1), pin(DimKey.OVERWORLD, 21, 21, 2));
		List<Checkpoint> cps = List.of(checkpoint(DimKey.OVERWORLD, 22, 22, 0xFF000003),
				checkpoint(DimKey.OVERWORLD, 23, 23, 0xFF000004));
		int[] buf = new int[4 * 4];
		ScreenshotMarkers.of(plan, ChunkShape.rect(area), OW, pins, cps, new Dots()).draw(buf, 4, 0, 4);
		assertEquals(0xFF000004, buf[1 * 4 + 1], "l'ultimo checkpoint sopra");

		buf = new int[4 * 4];
		ScreenshotMarkers.of(plan, ChunkShape.rect(area), OW, pins, List.of(), new Dots()).draw(buf, 4, 0, 4);
		assertEquals(0xFF000002, buf[1 * 4 + 1], "l'ultimo pin sopra");

		// l'ordine resta anche con un pin più recente in alto (ordine per riga diverso da quello di disegno)
		Sprite tall = new Sprite(1, 3, 0, 2, new int[] {0xFF0000AA, 0xFF0000AA, 0xFF0000AA});
		ScreenshotMarkers.Sprites mixed = new Dots() {
			@Override
			public Sprite checkpoint(Checkpoint c, boolean otherDim) {
				return c.argb() == 0xFF000003 ? tall : super.checkpoint(c, otherDim);
			}
		};
		List<Checkpoint> two = List.of(checkpoint(DimKey.OVERWORLD, 16, 32, 0xFF000003),
				checkpoint(DimKey.OVERWORLD, 16, 16, 0xFF000004));
		buf = new int[4 * 4];
		ScreenshotMarkers.of(plan, ChunkShape.rect(area), OW, pins, two, mixed).draw(buf, 4, 0, 4);
		assertEquals(0xFF000004, buf[1 * 4 + 1], "il più recente sopra lo sprite alto");
		assertEquals(0xFF0000AA, buf[2 * 4 + 1]);
	}

	@Test
	void aMarkerAcrossTwoStripsIsDrawnInBoth() {
		ChunkRect area = new ChunkRect(0, 0, 31, 31);
		ScreenshotPlan plan = plan(area, 64);
		Random rnd = new Random(81);
		List<Pin> pins = new ArrayList<>();
		List<Checkpoint> cps = new ArrayList<>();
		for (int i = 0; i < 60; i++) {
			pins.add(pin(i % 2 == 0 ? DimKey.OVERWORLD : DimKey.NETHER, rnd.nextInt(512), rnd.nextInt(512), i));
			cps.add(checkpoint(DimKey.OVERWORLD, rnd.nextInt(512), rnd.nextInt(512), 0xFF000000 | rnd.nextInt()));
		}
		MarkerSprites sprites = new MarkerSprites(flag(), Map.of());
		ScreenshotMarkers m = ScreenshotMarkers.of(plan, ChunkShape.rect(area), Map.of(DimKey.OVERWORLD, 0,
				DimKey.NETHER, 3), pins, cps, sprites);
		assertTrue(m.size() > 60);
		int[] whole = new int[32 * 32];
		m.draw(whole, 32, 0, 32);
		// a strisce di altezze diverse: stessa immagine
		for (int rows : new int[] {1, 3, 7, 13}) {
			int[] strips = new int[32 * 32];
			for (int r0 = 0; r0 < 32; r0 += rows) {
				int n = Math.min(rows, 32 - r0);
				int[] strip = new int[32 * n];
				m.draw(strip, 32, r0, n);
				System.arraycopy(strip, 0, strips, r0 * 32, strip.length);
			}
			assertArrayEquals(whole, strips, "strisce di " + rows + " righe");
		}
	}

	@Test
	void markersAreClippedAtTheEdges() {
		Sprite square = new Sprite(3, 3, 1, 1, filled(9, 0xFF112233));
		ChunkRect area = new ChunkRect(0, 0, 4, 4);
		ScreenshotPlan plan = plan(area, 64);
		ScreenshotMarkers.Sprites sq = new Dots() {
			@Override
			public Sprite pin(Pin pin, boolean otherDim) {
				return square;
			}
		};
		// agli angoli (0, 0) e (4, 4): metà fuori
		ScreenshotMarkers m = ScreenshotMarkers.of(plan, ChunkShape.rect(area), OW,
				List.of(pin(DimKey.OVERWORLD, 0, 0, 1), pin(DimKey.OVERWORLD, 64, 64, 2)), List.of(), sq);
		int[] buf = new int[5 * 5];
		m.draw(buf, 5, 0, 5);
		int[] expected = new int[25];
		for (int z = 0; z < 5; z++) {
			for (int x = 0; x < 5; x++) {
				if ((x <= 1 && z <= 1) || (x >= 3 && z >= 3)) {
					expected[z * 5 + x] = 0xFF112233;
				}
			}
		}
		assertArrayEquals(expected, buf);
		// una striscia che finisce prima del marker in basso non scrive oltre le sue righe
		int[] top = new int[5 * 2];
		m.draw(top, 5, 0, 2);
		assertArrayEquals(Arrays.copyOf(expected, 10), top);
	}

	@Test
	void markersOverTheChunksUseSourceOver() {
		Sprite half = new Sprite(1, 1, 0, 0, new int[] {0x80FFFFFF});
		ChunkRect area = new ChunkRect(0, 0, 0, 0);
		ScreenshotMarkers m = ScreenshotMarkers.of(plan(area, 64), ChunkShape.rect(area), OW,
				List.of(pin(DimKey.OVERWORLD, 0, 0, 1)), List.of(), new Dots() {
					@Override
					public Sprite pin(Pin pin, boolean otherDim) {
						return half;
					}
				});
		int[] buf = {0xFF000000};
		m.draw(buf, 1, 0, 1);
		assertEquals(ScreenshotRenderer.over(0x80FFFFFF, 0xFF000000), buf[0]);
	}

	// ------------------------------------------------------------------ sprite

	@Test
	void checkpointSpriteIsTheDiamondOfTheMap() {
		Sprite s = MarkerSprites.checkpointSprite(0x802060FF, false);
		assertEquals(10, s.width());
		assertEquals(10, s.height());
		assertEquals(4, s.anchorX());
		assertEquals(4, s.anchorY());
		assertEquals(0xFF2060FF, at(s, 4, 4), "colore opaco al centro");
		assertEquals(MarkerSprites.BORDER, at(s, 4, 0));
		assertEquals(MarkerSprites.BORDER, at(s, 0, 4));
		assertEquals(MapTheme.SHADOW, at(s, 9, 5), "ombra a destra");
		assertEquals(0, at(s, 0, 0));
		assertEquals(MapTheme.mix(0xFF2060FF, 0xFFFFFFFF, 0.55f), at(s, 3, 3), "riflesso");
		assertEquals(MarkerSprites.BORDER_OTHER_DIM, at(MarkerSprites.checkpointSprite(0xFF2060FF, true), 4, 0));
	}

	@Test
	void pinSpriteHasTheTipOnTheBlock() {
		int[] icon = filled(MarkerSprites.PIN_SIZE * MarkerSprites.PIN_SIZE, 0xFFCC0000);
		Sprite flag = MarkerSprites.pinSprite(icon, false, false);
		assertEquals(MarkerSprites.FLAG_TIP_X, flag.anchorX());
		assertEquals(MarkerSprites.PIN_SIZE - 1, flag.anchorY(), "punta sull'ultima riga");
		assertEquals(13, flag.width());
		assertEquals(13, flag.height());
		assertEquals(0xFFCC0000, at(flag, flag.anchorX(), flag.anchorY()));
		assertEquals(MapTheme.SHADOW, at(flag, 12, 12), "ombra di 1 px");

		Sprite centered = MarkerSprites.pinSprite(icon, true, false);
		assertEquals(MarkerSprites.PIN_SIZE / 2, centered.anchorX());
		assertEquals(MarkerSprites.PIN_SIZE / 2, centered.anchorY());

		Sprite other = MarkerSprites.pinSprite(icon, false, true);
		assertEquals(MarkerSprites.DOT, at(other, other.anchorX(), other.anchorY() + 1), "puntino viola sotto");
		assertEquals(MarkerSprites.DOT_BORDER, at(other, other.anchorX() - 1, other.anchorY() + 3));
		assertEquals(15, other.height());
	}

	@Test
	void spritesAreSharedAndAMissingIconIsTheFlagCentered() {
		int[] f = flag();
		int[] mod = filled(MarkerSprites.PIN_SIZE * MarkerSprites.PIN_SIZE, 0xFF00FF00);
		MarkerSprites sprites = new MarkerSprites(f, Map.of("mod:icon", mod));
		Pin a = new Pin(UUID.randomUUID(), DimKey.OVERWORLD, 0, 0, 1, "mod", "mod:icon", null);
		Pin b = new Pin(UUID.randomUUID(), DimKey.OVERWORLD, 5, 5, 2, "mod", "mod:icon", null);
		Pin missing = new Pin(UUID.randomUUID(), DimKey.OVERWORLD, 0, 0, 1, "mod", "mod:gone", null);
		Pin player = pin(DimKey.OVERWORLD, 0, 0, 1);
		assertSame(sprites.pin(a, false), sprites.pin(b, false));
		assertEquals(0xFF00FF00, at(sprites.pin(a, false), 6, 6));
		Sprite gone = sprites.pin(missing, false);
		assertNotNull(gone);
		assertEquals(MarkerSprites.PIN_SIZE / 2, gone.anchorX(), "la forma dipende solo da icon(), come sulla mappa");
		assertEquals(f[0], at(gone, 0, 0));
		assertEquals(MarkerSprites.FLAG_TIP_X, sprites.pin(player, false).anchorX());
		Checkpoint c1 = checkpoint(DimKey.OVERWORLD, 0, 0, 0xFF123456);
		Checkpoint c2 = checkpoint(DimKey.OVERWORLD, 9, 9, 0xFF123456);
		assertSame(sprites.checkpoint(c1, false), sprites.checkpoint(c2, false));
		assertNull(new MarkerSprites(null, Map.of()).pin(player, false));
	}

	@Test
	void scaleNearestPicksTheTexelOfThePixelCenter() {
		int[] src = new int[16 * 16];
		for (int i = 0; i < src.length; i++) {
			src[i] = i;
		}
		int[] out = MarkerSprites.scaleNearest(src, 16, 12);
		// colonna d → texel floor((d + 0,5) · 16 / 12): 0, 2, 3, 4, 6, 7, 8, 10, 11, 12, 14, 15
		int[] cols = {0, 2, 3, 4, 6, 7, 8, 10, 11, 12, 14, 15};
		for (int y = 0; y < 12; y++) {
			for (int x = 0; x < 12; x++) {
				assertEquals(cols[y] * 16 + cols[x], out[y * 12 + x]);
			}
		}
		int[] up = MarkerSprites.scaleNearest(new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18,
				19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42, 43, 44, 45,
				46, 47, 48, 49, 50, 51, 52, 53, 54, 55, 56, 57, 58, 59, 60, 61, 62, 63, 64}, 8, 12);
		assertEquals(1, up[0]);
		assertEquals(64, up[143]);
	}

	// ------------------------------------------------------------------ utilità

	/** Una bandierina di prova: colori diversi per pixel. */
	static int[] flag() {
		int[] f = new int[MarkerSprites.PIN_SIZE * MarkerSprites.PIN_SIZE];
		for (int i = 0; i < f.length; i++) {
			f[i] = 0xFF000000 | (i * 0x010203);
		}
		return f;
	}

	private static int[] filled(int n, int argb) {
		int[] a = new int[n];
		Arrays.fill(a, argb);
		return a;
	}

	private static int at(@Nullable Sprite s, int x, int y) {
		assertNotNull(s);
		return s.argb()[y * s.width() + x];
	}
}
