package com.teoe.map.select;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.core.TileKey;
import com.teoe.map.lod.LodPyramid;
import com.teoe.map.pin.Pin;
import com.teoe.map.render.ChunkLayerStyle;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.storage.TestSnapshots;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Criterio del WP10, al lato massimo dal WP-46: esportare {@link ScreenshotPlan#MAX_PX} × {@link ScreenshotPlan#MAX_PX}
 * (32768²) al livello 0 non supera 100 MB di heap oltre la base. Il lato viene dalla costante, così il test segue il
 * limite se cambia. Gira con {@code ./gradlew heapTest} (anche dentro {@code build}), in una JVM con {@code -Xmx112m}:
 * se l'esportazione finisce lì, JUnit compreso, e il picco misurato resta sotto la soglia, l'heap aggiuntivo è sotto i
 * 100 MB. Dati densi in tutti i tile, overlay con due layer (il caso peggiore), uscita scartata. WP-81: con
 * {@value #PINS} pin (bandierine e icone di mod, Overworld e Nether) e {@value #CHECKPOINTS} checkpoint sopra.
 */
@Tag("heap")
class ScreenshotHeapTest {
	private static final int SIDE = ScreenshotPlan.MAX_PX;
	private static final int PINS = 6000;
	private static final int CHECKPOINTS = 2000;

	@Test
	void exportMaxPxSquaredFitsInSmallHeap() throws IOException {
		long maxHeap = Runtime.getRuntime().maxMemory();
		assumeTrue(maxHeap <= 128L << 20, "va lanciato con ./gradlew heapTest (-Xmx112m), qui maxMemory=" + maxHeap);

		byte[] l0 = new byte[LodPyramid.STATE_BYTES];
		for (int i = 0; i < LodPyramid.CELLS; i++) {
			int x = i & 255;
			int z = i >> 8;
			LodPyramid.setStateId(l0, i, 1 + ((x >> 3) + (z >> 4)) % 3);
		}
		ScreenshotPlan plan = ScreenshotPlan.of(new ChunkRect(0, 0, SIDE - 1, SIDE - 1), SIDE);
		assertNotNull(plan);
		assertEquals(0, plan.level());
		assertEquals(SIDE, plan.width());

		List<ScreenshotRenderer.Layer> layers = List.of(
				new ScreenshotRenderer.Layer(DimKey.NETHER, new ChunkLayerStyle(0.45f, 1f, DimTransform.SCALE),
						TestSnapshots.readOnlyStore(DimKey.NETHER, (TileKey k) -> l0)),
				new ScreenshotRenderer.Layer(DimKey.OVERWORLD, new ChunkLayerStyle(1f, 0.4f, 1),
						TestSnapshots.readOnlyStore(DimKey.OVERWORLD, (TileKey k) -> l0)));

		System.gc();
		long baseline = usedHeap();
		resetPeaks();
		long t0 = System.nanoTime();
		CountingStream out = new CountingStream();
		ScreenshotMarkers markers = markers(plan, layers);
		assertTrue(markers.size() > PINS, "marker: " + markers.size());
		ScreenshotRenderer r = new ScreenshotRenderer(plan, layers, ColorPalette.defaults(), null, markers);
		try (StreamingPngWriter w = new StreamingPngWriter(out, plan.width(), plan.height())) {
			for (int i = 0; i < r.strips(); i++) {
				r.renderStrip(i, w);
			}
		}
		long ms = (System.nanoTime() - t0) / 1_000_000;
		long peak = peakHeap();
		System.out.printf("Screenshot %d×%d: %d ms, PNG %.1f MB, heap max %d MB, base %d MB, picco %d MB%n", SIDE, SIDE,
				ms, out.count / 1e6, maxHeap >> 20, baseline >> 20, peak >> 20);
		assertTrue(out.count > 0);
		assertTrue(peak - baseline < 100L << 20, "picco oltre la base: " + ((peak - baseline) >> 20) + " MB");
	}

	/** Pin e checkpoint sparsi nell'area: un terzo del Nether (×8), un terzo con l'icona di una di 4 mod. */
	private static ScreenshotMarkers markers(ScreenshotPlan plan, List<ScreenshotRenderer.Layer> layers) {
		Random rnd = new Random(81);
		int blocks = SIDE * 16;
		List<Pin> pins = new ArrayList<>(PINS);
		for (int i = 0; i < PINS; i++) {
			boolean nether = i % 3 == 0;
			int range = nether ? blocks / 8 : blocks;
			String icon = i % 3 == 1 ? "mod:icon_" + (i % 4) : null;
			pins.add(new Pin(UUID.randomUUID(), nether ? DimKey.NETHER : DimKey.OVERWORLD, rnd.nextInt(range),
					rnd.nextInt(range), i, icon == null ? null : "mod", icon, null));
		}
		List<Checkpoint> checkpoints = new ArrayList<>(CHECKPOINTS);
		for (int i = 0; i < CHECKPOINTS; i++) {
			checkpoints.add(new Checkpoint(UUID.randomUUID(), "c" + i, 0xFF000000 | rnd.nextInt(8) * 0x203040,
					DimKey.OVERWORLD, rnd.nextInt(blocks), rnd.nextInt(blocks), i));
		}
		Map<String, int[]> icons = new HashMap<>();
		for (int m = 0; m < 4; m++) {
			icons.put("mod:icon_" + m, ScreenshotMarkersTest.flag());
		}
		return ScreenshotMarkers.of(plan, ChunkShape.rect(plan.area()), ScreenshotMarkers.scaleShifts(layers), pins,
				checkpoints, new MarkerSprites(ScreenshotMarkersTest.flag(), icons));
	}

	private static long usedHeap() {
		long sum = 0;
		for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
			if (p.getType() == MemoryType.HEAP) {
				sum += p.getUsage().getUsed();
			}
		}
		return sum;
	}

	private static void resetPeaks() {
		for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
			p.resetPeakUsage();
		}
	}

	private static long peakHeap() {
		long sum = 0;
		for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
			if (p.getType() == MemoryType.HEAP) {
				sum += p.getPeakUsage().getUsed();
			}
		}
		return sum;
	}

	private static final class CountingStream extends OutputStream {
		long count;

		@Override
		public void write(int b) {
			count++;
		}

		@Override
		public void write(byte[] b, int off, int len) {
			count += len;
		}
	}
}
