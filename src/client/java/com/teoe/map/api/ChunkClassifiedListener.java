package com.teoe.map.api;

/**
 * Riceve le classificazioni dei chunk ({@link ChunkApi#onClassified}), sul main thread. Arrivano migliaia di eventi al
 * secondo all'ingresso in un mondo: il listener deve essere veloce e spostare il lavoro pesante su un thread suo.
 */
@FunctionalInterface
public interface ChunkClassifiedListener {
	void onClassified(ChunkClassified event);
}
