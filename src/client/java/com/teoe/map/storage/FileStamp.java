package com.teoe.map.storage;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.EnumSet;
import java.util.concurrent.TimeUnit;

/**
 * Dimensione e data di modifica di un file (WP-157): se sono le stesse di prima il file si considera lo stesso, senza
 * leggerlo. Vale anche per i file scritti da fuori. IO: mai su main o render thread.
 *
 * @param modifiedNanos nanosecondi epoch, con la precisione del file system
 */
public record FileStamp(long size, long modifiedNanos) {
	/** Il file adesso; {@code null} se manca o non si può leggere. */
	public static @Nullable FileStamp of(Path file) {
		try {
			return of(Files.readAttributes(file, BasicFileAttributes.class));
		} catch (IOException e) {
			return null;
		}
	}

	/**
	 * Tutti i file {@code <x>.<z>.bin} di {@code levelDir}, per tile impacchettato come
	 * {@link DimensionStore#tilesL0()}; vuoto se la cartella manca. In una passata sola: su Windows gli attributi arrivano
	 * con l'elenco della cartella, su Linux costano una {@code stat} per file.
	 */
	public static Long2ObjectMap<FileStamp> ofTiles(Path levelDir) throws IOException {
		Long2ObjectMap<FileStamp> out = new Long2ObjectOpenHashMap<>();
		if (!Files.isDirectory(levelDir)) {
			return out;
		}
		Files.walkFileTree(levelDir, EnumSet.of(FileVisitOption.FOLLOW_LINKS), 1, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
				String[] parts = file.getFileName().toString().split("\\.");
				if (attrs.isRegularFile() && parts.length == 3 && parts[2].equals("bin")) {
					try {
						out.put(LongHashSet.pack(Integer.parseInt(parts[0]), Integer.parseInt(parts[1])), of(attrs));
					} catch (NumberFormatException ignored) {
						// non è un nostro file
					}
				}
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFileFailed(Path file, IOException e) {
				return FileVisitResult.CONTINUE; // sparito intanto: resta fuori
			}
		});
		return out;
	}

	private static FileStamp of(BasicFileAttributes attrs) {
		return new FileStamp(attrs.size(), attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS));
	}
}
