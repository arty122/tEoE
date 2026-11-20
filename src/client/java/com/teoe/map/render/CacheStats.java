package com.teoe.map.render;

/**
 * Fotografia dello stato della cache dei tile, per il debug e i benchmark.
 *
 * @param dataTiles        snapshot nella cache dati
 * @param dataBytes        peso stimato della cache dati
 * @param dataBudgetBytes  budget della cache dati
 * @param textures         texture GPU allocate
 * @param textureBudget    budget delle texture
 * @param inFlight         caricamenti in corso (compresi quelli in attesa di upload)
 * @param pendingUploads   pixel pronti in attesa di upload
 * @param uploadsLastFrame upload eseguiti nell'ultimo {@code tickUploads}
 * @param loads            caricamenti avviati in totale (dallo storage o dalla cache dati)
 * @param uploads          upload eseguiti in totale
 * @param discarded        risultati scartati in totale (tile non più visibili, palette cambiata, cache svuotata)
 * @param evictions        texture espulse in totale per il budget
 * @param errors           letture fallite in totale
 */
public record CacheStats(int dataTiles, long dataBytes, long dataBudgetBytes, int textures, int textureBudget,
		int inFlight, int pendingUploads, int uploadsLastFrame, long loads, long uploads, long discarded, long evictions,
		long errors) {

	/** true se entrambe le cache sono entro il budget. */
	public boolean withinBudget() {
		return dataBytes <= dataBudgetBytes && textures <= textureBudget;
	}

	/** Riga breve per log e HUD. */
	public String describe() {
		return String.format("dati %d tile %.1f/%d MB | texture %d/%d | in volo %d (upload %d, ultimo frame %d) | "
						+ "load %d, upload %d, scartati %d, espulse %d, errori %d",
				dataTiles, dataBytes / 1048576.0, dataBudgetBytes >> 20, textures, textureBudget, inFlight,
				pendingUploads, uploadsLastFrame, loads, uploads, discarded, evictions, errors);
	}
}
