package com.teoe.map.importer.sqlite;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Un file di database SQLite aperto in <b>sola lettura</b> (WP-98, import di XaeroPlus). Java puro, senza librerie:
 * header del file, pagine con una piccola cache LRU, WAL e {@code sqlite_schema}. Le b-tree si leggono con
 * {@link BTreeCursor}.
 * <p>
 * <b>Sola lettura:</b> il file si apre con {@link StandardOpenOption#READ} e basta; nessun lock, nessun checkpoint del
 * WAL, nessuna scrittura di {@code -shm}. Il database non cambia mai.
 * <p>
 * <b>WAL:</b> se accanto c'è {@code <nome>-wal}, all'apertura se ne leggono i frame fino all'ultimo commit valido (salt
 * uguali a quelli dell'header e checksum cumulativi corretti, come fa SQLite nel recupero del WAL): l'ultima versione di
 * ogni pagina scritta da una transazione completa sostituisce quella del file principale. Le pagine del WAL si tengono
 * in RAM (al più la grandezza del WAL, di solito pochi MB: SQLite lo riporta nel file al checkpoint), così quello che si
 * legge non cambia se intanto chi scrive fa un checkpoint. {@code -shm} non serve. Un WAL illeggibile o non valido si
 * ignora con un avviso ({@link #warnings()}) e si legge solo il file principale.
 * <p>
 * <b>Limite:</b> se un altro processo scrive sul database mentre lo si legge, un checkpoint può portare nel file
 * principale pagine più nuove dell'istantanea del WAL presa all'apertura: si possono perdere o vedere due volte le
 * righe toccate nel frattempo, o leggere una b-tree incoerente ({@link SqliteFormatException}).
 * <p>
 * Non thread-safe: un'istanza per thread (il thread di IO dell'import).
 */
public final class SqliteFile implements AutoCloseable {
	private static final byte[] MAGIC = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
	static final int HEADER_SIZE = 100;
	private static final int WAL_HEADER = 32;
	private static final int WAL_FRAME_HEADER = 24;
	private static final int WAL_MAGIC = 0x377f0682;
	private static final int WAL_VERSION = 3007000;
	/** Pagine nella cache LRU (pagine interne delle b-tree e foglie appena lette). */
	static final int CACHE_PAGES = 512;

	private final Path path;
	private final FileChannel channel;
	private final long fileSize;
	private final int pageSize;
	private final int usableSize;
	private final int pageCount;
	private final Map<Integer, byte[]> walPages;
	private final List<String> warnings;
	private final LinkedHashMap<Integer, byte[]> cache = new LinkedHashMap<>(64, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Integer, byte[]> eldest) {
			return size() > CACHE_PAGES;
		}
	};
	private long pagesRead;

	private SqliteFile(Path path, FileChannel channel, long fileSize, int pageSize, int usableSize, int pageCount,
			Map<Integer, byte[]> walPages, List<String> warnings) {
		this.path = path;
		this.channel = channel;
		this.fileSize = fileSize;
		this.pageSize = pageSize;
		this.usableSize = usableSize;
		this.pageCount = pageCount;
		this.walPages = walPages;
		this.warnings = warnings;
	}

	/**
	 * Apre {@code db} in sola lettura, con il suo {@code -wal} se c'è.
	 *
	 * @throws SqliteFormatException se il file non è un database SQLite leggibile (header, codifica non UTF-8)
	 * @throws IOException           errori di lettura
	 */
	public static SqliteFile open(Path db) throws IOException {
		FileChannel ch = FileChannel.open(db, StandardOpenOption.READ);
		try {
			return open(db, ch);
		} catch (IOException | RuntimeException e) {
			ch.close();
			throw e;
		}
	}

	private static SqliteFile open(Path db, FileChannel ch) throws IOException {
		long size = ch.size();
		List<String> warnings = new ArrayList<>();
		int filePageSize = 0;
		if (size > 0) {
			if (size < HEADER_SIZE) {
				throw new SqliteFormatException("file troppo corto per un database SQLite");
			}
			byte[] header = new byte[HEADER_SIZE];
			readFully(ch, ByteBuffer.wrap(header), 0);
			checkHeader(header);
			filePageSize = headerPageSize(header);
		}
		Path walPath = db.resolveSibling(db.getFileName() + "-wal");
		Wal wal = Wal.EMPTY;
		if (Files.isRegularFile(walPath)) {
			try {
				wal = readWal(walPath, filePageSize);
			} catch (IOException e) {
				warnings.add("WAL illeggibile, si legge solo il file principale: " + e.getMessage());
			}
		}
		int pageSize = filePageSize != 0 ? filePageSize : wal.pageSize;
		if (pageSize == 0) {
			throw new SqliteFormatException("database vuoto");
		}
		// Header vero: dalla pagina 1 del WAL se c'è (può essere più nuova del file, o il file può essere vuoto).
		byte[] page1 = wal.pages.get(1);
		byte[] header;
		if (page1 != null) {
			header = Arrays.copyOf(page1, HEADER_SIZE);
			checkHeader(header);
			if (headerPageSize(header) != pageSize) {
				throw new SqliteFormatException("dimensione della pagina diversa tra file e WAL");
			}
		} else if (size == 0) {
			throw new SqliteFormatException("database vuoto");
		} else {
			header = new byte[HEADER_SIZE];
			readFully(ch, ByteBuffer.wrap(header), 0);
		}
		int reserved = header[20] & 0xFF;
		int usable = pageSize - reserved;
		if (usable < 480) {
			throw new SqliteFormatException("spazio riservato per pagina non valido: " + reserved);
		}
		int pageCount;
		if (wal.dbSize > 0) {
			pageCount = wal.dbSize;
		} else {
			int inHeader = readInt(header, 28);
			boolean valid = inHeader > 0 && readInt(header, 24) == readInt(header, 92);
			pageCount = valid ? inHeader : (int) Math.min(Integer.MAX_VALUE, size / pageSize);
		}
		return new SqliteFile(db, ch, size, pageSize, usable, pageCount, wal.pages, warnings);
	}

	private static void checkHeader(byte[] h) throws SqliteFormatException {
		if (!Arrays.equals(h, 0, MAGIC.length, MAGIC, 0, MAGIC.length)) {
			throw new SqliteFormatException("non è un database SQLite");
		}
		if (headerPageSize(h) == 0) {
			throw new SqliteFormatException("dimensione della pagina non valida");
		}
		int readVersion = h[19] & 0xFF;
		if (readVersion != 1 && readVersion != 2) {
			throw new SqliteFormatException("versione di lettura del formato non supportata: " + readVersion);
		}
		int encoding = readInt(h, 56);
		if (encoding != 0 && encoding != 1) {
			throw new SqliteFormatException("codifica del testo non UTF-8 (" + encoding + ")");
		}
	}

	/** La dimensione della pagina dall'header (1 = 65536); 0 se non valida. */
	private static int headerPageSize(byte[] h) {
		int v = ((h[16] & 0xFF) << 8) | (h[17] & 0xFF);
		if (v == 1) {
			return 65536;
		}
		return v >= 512 && Integer.bitCount(v) == 1 ? v : 0;
	}

	public Path path() {
		return path;
	}

	public int pageSize() {
		return pageSize;
	}

	/** Byte usabili di una pagina (dimensione meno lo spazio riservato). */
	public int usableSize() {
		return usableSize;
	}

	/** Pagine del database (dal commit del WAL, dall'header o dalla lunghezza del file). */
	public int pageCount() {
		return pageCount;
	}

	/** Pagine lette dal disco o dal WAL (le richieste soddisfatte dalla cache non contano). */
	public long pagesRead() {
		return pagesRead;
	}

	/** Pagine sostituite dal WAL. */
	public int walPageCount() {
		return walPages.size();
	}

	/** Avvisi dell'apertura (WAL ignorato). */
	public List<String> warnings() {
		return List.copyOf(warnings);
	}

	/**
	 * La pagina {@code pgno} (da 1). L'array è condiviso con la cache: non va modificato.
	 *
	 * @throws SqliteFormatException se la pagina non esiste
	 */
	public byte[] page(int pgno) throws IOException {
		if (pgno < 1 || pgno > pageCount) {
			throw new SqliteFormatException("pagina " + pgno + " fuori dal database (" + pageCount + " pagine)");
		}
		byte[] p = cache.get(pgno);
		if (p != null) {
			return p;
		}
		p = walPages.get(pgno);
		if (p == null) {
			long off = (long) (pgno - 1) * pageSize;
			if (off + pageSize > fileSize) {
				throw new SqliteFormatException("pagina " + pgno + " oltre la fine del file (file troncato?)");
			}
			p = new byte[pageSize];
			readFully(channel, ByteBuffer.wrap(p), off);
		}
		pagesRead++;
		cache.put(pgno, p);
		return p;
	}

	// ------------------------------------------------------------------ schema

	/** Una riga di {@code sqlite_schema}. {@code rootPage} è 0 per viste e trigger. */
	public record SchemaEntry(String type, String name, String tableName, int rootPage, String sql) {
	}

	/** Le righe di {@code sqlite_schema} (b-tree table con radice nella pagina 1). */
	public List<SchemaEntry> schema() throws IOException {
		List<SchemaEntry> out = new ArrayList<>();
		BTreeCursor c = new BTreeCursor(this, 1);
		for (boolean ok = c.first(); ok; ok = c.next()) {
			Record r = c.record();
			if (r.columnCount() < 5) {
				throw new SqliteFormatException("riga di sqlite_schema con " + r.columnCount() + " colonne");
			}
			long root = r.isInteger(3) ? r.getLong(3) : 0;
			if (root < 0 || root > pageCount) {
				throw new SqliteFormatException("rootpage non valida in sqlite_schema: " + root);
			}
			out.add(new SchemaEntry(r.getText(0), r.getText(1), r.getText(2), (int) root, r.getText(4)));
		}
		return out;
	}

	@Override
	public void close() throws IOException {
		cache.clear();
		channel.close();
	}

	// ------------------------------------------------------------------ WAL

	/** Le pagine committate del WAL, la dimensione della pagina e il numero di pagine dopo l'ultimo commit. */
	private record Wal(Map<Integer, byte[]> pages, int pageSize, int dbSize) {
		static final Wal EMPTY = new Wal(Map.of(), 0, 0);
	}

	/**
	 * Legge i frame del WAL fino all'ultimo commit valido. Un frame con salt diversi o checksum sbagliato chiude il WAL
	 * (è il resto di una generazione precedente o una transazione interrotta): non è un errore.
	 *
	 * @param dbPageSize la dimensione della pagina del file principale, 0 se il file è vuoto
	 * @throws IOException se l'header del WAL non è valido o il file non si legge
	 */
	private static Wal readWal(Path walPath, int dbPageSize) throws IOException {
		try (FileChannel ch = FileChannel.open(walPath, StandardOpenOption.READ)) {
			long size = ch.size();
			if (size < WAL_HEADER) {
				return Wal.EMPTY; // WAL vuoto (dopo un checkpoint completo): normale
			}
			byte[] h = new byte[WAL_HEADER];
			readFully(ch, ByteBuffer.wrap(h), 0);
			int magic = readInt(h, 0);
			if ((magic & ~1) != WAL_MAGIC) {
				throw new SqliteFormatException("magic del WAL non valido");
			}
			boolean bigEndian = (magic & 1) != 0;
			if (readInt(h, 4) != WAL_VERSION) {
				throw new SqliteFormatException("versione del WAL non supportata: " + readInt(h, 4));
			}
			int pageSize = readInt(h, 8);
			if (pageSize < 512 || pageSize > 65536 || Integer.bitCount(pageSize) != 1) {
				throw new SqliteFormatException("dimensione della pagina del WAL non valida: " + pageSize);
			}
			if (dbPageSize != 0 && pageSize != dbPageSize) {
				throw new SqliteFormatException("dimensione della pagina del WAL diversa da quella del database");
			}
			int salt1 = readInt(h, 16);
			int salt2 = readInt(h, 20);
			int[] sum = new int[2];
			checksum(h, 0, 24, bigEndian, sum);
			if (sum[0] != readInt(h, 24) || sum[1] != readInt(h, 28)) {
				return Wal.EMPTY; // header non valido: SQLite ignora il WAL
			}
			Map<Integer, byte[]> committed = new HashMap<>();
			Map<Integer, byte[]> pending = new HashMap<>();
			int dbSize = 0;
			byte[] fh = new byte[WAL_FRAME_HEADER];
			long frameSize = WAL_FRAME_HEADER + (long) pageSize;
			for (long off = WAL_HEADER; off + frameSize <= size; off += frameSize) {
				readFully(ch, ByteBuffer.wrap(fh), off);
				int pgno = readInt(fh, 0);
				int commit = readInt(fh, 4);
				if (pgno <= 0 || readInt(fh, 8) != salt1 || readInt(fh, 12) != salt2) {
					break;
				}
				byte[] page = new byte[pageSize];
				readFully(ch, ByteBuffer.wrap(page), off + WAL_FRAME_HEADER);
				checksum(fh, 0, 8, bigEndian, sum);
				checksum(page, 0, pageSize, bigEndian, sum);
				if (sum[0] != readInt(fh, 16) || sum[1] != readInt(fh, 20)) {
					break;
				}
				pending.put(pgno, page);
				if (commit != 0) {
					committed.putAll(pending);
					pending.clear();
					dbSize = commit;
				}
			}
			return committed.isEmpty() ? new Wal(Map.of(), pageSize, 0) : new Wal(committed, pageSize, dbSize);
		}
	}

	/** Checksum del WAL: somme di Fletcher a 32 bit su parole a coppie, continuando da {@code s}. */
	static void checksum(byte[] b, int off, int len, boolean bigEndian, int[] s) {
		int s0 = s[0];
		int s1 = s[1];
		for (int i = off; i < off + len; i += 8) {
			int x0 = bigEndian ? readInt(b, i) : Integer.reverseBytes(readInt(b, i));
			int x1 = bigEndian ? readInt(b, i + 4) : Integer.reverseBytes(readInt(b, i + 4));
			s0 += x0 + s1;
			s1 += x1 + s0;
		}
		s[0] = s0;
		s[1] = s1;
	}

	// ------------------------------------------------------------------ utilità

	static int readInt(byte[] b, int off) {
		return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16) | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
	}

	static int readShort(byte[] b, int off) {
		return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
	}

	private static void readFully(FileChannel ch, ByteBuffer buf, long pos) throws IOException {
		while (buf.hasRemaining()) {
			int n = ch.read(buf, pos + buf.position());
			if (n < 0) {
				throw new SqliteFormatException("fine del file inattesa");
			}
		}
	}
}
