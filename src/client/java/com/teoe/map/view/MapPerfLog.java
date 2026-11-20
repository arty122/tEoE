package com.teoe.map.view;

import com.teoe.map.TeoeMapClient;

import java.util.Locale;

/**
 * Tempi della mappa per il benchmark delle viste ({@code -Dteoe_map.bench=true}, vedi {@link MapController}): intervallo
 * tra due frame e tempo CPU del disegno dei layer. Solo render thread.
 */
final class MapPerfLog {
	private long lastFrameAt;
	private int frames;
	private long frameSum;
	private long frameMax;
	private long mapSum;
	private long mapMax;
	private int level;

	void reset() {
		lastFrameAt = 0;
		frames = 0;
		frameSum = frameMax = mapSum = mapMax = 0;
	}

	/** Un frame della mappa: {@code mapNanos} è il tempo del disegno dei layer, {@code level} il livello scelto. */
	void frame(long mapNanos, int level) {
		long now = System.nanoTime();
		if (lastFrameAt != 0) {
			long dt = now - lastFrameAt;
			frames++;
			frameSum += dt;
			frameMax = Math.max(frameMax, dt);
			mapSum += mapNanos;
			mapMax = Math.max(mapMax, mapNanos);
		}
		lastFrameAt = now;
		this.level = level;
	}

	void logAndReset(MapView view, Camera cam) {
		if (frames > 0) {
			TeoeMapClient.LOGGER.info(String.format(Locale.ROOT,
					"Bench vista %s: %d frame, frametime medio %.2f ms (max %.2f), mappa CPU media %.3f ms (max %.3f),"
							+ " L%d, %.5f px/chunk",
					view == null ? "-" : view.id(), frames, frameSum / 1e6 / frames, frameMax / 1e6,
					mapSum / 1e6 / frames, mapMax / 1e6, level, cam.pixelsPerChunk()));
		}
		reset();
	}
}
