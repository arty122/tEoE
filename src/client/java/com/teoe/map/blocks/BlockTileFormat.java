package com.teoe.map.blocks;

import com.teoe.map.storage.AtomicFiles;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import org.jetbrains.annotations.Nullable;

/**
 * File di un tile dei blocchi (WP-127): {@code blocks/B<livello>/<tileX>.<tileZ>.bin}. Header big-endian: magic
 * {@code "TEOB"}, {@code version} u8 = 1, {@code level} u8, {@code tileX} i32, {@code tileZ} i32; poi i 65.536 pixel
 * compressi con zlib. Indipendente dai tile {@code L0..L8} e dal loro {@code formatVersion}.
 */
final class BlockTileFormat {
	static final int MAGIC = 0x54454F42; // "TEOB"
	static final int VERSION = 1;
	static final int HEADER_BYTES = 4 + 1 + 1 + 4 + 4;

	private BlockTileFormat() {
	}

	static Path levelDir(Path dir, int level) {
		return dir.resolve("B" + level);
	}

	static Path path(Path dir, BlockTile.Key key) {
		return levelDir(dir, key.level()).resolve(key.x() + "." + key.z() + ".bin");
	}

	static void write(Path dir, BlockTile.Key key, byte[] pixels) throws IOException {
		AtomicFiles.write(path(dir, key), encode(key, pixels));
	}

	/**
	 * @return i pixel, oppure {@code null} se il file non esiste
	 * @throws IOException se il file non si legge o non è valido
	 */
	static byte @Nullable [] read(Path dir, BlockTile.Key key) throws IOException {
		byte[] file;
		try {
			file = Files.readAllBytes(path(dir, key));
		} catch (NoSuchFileException e) {
			return null;
		}
		return decode(key, file);
	}

	static byte[] encode(BlockTile.Key key, byte[] pixels) {
		if (pixels.length != BlockTile.BYTES) {
			throw new IllegalArgumentException("Tile dei blocchi di " + pixels.length + " byte");
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream(HEADER_BYTES + 16384);
		out.writeBytes(ByteBuffer.allocate(HEADER_BYTES)
				.putInt(MAGIC)
				.put((byte) VERSION)
				.put((byte) key.level())
				.putInt(key.x())
				.putInt(key.z())
				.array());
		Deflater deflater = new Deflater();
		try {
			deflater.setInput(pixels);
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

	static byte[] decode(BlockTile.Key key, byte[] file) throws IOException {
		if (file.length < HEADER_BYTES) {
			throw new IOException("File troppo corto (" + file.length + " B)");
		}
		ByteBuffer header = ByteBuffer.wrap(file, 0, HEADER_BYTES);
		int magic = header.getInt();
		int version = header.get() & 0xFF;
		int level = header.get() & 0xFF;
		int x = header.getInt();
		int z = header.getInt();
		if (magic != MAGIC) {
			throw new IOException("Magic non valido: 0x" + Integer.toHexString(magic));
		}
		if (version != VERSION) {
			throw new IOException("Versione del formato " + version + ", attesa " + VERSION);
		}
		if (level != key.level() || x != key.x() || z != key.z()) {
			throw new IOException("L'header indica il tile B" + level + " " + x + "," + z + ", atteso " + key);
		}
		// Un byte in più: se si riempie, il payload è più lungo del previsto.
		byte[] data = new byte[BlockTile.BYTES + 1];
		Inflater inflater = new Inflater();
		int n = 0;
		try {
			inflater.setInput(file, HEADER_BYTES, file.length - HEADER_BYTES);
			while (n < data.length && !inflater.finished()) {
				int r = inflater.inflate(data, n, data.length - n);
				if (r == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
					break;
				}
				n += r;
			}
			if (n != BlockTile.BYTES || !inflater.finished() || inflater.getRemaining() != 0) {
				throw new IOException("Payload di lunghezza errata o troncato");
			}
		} catch (DataFormatException e) {
			throw new IOException("Payload zlib non valido: " + e.getMessage());
		} finally {
			inflater.end();
		}
		return Arrays.copyOf(data, BlockTile.BYTES);
	}
}
