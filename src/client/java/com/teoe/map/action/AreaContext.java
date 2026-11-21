package com.teoe.map.action;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.WorldId;
import com.teoe.map.view.MapView;

import java.util.Objects;

/**
 * Un'area selezionata sulla mappa: {@code Shift} + trascinamento (rettangolo) o, dal WP-84, {@code Ctrl} + click
 * (poligono).
 *
 * @param world            il server o mondo della sessione
 * @param view             la vista in cui è stata selezionata
 * @param rectInViewSpace  il rettangolo che contiene l'area ({@code shape.bounds()}), nello spazio di
 *                         {@code view.spaceDim()}: per le azioni che guardano solo il rettangolo
 * @param shape            la forma dell'area (WP-84): un rettangolo uguale a {@code rectInViewSpace} o un poligono;
 *                         le azioni che non sanno usare il poligono non compaiono ({@link MapAction#supportsShape})
 */
public record AreaContext(WorldId world, MapView view, ChunkRect rectInViewSpace, ChunkShape shape)
		implements ActionContext {
	public AreaContext {
		Objects.requireNonNull(world, "world");
		Objects.requireNonNull(view, "view");
		Objects.requireNonNull(rectInViewSpace, "rectInViewSpace");
		Objects.requireNonNull(shape, "shape");
		if (!shape.bounds().equals(rectInViewSpace)) {
			throw new IllegalArgumentException("rectInViewSpace " + rectInViewSpace + " diverso da shape.bounds() "
					+ shape.bounds());
		}
	}

	/** Un'area rettangolare (la selezione con {@code Shift}). */
	public AreaContext(WorldId world, MapView view, ChunkRect rectInViewSpace) {
		this(world, view, rectInViewSpace, ChunkShape.rect(rectInViewSpace));
	}

	/** Un'area della forma {@code shape}, con {@code rectInViewSpace = shape.bounds()}. */
	public AreaContext(WorldId world, MapView view, ChunkShape shape) {
		this(world, view, shape.bounds(), shape);
	}
}
