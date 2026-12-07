package com.teoe.map.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.DimKey;
import com.teoe.map.importer.XaeroPlusSource.Database;
import com.teoe.map.importer.sqlite.SqliteFormatException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Cartelle e database di XaeroPlus (WP-98, WP-99): elenco, validazione, cartella del mondo attuale, versioni dello schema. */
class XaeroPlusSourceTest {
	@TempDir
	Path tmp;

	private void db(Path folder, Database db, int version) throws Exception {
		Files.createDirectories(folder);
		try (Connection c = TestDbs.connect(folder.resolve(db.fileName()))) {
			TestDbs.createV2(c, version, DimKey.OVERWORLD.id(), DimKey.NETHER.id(), "custom:dim");
			TestDbs.insert(c, DimKey.OVERWORLD.id(), 1, 2);
		}
	}

	@Test
	void listsOnlyFoldersWithDatabases() throws Exception {
		Path xaero = tmp.resolve(XaeroPlusSource.XAERO_FOLDER);
		db(xaero.resolve("Multiplayer_2b2t.org"), Database.PALETTE_NEW, 2);
		db(xaero.resolve("Multiplayer_2b2t.org"), Database.OLD_CHUNKS, 2);
		db(xaero.resolve("Nuovo mondo"), Database.OLD_BIOMES, 2);
		Files.createDirectories(xaero.resolve("Multiplayer_vuoto").resolve("null"));
		Files.writeString(xaero.resolve("Multiplayer_altro.db"), "un file, non una cartella");
		List<XaeroPlusSource.Folder> list = XaeroPlusSource.list(xaero);
		assertEquals(List.of("Multiplayer_2b2t.org", "Nuovo mondo"), list.stream().map(XaeroPlusSource.Folder::name).toList());
		XaeroPlusSource.Folder f = list.getFirst();
		assertTrue(f.has(Database.PALETTE_NEW));
		assertTrue(f.has(Database.OLD_CHUNKS));
		assertEquals(2, f.sizes().size());
		assertTrue(f.sizes().get(Database.PALETTE_NEW) > 0);
		assertNull(XaeroPlusSource.inspect(xaero.resolve("Multiplayer_vuoto")), "cartella senza database");
		assertNull(XaeroPlusSource.inspect(tmp.resolve("non esiste")));
		assertNotNull(XaeroPlusSource.inspect(xaero.resolve("Nuovo mondo")));
		assertTrue(XaeroPlusSource.list(tmp.resolve("manca")).isEmpty());
		// WP-99: Xaero recente, non la cartella XaeroWorldMap delle versioni vecchie
		assertEquals(Path.of("xaero", "world-map"), XaeroPlusSource.XAERO_FOLDER);
	}

	@Test
	void guessesTheFolderOfTheCurrentWorld() {
		List<String> folders = List.of("Multiplayer_2b2t.org", "Multiplayer_Il mio server", "Multiplayer_play.example.org_25566",
				"Multiplayer_localhost", "Nuovo mondo", "Mondo_2");
		assertEquals("Multiplayer_2b2t.org", XaeroPlusSource.bestMatch(folders, "2b2t.org_25565", null));
		// dominio base (XaeroPlus BASE_DOMAIN): connect.2b2t.org → 2b2t.org
		assertEquals("Multiplayer_2b2t.org", XaeroPlusSource.bestMatch(folders, "connect.2b2t.org_25565", null));
		// nome del server nella lista (XaeroPlus SERVER_NAME)
		assertEquals("Multiplayer_Il mio server",
				XaeroPlusSource.bestMatch(folders, "10.0.0.5_25565", "Il mio server"));
		// porta diversa dalla 25565 nel nome
		assertEquals("Multiplayer_play.example.org_25566",
				XaeroPlusSource.bestMatch(folders, "play.example.org_25566", null));
		assertEquals("Multiplayer_localhost", XaeroPlusSource.bestMatch(folders, "localhost_25565", null));
		// singleplayer: il nome della cartella del mondo, sanificato come il WorldId
		assertEquals("Nuovo mondo", XaeroPlusSource.bestMatch(folders, "sp_nuovo_mondo", null));
		assertNull(XaeroPlusSource.bestMatch(folders, "sp_altro", null));
		assertNull(XaeroPlusSource.bestMatch(folders, "constantiam.net_25565", "Constantiam"));
		// una cartella di server non vale per un mondo singleplayer con lo stesso nome
		assertNull(XaeroPlusSource.bestMatch(List.of("Multiplayer_localhost"), "sp_localhost", null));
	}

	@Test
	void opensKnownVersionsAndSkipsTheOthers() throws Exception {
		Path folder = tmp.resolve("w");
		db(folder, Database.PALETTE_NEW, 2);
		try (XaeroPlusSource.Opened o = XaeroPlusSource.open(folder, Database.PALETTE_NEW)) {
			assertEquals(2, o.version());
			assertNotNull(o.table(DimKey.OVERWORLD));
			assertNotNull(o.table(DimKey.NETHER));
			assertNull(o.table(DimKey.END), "tabella assente");
		}
		db(folder, Database.OLD_CHUNKS, 3);
		SqliteFormatException e = assertThrows(SqliteFormatException.class,
				() -> XaeroPlusSource.open(folder, Database.OLD_CHUNKS));
		assertTrue(e.getMessage().contains("3"), e.getMessage());
		// senza metadata (formato con le tabelle "0", "-1", "1"): versione 0, saltato
		try (Connection c = TestDbs.connect(folder.resolve(Database.OLD_BIOMES.fileName()))) {
			c.createStatement().executeUpdate("CREATE TABLE \"0\" (x INTEGER, z INTEGER, foundTime INTEGER)");
		}
		assertThrows(SqliteFormatException.class, () -> XaeroPlusSource.open(folder, Database.OLD_BIOMES));
	}

	@Test
	void versionOneUsesTheXzIndex() throws Exception {
		Path folder = tmp.resolve("v1");
		Files.createDirectories(folder);
		try (Connection c = TestDbs.connect(folder.resolve(Database.PALETTE_INVERSE.fileName()))) {
			TestDbs.createV1(c, DimKey.OVERWORLD.id());
			TestDbs.insert(c, DimKey.OVERWORLD.id(), 5, 6);
		}
		try (XaeroPlusSource.Opened o = XaeroPlusSource.open(folder, Database.PALETTE_INVERSE)) {
			assertEquals(1, o.version());
			assertNotNull(o.table(DimKey.OVERWORLD));
		}
	}

	@Test
	void oldBiomesOnlyInTheOverworld() throws Exception {
		Path folder = tmp.resolve("b");
		db(folder, Database.OLD_BIOMES, 2);
		try (XaeroPlusSource.Opened o = XaeroPlusSource.open(folder, Database.OLD_BIOMES)) {
			assertNotNull(o.table(DimKey.OVERWORLD));
			assertNull(o.table(DimKey.NETHER), "OldBiomes nel Nether si ignora anche se la tabella c'è");
		}
	}
}
