package com.teoe.map.highway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParseException;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Il file delle highway (WP-94): default creati se manca, round-trip, campi facoltativi, voci non valide scartate, file
 * malformato o di un'altra versione lasciato com'è.
 */
class HighwayFileTest {
	@TempDir
	Path dir;

	private Path file() {
		return dir.resolve(HighwayFile.FILE_NAME);
	}

	@Test
	void defaultsAreTheTwoAxesAndTheTwoDiagonalsThroughTheOrigin() {
		List<Highway> d = HighwayFile.defaults();
		assertEquals(4, d.size());
		int r = HighwayFile.DEFAULT_REACH;
		assertEquals(List.of(new BlockXZ(-r, 0), new BlockXZ(r, 0)), d.get(0).points());
		assertEquals(List.of(new BlockXZ(0, -r), new BlockXZ(0, r)), d.get(1).points());
		assertEquals(List.of(new BlockXZ(-r, -r), new BlockXZ(r, r)), d.get(2).points());
		assertEquals(List.of(new BlockXZ(r, -r), new BlockXZ(-r, r)), d.get(3).points());
		for (Highway h : d) {
			assertTrue(h.dims().isEmpty(), "tutte le dimensioni");
			assertTrue(h.appliesTo(DimKey.OVERWORLD) && h.appliesTo(DimKey.NETHER) && h.appliesTo(DimKey.END));
			assertNull(h.color(), "colore della config");
		}
	}

	@Test
	void missingFileIsCreatedWithTheDefaults() throws Exception {
		HighwayFile.Loaded l = HighwayFile.load(file());
		assertEquals(HighwayFile.Status.CREATED, l.status());
		assertEquals(HighwayFile.defaults(), l.highways());
		assertTrue(Files.exists(file()));

		HighwayFile.Loaded again = HighwayFile.load(file());
		assertEquals(HighwayFile.Status.LOADED, again.status());
		assertEquals(HighwayFile.defaults(), again.highways());
		assertEquals(0, again.discarded());
	}

	@Test
	void oneHighwayPerLine() {
		String json = HighwayFile.toJson(HighwayFile.defaults());
		assertEquals(5 + 4, json.split("\n").length, "involucro di 5 righe + una riga per highway");
		assertTrue(json.contains("\"points\":[[-30000000,0],[30000000,0]]"), json);
		assertFalse(json.contains("color"), "senza colore nel file: vale quello della config");
		assertEquals("{\n  \"version\": 1,\n  \"highways\": []\n}\n", HighwayFile.toJson(List.of()));
	}

	@Test
	void roundTripWithOptionalFields() {
		List<Highway> list = List.of(
				new Highway("Ring 1k", List.of(DimKey.NETHER), List.of(new BlockXZ(-1000, -1000),
						new BlockXZ(1000, -1000), new BlockXZ(1000, 1000), new BlockXZ(-1000, 1000),
						new BlockXZ(-1000, -1000)), 0xFFFF8000),
				new Highway(null, List.of(DimKey.OVERWORLD, new DimKey("mod:custom")),
						List.of(new BlockXZ(5, 6), new BlockXZ(7, 8)), null));
		HighwayFile.Loaded l = HighwayFile.parse(HighwayFile.toJson(list));
		assertEquals(list, l.highways());
		assertFalse(l.highways().get(0).appliesTo(DimKey.OVERWORLD));
		assertTrue(l.highways().get(0).appliesTo(DimKey.NETHER));
	}

	@Test
	void shortDimensionIdsAndRgbColors() {
		HighwayFile.Loaded l = HighwayFile.parse("""
				{"version": 1, "highways": [
				  {"dims": ["the_nether", "minecraft:the_end"], "points": [[0, 0], [100, 0]], "color": "#FF0000"}
				]}""");
		Highway h = l.highways().get(0);
		assertEquals(List.of(DimKey.NETHER, DimKey.END), h.dims());
		assertEquals(0xFFFF0000, h.color());
	}

	@Test
	void invalidEntriesAreDiscardedAndTheOthersKept() {
		HighwayFile.Loaded l = HighwayFile.parse("""
				{"version": 1, "highways": [
				  {"name": "buona", "points": [[0, 0], [10, 10]]},
				  {"name": "un punto", "points": [[0, 0]]},
				  {"name": "senza punti"},
				  {"name": "punto a tre", "points": [[0, 0, 0], [1, 1]]},
				  {"name": "non intero", "points": [[0.5, 0], [1, 1]]},
				  {"name": "fuori dagli int", "points": [[3000000000, 0], [1, 1]]},
				  {"name": "dims non array", "dims": "the_nether", "points": [[0, 0], [1, 1]]},
				  {"name": "dim vuota", "dims": [""], "points": [[0, 0], [1, 1]]},
				  "non un oggetto",
				  {"name": "colore rotto", "points": [[0, 0], [1, 1]], "color": "rosso"}
				]}""");
		assertEquals(8, l.discarded());
		assertEquals(List.of("buona", "colore rotto"), l.highways().stream().map(Highway::name).toList());
		assertNull(l.highways().get(1).color(), "colore non valido → quello della config");
	}

	@Test
	void malformedFileOrOtherVersionThrowsOnParse() {
		assertThrows(JsonParseException.class, () -> HighwayFile.parse("[]"));
		assertThrows(JsonParseException.class, () -> HighwayFile.parse("{\"highways\": []}"));
		assertThrows(JsonParseException.class, () -> HighwayFile.parse("{\"version\": 2, \"highways\": []}"));
		assertThrows(JsonParseException.class, () -> HighwayFile.parse("{\"version\": 1}"));
	}

	@Test
	void malformedFileIsLeftUntouchedAndGivesNoHighways() throws Exception {
		String broken = "{\"version\": 1, \"highways\": [ {\"points\": [[0,0],[1,1]] ";
		Files.writeString(file(), broken, StandardCharsets.UTF_8);
		HighwayFile.Loaded l = HighwayFile.load(file());
		assertEquals(HighwayFile.Status.MALFORMED, l.status());
		assertTrue(l.highways().isEmpty());
		assertEquals(broken, Files.readString(file()), "il file del giocatore non si tocca");
		assertFalse(Files.exists(dir.resolve(HighwayFile.FILE_NAME + ".corrupt")));
	}

	@Test
	void emptyListIsValid() throws Exception {
		Files.writeString(file(), "{\"version\": 1, \"highways\": []}", StandardCharsets.UTF_8);
		HighwayFile.Loaded l = HighwayFile.load(file());
		assertEquals(HighwayFile.Status.LOADED, l.status());
		assertTrue(l.highways().isEmpty());
	}
}
