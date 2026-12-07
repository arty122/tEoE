package com.teoe.map.importer.sqlite;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Un record SQLite (formato dei file, §2.1 di <i>Database File Format</i>): header con la sua lunghezza in varint e un
 * tipo seriale in varint per colonna, poi i valori. Decodificatore riutilizzabile (nessuna allocazione per record):
 * {@link #parse} legge l'header e ricorda dove sta ogni valore, i getter leggono i valori dal buffer. Java puro.
 * <p>
 * Tipi seriali: 0 NULL, 1..6 interi big-endian con segno di 1, 2, 3, 4, 6, 8 byte, 7 reale, 8 e 9 le costanti 0 e 1,
 * pari ≥ 12 BLOB di {@code (n − 12) / 2} byte, dispari ≥ 13 testo di {@code (n − 13) / 2} byte.
 */
public final class Record {
	private static final int[] INT_BYTES = {0, 1, 2, 3, 4, 6, 8};

	private byte[] buf;
	private int count;
	private long[] types = new long[8];
	private int[] offsets = new int[8];

	/**
	 * Legge l'header del record in {@code buf[off, off + len)}.
	 *
	 * @throws SqliteFormatException se header o valori escono dal record
	 */
	public Record parse(byte[] buf, int off, int len) throws SqliteFormatException {
		this.buf = buf;
		int end = off + len;
		if (len <= 0 || end > buf.length) {
			throw new SqliteFormatException("record vuoto o fuori dalla pagina");
		}
		long headerSize = readVarint(buf, off, end);
		int p = off + varintLength(buf, off, end);
		if (headerSize < 1 || headerSize > len) {
			throw new SqliteFormatException("header del record non valido");
		}
		int headerEnd = off + (int) headerSize;
		int body = headerEnd;
		count = 0;
		while (p < headerEnd) {
			long type = readVarint(buf, p, headerEnd);
			p += varintLength(buf, p, headerEnd);
			if (count == types.length) {
				types = Arrays.copyOf(types, count * 2);
				offsets = Arrays.copyOf(offsets, count * 2);
			}
			types[count] = type;
			offsets[count] = body;
			long size = contentSize(type);
			if (size < 0 || body + size > end) {
				throw new SqliteFormatException("valore del record fuori dal record (tipo " + type + ")");
			}
			body += (int) size;
			count++;
		}
		return this;
	}

	public int columnCount() {
		return count;
	}

	public long serialType(int column) {
		return column < count ? types[column] : 0;
	}

	public boolean isNull(int column) {
		return serialType(column) == 0;
	}

	/** {@code true} se la colonna è un intero (tipi 1..6, 8, 9). */
	public boolean isInteger(int column) {
		long t = serialType(column);
		return t >= 1 && t <= 6 || t == 8 || t == 9;
	}

	/**
	 * Il valore intero della colonna.
	 *
	 * @throws SqliteFormatException se la colonna non è un intero
	 */
	public long getLong(int column) throws SqliteFormatException {
		long t = serialType(column);
		if (t == 8) {
			return 0;
		}
		if (t == 9) {
			return 1;
		}
		if (t < 1 || t > 6) {
			throw new SqliteFormatException("colonna " + column + " non intera (tipo " + t + ")");
		}
		int n = INT_BYTES[(int) t];
		int p = offsets[column];
		long v = buf[p]; // primo byte con il segno
		for (int i = 1; i < n; i++) {
			v = (v << 8) | (buf[p + i] & 0xFF);
		}
		return v;
	}

	/** Il testo UTF-8 della colonna; {@code null} se è NULL. */
	public String getText(int column) throws SqliteFormatException {
		long t = serialType(column);
		if (t == 0) {
			return null;
		}
		if (t < 13 || (t & 1) == 0) {
			throw new SqliteFormatException("colonna " + column + " non di testo (tipo " + t + ")");
		}
		return new String(buf, offsets[column], (int) ((t - 13) / 2), StandardCharsets.UTF_8);
	}

	/** Byte occupati nel corpo da un valore del tipo seriale; {@code -1} per i tipi riservati 10 e 11. */
	static long contentSize(long type) {
		if (type < 0) {
			return -1;
		}
		if (type <= 6) {
			return INT_BYTES[(int) type];
		}
		if (type == 7) {
			return 8;
		}
		if (type <= 9) {
			return 0;
		}
		if (type <= 11) {
			return -1;
		}
		return (type - 12) / 2;
	}

	// ------------------------------------------------------------------ varint

	/**
	 * Varint di SQLite in {@code b[off, end)}: da 1 a 9 byte big-endian, 7 bit per byte con il bit alto di
	 * continuazione, il nono byte con tutti gli 8 bit.
	 *
	 * @throws SqliteFormatException se il varint esce da {@code end}
	 */
	public static long readVarint(byte[] b, int off, int end) throws SqliteFormatException {
		long v = 0;
		for (int i = 0; i < 9; i++) {
			if (off + i >= end) {
				throw new SqliteFormatException("varint troncato");
			}
			int x = b[off + i] & 0xFF;
			if (i == 8) {
				return (v << 8) | x;
			}
			v = (v << 7) | (x & 0x7F);
			if ((x & 0x80) == 0) {
				return v;
			}
		}
		return v;
	}

	/** Lunghezza in byte del varint che comincia in {@code off} (al più 9; non controlla la fine oltre il nono). */
	public static int varintLength(byte[] b, int off, int end) throws SqliteFormatException {
		for (int i = 0; i < 8; i++) {
			if (off + i >= end) {
				throw new SqliteFormatException("varint troncato");
			}
			if ((b[off + i] & 0x80) == 0) {
				return i + 1;
			}
		}
		if (off + 8 >= end) {
			throw new SqliteFormatException("varint troncato");
		}
		return 9;
	}
}
