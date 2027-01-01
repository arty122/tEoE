package com.teoe.map.storage;

import com.teoe.map.core.TileKey;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * I tile L0 di una cartella letti senza uno store (WP-157), per le statistiche: i file già scritti di una dimensione
 * aperta ({@link DimensionStore#isUnsaved}) e quelli di una custom non aperta, di cui può non essere noto l'id che serve a
 * {@link MapStorage}. Sola lettura. Si può usare da un thread qualsiasi tranne main e render, anche durante le scritture,
 * che sono atomiche; vede solo quello che è già su disco.
 */
public final class TileFiles {
	private TileFiles() {
	}

	/** {@code true} se {@code dir} è la cartella di una dimensione: ha un indice o dei tile L0. */
	public static boolean isDimension(Path dir) {
		return Files.isRegularFile(RegionIndex.path(dir)) || Files.isDirectory(l0(dir));
	}

	/** I tile L0 della cartella, impacchettati come {@link DimensionStore#tilesL0()}; dai nomi dei file. */
	public static long[] tilesL0(Path dir) throws IOException {
		return RegionIndex.scanL0(dir);
	}

	/** La cartella dei tile L0. */
	public static Path l0(Path dir) {
		return dir.resolve("L0");
	}

	/** Il file del tile, che può non esserci. */
	public static Path file(Path dir, TileKey key) {
		return TileFormat.path(dir, key);
	}

	/**
	 * Il tile, vuoto se il file non c'è.
	 *
	 * @throws IOException se il file è illeggibile o non valido; resta dov'è
	 */
	public static TileSnapshot read(Path dir, TileKey key) throws IOException {
		return Snapshots.of(key, TileFormat.read(dir, key));
	}
}
