package com.teoe.map.api;

/** Riceve le riconsiderazioni dei chunk ({@link ChunkApi#onReclassified}), sul main thread. Deve essere veloce. */
@FunctionalInterface
public interface ChunkReclassifiedListener {
	void onReclassified(ChunkReclassified event);
}
