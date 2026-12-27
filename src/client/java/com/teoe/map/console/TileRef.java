package com.teoe.map.console;

import com.teoe.map.core.DimKey;
import com.teoe.map.core.TileKey;

/** Un tile di una dimensione. */
public record TileRef(DimKey dim, TileKey key) {
}
