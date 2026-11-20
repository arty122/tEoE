package com.teoe.map.render;

/**
 * Budget della cache dei tile (SPEC §7.2). La mappa usa {@link #DEFAULT} (WP-45: i budget non sono più opzioni della
 * config); i test e i benchmark ne creano altri e li cambiano a caldo con {@link TileTextureCache#setOptions}.
 *
 * @param dataBudgetBytes  budget della cache dati (snapshot dallo storage), in byte
 * @param textureBudget    numero massimo di texture 256×256 (256 KB di VRAM l'una)
 * @param uploadsPerFrame  upload di texture al massimo per frame
 * @param maxInFlight      caricamenti al massimo in corso (lettura + conversione + attesa dell'upload); le richieste
 *                         oltre il limite vengono ignorate e ripetute dal renderer al frame successivo
 */
public record TileCacheOptions(long dataBudgetBytes, int textureBudget, int uploadsPerFrame, int maxInFlight) {
	public static final TileCacheOptions DEFAULT = new TileCacheOptions(128L << 20, 256, 8, 16);

	public TileCacheOptions {
		if (dataBudgetBytes < 0 || textureBudget < 0 || uploadsPerFrame < 1 || maxInFlight < 1) {
			throw new IllegalArgumentException("Opzioni della cache non valide");
		}
	}
}
