package com.teoe.map.style;

import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.MapView;

import net.minecraft.client.gui.Font;

import org.joml.Matrix3x2fStack;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Apertura della mappa e cambio vista (WP-153): la mappa si srotola dal centro e il nome della vista compare in alto per
 * un momento, tra due filetti. Non riceve click e non ritarda nulla. Solo render thread.
 */
public final class ViewTitle {
	private static final long UNROLL_NANOS = 220_000_000L;
	private static final long IN_NANOS = 140_000_000L;
	private static final long HOLD_NANOS = 750_000_000L;
	private static final long OUT_NANOS = 450_000_000L;
	private static final int SCALE = 2;
	/** Sotto questa alpha il testo non si disegna. */
	private static final int MIN_ALPHA = 8;
	private static final int LINE = 60;

	private @Nullable String viewId;
	private long shownAt;
	private long openedAt;

	/** La mappa si sta aprendo: al prossimo frame si srotola e compare il nome. */
	public void opened() {
		viewId = null;
		openedAt = System.nanoTime();
	}

	/**
	 * Quanta mappa si vede adesso.
	 *
	 * @return larghezza della parte srotolata in pixel, {@code w} se è tutta aperta
	 */
	public int unrolled(int w) {
		long t = System.nanoTime() - openedAt;
		if (!MapStyles.animated() || t >= UNROLL_NANOS) {
			return w;
		}
		return Math.clamp(Math.round(w * Ease.out(t / (float) UNROLL_NANOS)), 1, w);
	}

	/** I due bordi luminosi della parte srotolata, larga {@code open} su {@code w}. */
	public static void unrollEdges(GuiCanvas g, int open, int w, int h) {
		int x0 = (w - open) / 2;
		int x1 = x0 + open;
		g.fill(x0, 0, x0 + 1, h, MapTheme.accent());
		g.fill(x1 - 1, 0, x1, h, MapTheme.accent());
	}

	/** Il nome della vista, se è cambiata da poco. */
	public void render(GuiCanvas g, Font font, MapView view, int w, int h) {
		long now = System.nanoTime();
		if (!view.id().equals(viewId)) {
			viewId = view.id();
			shownAt = now;
		}
		float t = opacity(now - shownAt);
		int alpha = Math.round(t * 255);
		if (!MapStyles.animated() || alpha < MIN_ALPHA) {
			return;
		}
		String text = view.name().getString().toUpperCase(Locale.ROOT);
		int half = font.width(text) * SCALE / 2;
		int cx = w / 2;
		int y = h / 8;
		Matrix3x2fStack pose = g.pose();
		pose.pushMatrix();
		pose.translate(cx - half, y);
		pose.scale(SCALE, SCALE);
		g.drawString(font, text, 0, 0, MapTheme.alpha(MapTheme.TEXT, alpha), true);
		pose.popMatrix();
		// filetti che si allungano dal testo e sfumano verso l'esterno
		int len = Math.round(LINE * Ease.out((now - shownAt) / (float) (IN_NANOS * 3)));
		int mid = y + 4 * SCALE - 1;
		for (int i = 0; i < len; i++) {
			int argb = MapTheme.alpha(MapTheme.accent(), alpha * (LINE - i) / LINE);
			g.fill(cx + half + 8 + i, mid, cx + half + 9 + i, mid + 1, argb);
			g.fill(cx - half - 9 - i, mid, cx - half - 8 - i, mid + 1, argb);
		}
	}

	/** L'opacità del nome a {@code age} dalla comparsa: entra, resta, esce. */
	static float opacity(long age) {
		if (age < IN_NANOS) {
			return Math.max(0, age / (float) IN_NANOS);
		}
		return Math.clamp((IN_NANOS + HOLD_NANOS + OUT_NANOS - age) / (float) OUT_NANOS, 0f, 1f);
	}
}
