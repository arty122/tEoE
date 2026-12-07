package com.teoe.map.importer;

import com.teoe.map.core.Lod;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Copia di backup dei dati di tEoE prima di un import (WP-98). Java puro, solo thread di IO.
 * <p>
 * Per ogni cartella di dimensione che l'import toccherà copia {@code index.bin} e i tile di {@code L0..L8} in
 * {@code <worldRoot>/backup/pre-import-<yyyyMMdd-HHmmss>/<dimFolder>/}; gli altri file (registro del trail follower,
 * {@code .corrupt}, {@code .tmp}) no. Una dimensione senza dati di tEoE ha nel backup una cartella vuota: rimetterla al
 * suo posto ripristina la mappa vuota. Per ripristinare, a gioco chiuso, si sostituisce la cartella della dimensione
 * con quella del backup ({@code README.md}).
 * <p>
 * La copia procede a passi ({@link #step}) con una scadenza, così il thread di IO si alterna con gli altri task; i
 * file di un livello si elencano quando si arriva a quel livello. Va fatta dopo un flush della sessione (i tile in RAM
 * non sono nel backup).
 */
public final class ImportBackup {
	/** La sottocartella dei backup nella cartella del mondo. */
	public static final String FOLDER = "backup";
	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT);

	private final Path worldRoot;
	private final Path dir;
	private final List<String> dimFolders;
	private int dim;
	/** -1 = {@code index.bin}, 0..8 = {@code L0..L8}, 9 = dimensione finita. */
	private int level = -1;
	private List<Path> files;
	private int pos;
	private long filesCopied;
	private long bytesCopied;

	/**
	 * @param worldRoot  {@code teoe_map/<worldId>}
	 * @param dimFolders le cartelle delle dimensioni da copiare ({@code DimKey.folderName()})
	 * @param time       data e ora dell'import, per il nome della cartella
	 */
	public ImportBackup(Path worldRoot, List<String> dimFolders, LocalDateTime time) {
		this.worldRoot = worldRoot;
		this.dimFolders = List.copyOf(dimFolders);
		Path base = worldRoot.resolve(FOLDER).resolve("pre-import-" + STAMP.format(time));
		Path d = base;
		for (int n = 2; Files.exists(d); n++) {
			d = base.resolveSibling(base.getFileName() + "-" + n); // due import nello stesso secondo
		}
		this.dir = d;
	}

	/** La cartella del backup. */
	public Path dir() {
		return dir;
	}

	public long filesCopied() {
		return filesCopied;
	}

	public long bytesCopied() {
		return bytesCopied;
	}

	/**
	 * Copia file fino a {@code deadlineNanos} ({@link System#nanoTime()}, almeno un file).
	 *
	 * @return {@code true} quando il backup è finito
	 * @throws IOException errore di copia: il backup non è completo e l'import non deve partire
	 */
	public boolean step(long deadlineNanos) throws IOException {
		boolean first = true;
		while (dim < dimFolders.size()) {
			if (!first && System.nanoTime() >= deadlineNanos) {
				return false;
			}
			first = false;
			Path src = worldRoot.resolve(dimFolders.get(dim));
			Path dst = dir.resolve(dimFolders.get(dim));
			if (level == -1) {
				Files.createDirectories(dst);
				copy(src.resolve("index.bin"), dst.resolve("index.bin"));
				level = 0;
				files = null;
				continue;
			}
			if (level > Lod.MAX_LEVEL) {
				dim++;
				level = -1;
				continue;
			}
			Path levelDir = src.resolve("L" + level);
			if (files == null) {
				files = list(levelDir);
				pos = 0;
				if (!files.isEmpty()) {
					Files.createDirectories(dst.resolve("L" + level));
				}
			}
			if (pos < files.size()) {
				Path f = files.get(pos++);
				copy(f, dst.resolve("L" + level).resolve(f.getFileName().toString()));
				continue;
			}
			level++;
			files = null;
		}
		return true;
	}

	/** I tile di un livello ({@code <x>.<z>.bin}); vuota se la cartella non c'è. */
	private static List<Path> list(Path levelDir) throws IOException {
		List<Path> out = new ArrayList<>();
		if (!Files.isDirectory(levelDir)) {
			return out;
		}
		try (DirectoryStream<Path> ds = Files.newDirectoryStream(levelDir, "*.bin")) {
			for (Path p : ds) {
				if (Files.isRegularFile(p)) {
					out.add(p);
				}
			}
		}
		return out;
	}

	private void copy(Path src, Path dst) throws IOException {
		if (!Files.isRegularFile(src)) {
			return;
		}
		Files.copy(src, dst);
		filesCopied++;
		bytesCopied += Files.size(dst);
	}
}
