package com.teoe.map.storage;

import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Indice dei tile presenti di una dimensione (SPEC §5.2), tenuto in RAM.
 * <p>
 * Contiene i tile L0; quelli dei livelli superiori si ricavano ({@code tile >> L}) e sono mantenuti in insiemi
 * separati, aggiornati a ogni aggiunta. Su disco ({@value #FILE_NAME}): magic {@code "TEOI"}, {@code version} u8,
 * {@code count} i32, poi {@code count × (tileX i32, tileZ i32)} dei tile L0. Big-endian. Non thread-safe.
 */
final class RegionIndex {
	static final String FILE_NAME = "index.bin";
	static final int MAGIC = 0x54454F49; // "TEOI"
	static final int VERSION = 1;
	static final int HEADER_BYTES = 4 + 1 + 4;

	private static final Pattern TILE_FILE = Pattern.compile("(-?\\d+)\\.(-?\\d+)\\.bin");

	private final LongHashSet[] levels = new LongHashSet[Lod.MAX_LEVEL + 1];

	RegionIndex() {
		for (int l = 0; l <= Lod.MAX_LEVEL; l++) {
			levels[l] = new LongHashSet();
		}
	}

	/** Aggiunge un tile L0 e i suoi antenati. @return true se il tile L0 non c'era */
	boolean addL0(int x, int z) {
		if (!levels[0].add(LongHashSet.pack(x, z))) {
			return false;
		}
		// Se un antenato c'è già, ci sono anche tutti quelli sopra.
		for (int l = 1; l <= Lod.MAX_LEVEL; l++) {
			if (!levels[l].add(LongHashSet.pack(x >> l, z >> l))) {
				break;
			}
		}
		return true;
	}

	boolean contains(TileKey key) {
		return levels[key.level()].contains(LongHashSet.pack(key.x(), key.z()));
	}

	/** Numero di tile L0. */
	int size() {
		return levels[0].size();
	}

	/** I tile del livello {@code level}, impacchettati con {@link LongHashSet#pack}. */
	long[] keysAt(int level) {
		return levels[level].toArray();
	}

	static Path path(Path dimDir) {
		return dimDir.resolve(FILE_NAME);
	}

	static byte[] encode(long[] l0) {
		ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + l0.length * 8)
				.putInt(MAGIC)
				.put((byte) VERSION)
				.putInt(l0.length);
		for (long k : l0) {
			buf.putInt(LongHashSet.unpackX(k)).putInt(LongHashSet.unpackZ(k));
		}
		return buf.array();
	}

	static long[] decode(byte[] file) throws CorruptFileException {
		if (file.length < HEADER_BYTES) {
			throw new CorruptFileException("Indice troppo corto (" + file.length + " B)");
		}
		ByteBuffer buf = ByteBuffer.wrap(file);
		int magic = buf.getInt();
		int version = buf.get() & 0xFF;
		int count = buf.getInt();
		if (magic != MAGIC) {
			throw new CorruptFileException("Magic dell'indice non valido: 0x" + Integer.toHexString(magic));
		}
		if (version != VERSION) {
			throw new CorruptFileException("Versione dell'indice " + version + ", attesa " + VERSION);
		}
		if (count < 0 || (long) count * 8 != file.length - HEADER_BYTES) {
			throw new CorruptFileException("Indice di lunghezza errata (count " + count + ", " + file.length + " B)");
		}
		long[] out = new long[count];
		for (int i = 0; i < count; i++) {
			out[i] = LongHashSet.pack(buf.getInt(), buf.getInt());
		}
		return out;
	}

	/** @return i tile L0 dell'indice, oppure {@code null} se il file non esiste */
	static long[] read(Path dimDir) throws IOException {
		try {
			return decode(Files.readAllBytes(path(dimDir)));
		} catch (NoSuchFileException e) {
			return null;
		}
	}

	static void write(Path dimDir, long[] l0) throws IOException {
		AtomicFiles.write(path(dimDir), encode(l0));
	}

	/** Ricava i tile L0 dai nomi dei file in {@code L0/} (per un indice mancante o corrotto). */
	static long[] scanL0(Path dimDir) throws IOException {
		Path dir = dimDir.resolve("L0");
		LongHashSet found = new LongHashSet();
		if (Files.isDirectory(dir)) {
			try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.bin")) {
				for (Path f : files) {
					Matcher m = TILE_FILE.matcher(f.getFileName().toString());
					if (m.matches()) {
						try {
							found.add(LongHashSet.pack(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))));
						} catch (NumberFormatException ignored) {
							// nome fuori dal range di int: non è un nostro file
						}
					}
				}
			}
		}
		return found.toArray();
	}
}
