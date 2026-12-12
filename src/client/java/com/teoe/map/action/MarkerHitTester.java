package com.teoe.map.action;

import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import org.jetbrains.annotations.Nullable;

/**
 * Il marker sotto il cursore, per {@link com.teoe.map.action.PointContext#checkpoint()}. Lo implementa un
 * {@link com.teoe.map.render.MapLayer} (il {@code CheckpointLayer} del WP09): al click destro si interrogano i layer
 * abilitati della vista che implementano questa interfaccia, dall'alto verso il basso, e vince il primo risultato non
 * {@code null}. Non serve registrarlo altrove. Un marker che non si disegna perché sta in un'area nascosta (WP-108) non
 * deve rispondere: niente tooltip né menu.
 */
public interface MarkerHitTester {
	/**
	 * Render thread.
	 *
	 * @param camera la camera della vista, con il viewport dell'ultimo frame
	 * @param guiX   posizione del cursore in pixel della GUI
	 * @param guiY   posizione del cursore in pixel della GUI
	 * @return il checkpoint sotto il cursore, o {@code null}
	 */
	@Nullable Checkpoint hitTest(MapView view, Camera camera, double guiX, double guiY);
}
