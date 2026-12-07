package com.teoe.map.importer.sqlite;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.importer.TestDbs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Lettore SQLite del WP-98 contro {@code sqlite-jdbc} sugli stessi file: stesse righe nello stesso ordine, ricerche,
 * più livelli di b-tree, schema con overflow, WAL (commit, frame non committati, checksum sbagliato, header rotto),
 * file troncati e non SQLite. Il database letto non cambia mai.
 */
class SqliteFileTest {
	private static final String OW = "minecraft:overworld";

	@TempDir
	Path tmp;

	private static int root(SqliteFile f, String table) throws IOException {
		for (SqliteFile.SchemaEntry e : f.schema()) {
			if (e.name().equals(table)) {
				return e.rootPage();
			}
		}
		throw new AssertionError("tabella " + table + " non trovata");
	}

	/** Tutte le righe {@code (x, z, foundTime)} con il nostro lettore, in ordine. */
	private static List<long[]> readAll(Path db, String table) throws IOException {
		try (SqliteFile f = SqliteFile.open(db)) {
			return readAll(f, table);
		}
	}

	private static List<long[]> readAll(SqliteFile f, String table) throws IOException {
		List<long[]> out = new ArrayList<>();
		BTreeCursor c = new BTreeCursor(f, root(f, table));
		for (boolean ok = c.first(); ok; ok = c.next()) {
			Record r = c.record();
			out.add(new long[] {r.getLong(0), r.getLong(1), r.getLong(2)});
		}
		return out;
	}

	private static void assertSameRows(List<long[]> expected, List<long[]> actual) {
		assertEquals(expected.size(), actual.size(), "numero di righe");
		for (int i = 0; i < expected.size(); i++) {
			assertArrayEquals(expected.get(i), actual.get(i), "riga " + i);
		}
	}

	/** {@code n} coppie distinte casuali con coordinate negative e grandi (±1,9 milioni di chunk). */
	private static long[] randomXz(Random rnd, int n, int range) {
		long[] xz = new long[2 * n];
		for (int i = 0; i < n; i++) {
			xz[2 * i] = rnd.nextInt(2 * range + 1) - range;
			xz[2 * i + 1] = rnd.nextInt(2 * range + 1) - range;
		}
		return xz;
	}

	private Path newDb(String name, int pageSize) throws SQLException {
		Path db = tmp.resolve(name);
		try (Connection c = TestDbs.connect(db); Statement s = c.createStatement()) {
			s.execute("PRAGMA page_size = " + pageSize);
			TestDbs.createV2(c, 2, OW);
		}
		return db;
	}

	@Test
	void singleRow() throws Exception {
		Path db = newDb("one.db", 4096);
		try (Connection c = TestDbs.connect(db)) {
			TestDbs.insert(c, OW, -5, 7);
		}
		try (SqliteFile f = SqliteFile.open(db)) {
			BTreeCursor cur = new BTreeCursor(f, root(f, OW));
			assertTrue(cur.isIndex(), "le tabelle WITHOUT ROWID sono b-tree index");
			assertTrue(cur.first());
			assertEquals(-5, cur.record().getLong(0));
			assertEquals(7, cur.record().getLong(1));
			assertFalse(cur.next());
			assertTrue(cur.last());
			assertEquals(-5, cur.record().getLong(0));
			assertTrue(cur.seek(-6, 0));
			assertEquals(7, cur.record().getLong(1));
			assertTrue(cur.seek(-5, 7));
			assertFalse(cur.seek(-5, 8));
			assertFalse(cur.seek(100, Long.MIN_VALUE));
		}
	}

	@Test
	void emptyTable() throws Exception {
		Path db = newDb("empty.db", 4096);
		try (SqliteFile f = SqliteFile.open(db)) {
			BTreeCursor cur = new BTreeCursor(f, root(f, OW));
			assertFalse(cur.first());
			assertFalse(cur.last());
			assertFalse(cur.seek(0, 0));
		}
	}

	@Test
	void thousandsOfRowsSameAsJdbc() throws Exception {
		Path db = newDb("k.db", 4096);
		try (Connection c = TestDbs.connect(db)) {
			TestDbs.insert(c, OW, randomXz(new Random(1), 5000, 1_900_000));
			TestDbs.insert(c, OW, Integer.MIN_VALUE, Integer.MAX_VALUE, Long.MAX_VALUE, Long.MIN_VALUE, 0, 0, -1, -1);
			assertSameRows(TestDbs.rows(c, OW), readAll(db, OW));
		}
	}

	@Test
	void hundredsOfThousandsOfRowsOnManyLevels() throws Exception {
		Path db = newDb("big.db", 1024);
		List<long[]> expected;
		try (Connection c = TestDbs.connect(db)) {
			TestDbs.insert(c, OW, randomXz(new Random(2), 300_000, 1_900_000));
			expected = TestDbs.rows(c, OW);
		}
		try (SqliteFile f = SqliteFile.open(db)) {
			assertSameRows(expected, readAll(f, OW));
			BTreeCursor cur = new BTreeCursor(f, root(f, OW));
			assertTrue(cur.first());
			assertTrue(cur.depth() >= 3, "b-tree di almeno 3 livelli, è di " + cur.depth());
			assertTrue(cur.last());
			assertEquals(expected.getLast()[0], cur.record().getLong(0));
			assertEquals(expected.getLast()[1], cur.record().getLong(1));
		}
	}

	@Test
	void seekFindsTheFirstRowNotBeforeTheKey() throws Exception {
		Path db = newDb("seek.db", 1024);
		Random rnd = new Random(3);
		try (Connection c = TestDbs.connect(db)) {
			TestDbs.insert(c, OW, randomXz(rnd, 50_000, 3000));
			try (SqliteFile f = SqliteFile.open(db);
					PreparedStatement ps = c.prepareStatement("SELECT x, z FROM \"" + OW
							+ "\" WHERE x > ? OR (x = ? AND z >= ?) ORDER BY x, z LIMIT 2")) {
				BTreeCursor cur = new BTreeCursor(f, root(f, OW));
				for (int i = 0; i < 3000; i++) {
					long x = rnd.nextInt(6200) - 3100;
					long z = i % 7 == 0 ? Long.MIN_VALUE : rnd.nextInt(6200) - 3100;
					ps.setLong(1, x);
					ps.setLong(2, x);
					ps.setLong(3, z);
					try (ResultSet rs = ps.executeQuery()) {
						boolean found = cur.seek(x, z);
						assertEquals(rs.next(), found, "seek(" + x + ", " + z + ")");
						if (found) {
							assertEquals(rs.getLong(1), cur.record().getLong(0));
							assertEquals(rs.getLong(2), cur.record().getLong(1));
							// e il cursore continua in ordine
							boolean more = cur.next();
							assertEquals(rs.next(), more);
							if (more) {
								assertEquals(rs.getLong(1), cur.record().getLong(0));
								assertEquals(rs.getLong(2), cur.record().getLong(1));
							}
						}
					}
				}
			}
		}
	}

	@Test
	void schemaWithOverflowPages() throws Exception {
		Path db = newDb("schema.db", 1024);
		StringBuilder sql = new StringBuilder("CREATE TABLE big (");
		for (int i = 0; i < 400; i++) {
			sql.append(i == 0 ? "" : ", ").append("colonna_numero_").append(i).append(" INTEGER");
		}
		sql.append(")");
		String expectedSql;
		try (Connection c = TestDbs.connect(db); Statement s = c.createStatement()) {
			s.executeUpdate(sql.toString());
			try (ResultSet rs = s.executeQuery("SELECT sql FROM sqlite_master WHERE name = 'big'")) {
				rs.next();
				expectedSql = rs.getString(1);
			}
		}
		assertTrue(expectedSql.length() > 3 * 1024, "lo schema deve usare pagine di overflow");
		try (SqliteFile f = SqliteFile.open(db)) {
			SqliteFile.SchemaEntry big = f.schema().stream().filter(e -> e.name().equals("big")).findFirst().orElseThrow();
			assertEquals("table", big.type());
			assertEquals(expectedSql, big.sql());
			assertTrue(big.rootPage() > 1);
		}
	}

	/** Un database in WAL con una connessione aperta (niente checkpoint automatico: tutto resta nel WAL). */
	private static Connection openWal(Path db) throws SQLException {
		Connection c = TestDbs.connect(db);
		try (Statement s = c.createStatement()) {
			s.execute("PRAGMA page_size = 1024");
			s.execute("PRAGMA journal_mode = WAL");
			s.execute("PRAGMA wal_autocheckpoint = 0");
		}
		return c;
	}

	@Test
	void walCommittedTransactionsAreRead() throws Exception {
		Path db = tmp.resolve("wal.db");
		try (Connection c = openWal(db)) {
			TestDbs.createV2(c, 2, OW);
			TestDbs.insert(c, OW, randomXz(new Random(4), 20_000, 50_000));
			TestDbs.insert(c, OW, 1, 2, 3, 4);
			Path wal = db.resolveSibling("wal.db-wal");
			assertTrue(Files.size(wal) > 0, "le righe devono stare nel WAL");
			List<long[]> expected = TestDbs.rows(c, OW); // prima degli hash: anche una lettura di SQLite tocca -shm
			String dbHash = TestDbs.hash(db);
			String walHash = TestDbs.hash(wal);
			String shmHash = TestDbs.hash(db.resolveSibling("wal.db-shm"));
			try (SqliteFile f = SqliteFile.open(db)) {
				assertTrue(f.walPageCount() > 0);
				assertTrue(f.warnings().isEmpty(), f.warnings().toString());
				assertSameRows(expected, readAll(f, OW));
			}
			assertEquals(dbHash, TestDbs.hash(db), "il database non cambia");
			assertEquals(walHash, TestDbs.hash(wal), "il WAL non cambia");
			assertEquals(shmHash, TestDbs.hash(db.resolveSibling("wal.db-shm")), "-shm non cambia");
		}
	}

	/**
	 * Stato A (primo commit) e stato B (secondo commit, molte pagine): copie del file principale (uguale nei due stati,
	 * niente checkpoint) e del WAL di B.
	 */
	private record WalStates(List<long[]> rowsA, List<long[]> rowsB, byte[] mainB, byte[] walB, int pageSize) {
	}

	private WalStates walStates() throws Exception {
		Path db = tmp.resolve("states.db");
		try (Connection c = openWal(db)) {
			TestDbs.createV2(c, 2, OW);
			TestDbs.insert(c, OW, randomXz(new Random(5), 5_000, 50_000));
			List<long[]> a = TestDbs.rows(c, OW);
			TestDbs.insert(c, OW, randomXz(new Random(6), 5_000, 50_000));
			List<long[]> b = TestDbs.rows(c, OW);
			return new WalStates(a, b, Files.readAllBytes(db), Files.readAllBytes(db.resolveSibling("states.db-wal")),
					1024);
		}
	}

	private Path writeCopy(String name, byte[] main, byte[] wal) throws IOException {
		Path db = tmp.resolve(name);
		Files.write(db, main);
		Files.write(db.resolveSibling(name + "-wal"), wal);
		return db;
	}

	@Test
	void walUncommittedFramesAreIgnored() throws Exception {
		WalStates s = walStates();
		Path whole = writeCopy("whole.db", s.mainB(), s.walB());
		assertSameRows(s.rowsB(), readAll(whole, OW));
		// senza l'ultimo frame (il commit della seconda transazione) le sue pagine non valgono
		int frame = 24 + s.pageSize();
		byte[] truncated = java.util.Arrays.copyOf(s.walB(), s.walB().length - frame);
		Path cut = writeCopy("cut.db", s.mainB(), truncated);
		assertSameRows(s.rowsA(), readAll(cut, OW));
	}

	@Test
	void walFrameWithBadChecksumEndsTheLog() throws Exception {
		WalStates s = walStates();
		byte[] wal = s.walB().clone();
		int frame = 24 + s.pageSize();
		wal[wal.length - frame / 2] ^= 0x55; // dentro la pagina dell'ultimo frame
		Path db = writeCopy("bad.db", s.mainB(), wal);
		assertSameRows(s.rowsA(), readAll(db, OW));
	}

	@Test
	void unreadableWalIsIgnoredWithAWarning() throws Exception {
		WalStates s = walStates();
		byte[] wal = s.walB().clone();
		wal[0] = 0; // magic rotto
		Path db = writeCopy("nowal.db", s.mainB(), wal);
		try (SqliteFile f = SqliteFile.open(db)) {
			assertEquals(1, f.warnings().size(), f.warnings().toString());
			assertEquals(0, f.walPageCount());
		}
	}

	@Test
	void truncatedFileGivesAFormatError() throws Exception {
		Path db = newDb("trunc.db", 1024);
		try (Connection c = TestDbs.connect(db)) {
			TestDbs.insert(c, OW, randomXz(new Random(7), 20_000, 1_000_000));
		}
		try (var ch = Files.newByteChannel(db, StandardOpenOption.WRITE)) {
			ch.truncate(Files.size(db) / 2);
		}
		assertThrows(SqliteFormatException.class, () -> readAll(db, OW));
	}

	@Test
	void notSqliteFilesAreRejected() throws Exception {
		Path text = tmp.resolve("text.db");
		Files.writeString(text, "questo non è un database SQLite, ma è abbastanza lungo da avere un header di 100 byte "
				+ "............................................................");
		assertThrows(SqliteFormatException.class, () -> SqliteFile.open(text));
		Path empty = tmp.resolve("empty.db");
		Files.write(empty, new byte[0]);
		assertThrows(SqliteFormatException.class, () -> SqliteFile.open(empty));
		Path shortFile = tmp.resolve("short.db");
		Files.write(shortFile, new byte[10]);
		assertThrows(SqliteFormatException.class, () -> SqliteFile.open(shortFile));
	}

	@Test
	void varints() throws Exception {
		long[] values = {0, 1, 127, 128, 16383, 16384, 1L << 35, -1, Long.MIN_VALUE, Long.MAX_VALUE};
		for (long v : values) {
			byte[] enc = encodeVarint(v);
			assertEquals(v, Record.readVarint(enc, 0, enc.length), "varint " + v);
			assertEquals(enc.length, Record.varintLength(enc, 0, enc.length));
		}
		assertThrows(SqliteFormatException.class, () -> Record.readVarint(new byte[] {(byte) 0x81}, 0, 1));
	}

	/** Codifica di un varint di SQLite (come {@code sqlite3PutVarint}). */
	private static byte[] encodeVarint(long v) {
		if ((v & (0xffL << 56)) != 0) {
			byte[] p = new byte[9];
			p[8] = (byte) v;
			v >>>= 8;
			for (int i = 7; i >= 0; i--) {
				p[i] = (byte) ((v & 0x7f) | 0x80);
				v >>>= 7;
			}
			return p;
		}
		byte[] buf = new byte[10];
		int n = 0;
		do {
			buf[n++] = (byte) ((v & 0x7f) | 0x80);
			v >>>= 7;
		} while (v != 0);
		buf[0] &= 0x7f;
		byte[] out = new byte[n];
		for (int i = 0, j = n - 1; j >= 0; j--, i++) {
			out[i] = buf[j];
		}
		return out;
	}
}
