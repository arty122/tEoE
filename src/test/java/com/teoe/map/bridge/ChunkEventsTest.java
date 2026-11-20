package com.teoe.map.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.api.ChunkClassified;
import com.teoe.map.api.ChunkReclassified;
import com.teoe.map.api.ChunkState;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.Subscription;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;

import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** {@link ChunkEvents} e {@link ListenerList} (WP-49). */
class ChunkEventsTest {
	@Test
	void eventsReachEveryListenerUntilClosed() {
		List<ChunkClassified> a = new ArrayList<>();
		List<ChunkClassified> b = new ArrayList<>();
		List<ChunkReclassified> re = new ArrayList<>();
		Subscription sa = ChunkEvents.onClassified("moda", a::add);
		Subscription broken = ChunkEvents.onClassified("rotta", e -> {
			throw new IllegalStateException("listener rotto");
		});
		Subscription sb = ChunkEvents.onClassified("modb", b::add);
		Subscription sr = ChunkEvents.onReclassified("moda", re::add);
		try {
			assertTrue(ChunkEvents.hasReclassifiedListeners());
			ChunkEvents.classified(DimKey.NETHER, 3, -4, CellState.OLD, true);
			ChunkEvents.classified(new DimKey("mymod:mining"), 0, 0, CellState.NEW, false);
			ChunkEvents.reclassified(DimKey.NETHER, 3, -4, CellState.OLD, CellState.OLD_RECENT);

			ChunkClassified first = new ChunkClassified(MapDimension.NETHER, 3, -4, ChunkState.OLD, true);
			assertEquals(List.of(first, new ChunkClassified(new MapDimension("mymod:mining"), 0, 0, ChunkState.NEW,
					false)), a);
			assertEquals(a, b, "il listener rotto non ferma quelli dopo");
			assertEquals(List.of(new ChunkReclassified(MapDimension.NETHER, 3, -4, ChunkState.OLD,
					ChunkState.OLD_RECENT)), re);

			sa.close();
			sa.close(); // idempotente
			ChunkEvents.classified(DimKey.OVERWORLD, 1, 1, CellState.OLD_GEN, true);
			assertEquals(2, a.size());
			assertEquals(3, b.size());
		} finally {
			broken.close();
			sb.close();
			sr.close();
		}
		assertFalse(ChunkEvents.hasReclassifiedListeners());
	}

	@Test
	void noAllocationWithoutListeners() {
		com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
		long tid = Thread.currentThread().threadId();
		for (int i = 0; i < 200_000; i++) { // riscaldamento del JIT
			ChunkEvents.classified(DimKey.NETHER, i, -i, CellState.OLD, true);
			ChunkEvents.reclassified(DimKey.NETHER, i, -i, CellState.OLD, CellState.OLD_RECENT);
		}
		long before = bean.getThreadAllocatedBytes(tid);
		for (int i = 0; i < 1_000_000; i++) {
			ChunkEvents.classified(DimKey.NETHER, i, -i, CellState.OLD, true);
			ChunkEvents.reclassified(DimKey.NETHER, i, -i, CellState.OLD, CellState.OLD_RECENT);
		}
		long allocated = bean.getThreadAllocatedBytes(tid) - before;
		// Un evento costa decine di byte: con un milione di chiamate qualunque allocazione per chiamata supera di molto
		// il margine (che copre solo il rumore della misura).
		assertTrue(allocated < 64 * 1024, "allocati " + allocated + " byte");
	}

	@Test
	void errorsAreLoggedOncePerMinutePerListener() {
		AtomicLong now = new AtomicLong();
		ListenerList<Runnable> list = new ListenerList<>("prova", now::get);
		List<String> calls = new ArrayList<>();
		list.add("rotta", () -> {
			calls.add("rotta");
			throw new IllegalStateException("sempre");
		});
		Subscription ok = list.add("buona", () -> calls.add("buona"));
		for (int i = 0; i < 3; i++) {
			list.dispatch(Runnable::run);
			now.addAndGet(30_000_000_000L);
		}
		assertEquals(List.of("rotta", "buona", "rotta", "buona", "rotta", "buona"), calls);
		ok.close();
		assertEquals(1, list.size());
	}
}
