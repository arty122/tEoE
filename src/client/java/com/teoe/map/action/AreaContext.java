package com.teoe.map.action;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.WorldId;
import com.teoe.map.view.MapView;

import java.util.Objects;

/**
 * Un'area selezionata sulla mappa ({@code Shift} + trascinamento).
 *
 * @param world            il server o mondo della sessione
 * @param view             la vista in cui è stata selezionata
 * @param rectInViewSpace  i chunk selezionati, nello spazio di {@code view.spaceDim()}
 */
public record AreaContext(WorldId world, MapView view, ChunkRect rectInViewSpace) implements ActionContext {
	public AreaContext {
		Objects.requireNonNull(world, "world");
		Objects.requireNonNull(view, "view");
		Objects.requireNonNull(rectInViewSpace, "rectInViewSpace");
	}
}
