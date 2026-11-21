package com.teoe.map.pin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;

/** Le icone dei pin delle mod (WP-80) senza Minecraft: lati ammessi e cache per id ({@link PinIcons.Cache}). */
class PinIconsTest {
	@Test
	void onlySquareTexturesFrom8To64Pixels() {
		for (int side : new int[] {8, 12, 16, 32, 64}) {
			assertTrue(PinIcons.isUsableSize(side, side), String.valueOf(side));
		}
		assertFalse(PinIcons.isUsableSize(7, 7));
		assertFalse(PinIcons.isUsableSize(65, 65));
		assertFalse(PinIcons.isUsableSize(128, 128));
		assertFalse(PinIcons.isUsableSize(16, 32));
		assertFalse(PinIcons.isUsableSize(0, 0));
	}

	@Test
	void anIconLoadsOnceAndIsNullUntilReady() {
		Map<String, CompletableFuture<String>> pending = new HashMap<>();
		List<String> loads = new ArrayList<>();
		Queue<Runnable> render = new ConcurrentLinkedQueue<>();
		Executor renderThread = render::add;
		PinIcons.Cache<String> cache = new PinIcons.Cache<>(id -> {
			loads.add(id);
			CompletableFuture<String> f = new CompletableFuture<>();
			pending.put(id, f);
			return f;
		}, renderThread, 10);

		assertNull(cache.get("a:portal.png"), "in caricamento: la bandierina");
		assertNull(cache.get("a:portal.png"));
		assertEquals(List.of("a:portal.png"), loads, "un caricamento per id");
		pending.get("a:portal.png").complete("texture");
		assertNull(cache.get("a:portal.png"), "l'esito si applica sul render thread");
		render.poll().run();
		assertEquals("texture", cache.get("a:portal.png"));
		assertEquals(0, cache.warnings());
	}

	@Test
	void aMissingIconWarnsOnceAndStaysTheFlag() {
		List<String> loads = new ArrayList<>();
		PinIcons.Cache<String> cache = new PinIcons.Cache<>(id -> {
			loads.add(id);
			if (id.startsWith("throws")) {
				throw new IllegalStateException("loader rotto");
			}
			return CompletableFuture.failedFuture(new java.io.FileNotFoundException("texture assente"));
		}, Runnable::run, 10);
		for (int i = 0; i < 5; i++) {
			assertNull(cache.get("a:missing.png"));
			assertNull(cache.get("throws:x.png"));
		}
		assertEquals(List.of("a:missing.png", "throws:x.png"), loads, "un tentativo per id");
		assertEquals(2, cache.warnings(), "un warning per icona");
	}

	@Test
	void beyondTheLimitNewIdsAreNotLoaded() {
		List<String> loads = new ArrayList<>();
		PinIcons.Cache<String> cache = new PinIcons.Cache<>(id -> {
			loads.add(id);
			return CompletableFuture.completedFuture(id.toUpperCase());
		}, Runnable::run, 3);
		for (int i = 0; i < 3; i++) {
			assertEquals("M:" + i, cache.get("m:" + i));
		}
		for (int i = 3; i < 10; i++) {
			assertNull(cache.get("m:" + i));
		}
		assertEquals(3, loads.size());
		assertEquals(3, cache.size());
		assertEquals(1, cache.warnings(), "un warning solo");
		assertEquals("M:0", cache.get("m:0"), "quelle già caricate restano");
	}
}
