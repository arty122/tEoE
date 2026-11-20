package com.teoe.map.select;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Writer PNG in streaming (SPEC §10), senza AWT: IHDR RGBA a 8 bit, IDAT compressi con {@link Deflater} riga per
 * riga, CRC di ogni chunk, IEND. Le righe arrivano in ordine dall'alto con {@link #writeRow}; la memoria usata è
 * proporzionale alla larghezza (una riga di byte e un buffer di uscita), non all'area.
 * <p>
 * Filtro di riga: {@link Filter#SUB} (default, comprime bene le corse dello stesso colore) oppure {@link Filter#NONE}.
 * Non thread-safe; prende possesso dello stream e lo chiude in {@link #close()}.
 */
public final class StreamingPngWriter implements Closeable {
	/** Filtro PNG applicato a ogni riga. */
	public enum Filter {
		NONE(0), SUB(1);

		final int type;

		Filter(int type) {
			this.type = type;
		}
	}

	/** Lato massimo ammesso dal formato (2^31 − 1); la larghezza è limitata anche dalla riga in un array. */
	public static final int MAX_WIDTH = (Integer.MAX_VALUE - 1) / 4;

	private static final byte[] SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
	private static final int IDAT_BUFFER = 64 * 1024;
	private static final byte[] IHDR = "IHDR".getBytes(StandardCharsets.US_ASCII);
	private static final byte[] IDAT = "IDAT".getBytes(StandardCharsets.US_ASCII);
	private static final byte[] IEND = "IEND".getBytes(StandardCharsets.US_ASCII);

	private final OutputStream out;
	private final int width;
	private final int height;
	private final Filter filter;
	private final Deflater deflater;
	private final byte[] row;
	private final byte[] idat = new byte[IDAT_BUFFER];
	private final CRC32 crc = new CRC32();
	private int idatLength;
	private int rowsWritten;
	private boolean closed;

	/** Come {@link #StreamingPngWriter(OutputStream, int, int, Filter, int)} con filtro Sub e compressione di default. */
	public StreamingPngWriter(OutputStream out, int width, int height) throws IOException {
		this(out, width, height, Filter.SUB, Deflater.DEFAULT_COMPRESSION);
	}

	/**
	 * Scrive subito firma e IHDR.
	 *
	 * @param level livello di {@link Deflater} (0..9 o {@link Deflater#DEFAULT_COMPRESSION})
	 */
	public StreamingPngWriter(OutputStream out, int width, int height, Filter filter, int level) throws IOException {
		if (width <= 0 || height <= 0 || width > MAX_WIDTH) {
			throw new IllegalArgumentException("Dimensioni PNG non valide: " + width + "×" + height);
		}
		this.out = out;
		this.width = width;
		this.height = height;
		this.filter = filter;
		this.row = new byte[1 + width * 4];
		this.deflater = new Deflater(level);
		try {
			out.write(SIGNATURE);
			byte[] ihdr = new byte[13];
			putInt(ihdr, 0, width);
			putInt(ihdr, 4, height);
			ihdr[8] = 8; // bit per canale
			ihdr[9] = 6; // RGBA
			// compressione 0 (deflate), filtri 0 (adattivi), nessun interlacciamento
			writeChunk(IHDR, ihdr, ihdr.length);
		} catch (IOException | RuntimeException e) {
			deflater.end();
			throw e;
		}
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	/** Righe scritte finora. */
	public int rowsWritten() {
		return rowsWritten;
	}

	/**
	 * Scrive la riga successiva: {@link #width()} pixel ARGB (non premoltiplicati) da {@code argb[offset]}.
	 *
	 * @throws IllegalStateException se le righe sono già tutte scritte o il writer è chiuso
	 */
	public void writeRow(int[] argb, int offset) throws IOException {
		if (closed || rowsWritten >= height) {
			throw new IllegalStateException(closed ? "Writer chiuso" : "Tutte le " + height + " righe sono già scritte");
		}
		if (offset < 0 || offset > argb.length - width) {
			throw new IndexOutOfBoundsException("Riga fuori dall'array: offset " + offset);
		}
		byte[] r = row;
		r[0] = (byte) filter.type;
		for (int i = 0, p = 1; i < width; i++, p += 4) {
			int c = argb[offset + i];
			r[p] = (byte) (c >>> 16);
			r[p + 1] = (byte) (c >>> 8);
			r[p + 2] = (byte) c;
			r[p + 3] = (byte) (c >>> 24);
		}
		if (filter == Filter.SUB) {
			// Da destra verso sinistra: ogni byte meno quello del pixel precedente (ancora non filtrato).
			for (int p = r.length - 1; p >= 5; p--) {
				r[p] = (byte) (r[p] - r[p - 4]);
			}
		}
		deflater.setInput(r);
		while (!deflater.needsInput()) {
			drain();
		}
		rowsWritten++;
	}

	/**
	 * Completa IDAT, scrive IEND e chiude lo stream. Se mancano righe lo stream si chiude comunque e si lancia
	 * {@link IllegalStateException} (il file è incompleto).
	 */
	@Override
	public void close() throws IOException {
		if (closed) {
			return;
		}
		closed = true;
		try (OutputStream o = out) {
			if (rowsWritten != height) {
				throw new IllegalStateException("PNG incompleto: " + rowsWritten + " righe su " + height);
			}
			deflater.finish();
			while (!deflater.finished()) {
				drain();
			}
			flushIdat();
			writeChunk(IEND, new byte[0], 0);
			o.flush();
		} finally {
			deflater.end();
		}
	}

	/** Comprime nel buffer IDAT; quando è pieno lo scrive come chunk. */
	private void drain() throws IOException {
		int n = deflater.deflate(idat, idatLength, idat.length - idatLength);
		idatLength += n;
		if (idatLength == idat.length) {
			flushIdat();
		}
	}

	private void flushIdat() throws IOException {
		if (idatLength > 0) {
			writeChunk(IDAT, idat, idatLength);
			idatLength = 0;
		}
	}

	private void writeChunk(byte[] type, byte[] data, int length) throws IOException {
		byte[] len = new byte[4];
		putInt(len, 0, length);
		out.write(len);
		out.write(type);
		out.write(data, 0, length);
		crc.reset();
		crc.update(type);
		crc.update(data, 0, length);
		byte[] c = new byte[4];
		putInt(c, 0, (int) crc.getValue());
		out.write(c);
	}

	private static void putInt(byte[] b, int off, int v) {
		b[off] = (byte) (v >>> 24);
		b[off + 1] = (byte) (v >>> 16);
		b[off + 2] = (byte) (v >>> 8);
		b[off + 3] = (byte) v;
	}
}
