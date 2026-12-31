package com.teoe.map.storage;

import com.teoe.map.core.TileKey;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * I tile L0 di una cartella letti senza uno store (WP-157): per una dimensione custom non aperta, di cui può non
 * essere noto l'id che serve a {@link MapStorage}. Sola lettura: un file illeggibile vale vuoto e resta dov'è. Si può
 * usare da un thread qualsiasi tranne main e render, anche durante le scritture, che sono atomiche; vede solo quello che
 * è già su disco.
 */
public final class TileFiles {
	private TileFiles() {
	}

	/** {@code true} se {@code dir} è la cartella di una dimensione: ha un indice o dei tile L0. */
	public static boolean isDimension(Path dir) {
		return Files.isRegularFile(RegionIndex.path(dir)) || Files.isDirectory(dir.resolve("L0"));
	}

	/** I tile L0 della cartella, impacchettati come {@link DimensionStore#tilesL0()}; dai nomi dei file. */
	public static long[] tilesL0(Path dir) throws IOException {
		return RegionIndex.scanL0(dir);
	}

	/** Il tile, vuoto se manca o è illeggibile. */
	public static TileSnapshot read(Path dir, TileKey key) {
		byte[] data;
		try {
			data = TileFormat.read(dir, key);
		} catch (IOException e) {
			data = null;
		}
		return Snapshots.of(key, data);
	}
}
