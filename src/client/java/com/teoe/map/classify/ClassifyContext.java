package com.teoe.map.classify;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;

import net.minecraft.client.multiplayer.ClientLevel;

import java.util.concurrent.Executor;

/** Contesto di un pacchetto: il level che lo riceve, la sua dimensione, il worker e la destinazione dei report. */
public interface ClassifyContext {
	ClientLevel level();

	DimKey dim();

	/** Executor a un thread ({@code teoe-map-classify}), separato da quello di IO. */
	Executor worker();

	ClassificationSink sink();

	/**
	 * Main thread. Stato già registrato di un chunk di {@link #dim()}, solo dai dati in RAM (nessun IO): {@code EMPTY}
	 * se il tile non è in memoria.
	 */
	CellState stateAt(int cx, int cz);
}
