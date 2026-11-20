package com.teoe.map.nav.follow;

import com.teoe.map.core.CellState;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link TrailChunkLog} e il suo indice ({@link ChunkStateIndex}), WP-47. */
class TrailChunkLogTest {
	@Test
	void fullQueueEvictsTheOldestAlsoFromTheIndex() {
		TrailChunkLog log = new TrailChunkLog(3);
		for (int i = 0; i < 5; i++) {
			assertTrue(log.add(CellState.OLD, i, 0));
		}
		assertEquals(3, log.size(CellState.OLD));
		assertEquals(TrailChunkLog.pack(2, 0), log.entry(CellState.OLD, 0));
		assertEquals(TrailChunkLog.pack(4, 0), log.entry(CellState.OLD, 2));
		assertFalse(log.isKnown(0, 0));
		assertFalse(log.isKnown(1, 0));
		assertEquals(CellState.OLD, log.typeAt(2, 0));
		assertEquals(3, log.size());
		assertThrows(IndexOutOfBoundsException.class, () -> log.entry(CellState.OLD, 3));
	}

	@Test
	void knownPositionOfAnyStateIsIgnoredAndAnEvictedOneComesBack() {
		TrailChunkLog log = new TrailChunkLog(2);
		assertTrue(log.add(CellState.NEW, 0, 0));
		assertFalse(log.add(CellState.OLD, 0, 0), "già NEW");
		assertFalse(log.add(CellState.NEW, 0, 0));
		assertEquals(CellState.NEW, log.typeAt(0, 0));
		assertEquals(0, log.size(CellState.OLD));
		log.add(CellState.NEW, 1, 0);
		log.add(CellState.NEW, 2, 0); // espelle (0, 0)
		assertNull(log.typeAt(0, 0));
		assertTrue(log.add(CellState.OLD, 0, 0), "espulsa: rientra come nuova");
		assertEquals(CellState.OLD, log.typeAt(0, 0));
	}

	@Test
	void totalCountsEveryAdditionPerState() {
		TrailChunkLog log = new TrailChunkLog(2);
		for (int i = 0; i < 7; i++) {
			log.add(CellState.OLD_GEN, i, i);
		}
		log.add(CellState.OLD_GEN, 6, 6); // duplicato: non conta
		assertEquals(7, log.totalAdded(CellState.OLD_GEN));
		assertEquals(0, log.totalAdded(CellState.OLD));
		assertEquals(2, log.size(CellState.OLD_GEN));
	}

	@Test
	void oldRecentGoesIntoTheOldQueue() {
		TrailChunkLog log = new TrailChunkLog(8);
		log.add(CellState.OLD_RECENT, 5, 5);
		assertEquals(1, log.size(CellState.OLD));
		assertEquals(1, log.size(CellState.OLD_RECENT));
		assertEquals(CellState.OLD, log.typeAt(5, 5));
		assertThrows(IllegalArgumentException.class, () -> log.add(CellState.EMPTY, 0, 0));
	}

	@Test
	void restorePutsTheFileFirstKeepsTheNewestAndSkipsDuplicates() {
		TrailChunkLog log = new TrailChunkLog(3);
		log.add(CellState.OLD, 100, 0); // arrivato prima della fine della lettura
		log.add(CellState.NEW, 1, 0); // anche nel file, come OLD: vince il file
		long[][] file = {
				{},
				{TrailChunkLog.pack(0, 0), TrailChunkLog.pack(1, 0), TrailChunkLog.pack(2, 0), TrailChunkLog.pack(3, 0)},
				{TrailChunkLog.pack(9, 9)}};
		log.restore(TrailChunkLog.Snapshot.inOrder(file));
		// Capacità 3: dal file restano le 3 più nuove (1, 2, 3), poi (100, 0) espelle (1, 0).
		assertArrayEquals(new long[]{TrailChunkLog.pack(2, 0), TrailChunkLog.pack(3, 0), TrailChunkLog.pack(100, 0)},
				log.snapshot().entries()[1]);
		assertEquals(0, log.size(CellState.NEW), "(1, 0) era già nel registro dal file");
		assertEquals(CellState.OLD_GEN, log.typeAt(9, 9));
		assertEquals(4, log.totalAdded(CellState.OLD), "riparte dalle voci entrate");
	}

	// ------------------------------------------------------------------ numero di arrivo (WP-63)

	/** La trail {@code type} fusa a mano: le voci di tutte le sue code ordinate per numero di arrivo. */
	static long[] merged(TrailChunkLog log, GoalSelector.TrailType type) {
		TrailChunkLog.Snapshot snap = log.snapshot();
		List<long[]> all = new ArrayList<>();
		for (CellState st : type.states()) {
			int s = TrailChunkLog.STATES.indexOf(st);
			for (int i = 0; i < snap.entries()[s].length; i++) {
				all.add(new long[]{snap.arrivals()[s][i], snap.entries()[s][i]});
			}
		}
		all.sort(Comparator.comparingLong(a -> a[0]));
		return all.stream().mapToLong(a -> a[1]).toArray();
	}

	@Test
	void arrivalNumbersAreCommonToAllQueuesAndDuplicatesTakeNone() {
		TrailChunkLog log = new TrailChunkLog(8);
		log.add(CellState.OLD, 0, 0);
		log.add(CellState.NEW, 1, 0);
		log.add(CellState.NEW, 0, 0); // già nel registro
		log.add(CellState.OLD_GEN, 2, 0);
		log.add(CellState.OLD_RECENT, 3, 0);
		TrailChunkLog.Snapshot s = log.snapshot();
		assertArrayEquals(new long[]{1}, s.arrivals()[0]);
		assertArrayEquals(new long[]{0, 3}, s.arrivals()[1]);
		assertArrayEquals(new long[]{2}, s.arrivals()[2]);
		log.clear();
		log.add(CellState.OLD_GEN, 0, 0);
		assertArrayEquals(new long[]{0}, log.snapshot().arrivals()[2], "dopo il wipe si riparte da zero");
	}

	@Test
	void lastEntriesFollowTheArrivalOrderAcrossTheQueues() {
		TrailChunkLog log = new TrailChunkLog(100);
		log.add(CellState.OLD, 0, 0);
		log.add(CellState.OLD_GEN, 1, 0);
		log.add(CellState.OLD_GEN, 2, 0);
		log.add(CellState.NEW, 50, 0);
		log.add(CellState.OLD, 3, 0);
		log.add(CellState.OLD_GEN, 4, 0);
		long[] all = {TrailChunkLog.pack(0, 0), TrailChunkLog.pack(1, 0), TrailChunkLog.pack(2, 0),
				TrailChunkLog.pack(3, 0), TrailChunkLog.pack(4, 0)};
		assertArrayEquals(all, log.lastEntries(GoalSelector.TrailType.BOTH, 5));
		assertArrayEquals(all, log.lastEntries(GoalSelector.TrailType.BOTH, 500));
		assertArrayEquals(new long[]{all[2], all[3], all[4]}, log.lastEntries(GoalSelector.TrailType.BOTH, 3));
		assertArrayEquals(new long[0], log.lastEntries(GoalSelector.TrailType.BOTH, 0));
		assertArrayEquals(new long[0], log.lastEntries(GoalSelector.TrailType.BOTH, -3));
		assertArrayEquals(new long[]{all[0], all[3]}, log.lastEntries(GoalSelector.TrailType.OLD, 9));
		assertArrayEquals(new long[]{all[2], all[4]}, log.lastEntries(GoalSelector.TrailType.OLD_GEN, 2));
		assertArrayEquals(new long[0], new TrailChunkLog(4).lastEntries(GoalSelector.TrailType.BOTH, 9));
	}

	/** La fusione contro un ordinamento a mano, con le code piene che fanno uscire voci a ritmi diversi. */
	@Test
	void theFusionMatchesASortOnRandomLogs() {
		Random rnd = new Random(63);
		for (int round = 0; round < 40; round++) {
			TrailChunkLog log = new TrailChunkLog(1 + rnd.nextInt(400));
			int span = 10 + rnd.nextInt(90);
			int oldBias = 1 + rnd.nextInt(6);
			for (int i = 0; i < 3000; i++) {
				CellState s = rnd.nextInt(8) == 0 ? CellState.NEW : rnd.nextInt(oldBias + 1) == 0 ? CellState.OLD_GEN
						: CellState.OLD;
				log.add(s, rnd.nextInt(span), rnd.nextInt(span));
			}
			for (GoalSelector.TrailType t : GoalSelector.TrailType.values()) {
				long[] all = merged(log, t);
				assertEquals(all.length, log.size(t));
				assertArrayEquals(all, log.lastEntries(t, all.length), "giro " + round + " " + t);
				int window = rnd.nextInt(all.length + 1);
				assertArrayEquals(Arrays.copyOfRange(all, all.length - window, all.length), log.lastEntries(t, window));
			}
		}
	}

	@Test
	void sizeAndTotalOfATrailAreTheSumOfItsQueues() {
		TrailChunkLog log = new TrailChunkLog(2);
		for (int i = 0; i < 5; i++) {
			log.add(CellState.OLD, i, 0);
		}
		log.add(CellState.OLD_GEN, 0, 9);
		log.add(CellState.NEW, 1, 9);
		assertEquals(2, log.size(GoalSelector.TrailType.OLD));
		assertEquals(1, log.size(GoalSelector.TrailType.OLD_GEN));
		assertEquals(3, log.size(GoalSelector.TrailType.BOTH), "la capacità resta per stato");
		assertEquals(5, log.totalAdded(GoalSelector.TrailType.OLD));
		assertEquals(1, log.totalAdded(GoalSelector.TrailType.OLD_GEN));
		assertEquals(6, log.totalAdded(GoalSelector.TrailType.BOTH));
	}

	/**
	 * Dopo il caricamento i numeri del file restano, quelli delle voci arrivate nel frattempo si spostano dopo il massimo
	 * letto (tenendo l'ordine tra le code) e il contatore riparte da lì.
	 */
	@Test
	void restoreKeepsTheNumbersAndTheCounterContinuesAfterTheMaximum() {
		TrailChunkLog log = new TrailChunkLog(8);
		log.add(CellState.OLD_GEN, 20, 0); // arrivate durante la lettura, nell'ordine 20, 21, 22
		log.add(CellState.OLD, 21, 0);
		log.add(CellState.OLD_GEN, 22, 0);
		log.restore(new TrailChunkLog.Snapshot(
				new long[][]{{TrailChunkLog.pack(5, 5)}, {TrailChunkLog.pack(0, 0), TrailChunkLog.pack(2, 0)},
						{TrailChunkLog.pack(1, 0)}},
				new long[][]{{1000}, {7, 90}, {40}}));
		long[][] back = log.snapshot().arrivals();
		assertArrayEquals(new long[]{1000}, back[0]);
		assertArrayEquals(new long[]{7, 90, 1002}, back[1]);
		assertArrayEquals(new long[]{40, 1001, 1003}, back[2]);
		assertArrayEquals(new long[]{TrailChunkLog.pack(0, 0), TrailChunkLog.pack(1, 0), TrailChunkLog.pack(2, 0),
				TrailChunkLog.pack(20, 0), TrailChunkLog.pack(21, 0), TrailChunkLog.pack(22, 0)},
				log.lastEntries(GoalSelector.TrailType.BOTH, 6));
		log.add(CellState.OLD, 23, 0);
		assertEquals(1004, log.snapshot().arrivals()[1][3], "dopo tutti i numeri assegnati");
		assertEquals(TrailChunkLog.pack(23, 0), log.lastEntries(GoalSelector.TrailType.BOTH, 1)[0]);
	}

	/** Il file più grande del registro: il massimo letto è tra le voci che restano, in ogni coda l'ultima. */
	@Test
	void restoreWithASmallerCapacityStaysInOrder() {
		TrailChunkLog big = new TrailChunkLog(100);
		for (int i = 0; i < 60; i++) {
			big.add(i % 3 == 0 ? CellState.OLD_GEN : CellState.OLD, i, 0);
		}
		TrailChunkLog small = new TrailChunkLog(10);
		small.restore(big.snapshot());
		assertEquals(20, small.size(GoalSelector.TrailType.BOTH));
		assertArrayEquals(merged(small, GoalSelector.TrailType.BOTH), small.lastEntries(GoalSelector.TrailType.BOTH, 20));
		assertEquals(TrailChunkLog.pack(59, 0), small.lastEntries(GoalSelector.TrailType.BOTH, 1)[0]);
		small.add(CellState.OLD_GEN, 100, 0);
		assertEquals(60, small.snapshot().arrivals()[2][9]);
	}

	@Test
	void aSnapshotWithTheWrongShapeIsRefused() {
		assertThrows(IllegalArgumentException.class, () -> new TrailChunkLog.Snapshot(new long[2][], new long[2][]));
		assertThrows(IllegalArgumentException.class, () -> new TrailChunkLog.Snapshot(
				new long[][]{{1}, {}, {}}, new long[][]{{}, {}, {}}));
	}

	@Test
	void changesMoveOnlyWhenTheLogChanges() {
		TrailChunkLog log = new TrailChunkLog(4);
		long c0 = log.changes();
		log.add(CellState.OLD, 0, 0);
		long c1 = log.changes();
		assertTrue(c1 != c0);
		log.add(CellState.NEW, 0, 0);
		assertEquals(c1, log.changes(), "duplicato");
		log.clear();
		assertTrue(log.changes() != c1);
		assertEquals(0, log.size());
		assertFalse(log.isKnown(0, 0));
	}

	@Test
	void indexMatchesAMapOnRandomOperations() {
		Random rnd = new Random(4747);
		ChunkStateIndex idx = new ChunkStateIndex();
		Map<Long, Integer> ref = new HashMap<>();
		for (int op = 0; op < 200_000; op++) {
			int x = rnd.nextInt(120) - 60;
			int z = rnd.nextInt(120) - 60;
			long k = TrailChunkLog.pack(x, z);
			if (rnd.nextInt(3) == 0) {
				idx.remove(x, z);
				ref.remove(k);
			} else if (!ref.containsKey(k)) {
				int v = 1 + rnd.nextInt(3);
				idx.put(x, z, v);
				ref.put(k, v);
			}
			int qx = rnd.nextInt(140) - 70;
			int qz = rnd.nextInt(140) - 70;
			assertEquals(ref.getOrDefault(TrailChunkLog.pack(qx, qz), 0), idx.get(qx, qz));
			if (op % 50_000 == 0) {
				idx.clear();
				ref.clear();
			}
		}
		assertEquals(ref.size(), idx.size());
	}

	@Test
	void farCoordinatesAndNegativeChunks() {
		TrailChunkLog log = new TrailChunkLog(16);
		int[][] pts = {{-1, -1}, {0, -1}, {-1, 0}, {1_874_999, -1_874_999}, {-1_875_000, 1_875_000}, {15, 16}, {-16, -17}};
		for (int[] p : pts) {
			log.add(CellState.OLD, p[0], p[1]);
		}
		for (int[] p : pts) {
			assertEquals(CellState.OLD, log.typeAt(p[0], p[1]));
			assertEquals(p[0], TrailChunkLog.unpackX(TrailChunkLog.pack(p[0], p[1])));
			assertEquals(p[1], TrailChunkLog.unpackZ(TrailChunkLog.pack(p[0], p[1])));
		}
		assertNull(log.typeAt(0, 0));
	}
}
