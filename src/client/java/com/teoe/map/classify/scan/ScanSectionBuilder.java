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
	/** Celle dei biomi di una sezione; l'indice di una cella è {@code (y << 4) | (z << 2) | x}. */
	public static final int BIOME_CELLS = 4 * 4 * 4;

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

	/** Come l'altro {@code build}, con il palette dei biomi a valore unico o globale (mai non compattato). */
	public ScanSection build(boolean nonEmpty, ScanSection.PaletteKind kind, int[] palette, int[] indexes,
			String[] biomePalette) {
		return build(nonEmpty, kind, palette, indexes, biomePalette, null);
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
	 * @param biomeIndexes indice del palette dei biomi per ognuna delle {@link #BIOME_CELLS} celle, solo per un palette
	 * lineare; {@code null} per il valore unico e il globale (WP-101: mai non compattati). Non viene trattenuto
	 */
	public ScanSection build(boolean nonEmpty, ScanSection.PaletteKind kind, int[] palette, int[] indexes,
			String[] biomePalette, int[] biomeIndexes) {
		boolean biomesUncompacted = biomeIndexes != null && biomesUncompacted(biomePalette.length, biomeIndexes);
		boolean checkBlocks = kind == ScanSection.PaletteKind.LINEAR || kind == ScanSection.PaletteKind.HASH;
		int size = palette == null ? states.size() : palette.length;
		if (indexes == null) {
			int state = size > 0 ? (palette == null ? 0 : palette[0]) : -1;
			boolean known = state >= 0 && state < states.size();
			// Tutte le posizioni sulla voce 0: compattato solo con una voce.
			return new ScanSection(nonEmpty, kind, palette, size, known ? new int[] {state} : new int[0],
					known ? new int[] {ScanSection.ALL_LAYERS} : new int[0], biomePalette, checkBlocks && size > 1,
					biomesUncompacted);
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
		// WP-101: compattato se e solo se gli indici in ordine di prima comparsa sono 0, 1, …, size − 1.
		boolean blocksUncompacted = checkBlocks && used != size;
		int distinct = 0;
		int stateCount = states.size();
		for (int j = 0; j < used; j++) {
			int index = usedIndexes[j];
			blocksUncompacted |= checkBlocks && index != j;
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
		return new ScanSection(nonEmpty, kind, palette, size, present, presentLayers, biomePalette,
				blocksUncompacted, biomesUncompacted);
	}

	/**
	 * Il palette dei biomi di {@code size} voci non è compattato (WP-101): gli indici delle celle, nell'ordine della
	 * prima comparsa, non sono esattamente {@code 0, 1, …, size − 1}. Gli indici fuori dal palette si ignorano.
	 */
	static boolean biomesUncompacted(int size, int[] biomeIndexes) {
		if (biomeIndexes.length < BIOME_CELLS) {
			throw new IllegalArgumentException("Servono " + BIOME_CELLS + " indici dei biomi, sono "
					+ biomeIndexes.length);
		}
		if (size > BIOME_CELLS) {
			return true; // più voci che celle: qualcuna è inutilizzata
		}
		long seen = 0;
		int next = 0;
		for (int i = 0; i < BIOME_CELLS; i++) {
			int index = biomeIndexes[i];
			if (index < 0 || index >= size || (seen & 1L << index) != 0) {
				continue;
			}
			if (index != next) {
				return true; // voce nuova fuori ordine
			}
			seen |= 1L << index;
			next++;
		}
		return next != size;
	}
}
