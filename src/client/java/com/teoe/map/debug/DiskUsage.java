package com.teoe.map.debug;

import com.teoe.map.core.Lod;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;

/**
 * Occupazione su disco di una dimensione (SPEC §5.2): file dei tile e byte per livello, indice e file {@code .corrupt}.
 * Java puro; legge solo i metadati dei file (da un thread che non sia il main o il render thread).
 *
 * @param files      numero di tile per livello ({@code L0/*.bin} … {@code L8/*.bin})
 * @param bytes      byte dei tile per livello
 * @param indexBytes dimensione di {@code index.bin} (0 se manca)
 * @param corrupt    file {@code *.corrupt} in tutte le cartelle dei livelli
 */
public record DiskUsage(long[] files, long[] bytes, long indexBytes, long corrupt) {
	public long totalFiles() {
		long n = 0;
		for (long f : files) {
			n += f;
		}
		return n;
	}

	public long totalBytes() {
		long n = indexBytes;
		for (long b : bytes) {
			n += b;
		}
		return n;
	}

	/** Scansione della cartella della dimensione ({@code <worldId>/<dimFolder>}); cartella mancante = tutto a zero. */
	public static DiskUsage scan(Path dimDir) throws IOException {
		long[] files = new long[Lod.MAX_LEVEL + 1];
		long[] bytes = new long[Lod.MAX_LEVEL + 1];
		long corrupt = 0;
		for (int l = 0; l <= Lod.MAX_LEVEL; l++) {
			Path dir = dimDir.resolve("L" + l);
			if (!Files.isDirectory(dir)) {
				continue;
			}
			try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
				for (Path f : stream) {
					String name = f.getFileName().toString();
					if (name.endsWith(".corrupt")) {
						corrupt++;
					} else if (name.endsWith(".bin")) {
						try {
							bytes[l] += Files.readAttributes(f, BasicFileAttributes.class).size();
							files[l]++;
						} catch (NoSuchFileException e) {
							// rinominato nel frattempo (scrittura atomica in corso)
						}
					}
				}
			}
		}
		long index = 0;
		try {
			index = Files.size(dimDir.resolve("index.bin"));
		} catch (NoSuchFileException e) {
			// nessun indice
		}
		return new DiskUsage(files, bytes, index, corrupt);
	}

	/** Una riga per livello con file e MB, più il totale. */
	public String describe() {
		StringBuilder sb = new StringBuilder();
		for (int l = 0; l <= Lod.MAX_LEVEL; l++) {
			if (files[l] > 0) {
				sb.append(String.format(Locale.ROOT, "L%d: %d tile, %s", l, files[l], mb(bytes[l]))).append('\n');
			}
		}
		sb.append(String.format(Locale.ROOT, "Totale: %d tile, %s (indice %s)", totalFiles(), mb(totalBytes()),
				mb(indexBytes)));
		if (corrupt > 0) {
			sb.append(String.format(Locale.ROOT, ", %d file .corrupt", corrupt));
		}
		return sb.toString();
	}

	static String mb(long bytes) {
		return bytes >= 1 << 20 ? String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
				: String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
	}
}
