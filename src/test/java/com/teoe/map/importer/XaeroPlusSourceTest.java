package com.teoe.map.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

/** Cartelle e database di XaeroPlus (WP-98, WP-99): elenco nelle due radici, validazione, cartella del mondo attuale, versioni dello schema. */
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
		Path xaero = tmp.resolve(XaeroPlusSource.LEGACY_FOLDER);
		db(xaero.resolve("Multiplayer_2b2t.org"), Database.PALETTE_NEW, 2);
		db(xaero.resolve("Multiplayer_2b2t.org"), Database.OLD_CHUNKS, 2);
		db(xaero.resolve("Nuovo mondo"), Database.OLD_BIOMES, 2);
		Files.createDirectories(xaero.resolve("Multiplayer_vuoto").resolve("null"));
		Files.writeString(xaero.resolve("Multiplayer_altro.db"), "un file, non una cartella");
		List<XaeroPlusSource.Folder> list = XaeroPlusSource.list(tmp);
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
		assertTrue(f.legacy(), "XaeroWorldMap è la radice vecchia");
	}

	@Test
	void listsBothRootsAndPrefersTheRecentOne() throws Exception {
		// WP-99: Xaero recente in xaero/world-map, le versioni vecchie in XaeroWorldMap
		Path recent = tmp.resolve("xaero").resolve("world-map");
		Path legacy = tmp.resolve("XaeroWorldMap");
		db(legacy.resolve("Multiplayer_2b2t.org"), Database.OLD_CHUNKS, 2);
		db(legacy.resolve("Multiplayer_constantiam.net"), Database.PALETTE_NEW, 2);
		db(recent.resolve("Multiplayer_2b2t.org"), Database.PALETTE_NEW, 2);
		db(recent.resolve("Multiplayer_9b9t.com"), Database.PALETTE_INVERSE, 2);
		Files.createDirectories(recent.resolve("Multiplayer_vuoto"));
		List<XaeroPlusSource.Folder> list = XaeroPlusSource.list(tmp);
		assertEquals(List.of("Multiplayer_2b2t.org", "Multiplayer_2b2t.org", "Multiplayer_9b9t.com",
				"Multiplayer_constantiam.net"), list.stream().map(XaeroPlusSource.Folder::name).toList());
		assertEquals(List.of(false, true, false, true), list.stream().map(XaeroPlusSource.Folder::legacy).toList(),
				"lo stesso nome due volte, prima la radice recente");
		assertEquals(recent.resolve("Multiplayer_2b2t.org"), list.get(0).path());
		assertEquals(legacy.resolve("Multiplayer_2b2t.org"), list.get(1).path());
		assertTrue(list.get(1).has(Database.OLD_CHUNKS));

		// preselezione: a pari nome vince xaero/world-map, in qualsiasi ordine arrivi la lista
		XaeroPlusSource.Folder best = XaeroPlusSource.bestFolder(list, "2b2t.org_25565", null);
		assertNotNull(best);
		assertFalse(best.legacy());
		best = XaeroPlusSource.bestFolder(List.of(list.get(1), list.get(0)), "connect.2b2t.org_25565", null);
		assertNotNull(best);
		assertFalse(best.legacy());
		// una cartella solo nella radice vecchia si preseleziona lo stesso
		best = XaeroPlusSource.bestFolder(list, "constantiam.net_25565", null);
		assertNotNull(best);
		assertTrue(best.legacy());
		// una corrispondenza più forte nella radice vecchia vince su una più debole in quella recente
		db(recent.resolve("Multiplayer_Il server"), Database.PALETTE_NEW, 2);
		db(legacy.resolve("Multiplayer_10.0.0.5"), Database.PALETTE_NEW, 2);
		best = XaeroPlusSource.bestFolder(XaeroPlusSource.list(tmp), "10.0.0.5_25565", "Il server");
		assertNotNull(best);
		assertEquals("Multiplayer_10.0.0.5", best.name());
		assertNull(XaeroPlusSource.bestFolder(list, "sp_mondo", null));

		// solo la radice recente (l'istanza dell'operatore)
		Path only = tmp.resolve("solo-recente");
		db(only.resolve("xaero").resolve("world-map").resolve("Multiplayer_constantiam.net"), Database.PALETTE_NEW, 2);
		assertEquals(1, XaeroPlusSource.list(only).size());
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
