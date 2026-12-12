package com.teoe.map.highway;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Una highway disegnata sulla mappa (WP-94): una spezzata di almeno due punti in coordinate di blocco, letta da
 * {@code config/teoe_map_highways.json} ({@link HighwayFile}). Le coordinate sono dell'Overworld se la highway vale
 * anche lì (nel Nether si disegnano ÷8, WP-109), altrimenti della dimensione in cui si disegna.
 *
 * @param name   nome libero, solo per chi legge il file ({@code null} se manca)
 * @param dims   dimensioni in cui si disegna; vuota = tutte
 * @param points vertici della spezzata, almeno due (in blocchi dell'Overworld se {@code appliesTo(OVERWORLD)})
 * @param color  colore ARGB della linea; {@code null} = quello della config ({@code highwayColor})
 */
public record Highway(@Nullable String name, List<DimKey> dims, List<BlockXZ> points, @Nullable Integer color) {
	public Highway {
		dims = List.copyOf(dims);
		points = List.copyOf(points);
		if (points.size() < 2) {
			throw new IllegalArgumentException("Una highway ha almeno due punti");
		}
	}

	/** {@code true} se la highway si disegna nelle viste di {@code dim}. */
	public boolean appliesTo(DimKey dim) {
		return dims.isEmpty() || dims.contains(Objects.requireNonNull(dim));
	}
}
