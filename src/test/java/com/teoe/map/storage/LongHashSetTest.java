package com.teoe.map.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

class LongHashSetTest {
	@Test
	void behavesLikeHashSet() {
		Random r = new Random(11);
		LongHashSet set = new LongHashSet(4);
		Set<Long> ref = new HashSet<>();
		for (int i = 0; i < 200_000; i++) {
			// Range piccolo: tante collisioni, tante rimozioni di chiavi presenti; include 0 e negativi.
			long key = LongHashSet.pack(r.nextInt(64) - 32, r.nextInt(64) - 32);
			switch (r.nextInt(3)) {
				case 0, 1 -> assertEquals(ref.add(key), set.add(key));
				default -> assertEquals(ref.remove(key), set.remove(key));
			}
			if (i % 997 == 0) {
				assertEquals(ref.size(), set.size());
				for (long k : ref) {
					assertTrue(set.contains(k));
				}
			}
		}
		long[] arr = set.toArray();
		assertEquals(ref.size(), arr.length);
		assertEquals(ref, new HashSet<>(Arrays.stream(arr).boxed().toList()));
		set.clear();
		assertEquals(0, set.size());
		assertFalse(set.contains(0));
	}

	@Test
	void packRoundTrip() {
		int[] values = {0, 1, -1, 255, 256, -256, -257, Integer.MAX_VALUE, Integer.MIN_VALUE};
		for (int x : values) {
			for (int z : values) {
				long k = LongHashSet.pack(x, z);
				assertEquals(x, LongHashSet.unpackX(k));
				assertEquals(z, LongHashSet.unpackZ(k));
			}
		}
	}
}
