package com.teoe.map.importer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Database di prova per i test dell'import (WP-98), creati con {@code sqlite-jdbc} (solo nei test): stesso schema di
 * XaeroPlus ({@code ChunkHighlightDatabase}, versione 2) o quello vecchio (versione 1, tabella con rowid e indice).
 */
public final class TestDbs {
	private TestDbs() {
	}

	public static Connection connect(Path db) throws SQLException {
		return DriverManager.getConnection("jdbc:sqlite:" + db);
	}

	/** Crea {@code metadata} con la versione e le tabelle WITHOUT ROWID delle dimensioni (schema di XaeroPlus, v2). */
	public static void createV2(Connection c, int version, String... dims) throws SQLException {
		try (Statement s = c.createStatement()) {
			s.executeUpdate("CREATE TABLE IF NOT EXISTS metadata (id INTEGER PRIMARY KEY, version INTEGER)");
			s.executeUpdate("INSERT OR REPLACE INTO metadata (id, version) VALUES ('0', " + version + ")");
			for (String d : dims) {
				s.executeUpdate("CREATE TABLE IF NOT EXISTS \"" + d
						+ "\" (x INTEGER, z INTEGER, foundTime INTEGER, PRIMARY KEY (x, z)) WITHOUT ROWID");
			}
		}
	}

	/** Schema della versione 1: tabelle con rowid e indice unico {@code (x, z)}. */
	public static void createV1(Connection c, String... dims) throws SQLException {
		try (Statement s = c.createStatement()) {
			s.executeUpdate("CREATE TABLE metadata (id INTEGER PRIMARY KEY, version INTEGER)");
			s.executeUpdate("INSERT INTO metadata (id, version) VALUES (0, 1)");
			for (String d : dims) {
				s.executeUpdate("CREATE TABLE \"" + d + "\" (x INTEGER, z INTEGER, foundTime INTEGER)");
				s.executeUpdate("CREATE UNIQUE INDEX \"unique_xz_" + d + "\" ON \"" + d + "\" (x, z)");
			}
		}
	}

	/** Inserisce le coppie {@code (x, z)} (array {@code [x0, z0, x1, z1, ...]}) in una transazione. */
	public static void insert(Connection c, String dim, long... xz) throws SQLException {
		boolean auto = c.getAutoCommit();
		c.setAutoCommit(false);
		try (PreparedStatement ps = c.prepareStatement("INSERT OR IGNORE INTO \"" + dim
				+ "\" (x, z, foundTime) VALUES (?, ?, ?)")) {
			for (int i = 0; i < xz.length; i += 2) {
				ps.setLong(1, xz[i]);
				ps.setLong(2, xz[i + 1]);
				ps.setLong(3, 1_700_000_000_000L + i);
				ps.addBatch();
				if ((i & 0xFFFF) == 0) {
					ps.executeBatch();
				}
			}
			ps.executeBatch();
		}
		c.commit();
		c.setAutoCommit(auto);
	}

	/** Le righe {@code (x, z, foundTime)} della tabella in ordine di {@code (x, z)}, lette con {@code sqlite-jdbc}. */
	public static List<long[]> rows(Connection c, String dim) throws SQLException {
		List<long[]> out = new ArrayList<>();
		try (Statement s = c.createStatement();
				ResultSet rs = s.executeQuery("SELECT x, z, foundTime FROM \"" + dim + "\" ORDER BY x, z")) {
			while (rs.next()) {
				out.add(new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3)});
			}
		}
		return out;
	}

	/** SHA-256 di un file, o {@code "-"} se non c'è. */
	public static String hash(Path f) throws IOException {
		if (!Files.exists(f)) {
			return "-";
		}
		try (InputStream in = Files.newInputStream(f)) {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			byte[] buf = new byte[1 << 16];
			for (int n; (n = in.read(buf)) > 0; ) {
				md.update(buf, 0, n);
			}
			return HexFormat.of().formatHex(md.digest());
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
