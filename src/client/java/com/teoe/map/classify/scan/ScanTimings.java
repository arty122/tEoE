package com.teoe.map.classify.scan;

import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Tempi del classificatore per il log di debug: main thread per finestre di {@link #WINDOW} chunk (media, mediana,
 * p99, massimo) e in totale, worker in media dall'avvio.
 * <p>
 * {@link #recordMain} solo dal main thread; {@link #recordWorker} da qualunque thread.
 */
public final class ScanTimings {
	/** Chunk per finestra: un report ogni {@value} chunk. */
	public static final int WINDOW = 256;

	private final long[] window = new long[WINDOW];
	private int windowSize;
	private long mainTotalNanos;
	private long mainCount;
	private final AtomicLong workerTotalNanos = new AtomicLong();
	private final AtomicLong workerCount = new AtomicLong();

	/**
	 * Tempo del main thread per un pacchetto di chunk. Restituisce il report quando la finestra è piena (e la
	 * riapre), altrimenti {@code null}.
	 */
	public Report recordMain(long nanos) {
		window[windowSize++] = nanos;
		mainTotalNanos += nanos;
		mainCount++;
		if (windowSize < WINDOW) {
			return null;
		}
		long[] sorted = window.clone();
		windowSize = 0;
		Arrays.sort(sorted);
		long sum = 0;
		for (long v : sorted) {
			sum += v;
		}
		long workers = workerCount.get();
		return new Report(mainCount, (double) sum / WINDOW, percentile(sorted, 0.50), percentile(sorted, 0.99),
				sorted[WINDOW - 1], (double) mainTotalNanos / mainCount, workers,
				workers == 0 ? 0 : (double) workerTotalNanos.get() / workers);
	}

	/** Tempo del worker per un chunk (decodifica e analisi). */
	public void recordWorker(long nanos) {
		workerTotalNanos.addAndGet(nanos);
		workerCount.incrementAndGet();
	}

	/** Percentile con il metodo del rango più vicino su valori ordinati. */
	static long percentile(long[] sorted, double p) {
		int rank = (int) Math.ceil(p * sorted.length);
		return sorted[Math.max(0, Math.min(sorted.length, rank) - 1)];
	}

	/**
	 * Report di una finestra; tempi in nanosecondi.
	 *
	 * @param chunks pacchetti di chunk visti dal main thread dall'avvio
	 * @param workerChunks chunk analizzati dal worker dall'avvio
	 */
	public record Report(long chunks, double mainMean, long mainMedian, long mainP99, long mainMax,
			double mainTotalMean, long workerChunks, double workerMean) {
		/** Testo per il log, in microsecondi. */
		public String format() {
			return String.format(Locale.ROOT,
					"scan: %d chunk; main thread ultimi %d: media %.1f µs, mediana %.1f µs, p99 %.1f µs, max %.1f µs;"
							+ " media totale %.1f µs; worker: media %.1f µs su %d chunk",
					chunks, WINDOW, mainMean / 1e3, mainMedian / 1e3, mainP99 / 1e3, mainMax / 1e3,
					mainTotalMean / 1e3, workerMean / 1e3, workerChunks);
		}
	}
}
