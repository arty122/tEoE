package com.teoe.map.storage;

import com.teoe.map.core.TileKey;
import com.teoe.map.lod.LodPyramid;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * File di un tile (SPEC §5.2): {@code <dim>/L<level>/<tileX>.<tileZ>.bin}.
 * <p>
 * Header big-endian: magic {@code "TEOM"} (4 B), {@code formatVersion} u8 = 1, {@code level} u8, {@code tileX} i32,
 * {@code tileZ} i32; poi il payload compresso con Deflate (formato zlib, con checksum): i dati grezzi del tile nel
 * layout di {@link LodPyramid}.
 */
final class TileFormat {
	static final int MAGIC = 0x54454F4D; // "TEOM"
	static final int VERSION = 1;
	static final int HEADER_BYTES = 4 + 1 + 1 + 4 + 4;

	private TileFormat() {
	}

	static Path path(Path dimDir, TileKey key) {
		return dimDir.resolve("L" + key.level()).resolve(key.x() + "." + key.z() + ".bin");
	}

	/** Scrittura atomica del tile. */
	static void write(Path dimDir, TileKey key, byte[] data) throws IOException {
		AtomicFiles.write(path(dimDir, key), encode(key, data));
	}

	/**
	 * @return i dati grezzi del tile, oppure {@code null} se il file non esiste
	 * @throws CorruptFileException se il file non è valido
	 */
	static byte[] read(Path dimDir, TileKey key) throws IOException {
		byte[] file;
		try {
			file = Files.readAllBytes(path(dimDir, key));
		} catch (NoSuchFileException e) {
			return null;
		}
		return decode(key, file);
	}

	static byte[] encode(TileKey key, byte[] data) {
		if (data.length != LodPyramid.bytesFor(key.level())) {
			throw new IllegalArgumentException("Dati di " + data.length + " byte per un tile di livello " + key.level());
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream(HEADER_BYTES + 4096);
		out.writeBytes(ByteBuffer.allocate(HEADER_BYTES)
				.putInt(MAGIC)
				.put((byte) VERSION)
				.put((byte) key.level())
				.putInt(key.x())
				.putInt(key.z())
				.array());
		Deflater deflater = new Deflater();
		try {
			deflater.setInput(data);
			deflater.finish();
			byte[] buf = new byte[8192];
			while (!deflater.finished()) {
				out.write(buf, 0, deflater.deflate(buf));
			}
		} finally {
			deflater.end();
		}
		return out.toByteArray();
	}

	/**
	 * Gli id di stato in L0 non si controllano: quelli riservati (4..15) vengono da una versione successiva e si
	 * conservano (SPEC §4.1).
	 *
	 * @throws CorruptFileException se header, chiave o payload non sono validi
	 */
	static byte[] decode(TileKey key, byte[] file) throws CorruptFileException {
		if (file.length < HEADER_BYTES) {
			throw new CorruptFileException("File troppo corto (" + file.length + " B)");
		}
		ByteBuffer header = ByteBuffer.wrap(file, 0, HEADER_BYTES);
		int magic = header.getInt();
		int version = header.get() & 0xFF;
		int level = header.get() & 0xFF;
		int x = header.getInt();
		int z = header.getInt();
		if (magic != MAGIC) {
			throw new CorruptFileException("Magic non valido: 0x" + Integer.toHexString(magic));
		}
		if (version != VERSION) {
			throw new CorruptFileException("Versione del formato " + version + ", attesa " + VERSION);
		}
		if (level != key.level() || x != key.x() || z != key.z()) {
			throw new CorruptFileException("L'header indica il tile L" + level + " " + x + "," + z + ", atteso " + key);
		}
		byte[] data = new byte[LodPyramid.bytesFor(level)];
		Inflater inflater = new Inflater();
		try {
			inflater.setInput(file, HEADER_BYTES, file.length - HEADER_BYTES);
			int n = 0;
			while (n < data.length) {
				int r = inflater.inflate(data, n, data.length - n);
				if (r == 0 && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) {
					break;
				}
				n += r;
			}
			// Con il buffer pieno il trailer zlib può non essere ancora stato consumato: si chiede un byte in più,
			// che non deve esistere.
			if (n == data.length && !inflater.finished() && inflater.inflate(new byte[1]) != 0) {
				throw new CorruptFileException("Payload più lungo del previsto");
			}
			if (n != data.length || !inflater.finished() || inflater.getRemaining() != 0) {
				throw new CorruptFileException("Payload di lunghezza errata o troncato");
			}
		} catch (DataFormatException e) {
			throw new CorruptFileException("Payload Deflate non valido: " + e.getMessage());
		} finally {
			inflater.end();
		}
		return data;
	}
}
