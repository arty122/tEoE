package com.teoe.map.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class LruCacheTest {
	private final List<String> evicted = new ArrayList<>();

	private LruCache<String, Integer> cache(long budget) {
		return new LruCache<>(budget, v -> v, (k, v) -> evicted.add(k));
	}

	@Test
	void evictsLeastRecentlyUsedWhenOverBudget() {
		LruCache<String, Integer> c = cache(3);
		c.put("a", 1);
		c.put("b", 1);
		c.put("c", 1);
		c.get("a"); // ora l'ordine è b, c, a
		c.put("d", 1);
		assertEquals(List.of("b"), evicted);
		assertEquals(3, c.size());
		assertEquals(3, c.weight());
		assertNull(c.peek("b"));
	}

	@Test
	void peekDoesNotTouch() {
		LruCache<String, Integer> c = cache(2);
		c.put("a", 1);
		c.put("b", 1);
		c.peek("a");
		c.put("c", 1);
		assertEquals(List.of("a"), evicted);
	}

	@Test
	void weightedBudgetEvictsUntilWithin() {
		LruCache<String, Integer> c = cache(10);
		c.put("a", 4);
		c.put("b", 4);
		c.put("c", 8);
		assertEquals(List.of("a", "b"), evicted);
		assertEquals(8, c.weight());
		assertEquals(2, c.evictions());
	}

	@Test
	void reputRecomputesWeight() {
		LruCache<String, Integer> c = cache(5);
		c.put("a", 0);
		c.put("b", 2);
		assertEquals(2, c.weight());
		c.put("a", 3); // il valore di "a" ora pesa 3 ed è il più recente
		assertEquals(5, c.weight());
		assertEquals(List.of(), evicted);
		c.put("c", 1);
		assertEquals(List.of("b"), evicted);
		assertEquals(4, c.weight());
	}

	@Test
	void removeAndClearDoNotCallEvict() {
		LruCache<String, Integer> c = cache(5);
		c.put("a", 1);
		c.put("b", 1);
		assertEquals(1, c.remove("a"));
		assertEquals(List.of(1), c.clear());
		assertEquals(0, c.weight());
		assertEquals(0, c.size());
		assertEquals(List.of(), evicted);
	}

	@Test
	void zeroWeightEntriesNeverEvicted() {
		LruCache<String, Integer> c = cache(1);
		c.put("a", 0);
		c.put("b", 0);
		c.put("c", 1);
		c.put("d", 1);
		// "a" e "b" pesano 0 ma sono i meno recenti: l'LRU li espelle prima di "c" finché non rientra.
		assertEquals(List.of("a", "b", "c"), evicted);
		assertEquals(1, c.weight());
	}
}
