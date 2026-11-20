package com.teoe.map.classify.scan;

import java.util.Objects;

/**
 * Costruisce le {@link ScanSection} dagli indici del palette delle 4096 posizioni. Gli stati presenti si ricavano dagli
 * indici usati (un passaggio sugli interi, nessuna lettura di stati per posizione).
 * <p>
 * Non thread-safe: tiene array di lavoro riusati tra le sezioni, quindi un'istanza per thread (il worker).
 */
public final class ScanSectionBuilder {
	/** Posizioni di una sezione; l'indice di una posizione è {@code (y << 8) | (z << 4) | x}. */
	public static final int POSITIONS = 16 * 16 * 16;

	private final StateTable states;
	/** Per indice del palette: bit degli strati in cui è usato. Tutto a zero tra una sezione e l'altra. */
	private final int[] layersByIndex;
	/** Per stato: bit degli strati in cui è presente. Tutto a zero tra una sezione e l'altra. */
	private final int[] layersByState;
	private final int[] usedIndexes = new int[POSITIONS];
	private final int[] usedStates = new int[POSITIONS];

	public ScanSectionBuilder(StateTable states) {
		this.states = Objects.requireNonNull(states, "states");
		this.layersByIndex = new int[Math.max(states.size(), 256)];
		this.layersByState = new int[states.size()];
	}

	public StateTable states() {
		return states;
	}

	/**
	 * Descrizione della sezione.
	 *
	 * @param nonEmpty contatore della sezione diverso da zero
	 * @param kind tipo del palette dei blocchi
	 * @param palette stati delle voci in ordine; {@code null} per {@link ScanSection.PaletteKind#GLOBAL}. Non viene
	 * copiato
	 * @param indexes indice del palette per ognuna delle {@link #POSITIONS} posizioni; {@code null} = tutte la voce 0
	 * (palette a 0 bit). Non viene trattenuto. Un indice fuori dal palette non rende presente nulla
	 * @param biomePalette voci del palette dei biomi (non viene copiato)
	 */
	public ScanSection build(boolean nonEmpty, ScanSection.PaletteKind kind, int[] palette, int[] indexes,
			String[] biomePalette) {
		int size = palette == null ? states.size() : palette.length;
		if (indexes == null) {
			int state = size > 0 ? (palette == null ? 0 : palette[0]) : -1;
			boolean known = state >= 0 && state < states.size();
			return new ScanSection(nonEmpty, kind, palette, size, known ? new int[] {state} : new int[0],
					known ? new int[] {ScanSection.ALL_LAYERS} : new int[0], biomePalette);
		}
		if (indexes.length < POSITIONS) {
			throw new IllegalArgumentException("Servono " + POSITIONS + " indici, sono " + indexes.length);
		}
		int limit = Math.min(size, layersByIndex.length);
		int used = 0;
		for (int i = 0; i < POSITIONS; i++) {
			int index = indexes[i];
			if (index < 0 || index >= limit) {
				continue;
			}
			int layers = layersByIndex[index];
			if (layers == 0) {
				usedIndexes[used++] = index;
			}
			layersByIndex[index] = layers | 1 << (i >>> 8);
		}
		int distinct = 0;
		int stateCount = states.size();
		for (int j = 0; j < used; j++) {
			int index = usedIndexes[j];
			int layers = layersByIndex[index];
			layersByIndex[index] = 0;
			int state = palette == null ? index : palette[index];
			if (state < 0 || state >= stateCount) {
				continue;
			}
			int previous = layersByState[state];
			if (previous == 0) {
				usedStates[distinct++] = state;
			}
			layersByState[state] = previous | layers;
		}
		int[] present = new int[distinct];
		int[] presentLayers = new int[distinct];
		for (int j = 0; j < distinct; j++) {
			int state = usedStates[j];
			present[j] = state;
			presentLayers[j] = layersByState[state];
			layersByState[state] = 0;
		}
		return new ScanSection(nonEmpty, kind, palette, size, present, presentLayers, biomePalette);
	}
}
