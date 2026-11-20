package com.teoe.map.classify.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ScanTimingsTest {
	@Test
	void reportEveryWindowWithStatistics() {
		ScanTimings timings = new ScanTimings();
		timings.recordWorker(300_000);
		timings.recordWorker(500_000);
		for (int i = 1; i < ScanTimings.WINDOW; i++) {
			assertNull(timings.recordMain(i * 1000L));
		}
		ScanTimings.Report report = timings.recordMain(ScanTimings.WINDOW * 1000L);
		assertNotNull(report);
		assertEquals(256, report.chunks());
		assertEquals(128_500, report.mainMean(), 1e-9);
		assertEquals(128_000, report.mainMedian());
		assertEquals(254_000, report.mainP99());
		assertEquals(256_000, report.mainMax());
		assertEquals(128_500, report.mainTotalMean(), 1e-9);
		assertEquals(2, report.workerChunks());
		assertEquals(400_000, report.workerMean(), 1e-9);
		assertTrue(report.format().startsWith("scan: 256 chunk"), report.format());

		for (int i = 1; i < ScanTimings.WINDOW; i++) {
			assertNull(timings.recordMain(10_000));
		}
		ScanTimings.Report second = timings.recordMain(10_000);
		assertEquals(512, second.chunks());
		assertEquals(10_000, second.mainMax(), "la finestra riparte da zero");
		assertEquals((128_500 + 10_000) / 2.0, second.mainTotalMean(), 1e-9);
	}

	@Test
	void workerMeanWithoutChunksIsZero() {
		ScanTimings timings = new ScanTimings();
		ScanTimings.Report report = null;
		for (int i = 0; i < ScanTimings.WINDOW; i++) {
			report = timings.recordMain(1);
		}
		assertEquals(0, report.workerChunks());
		assertEquals(0, report.workerMean(), 1e-9);
	}

	@Test
	void percentileNearestRank() {
		long[] sorted = {1, 2, 3, 4};
		assertEquals(2, ScanTimings.percentile(sorted, 0.5));
		assertEquals(4, ScanTimings.percentile(sorted, 0.99));
		assertEquals(1, ScanTimings.percentile(sorted, 0));
	}
}
