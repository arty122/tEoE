package com.teoe.map.style;

import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.MapView;

/**
 * Lo stile in uso (WP-153): a ogni frame di mappa o minimappa mette in {@link MapTheme} la tavolozza della vista. Mappa e
 * minimappa non si vedono mai insieme, quindi la dissolvenza è una sola. Solo render thread.
 */
public final class MapStyles {
	private static final PaletteFade FADE = new PaletteFade();

	private MapStyles() {
	}

	/** Da chiamare all'inizio del frame, prima di disegnare qualunque cosa. */
	public static void beginFrame(MapView view) {
		MapTheme.use(FADE.update(Palette.of(TeoeMapConfig.get().mapStyle, view.spaceDim(), view.isOverlay()),
				animated(), System.nanoTime()));
	}

	/** {@code true} se si vedono le animazioni: opzione accesa e stile diverso dal classico. */
	public static boolean animated() {
		TeoeMapConfig c = TeoeMapConfig.get();
		return c.mapAnimations && c.mapStyle != MapStyle.CLASSIC;
	}
}
