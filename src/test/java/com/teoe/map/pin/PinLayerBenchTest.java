package com.teoe.map.pin;

import com.teoe.map.core.DimKey;
import com.teoe.map.debug.SyntheticPins;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Costo per frame dei pin sulla mappa (WP-79), senza Minecraft: 50.000 pin sintetici ({@link SyntheticPins}), il
 * calcolo di cosa disegnare ({@link PinDrawPlan#visible}) più l'hit-test del tooltip sotto il cursore a ogni frame,
 * nella vista Overworld (50.000 pin) e nell'overlay (25.000 in Overworld e 25.000 nel Nether ×8), con i pin sparsi
 * (±100.000 blocchi) o densi (±5.000 blocchi), a zoom vicino, medio, lontano e al massimo zoom-out. Schermo 1920 × 1080
 * con la GUI ×2 (960 × 540 px della GUI), pan di qualche pixel a ogni frame. Conta anche le bandierine disegnate (due
 * blit ciascuna, con l'ombra): il costo del disegno vero (GPU, invio dei quad) non si misura qui.
 * <p>
 * Misura a parte il primo frame dopo una modifica dello store: indice ({@link PinIndex#of}) e diradamento del livello.
 * {@code @Tag("bench")}: {@code ./gradlew :1.21.11:benchTest --tests com.teoe.map.pin.PinLayerBenchTest}.
 */
@Tag("bench")
class PinLayerBenchTest {
	static final int PINS = 50_000;
	static final int WIDTH = 960;
	static final int HEIGHT = 540;
	static final double GUI_SCALE = 2;
	static final int WARMUP = 200;
	static final int FRAMES = 1000;
	static final double[] ZOOMS = {8, 1, 0.25, 1 / 32.0, 0};
	static final String[] ZOOM_NAMES = {"vicino", "medio", "L-2", "lontano", "max zoom-out"};

	static final MapView OVERWORLD = new MapView("ow", Component.literal("OW"), DimKey.OVERWORLD, List.of());

	private static List<Pin> pins(boolean overlay, int radius) {
		if (!overlay) {
			return SyntheticPins.generate(DimKey.OVERWORLD, 0, 0, radius, PINS, 1, 0);
		}
		List<Pin> all = new ArrayList<>(SyntheticPins.generate(DimKey.OVERWORLD, 0, 0, radius, PINS / 2, 1, 0));
		all.addAll(SyntheticPins.generate(DimKey.NETHER, 0, 0, radius / 8, PINS / 2, 2, PINS));
		return all;
	}

	@Test
	void frameCost() {
		for (int radius : new int[] {100_000, 5_000}) {
			for (boolean overlay : new boolean[] {false, true}) {
				PinIndex index = PinIndex.of(pins(overlay, radius));
				Set<DimKey> dims = overlay ? Set.of(DimKey.OVERWORLD, DimKey.NETHER) : Set.of(DimKey.OVERWORLD);
				for (int z = 0; z < ZOOMS.length; z++) {
					run(index, dims, radius, overlay, z);
				}
			}
		}
	}

	private static void run(PinIndex index, Set<DimKey> dims, int radius, boolean overlay, int zoom) {
		PinDrawPlan plan = new PinDrawPlan(dims);
		Camera cam = new Camera();
		cam.setViewport(WIDTH, HEIGHT, GUI_SCALE);
		cam.setPixelsPerChunk(ZOOMS[zoom] == 0 ? cam.minPixelsPerChunk() : ZOOMS[zoom]);
		long[] nanos = new long[FRAMES];
		long sink = 0;
		int drawn = 0;
		for (int f = -WARMUP; f < FRAMES; f++) {
			double px = ((f & 15) - 8) * 3 / cam.pixelsPerChunk();
			cam.centerOn(px, px / 2);
			long s = System.nanoTime();
			List<PinDrawPlan.Placed> placed = plan.visible(index, OVERWORLD, cam);
			Pin hovered = plan.hitTest(index, OVERWORLD, cam, WIDTH / 2.0, HEIGHT / 2.0);
			long dt = System.nanoTime() - s;
			sink += placed.size() + (hovered == null ? 0 : 1);
			drawn = placed.size();
			if (f >= 0) {
				nanos[f] = dt;
			}
		}
		Arrays.sort(nanos);
		double mean = Arrays.stream(nanos).average().orElse(0) / 1e6;
		System.out.printf(Locale.ROOT,
				"[WP-79] %-7s %-6s %-12s: %7.4f ms/frame (mediana %.4f, p99 %.4f, max %.4f) | bandierine %5d (%d)%n",
				overlay ? "overlay" : "OW", radius > 10_000 ? "sparsi" : "densi", ZOOM_NAMES[zoom], mean,
				nanos[FRAMES / 2] / 1e6, nanos[FRAMES * 99 / 100] / 1e6, nanos[FRAMES - 1] / 1e6, drawn, sink & 1);
	}

	/** Il primo frame dopo una modifica: indice nuovo (lo costruisce {@link PinStore#index()}) e livello diradato. */
	@Test
	void firstFrameAfterAChange() {
		for (int radius : new int[] {100_000, 5_000}) {
			List<Pin> pins = pins(true, radius);
			Set<DimKey> dims = Set.of(DimKey.OVERWORLD, DimKey.NETHER);
			for (int zoom : new int[] {0, 3, 4}) {
				Camera cam = new Camera();
				cam.setViewport(WIDTH, HEIGHT, GUI_SCALE);
				cam.setPixelsPerChunk(ZOOMS[zoom] == 0 ? cam.minPixelsPerChunk() : ZOOMS[zoom]);
				cam.centerOn(0, 0);
				long bestIndex = Long.MAX_VALUE;
				long bestLevel = Long.MAX_VALUE;
				for (int run = 0; run < 20; run++) {
					long s = System.nanoTime();
					PinIndex index = PinIndex.of(pins);
					long t = System.nanoTime();
					new PinDrawPlan(dims).visible(index, OVERWORLD, cam);
					long e = System.nanoTime();
					bestIndex = Math.min(bestIndex, t - s);
					bestLevel = Math.min(bestLevel, e - t);
				}
				System.out.printf(Locale.ROOT, "[WP-79] primo frame dopo una modifica, overlay, %s, %s: indice %.2f ms,"
						+ " diradamento e frame %.2f ms (migliori di 20)%n", radius > 10_000 ? "sparsi" : "densi",
						ZOOM_NAMES[zoom], bestIndex / 1e6, bestLevel / 1e6);
			}
		}
	}
}
