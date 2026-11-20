package com.teoe.map.storage;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;

import java.nio.file.Path;
import java.util.Random;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Micro-benchmark (escluso da {@code ./gradlew test}; si lancia con {@code ./gradlew bench}). */
@Tag("bench")
class StorageBenchTest {
	private static final int N = 1_000_000;
	/** Lato dell'area, in chunk, su cui sono sparsi i report (16×16 tile L0). */
	private static final int AREA = 4096;

	@TempDir
	Path tmp;

	@Test
	void reportInitialAverageUnderOneMicrosecond() {
		Random r = new Random(1234);
		int[] xs = new int[N];
		int[] zs = new int[N];
		CellState[] states = new CellState[N];
		CellState[] choices = {CellState.NEW, CellState.OLD, CellState.OLD_GEN};
		for (int i = 0; i < N; i++) {
			xs[i] = r.nextInt(AREA) - AREA / 2;
			zs[i] = r.nextInt(AREA) - AREA / 2;
			states[i] = choices[r.nextInt(3)];
		}
		try (IoExecutor io = new IoExecutor()) {
			int rounds = 5;
			double total = 0;
			for (int round = 0; round < rounds; round++) {
				// Modalità di gioco: niente IO sul thread chiamante; ogni giro su uno store nuovo.
				MapStorage storage = new MapStorage(tmp.resolve("r" + round), io, StorageOptions.DEFAULT);
				DimensionStore store = storage.dimension(DimKey.OVERWORLD);
				io.drain().join();
				long t0 = System.nanoTime();
				for (int i = 0; i < N; i++) {
					store.reportInitial(xs[i], zs[i], states[i]);
				}
				double ns = (System.nanoTime() - t0) / (double) N;
				System.out.printf("reportInitial, giro %d: %.1f ns/chiamata%n", round, ns);
				total += ns;
				io.drain().join(); // nessun flush: l'IO è escluso dalla misura
			}
			double avg = total / rounds; // compreso il primo giro, a freddo
			System.out.printf("Media: %.1f ns/chiamata%n", avg);
			assertTrue(avg < 1000, "media " + avg + " ns ≥ 1 µs");
		}
	}
}
