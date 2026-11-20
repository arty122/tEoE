package com.teoe.map.storage;

/**
 * Opzioni dello storage.
 *
 * @param writeCacheTiles numero di tile oltre il quale le pagine di scrittura pulite vengono rilasciate (LRU);
 *                        i tile dirty, in caricamento o in scrittura restano comunque in RAM
 * @param syncLoads       {@code true} solo nei test: un tile non in RAM viene letto dal disco subito, sul thread
 *                        chiamante; {@code false} in gioco: viene creato vuoto e unito ai dati su disco in modo
 *                        asincrono (vedi {@link DimensionStore})
 */
public record StorageOptions(int writeCacheTiles, boolean syncLoads) {
	public static final StorageOptions DEFAULT = new StorageOptions(128, false);

	public StorageOptions {
		if (writeCacheTiles < 0) {
			throw new IllegalArgumentException("writeCacheTiles < 0");
		}
	}

	public static StorageOptions forTests() {
		return new StorageOptions(DEFAULT.writeCacheTiles, true);
	}
}
