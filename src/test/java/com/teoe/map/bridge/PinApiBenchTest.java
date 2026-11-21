package com.teoe.map.bridge;

import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.PinApi;
import com.teoe.map.api.PinRequest;
import com.teoe.map.pin.PinStore;
import com.teoe.map.storage.IoExecutor;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;

/**
 * Costo dell'API dei pin con {@value PinApi#MAX_PINS_PER_MOD} pin di una mod (WP-80), sulla facciata pura con
 * {@link FakeHost}: un {@code addAll} (come {@code /teoemap api pin fill}), lo stesso numero di {@code add} singoli di
 * fila, la prima lettura dell'indice dopo la modifica, {@code in(dim, area)} su aree di 32 × 32 chunk e
 * {@code removeAllOwn}. Migliore di {@value #RUNS} giri.
 * {@code @Tag("bench")}: {@code ./gradlew :1.21.11:benchTest --tests com.teoe.map.bridge.PinApiBenchTest}.
 */
@Tag("bench")
class PinApiBenchTest {
	static final int PINS = PinApi.MAX_PINS_PER_MOD;
	static final int RUNS = 10;
	static final int QUERIES = 1000;

	@TempDir
	Path root;

	@Test
	void apiCostWithTheMaximumNumberOfPins() throws Exception {
		Random rnd = new Random(80);
		List<PinRequest> requests = new ArrayList<>(PINS);
		for (int i = 0; i < PINS; i++) {
			requests.add(new PinRequest(MapDimension.OVERWORLD, rnd.nextInt(200_001) - 100_000,
					rnd.nextInt(200_001) - 100_000, i % 2 == 0 ? "mymod:textures/pin/portal.png" : null, "n" + i));
		}
		long addAll = Long.MAX_VALUE;
		long adds = Long.MAX_VALUE;
		long index = Long.MAX_VALUE;
		long query = Long.MAX_VALUE;
		long remove = Long.MAX_VALUE;
		long found = 0;
		try (IoExecutor io = new IoExecutor()) {
			for (int run = 0; run < RUNS; run++) {
				FakeHost host = new FakeHost(io, root.resolve("run" + run)).open();
				PinApi api = new TeoeMapApiImpl("mymod", new ApiRuntime(host)).pins();
				PinStore store = Objects.requireNonNull(host.pins);

				long s = System.nanoTime();
				api.addAll(requests);
				addAll = Math.min(addAll, System.nanoTime() - s);
				s = System.nanoTime();
				store.index();
				index = Math.min(index, System.nanoTime() - s);

				s = System.nanoTime();
				for (int i = 0; i < QUERIES; i++) {
					int cx = rnd.nextInt(12_500) - 6_250;
					int cz = rnd.nextInt(12_500) - 6_250;
					found += api.in(MapDimension.OVERWORLD, new ChunkArea(cx, cz, cx + 31, cz + 31)).size();
				}
				query = Math.min(query, System.nanoTime() - s);

				s = System.nanoTime();
				api.removeAllOwn();
				remove = Math.min(remove, System.nanoTime() - s);

				s = System.nanoTime();
				for (PinRequest r : requests) {
					api.add(r.dim(), r.x(), r.z(), r.icon(), r.label());
				}
				adds = Math.min(adds, System.nanoTime() - s);
				host.close();
			}
		}
		System.out.printf(Locale.ROOT, "[WP-80] %d pin: addAll %.2f ms, indice dopo %.2f ms, %d add singoli %.0f ms "
						+ "(%.1f µs l'uno), in(area 32×32) %.4f ms (trovati %d), removeAllOwn %.2f ms (migliori di %d)%n",
				PINS, addAll / 1e6, index / 1e6, PINS, adds / 1e6, adds / 1e3 / PINS, query / 1e6 / QUERIES, found,
				remove / 1e6, RUNS);
	}
}
