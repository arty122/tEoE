package com.teoe.map.importer.sqlite;

import java.io.IOException;

/**
 * Cursore su una b-tree di un {@link SqliteFile} (WP-98). Java puro, sola lettura.
 * <ul>
 *   <li><b>table</b> (pagine 5 interne e 13 foglie, come {@code sqlite_schema}): le righe stanno solo nelle foglie, in
 *       ordine di rowid; le celle interne sono solo divisori. Si scorrono con {@link #first()} e {@link #next()};</li>
 *   <li><b>index</b> (pagine 2 interne e 10 foglie, gli indici e le tabelle {@code WITHOUT ROWID}): è una b-tree vera,
 *       anche le celle interne sono record (ogni chiave compare una volta). L'ordine è quello della chiave:
 *       {@link #seek(long, long)} si posiziona sul primo record con le prime due colonne intere
 *       {@code ≥ (k0, k1)}, {@link #last()} sull'ultimo.</li>
 * </ul>
 * Il cursore tiene la pila delle pagine dalla radice al record attuale (pagina e indice della cella o del figlio).
 * Payload lunghi: la parte locale e le pagine di overflow, con le formule del formato dei file.
 * <p>
 * Una pagina che non è del tipo atteso, celle fuori dalla pagina o una b-tree troppo profonda danno
 * {@link SqliteFormatException}.
 */
public final class BTreeCursor {
	/** Profondità massima accettata (SQLite non supera 20). */
	private static final int MAX_DEPTH = 40;
	private static final int INDEX_INTERIOR = 2;
	private static final int TABLE_INTERIOR = 5;
	private static final int INDEX_LEAF = 10;
	private static final int TABLE_LEAF = 13;

	private final SqliteFile file;
	private final int root;
	private final boolean index;
	private final int usable;
	private final int[] pages = new int[MAX_DEPTH];
	private final int[] idx = new int[MAX_DEPTH];
	private final byte[][] data = new byte[MAX_DEPTH][];
	private int depth;
	private boolean valid;
	private final Record record = new Record();
	private final Record probe = new Record();
	private byte[] payload = new byte[256];

	/**
	 * @param rootPage la pagina radice (da {@code sqlite_schema}; 1 per lo schema)
	 * @throws SqliteFormatException se la radice non è una pagina di b-tree
	 */
	public BTreeCursor(SqliteFile file, int rootPage) throws IOException {
		this.file = file;
		this.root = rootPage;
		this.usable = file.usableSize();
		int type = type(file.page(rootPage), rootPage);
		this.index = type == INDEX_INTERIOR || type == INDEX_LEAF;
		if (!index && type != TABLE_INTERIOR && type != TABLE_LEAF) {
			throw new SqliteFormatException("pagina " + rootPage + " non è una b-tree (tipo " + type + ")");
		}
	}

	/** {@code true} per una b-tree index (indici e tabelle {@code WITHOUT ROWID}). */
	public boolean isIndex() {
		return index;
	}

	/** Pagine dalla radice al record attuale (1 = la radice è una foglia). */
	public int depth() {
		return depth;
	}

	/** {@code true} se il cursore è su un record. */
	public boolean valid() {
		return valid;
	}

	// ------------------------------------------------------------------ posizionamento

	/** Sul primo record; {@code false} se la b-tree è vuota. */
	public boolean first() throws IOException {
		try {
			depth = 0;
			push(root);
			return descendLeftmost();
		} catch (IndexOutOfBoundsException e) {
			throw corrupt(e);
		}
	}

	/**
	 * Solo b-tree index: sull'ultimo record; {@code false} se è vuota. Dopo {@code last()} il cursore non va avanti
	 * ({@link #next()} restituisce {@code false}).
	 */
	public boolean last() throws IOException {
		requireIndex();
		try {
			depth = 0;
			int pg = root;
			while (true) {
				push(pg);
				int top = depth - 1;
				byte[] p = data[top];
				int n = cellCount(p, pg);
				if (isLeaf(p, pg)) {
					idx[top] = n - 1;
					return valid = n > 0;
				}
				idx[top] = n;
				pg = child(p, pg, n);
			}
		} catch (IndexOutOfBoundsException e) {
			throw corrupt(e);
		}
	}

	/**
	 * Solo b-tree index: sul primo record con le prime due colonne {@code (c0, c1) ≥ (k0, k1)} (confronto tra interi);
	 * {@code false} se non c'è.
	 *
	 * @throws SqliteFormatException se una chiave confrontata non ha due colonne intere
	 */
	public boolean seek(long k0, long k1) throws IOException {
		requireIndex();
		try {
			depth = 0;
			int pg = root;
			while (true) {
				push(pg);
				int top = depth - 1;
				byte[] p = data[top];
				int n = cellCount(p, pg);
				int lo = 0;
				int hi = n;
				while (lo < hi) { // prima cella con chiave ≥ (k0, k1)
					int mid = (lo + hi) >>> 1;
					if (compareKey(p, pg, mid, k0, k1) < 0) {
						lo = mid + 1;
					} else {
						hi = mid;
					}
				}
				idx[top] = lo;
				if (isLeaf(p, pg)) {
					if (lo < n) {
						return valid = true;
					}
					return afterLeaf();
				}
				// Le chiavi ≥ (k0, k1) cominciano nel figlio lo o, se lì non ce ne sono, sono la cella lo stessa.
				pg = child(p, pg, lo);
			}
		} catch (IndexOutOfBoundsException e) {
			throw corrupt(e);
		}
	}

	/** Sul record successivo; {@code false} alla fine. */
	public boolean next() throws IOException {
		if (!valid) {
			return false;
		}
		try {
			int top = depth - 1;
			byte[] p = data[top];
			int pg = pages[top];
			if (isLeaf(p, pg)) {
				if (++idx[top] < cellCount(p, pg)) {
					return true;
				}
				return afterLeaf();
			}
			// Su una cella interna (solo index): il prossimo è il primo record del figlio a destra della cella.
			idx[top]++;
			push(child(p, pg, idx[top]));
			return descendLeftmost();
		} catch (IndexOutOfBoundsException e) {
			throw corrupt(e);
		}
	}

	/** Dalla pagina in cima alla pila (appena aggiunta) scende sempre a sinistra fino a una foglia. */
	private boolean descendLeftmost() throws IOException {
		while (true) {
			int top = depth - 1;
			byte[] p = data[top];
			int pg = pages[top];
			idx[top] = 0;
			if (isLeaf(p, pg)) {
				if (cellCount(p, pg) > 0) {
					return valid = true;
				}
				return afterLeaf();
			}
			push(child(p, pg, 0));
		}
	}

	/** Foglia finita: risale fino al prossimo record (la cella interna da cui si era scesi, o il figlio dopo). */
	private boolean afterLeaf() throws IOException {
		depth--;
		while (depth > 0) {
			int top = depth - 1;
			byte[] p = data[top];
			int pg = pages[top];
			int n = cellCount(p, pg);
			if (idx[top] < n) {
				if (index) {
					return valid = true; // la cella interna idx[top] è un record
				}
				idx[top]++;
				push(child(p, pg, idx[top]));
				return descendLeftmost();
			}
			depth--;
		}
		return valid = false;
	}

	private void push(int pg) throws IOException {
		if (depth == MAX_DEPTH) {
			throw new SqliteFormatException("b-tree troppo profonda (ciclo di pagine?)");
		}
		byte[] p = file.page(pg);
		int type = type(p, pg);
		boolean ok = index ? type == INDEX_INTERIOR || type == INDEX_LEAF : type == TABLE_INTERIOR || type == TABLE_LEAF;
		if (!ok) {
			throw new SqliteFormatException("pagina " + pg + " di tipo " + type + " in una b-tree "
					+ (index ? "index" : "table"));
		}
		pages[depth] = pg;
		data[depth] = p;
		idx[depth] = 0;
		depth++;
	}

	private void requireIndex() {
		if (!index) {
			throw new IllegalStateException("operazione solo per le b-tree index");
		}
	}

	// ------------------------------------------------------------------ record attuale

	/** Il record attuale (l'istanza è riusata: vale fino alla prossima chiamata). */
	public Record record() throws IOException {
		if (!valid) {
			throw new IllegalStateException("cursore non posizionato");
		}
		int top = depth - 1;
		try {
			return payloadRecord(data[top], pages[top], idx[top], record);
		} catch (IndexOutOfBoundsException e) {
			throw corrupt(e);
		}
	}

	/** Il rowid del record attuale (solo b-tree table). */
	public long rowid() throws IOException {
		if (!valid || index) {
			throw new IllegalStateException("rowid solo su una b-tree table posizionata");
		}
		int top = depth - 1;
		byte[] p = data[top];
		int c = cellOffset(p, pages[top], idx[top]);
		int len = Record.varintLength(p, c, p.length);
		return Record.readVarint(p, c + len, p.length);
	}

	private int compareKey(byte[] p, int pg, int cell, long k0, long k1) throws IOException {
		Record r = payloadRecord(p, pg, cell, probe);
		if (r.columnCount() < 2 || !r.isInteger(0) || !r.isInteger(1)) {
			throw new SqliteFormatException("chiave senza due colonne intere nella pagina " + pg);
		}
		int c = Long.compare(r.getLong(0), k0);
		return c != 0 ? c : Long.compare(r.getLong(1), k1);
	}

	/** Il record della cella {@code cell} della pagina, con le pagine di overflow se il payload non sta tutto lì. */
	private Record payloadRecord(byte[] p, int pg, int cell, Record into) throws IOException {
		int c = cellOffset(p, pg, cell);
		boolean leaf = isLeaf(p, pg);
		if (!index && !leaf) {
			throw new IllegalStateException("le celle interne di una b-tree table non hanno record");
		}
		int pos = leaf ? c : c + 4; // le celle interne delle index cominciano con il figlio sinistro
		long size = Record.readVarint(p, pos, p.length);
		pos += Record.varintLength(p, pos, p.length);
		if (!index) {
			pos += Record.varintLength(p, pos, p.length); // rowid
		}
		if (size < 0 || size > Integer.MAX_VALUE - 16) {
			throw new SqliteFormatException("payload non valido nella pagina " + pg);
		}
		int total = (int) size;
		int local = localSize(total);
		if (local == total) {
			if (pos + total > usable) {
				throw new SqliteFormatException("payload fuori dalla pagina " + pg);
			}
			return into.parse(p, pos, total);
		}
		if (payload.length < total) {
			payload = new byte[Math.max(total, payload.length * 2)];
		}
		System.arraycopy(p, pos, payload, 0, local);
		int next = SqliteFile.readInt(p, pos + local);
		int done = local;
		int guard = 0;
		while (done < total) {
			if (next == 0 || ++guard > file.pageCount()) {
				throw new SqliteFormatException("catena di overflow interrotta nella pagina " + pg);
			}
			byte[] o = file.page(next);
			int n = Math.min(total - done, usable - 4);
			System.arraycopy(o, 4, payload, done, n);
			done += n;
			next = SqliteFile.readInt(o, 0);
		}
		return into.parse(payload, 0, total);
	}

	/** Byte del payload che stanno nella cella (formule del formato dei file). */
	private int localSize(int total) {
		int maxLocal = index ? (usable - 12) * 64 / 255 - 23 : usable - 35;
		if (total <= maxLocal) {
			return total;
		}
		int minLocal = (usable - 12) * 32 / 255 - 23;
		int k = minLocal + (total - minLocal) % (usable - 4);
		return k <= maxLocal ? k : minLocal;
	}

	// ------------------------------------------------------------------ pagina

	private static int headerOffset(int pg) {
		return pg == 1 ? SqliteFile.HEADER_SIZE : 0;
	}

	private static int type(byte[] p, int pg) {
		return p[headerOffset(pg)] & 0xFF;
	}

	private static boolean isLeaf(byte[] p, int pg) {
		int t = type(p, pg);
		return t == INDEX_LEAF || t == TABLE_LEAF;
	}

	private static int cellCount(byte[] p, int pg) {
		return SqliteFile.readShort(p, headerOffset(pg) + 3);
	}

	private int cellOffset(byte[] p, int pg, int cell) throws SqliteFormatException {
		int h = headerOffset(pg);
		int ptr = h + (isLeaf(p, pg) ? 8 : 12) + 2 * cell;
		int off = SqliteFile.readShort(p, ptr);
		if (off < h || off >= usable) {
			throw new SqliteFormatException("cella " + cell + " fuori dalla pagina " + pg);
		}
		return off;
	}

	/** Il figlio {@code i} di una pagina interna: il sinistro della cella {@code i}, o quello più a destra per n. */
	private int child(byte[] p, int pg, int i) throws SqliteFormatException {
		int n = cellCount(p, pg);
		int h = headerOffset(pg);
		int c = i < n ? SqliteFile.readInt(p, cellOffset(p, pg, i)) : SqliteFile.readInt(p, h + 8);
		if (c < 1 || c == pg) {
			throw new SqliteFormatException("figlio non valido nella pagina " + pg);
		}
		return c;
	}

	private static SqliteFormatException corrupt(IndexOutOfBoundsException e) {
		return new SqliteFormatException("pagina malformata (" + e.getMessage() + ")");
	}
}
