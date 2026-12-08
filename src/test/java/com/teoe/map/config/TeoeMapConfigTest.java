package com.teoe.map.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.elytra.FlightMode;
import com.teoe.map.elytra.FlightSettings;
import com.teoe.map.minimap.MinimapPosition;
import com.teoe.map.nav.ElytraEngine;
import com.teoe.map.nav.follow.FollowNavigatorType;
import com.teoe.map.nav.follow.GoalSelector;
import com.teoe.map.nav.plan.TrailGapFiller;
import com.teoe.map.render.ColorPalette;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TeoeMapConfigTest {
	/** I 13 campi diventati costanti nel WP-45 (unico posto, con il test di compatibilità, che li nomina). */
	static final List<String> REMOVED_FIELDS = List.of("priority", "hoverHighlight", "dataBudgetMb", "textureBudget",
			"uploadsPerFrame", "flushIntervalSec", "screenshotMaxPx", "elytraMinimumAvoidance", "elytraFreeLook",
			"elytraRenderIgnoreDepth", "recentOldDetection", "recentOldMinSignals", "recentOldPlayerRadius");

	@TempDir
	Path dir;

	private Path file() {
		return dir.resolve(TeoeMapConfig.FILE_NAME);
	}

	@Test
	void missingFileIsCreatedWithSpecDefaults() throws Exception {
		TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
		assertTrue(Files.exists(file()));
		JsonObject json = JsonParser.parseString(Files.readString(file())).getAsJsonObject();
		for (DimKey dim : TeoeMapConfig.KNOWN_DIMS) {
			JsonObject colors = json.getAsJsonObject("colors").getAsJsonObject(dim.id());
			assertEquals("#B0FF3030", colors.get("NEW").getAsString());
			assertEquals("#B030FF30", colors.get("OLD").getAsString());
			assertEquals("#B0FFD020", colors.get("OLD_GEN").getAsString());
			assertEquals("#B040A0FF", colors.get("SOFT_OLD").getAsString());
		}
		assertEquals(0.45f, json.get("overlayNetherAlpha").getAsFloat());
		assertEquals(0.4f, json.get("overlayInset").getAsFloat());
		assertTrue(json.get("showGrid").getAsBoolean());
		assertFalse(json.has("centerOnOpen"), "tolta nel WP-60");
		for (String removed : REMOVED_FIELDS) {
			assertFalse(json.has(removed), removed + " è una costante dal WP-45");
		}
		assertEquals(0xD0101014, c.backgroundArgb());
		assertEquals(new TeoeMapConfig().toJson(), c.toJson());
	}

	@Test
	void saveAndReloadKeepsEverySetting() throws Exception {
		TeoeMapConfig c = new TeoeMapConfig();
		c.setColor(DimKey.OVERWORLD, CellState.NEW, 0x11223344);
		c.setColor(DimKey.NETHER, CellState.OLD, 0xFF00FF00);
		c.setColor(DimKey.END, CellState.OLD_GEN, 0x80ABCDEF);
		c.setColor(new DimKey("mymod:moon"), CellState.NEW, 0xFF0000FF);
		c.overlayNetherAlpha = 0.7f;
		c.overlayInset = 0.25f;
		c.backgroundOpacity = 0.5f;
		c.showGrid = false;
		c.write(file());

		TeoeMapConfig r = TeoeMapConfig.load(file());
		assertEquals(c.toJson(), r.toJson());
		assertEquals(0x11223344, r.color(DimKey.OVERWORLD, CellState.NEW));
		assertEquals(0xFF00FF00, r.color(DimKey.NETHER, CellState.OLD));
		assertEquals(0x80ABCDEF, r.color(DimKey.END, CellState.OLD_GEN));
		assertEquals(0xFF0000FF, r.color(new DimKey("mymod:moon"), CellState.NEW));
		assertEquals(0.7f, r.overlayNetherAlpha);
		assertEquals(0.25f, r.overlayInset);
		assertEquals(0.5f, r.backgroundOpacity);
		assertFalse(r.showGrid);
		assertEquals(c.paletteSignature(), r.paletteSignature());
	}

	@Test
	void malformedJsonFallsBackToDefaultsAndKeepsABackup() throws Exception {
		Files.writeString(file(), "{ \"showGrid\": false, ", StandardCharsets.UTF_8);
		TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
		assertEquals(new TeoeMapConfig().toJson(), c.toJson());
		Path corrupt = dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt");
		assertEquals("{ \"showGrid\": false, ", Files.readString(corrupt));
		assertEquals(new TeoeMapConfig().toJson(), TeoeMapConfig.load(file()).toJson());
	}

	@Test
	void wrongTypesAndEmptyFileFallBackToDefaults() throws Exception {
		Files.writeString(file(), "{ \"navTrailStates\": 42 }");
		assertEquals(new TeoeMapConfig().toJson(), TeoeMapConfig.load(file()).toJson());
		Files.writeString(file(), "");
		assertEquals(new TeoeMapConfig().toJson(), TeoeMapConfig.load(file()).toJson());
	}

	@Test
	void invalidValuesAreClampedOrDefaulted() throws Exception {
		Files.writeString(file(), """
				{
				  "colors": { "minecraft:the_nether": { "NEW": "nope", "OLD": "#00FF00" }, "": { "NEW": "#FFFFFFFF" } },
				  "overlayNetherAlpha": 3.0,
				  "overlayInset": 0.0,
				  "backgroundOpacity": -1
				}
				""");
		TeoeMapConfig c = TeoeMapConfig.load(file());
		assertEquals(ColorPalette.DEFAULT_NEW, c.color(DimKey.NETHER, CellState.NEW));
		assertEquals(0xFF00FF00, c.color(DimKey.NETHER, CellState.OLD));
		assertEquals(ColorPalette.DEFAULT_NEW, c.color(DimKey.OVERWORLD, CellState.NEW));
		assertEquals(1f, c.overlayNetherAlpha);
		assertEquals(TeoeMapConfig.MIN_OVERLAY_INSET, c.overlayInset);
		assertEquals(0f, c.backgroundOpacity);
		assertEquals(TeoeMapConfig.DEFAULT_MINIMAP_SIZE, c.minimapSize); // mancante → default
	}

	@Test
	void paletteUsesOverworldColorsForCustomDimensions() {
		TeoeMapConfig c = new TeoeMapConfig();
		c.setColor(DimKey.OVERWORLD, CellState.NEW, 0xFF112233);
		c.setColor(DimKey.NETHER, CellState.NEW, 0xFF445566);
		ColorPalette p = c.palette();
		DimKey custom = new DimKey("mymod:moon");
		assertEquals(0xFF112233, p.colorOf(DimKey.OVERWORLD, CellState.NEW));
		assertEquals(0xFF445566, p.colorOf(DimKey.NETHER, CellState.NEW));
		assertEquals(0xFF112233, p.colorOf(custom, CellState.NEW));
		assertEquals(0xFF112233, c.color(custom, CellState.NEW));
		// WP-45: priorità fissa NEW > OLD_GEN > SOFT_OLD > OLD
		assertEquals(ColorPalette.DEFAULT_PRIORITY, p.priority());
		assertEquals(List.of(CellState.NEW, CellState.OLD_GEN, CellState.SOFT_OLD, CellState.OLD), p.priority());
		byte newAndOld = (byte) (CellState.NEW.bit() | CellState.OLD.bit());
		assertEquals(0xFF112233, p.colorOfMask(DimKey.OVERWORLD, newAndOld));
		byte oldAndSoftOld = (byte) (CellState.OLD.bit() | CellState.SOFT_OLD.bit());
		assertEquals(ColorPalette.DEFAULT_SOFT_OLD, p.colorOfMask(DimKey.OVERWORLD, oldAndSoftOld));
	}

	@Test
	void paletteSignatureChangesOnlyWithColors() {
		TeoeMapConfig a = new TeoeMapConfig();
		TeoeMapConfig b = a.copy();
		b.showGrid = false;
		b.minimapSize = 200;
		b.overlayNetherAlpha = 0.9f;
		b.navTrailStates = List.of(CellState.NEW);
		b.elytraFlightSpeed = 100;
		assertEquals(a.paletteSignature(), b.paletteSignature());
		b.setColor(DimKey.END, CellState.OLD, 0x01020304);
		assertNotEquals(a.paletteSignature(), b.paletteSignature());
		TeoeMapConfig d = a.copy();
		d.setColor(DimKey.OVERWORLD, CellState.SOFT_OLD, 0xFF000001);
		assertNotEquals(a.paletteSignature(), d.paletteSignature());
	}

	@Test
	void colorParsing() {
		assertEquals(0xB0FF3030, TeoeMapConfig.parseColor("#B0FF3030"));
		assertEquals(0xFF00FF00, TeoeMapConfig.parseColor("00ff00"));
		assertEquals(null, TeoeMapConfig.parseColor("#12345"));
		assertEquals(null, TeoeMapConfig.parseColor("#GGGGGGGG"));
		assertEquals("#0000000A", TeoeMapConfig.formatColor(10));
	}

	@Test
	void minimapFieldsRoundTrip() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertTrue(d.minimapEnabled);
		assertEquals(MinimapPosition.TOP_RIGHT, d.minimapPosition);
		assertEquals(128, d.minimapSize);
		JsonObject json = JsonParser.parseString(Files.readString(file())).getAsJsonObject();
		assertEquals("TOP_RIGHT", json.get("minimapPosition").getAsString());

		for (MinimapPosition p : MinimapPosition.values()) {
			TeoeMapConfig c = new TeoeMapConfig();
			c.minimapEnabled = false;
			c.minimapPosition = p;
			c.minimapSize = 200;
			c.write(file());
			TeoeMapConfig back = TeoeMapConfig.load(file());
			assertFalse(back.minimapEnabled);
			assertEquals(p, back.minimapPosition);
			assertEquals(200, back.minimapSize);
			assertEquals(c.toJson(), back.toJson());
		}
	}

	@Test
	void oldConfigWithoutMinimapFieldsLoadsWithDefaults() throws Exception {
		// Una config del WP07 (senza i campi della minimappa), con altre impostazioni cambiate.
		TeoeMapConfig old = new TeoeMapConfig();
		old.showGrid = false;
		old.navRowGap = 20;
		JsonObject json = JsonParser.parseString(old.toJson()).getAsJsonObject();
		json.remove("minimapEnabled");
		json.remove("minimapPosition");
		json.remove("minimapSize");
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);

		TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
		assertTrue(c.minimapEnabled);
		assertEquals(MinimapPosition.TOP_RIGHT, c.minimapPosition);
		assertEquals(128, c.minimapSize);
		assertFalse(c.showGrid);
		assertEquals(20, c.navRowGap);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file())); // il file non viene riscritto alla lettura
	}

	@Test
	void invalidMinimapValuesAreClampedOrDefaulted() throws Exception {
		Files.writeString(file(), "{\"minimapEnabled\": false, \"minimapPosition\": \"CENTER\", \"minimapSize\": 9999}",
				StandardCharsets.UTF_8);
		TeoeMapConfig c = TeoeMapConfig.load(file());
		assertFalse(c.minimapEnabled);
		assertEquals(MinimapPosition.TOP_RIGHT, c.minimapPosition);
		assertEquals(TeoeMapConfig.MAX_MINIMAP_SIZE, c.minimapSize);
		Files.writeString(file(), "{\"minimapPosition\": null, \"minimapSize\": 3}", StandardCharsets.UTF_8);
		c = TeoeMapConfig.load(file());
		assertEquals(MinimapPosition.TOP_RIGHT, c.minimapPosition);
		assertEquals(TeoeMapConfig.MIN_MINIMAP_SIZE, c.minimapSize);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
	}

	@Test
	void navFieldsHaveSpecDefaultsAndRoundTrip() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertEquals(80, d.navBaritoneReachRadius);
		assertEquals(64, d.navLookReachRadius);
		assertEquals(12, d.navRowGap);
		assertEquals(12, d.navSpiralGap);
		assertEquals(5, d.navSpiralTurns);
		assertEquals(List.of(CellState.OLD, CellState.OLD_GEN), d.navTrailStates);
		assertEquals(1, d.navTrailEdgeExclusion);
		JsonObject json = JsonParser.parseString(Files.readString(file())).getAsJsonObject();
		assertEquals("[\"OLD\",\"OLD_GEN\"]", json.get("navTrailStates").toString());

		TeoeMapConfig c = new TeoeMapConfig();
		c.navBaritoneReachRadius = 200;
		c.navLookReachRadius = 16;
		c.navRowGap = 1;
		c.navSpiralGap = 64;
		c.navSpiralTurns = 100;
		c.navTrailStates = List.of(CellState.NEW);
		c.navTrailEdgeExclusion = 16;
		c.write(file());
		TeoeMapConfig back = TeoeMapConfig.load(file());
		assertEquals(200, back.navBaritoneReachRadius);
		assertEquals(16, back.navLookReachRadius);
		assertEquals(1, back.navRowGap);
		assertEquals(64, back.navSpiralGap);
		assertEquals(100, back.navSpiralTurns);
		assertEquals(List.of(CellState.NEW), back.navTrailStates);
		assertEquals(16, back.navTrailEdgeExclusion);
		assertEquals(c.toJson(), back.toJson());
	}

	@Test
	void oldConfigWithoutNavFieldsLoadsWithDefaults() throws Exception {
		// Una config del WP-14 (senza i campi nav*), con altre impostazioni cambiate.
		TeoeMapConfig old = new TeoeMapConfig();
		old.minimapSize = 200;
		old.showGrid = false;
		JsonObject json = JsonParser.parseString(old.toJson()).getAsJsonObject();
		for (String f : List.of("navBaritoneReachRadius", "navLookReachRadius", "navRowGap", "navSpiralGap",
				"navSpiralTurns", "navTrailStates", "navTrailEdgeExclusion")) {
			assertTrue(json.has(f), f);
			json.remove(f);
		}
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);

		TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
		assertEquals(new TeoeMapConfig().navBaritoneReachRadius, c.navBaritoneReachRadius);
		assertEquals(64, c.navLookReachRadius);
		assertEquals(12, c.navRowGap);
		assertEquals(12, c.navSpiralGap);
		assertEquals(5, c.navSpiralTurns);
		assertEquals(List.of(CellState.OLD, CellState.OLD_GEN), c.navTrailStates);
		assertEquals(1, c.navTrailEdgeExclusion);
		assertEquals(200, c.minimapSize);
		assertFalse(c.showGrid);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file())); // il file non viene riscritto alla lettura
	}

	@Test
	void configWithTheRemovedNavResumeOnJoinLoadsWithoutCorrupt() throws Exception {
		// Una config del WP-21 con navResumeOnJoin (tolto nel WP-28): Gson ignora il campo.
		TeoeMapConfig old = new TeoeMapConfig();
		old.minimapSize = 180;
		JsonObject json = JsonParser.parseString(old.toJson()).getAsJsonObject();
		assertFalse(json.has("navResumeOnJoin"));
		json.addProperty("navResumeOnJoin", false);
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);

		TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
		assertEquals(180, c.minimapSize);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
		assertFalse(JsonParser.parseString(c.toJson()).getAsJsonObject().has("navResumeOnJoin"),
				"al prossimo salvataggio il campo sparisce");
	}

	@Test
	void invalidNavValuesAreClampedOrDefaulted() throws Exception {
		Files.writeString(file(), """
				{"navBaritoneReachRadius": 1, "navLookReachRadius": 99999, "navRowGap": 0, "navSpiralGap": 65,
				 "navSpiralTurns": -3, "navTrailStates": ["OLD_GEN", "BOGUS", "EMPTY", "NEW", "NEW"],
				 "navTrailEdgeExclusion": 17}
				""", StandardCharsets.UTF_8);
		TeoeMapConfig c = TeoeMapConfig.load(file());
		assertEquals(TeoeMapConfig.MIN_NAV_REACH_RADIUS, c.navBaritoneReachRadius);
		assertEquals(TeoeMapConfig.MAX_NAV_REACH_RADIUS, c.navLookReachRadius);
		assertEquals(TeoeMapConfig.MIN_NAV_GAP, c.navRowGap);
		assertEquals(TeoeMapConfig.MAX_NAV_GAP, c.navSpiralGap);
		assertEquals(TeoeMapConfig.MIN_NAV_SPIRAL_TURNS, c.navSpiralTurns);
		assertEquals(List.of(CellState.NEW, CellState.OLD_GEN), c.navTrailStates);
		assertEquals(TeoeMapConfig.MAX_NAV_TRAIL_EDGE_EXCLUSION, c.navTrailEdgeExclusion);
		Files.writeString(file(), "{\"navTrailEdgeExclusion\": -2}", StandardCharsets.UTF_8);
		assertEquals(0, TeoeMapConfig.load(file()).navTrailEdgeExclusion);

		Files.writeString(file(), "{\"navTrailStates\": []}", StandardCharsets.UTF_8);
		assertEquals(List.of(CellState.OLD, CellState.OLD_GEN), TeoeMapConfig.load(file()).navTrailStates);
		Files.writeString(file(), "{\"navTrailStates\": null}", StandardCharsets.UTF_8);
		assertEquals(List.of(CellState.OLD, CellState.OLD_GEN), TeoeMapConfig.load(file()).navTrailStates);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
	}

	/** WP-64: il metodo delle trail è tolto: il campo nel JSON, con qualsiasi valore, si ignora e al salvataggio sparisce. */
	@Test
	void theOldTrailPlannerChoiceIsIgnoredAndGoneAfterSaving() throws Exception {
		for (String value : List.of("\"BANDS\"", "\"LINES\"", "\"DIAGONAL\"", "null", "3", "{\"a\": 1}")) {
			String old = "{\"navRowGap\": 10, \"navTrailMethod\": " + value + "}";
			Files.writeString(file(), old, StandardCharsets.UTF_8);
			TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
			assertEquals(10, c.navRowGap, value);
			assertEquals(old, Files.readString(file()), "il file non viene riscritto alla lettura");
			c.write(file());
			JsonObject json = JsonParser.parseString(Files.readString(file())).getAsJsonObject();
			assertFalse(json.has("navTrailMethod"), value);
			assertEquals(10, json.get("navRowGap").getAsInt());
		}
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
	}

	/** WP-27: {@code navTrailFill} acceso di default, round-trip, config precedente senza il campo → default. */
	@Test
	void trailFillDefaultsToOnAndRoundTrips() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertTrue(d.navTrailFill);

		TeoeMapConfig c = new TeoeMapConfig();
		c.navTrailFill = false;
		c.write(file());
		assertFalse(TeoeMapConfig.load(file()).navTrailFill);

		JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		assertTrue(json.has("navTrailFill"));
		json.remove("navTrailFill");
		json.addProperty("navTrailEdgeExclusion", 3);
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertTrue(old.navTrailFill);
		assertEquals(3, old.navTrailEdgeExclusion);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/**
	 * WP-57: {@code navTrailFillRadius} vale 14 di default (il raggio dello script), fa il round-trip, fuori
	 * dall'intervallo si riporta nei limiti e una config precedente senza il campo prende il default.
	 */
	@Test
	void trailFillRadiusDefaultsToTheScriptRadiusAndIsClamped() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertEquals(14, d.navTrailFillRadius);
		assertEquals(TrailGapFiller.DEFAULT_RADIUS, TeoeMapConfig.DEFAULT_NAV_TRAIL_FILL_RADIUS);

		TeoeMapConfig c = new TeoeMapConfig();
		c.navTrailFillRadius = 40;
		c.write(file());
		assertEquals(40, TeoeMapConfig.load(file()).navTrailFillRadius);

		Files.writeString(file(), "{\"navTrailFillRadius\": 0}", StandardCharsets.UTF_8);
		assertEquals(TeoeMapConfig.MIN_NAV_TRAIL_FILL_RADIUS, TeoeMapConfig.load(file()).navTrailFillRadius);
		Files.writeString(file(), "{\"navTrailFillRadius\": 500}", StandardCharsets.UTF_8);
		assertEquals(TeoeMapConfig.MAX_NAV_TRAIL_FILL_RADIUS, TeoeMapConfig.load(file()).navTrailFillRadius);

		JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		assertTrue(json.has("navTrailFillRadius"));
		json.remove("navTrailFillRadius");
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		assertEquals(14, TeoeMapConfig.loadOrCreate(file()).navTrailFillRadius);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
	}

	/**
	 * WP-103: {@code navTrailFillMode} vale {@code PER_HOLE} di default, fa il round-trip con il nome del valore,
	 * sconosciuto o {@code null} → default, una config precedente senza il campo prende il default; sempre senza
	 * {@code .corrupt} e con le altre opzioni conservate.
	 */
	@Test
	void trailFillModeDefaultsToPerHoleAndRoundTrips() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertEquals(TrailGapFiller.Mode.PER_HOLE, d.navTrailFillMode);

		TeoeMapConfig c = new TeoeMapConfig();
		c.navTrailFillMode = TrailGapFiller.Mode.GLOBAL;
		c.navTrailFillRadius = 30;
		c.write(file());
		assertEquals(TrailGapFiller.Mode.GLOBAL, TeoeMapConfig.load(file()).navTrailFillMode);
		assertEquals("GLOBAL", JsonParser.parseString(Files.readString(file())).getAsJsonObject()
				.get("navTrailFillMode").getAsString());

		JsonObject json = JsonParser.parseString(c.toJson()).getAsJsonObject();
		json.remove("navTrailFillMode");
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig missing = TeoeMapConfig.loadOrCreate(file());
		assertEquals(TrailGapFiller.Mode.PER_HOLE, missing.navTrailFillMode, "config senza il campo");
		assertEquals(30, missing.navTrailFillRadius);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));

		for (String mode : new String[] {"GLOBAL", "PER_HOLE", "PIPPO", null}) {
			if (mode == null) {
				json.add("navTrailFillMode", JsonNull.INSTANCE);
			} else {
				json.addProperty("navTrailFillMode", mode);
			}
			Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
			TeoeMapConfig e = TeoeMapConfig.loadOrCreate(file());
			TrailGapFiller.Mode expected = "GLOBAL".equals(mode) ? TrailGapFiller.Mode.GLOBAL
					: TrailGapFiller.Mode.PER_HOLE;
			assertEquals(expected, e.navTrailFillMode, mode);
			assertEquals(30, e.navTrailFillRadius, mode);
			assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")), mode);
		}
	}

	/**
	 * WP-66: il filtro delle zone già caricate è spento di default, fa il round-trip e una config precedente senza il
	 * campo lo prende spento; {@code navTrailSkipLoadedRadius}, tolto nello stesso WP, si ignora e sparisce al salvataggio.
	 */
	@Test
	void trailSkipLoadedDefaultsToOffAndTheRadiusFieldIsIgnored() throws Exception {
		assertFalse(TeoeMapConfig.loadOrCreate(file()).navTrailSkipLoaded);

		TeoeMapConfig c = new TeoeMapConfig();
		c.navTrailSkipLoaded = true;
		c.write(file());
		assertTrue(TeoeMapConfig.load(file()).navTrailSkipLoaded);

		JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		assertTrue(json.has("navTrailSkipLoaded"));
		json.remove("navTrailSkipLoaded");
		json.addProperty("navTrailSkipLoadedRadius", 20);
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertFalse(old.navTrailSkipLoaded);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertFalse(JsonParser.parseString(old.toJson()).getAsJsonObject().has("navTrailSkipLoadedRadius"));
	}

	/**
	 * WP-50: <i>Nascondi coordinate</i> è spento di default, fa il round-trip e una config precedente senza il campo lo
	 * prende spento senza {@code .corrupt} e senza riscrivere il file.
	 */
	@Test
	void hideCoordsDefaultsToOffAndRoundTrips() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertFalse(d.hideCoords);

		TeoeMapConfig c = new TeoeMapConfig();
		c.hideCoords = true;
		c.write(file());
		assertTrue(TeoeMapConfig.load(file()).hideCoords);

		JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		assertTrue(json.has("hideCoords"));
		json.remove("hideCoords");
		json.addProperty("showGrid", false);
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertFalse(old.hideCoords);
		assertFalse(old.showGrid);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/**
	 * WP-94: <i>Mostra le highway</i> è acceso di default, fa il round-trip e una config precedente senza il campo lo
	 * prende acceso senza {@code .corrupt} e senza riscrivere il file.
	 */
	@Test
	void showHighwaysDefaultsToOnAndRoundTrips() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertTrue(d.showHighways);

		TeoeMapConfig c = new TeoeMapConfig();
		c.showHighways = false;
		c.write(file());
		assertFalse(TeoeMapConfig.load(file()).showHighways);
		assertFalse(c.copy().showHighways);

		JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		assertTrue(json.has("showHighways"));
		json.remove("showHighways");
		json.addProperty("showGrid", false);
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertTrue(old.showHighways);
		assertFalse(old.showGrid);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/**
	 * WP-94: il colore delle highway ha il default, fa il round-trip con l'alpha, si normalizza in {@code #AARRGGBB}
	 * ({@code #RRGGBB} opaco) e un valore non valido torna al default; una config senza il campo prende il default.
	 */
	/**
	 * WP-95: i campi dei disegni (WP-97: tre, {@code showDrawings} è tolto) hanno i default, fanno il round-trip (colori
	 * con l'alpha, normalizzati in {@code #AARRGGBB}), un colore non valido torna al default, lo spessore si riporta in
	 * 1..16, e una config precedente senza i campi li prende di default senza {@code .corrupt} né riscrittura.
	 */
	@Test
	void drawingFieldsDefaultRoundTripAndSanitize() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertEquals("#FFFFD54F", d.drawingLineColor);
		assertEquals("#50FFD54F", d.drawingFillColor);
		assertEquals(2, d.drawingLineWidth);
		assertEquals(TeoeMapConfig.DEFAULT_DRAWING_LINE_COLOR, d.drawingLineArgb());
		assertEquals(TeoeMapConfig.DEFAULT_DRAWING_FILL_COLOR, d.drawingFillArgb());

		TeoeMapConfig c = new TeoeMapConfig();
		c.drawingLineColor = "#80ff0000";
		c.drawingFillColor = "00FF00";
		c.drawingLineWidth = 9;
		c.write(file());
		TeoeMapConfig r = TeoeMapConfig.load(file());
		assertEquals("#80FF0000", r.drawingLineColor);
		assertEquals(0xFF00FF00, r.drawingFillArgb());
		assertEquals(9, r.drawingLineWidth);
		assertEquals(9, c.copy().drawingLineWidth);

		c.drawingLineColor = "giallo";
		c.drawingFillColor = null;
		c.drawingLineWidth = 99;
		c.write(file());
		r = TeoeMapConfig.load(file());
		assertEquals("#FFFFD54F", r.drawingLineColor);
		assertEquals("#50FFD54F", r.drawingFillColor);
		assertEquals(TeoeMapConfig.MAX_DRAWING_LINE_WIDTH, r.drawingLineWidth);
		c.drawingLineWidth = 0;
		c.write(file());
		assertEquals(TeoeMapConfig.MIN_DRAWING_LINE_WIDTH, TeoeMapConfig.load(file()).drawingLineWidth);

		JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		for (String f : new String[] {"drawingLineColor", "drawingLineWidth", "drawingFillColor"}) {
			assertTrue(json.has(f), f);
			json.remove(f);
		}
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertEquals(TeoeMapConfig.DEFAULT_DRAWING_LINE_COLOR, old.drawingLineArgb());
		assertEquals(TeoeMapConfig.DEFAULT_DRAWING_FILL_COLOR, old.drawingFillArgb());
		assertEquals(TeoeMapConfig.DEFAULT_DRAWING_LINE_WIDTH, old.drawingLineWidth);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/**
	 * WP-97: {@code showDrawings} (WP-95) è tolto: in una config salvata, acceso o spento, si ignora senza
	 * {@code .corrupt} né riscrittura alla lettura e sparisce al salvataggio; gli altri campi dei disegni restano.
	 */
	@Test
	void oldShowDrawingsIsIgnoredAndDisappearsOnSave() throws Exception {
		assertFalse(JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject().has("showDrawings"));
		for (boolean value : new boolean[] {false, true}) {
			JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
			json.addProperty("showDrawings", value);
			json.addProperty("drawingLineWidth", 7);
			Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);

			TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
			assertEquals(7, c.drawingLineWidth);
			assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
			assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");

			c.write(file());
			JsonObject saved = JsonParser.parseString(Files.readString(file())).getAsJsonObject();
			assertFalse(saved.has("showDrawings"), "sparisce al salvataggio");
			assertEquals(7, saved.get("drawingLineWidth").getAsInt());
		}
	}

	@Test
	void highwayColorDefaultsRoundTripsAndSanitizes() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertEquals(TeoeMapConfig.DEFAULT_HIGHWAY_COLOR, d.highwayArgb());
		assertEquals("#A0FFFFFF", d.highwayColor);

		TeoeMapConfig c = new TeoeMapConfig();
		c.highwayColor = "#40ff8000";
		c.write(file());
		TeoeMapConfig r = TeoeMapConfig.load(file());
		assertEquals(0x40FF8000, r.highwayArgb());
		assertEquals("#40FF8000", r.highwayColor);

		c.highwayColor = "00FF00";
		c.write(file());
		assertEquals(0xFF00FF00, TeoeMapConfig.load(file()).highwayArgb());

		c.highwayColor = "verde";
		c.write(file());
		assertEquals(TeoeMapConfig.DEFAULT_HIGHWAY_COLOR, TeoeMapConfig.load(file()).highwayArgb());
		c.highwayColor = null;
		c.write(file());
		assertEquals("#A0FFFFFF", TeoeMapConfig.load(file()).highwayColor);

		JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		json.remove("highwayColor");
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		assertEquals(TeoeMapConfig.DEFAULT_HIGHWAY_COLOR, TeoeMapConfig.loadOrCreate(file()).highwayArgb());
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
	}

	/**
	 * WP-79: <i>Mostra i pin</i> è acceso di default, fa il round-trip e una config precedente senza il campo lo prende
	 * acceso senza {@code .corrupt} e senza riscrivere il file.
	 */
	@Test
	void showPinsDefaultsToOnAndRoundTrips() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertTrue(d.showPins);

		TeoeMapConfig c = new TeoeMapConfig();
		c.showPins = false;
		c.write(file());
		assertFalse(TeoeMapConfig.load(file()).showPins);
		assertFalse(c.copy().showPins);

		JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		assertTrue(json.has("showPins"));
		json.remove("showPins");
		json.addProperty("showGrid", false);
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertTrue(old.showPins);
		assertFalse(old.showGrid);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/**
	 * WP-81: checkpoint e pin negli screenshot sono accesi di default, fanno il round-trip (anche uno solo spento) e una
	 * config precedente senza i campi li prende accesi senza {@code .corrupt} e senza riscrivere il file.
	 */
	@Test
	void screenshotMarkersDefaultToOnAndRoundTrip() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertTrue(d.screenshotCheckpoints);
		assertTrue(d.screenshotPins);

		TeoeMapConfig c = new TeoeMapConfig();
		c.screenshotCheckpoints = false;
		c.write(file());
		TeoeMapConfig read = TeoeMapConfig.load(file());
		assertFalse(read.screenshotCheckpoints);
		assertTrue(read.screenshotPins);
		c.screenshotCheckpoints = true;
		c.screenshotPins = false;
		c.write(file());
		read = TeoeMapConfig.load(file());
		assertTrue(read.screenshotCheckpoints);
		assertFalse(read.screenshotPins);
		assertFalse(c.copy().screenshotPins);

		JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		assertTrue(json.has("screenshotCheckpoints"));
		assertTrue(json.has("screenshotPins"));
		json.remove("screenshotCheckpoints");
		json.remove("screenshotPins");
		json.addProperty("showGrid", false);
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertTrue(old.screenshotCheckpoints);
		assertTrue(old.screenshotPins);
		assertFalse(old.showGrid);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/**
	 * WP-60: un {@code centerOnOpen} di una config precedente, anche spento, si ignora senza {@code .corrupt} e sparisce
	 * al salvataggio; il resto della config resta.
	 */
	@Test
	void oldCenterOnOpenIsIgnoredAndDisappearsOnSave() throws Exception {
		JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		json.addProperty("centerOnOpen", false);
		json.addProperty("showGrid", false);
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);

		TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
		assertFalse(c.showGrid);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");

		c.write(file());
		JsonObject saved = JsonParser.parseString(Files.readString(file())).getAsJsonObject();
		assertFalse(saved.has("centerOnOpen"));
		assertFalse(saved.get("showGrid").getAsBoolean());
	}

	/**
	 * WP-47: le nove opzioni del trail follower hanno i default del prototipo, fanno il round-trip, si riportano
	 * nell'intervallo; una config precedente senza i campi prende i default senza {@code .corrupt}.
	 */
	@Test
	void trailFollowerFieldsHaveDefaultsClampAndRoundTrip() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertEquals(FollowNavigatorType.PREDICTIVE, d.navFollowNavigator);
		assertEquals(GoalSelector.TrailType.BOTH, d.navFollowTrail, "WP-63");
		assertEquals(8192, d.navFollowLogSize);
		assertEquals(300, d.navFollowPredictDistance);
		assertEquals(0.5, d.navFollowHopWeight);
		assertEquals(256, d.navFollowDirectionWindow);
		assertEquals(1.0, d.navFollowRecencyWeight);
		assertEquals(1.5, d.navFollowDirectionWeight);
		assertEquals(0.5, d.navFollowAvoidWeight);
		JsonObject json = JsonParser.parseString(Files.readString(file())).getAsJsonObject();
		assertEquals("PREDICTIVE", json.get("navFollowNavigator").getAsString());
		assertEquals("BOTH", json.get("navFollowTrail").getAsString());

		TeoeMapConfig c = new TeoeMapConfig();
		c.navFollowNavigator = FollowNavigatorType.FRONTIER;
		c.navFollowTrail = GoalSelector.TrailType.OLD_GEN;
		c.navFollowLogSize = 65536;
		c.navFollowPredictDistance = 32;
		c.navFollowHopWeight = 0.8;
		c.navFollowDirectionWindow = 2048;
		c.navFollowRecencyWeight = 0;
		c.navFollowDirectionWeight = 4.25;
		c.navFollowAvoidWeight = 2;
		c.write(file());
		TeoeMapConfig back = TeoeMapConfig.load(file());
		assertEquals(c.toJson(), back.toJson());
		assertEquals(GoalSelector.TrailType.OLD_GEN, back.navFollowTrail);
		assertEquals(4.25, back.navFollowDirectionWeight);

		Files.writeString(file(), """
				{"navFollowNavigator": "HEADING", "navFollowTrail": "NEW", "navFollowLogSize": 10,
				 "navFollowPredictDistance": 99999, "navFollowDirectionWindow": 1, "navFollowRecencyWeight": -3,
				 "navFollowHopWeight": 1.5,
				 "navFollowDirectionWeight": 7, "navFollowAvoidWeight": 2.5}
				""", StandardCharsets.UTF_8);
		TeoeMapConfig clamped = TeoeMapConfig.load(file());
		assertEquals(FollowNavigatorType.PREDICTIVE, clamped.navFollowNavigator, "sconosciuto → default");
		assertEquals(GoalSelector.TrailType.BOTH, clamped.navFollowTrail, "sconosciuto → default");
		assertEquals(1024, clamped.navFollowLogSize);
		assertEquals(2000, clamped.navFollowPredictDistance);
		assertEquals(1, clamped.navFollowHopWeight);
		assertEquals(16, clamped.navFollowDirectionWindow);
		assertEquals(0, clamped.navFollowRecencyWeight);
		assertEquals(5, clamped.navFollowDirectionWeight);
		assertEquals(2, clamped.navFollowAvoidWeight);

		JsonObject older = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		for (String f : List.of("navFollowNavigator", "navFollowTrail", "navFollowLogSize", "navFollowPredictDistance",
				"navFollowHopWeight",
				"navFollowDirectionWindow", "navFollowRecencyWeight", "navFollowDirectionWeight",
				"navFollowAvoidWeight")) {
			assertTrue(older.has(f), f);
			older.remove(f);
		}
		older.addProperty("navRowGap", 9);
		Files.writeString(file(), older.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertEquals(new TeoeMapConfig().navFollowLogSize, old.navFollowLogSize);
		assertEquals(FollowNavigatorType.PREDICTIVE, old.navFollowNavigator);
		assertEquals(GoalSelector.TrailType.BOTH, old.navFollowTrail);
		assertEquals(0.5, old.navFollowAvoidWeight);
		assertEquals(9, old.navRowGap);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(older.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/**
	 * WP-90: margine del goal e tolleranza della direzione di Skeleton: default di oggi (290 e 10), round-trip, valori
	 * fuori intervallo riportati nei limiti, config precedente senza i campi → default senza {@code .corrupt}.
	 */
	@Test
	void skeletonFieldsHaveDefaultsClampAndRoundTrip() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertEquals(290, d.navFollowSkeletonGoalMargin);
		assertEquals(10, d.navFollowSkeletonTurnTolerance);
		assertEquals(290, TeoeMapConfig.DEFAULT_NAV_FOLLOW_SKELETON_GOAL_MARGIN);
		assertEquals(10, TeoeMapConfig.DEFAULT_NAV_FOLLOW_SKELETON_TURN_TOLERANCE);
		JsonObject json = JsonParser.parseString(Files.readString(file())).getAsJsonObject();
		assertEquals(290, json.get("navFollowSkeletonGoalMargin").getAsInt());
		assertEquals(10, json.get("navFollowSkeletonTurnTolerance").getAsInt());

		TeoeMapConfig c = new TeoeMapConfig();
		c.navFollowSkeletonGoalMargin = 1000;
		c.navFollowSkeletonTurnTolerance = 5;
		c.write(file());
		TeoeMapConfig back = TeoeMapConfig.load(file());
		assertEquals(c.toJson(), back.toJson());
		assertEquals(1000, back.navFollowSkeletonGoalMargin);
		assertEquals(5, back.navFollowSkeletonTurnTolerance);

		Files.writeString(file(), """
				{"navFollowSkeletonGoalMargin": 30, "navFollowSkeletonTurnTolerance": 90}
				""", StandardCharsets.UTF_8);
		TeoeMapConfig low = TeoeMapConfig.load(file());
		assertEquals(50, low.navFollowSkeletonGoalMargin, "sotto il minimo (sopra i 30 del rinnovo)");
		assertEquals(45, low.navFollowSkeletonTurnTolerance);
		Files.writeString(file(), """
				{"navFollowSkeletonGoalMargin": 5000, "navFollowSkeletonTurnTolerance": 1}
				""", StandardCharsets.UTF_8);
		TeoeMapConfig high = TeoeMapConfig.load(file());
		assertEquals(1000, high.navFollowSkeletonGoalMargin);
		assertEquals(5, high.navFollowSkeletonTurnTolerance);

		JsonObject older = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		for (String f : List.of("navFollowSkeletonGoalMargin", "navFollowSkeletonTurnTolerance")) {
			assertTrue(older.has(f), f);
			older.remove(f);
		}
		older.addProperty("navFollowPredictDistance", 444);
		Files.writeString(file(), older.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertEquals(290, old.navFollowSkeletonGoalMargin);
		assertEquals(10, old.navFollowSkeletonTurnTolerance);
		assertEquals(444, old.navFollowPredictDistance);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(older.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/**
	 * WP-63: il nuovo default vale solo per chi non ha un valore salvato: un {@code OLD} o un {@code OLD_GEN} scritti da
	 * una versione precedente restano (nessuna migrazione, {@code CONFIG_VERSION} è sempre 1).
	 */
	@Test
	void aSavedTrailKeepsItsValue() throws Exception {
		assertEquals(1, TeoeMapConfig.CONFIG_VERSION);
		for (GoalSelector.TrailType saved : GoalSelector.TrailType.values()) {
			JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
			json.addProperty("navFollowTrail", saved.name());
			Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
			assertEquals(saved, TeoeMapConfig.loadOrCreate(file()).navFollowTrail);
			assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
		}
	}

	/**
	 * WP-32: previsione del terreno accesa e seme di Baritone di default, round-trip (anche un seme negativo e uno oltre
	 * 2^53, che un double non terrebbe), config precedente senza i campi → default senza {@code .corrupt}.
	 */
	@Test
	void elytraFieldsHaveDefaultsAndRoundTrip() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertTrue(d.elytraPredictTerrain);
		assertEquals(146008555100680L, d.elytraNetherSeed);

		for (long seed : new long[] {-4172144997902289642L, (1L << 53) + 1, 0}) {
			TeoeMapConfig c = new TeoeMapConfig();
			c.elytraPredictTerrain = false;
			c.elytraNetherSeed = seed;
			c.write(file());
			TeoeMapConfig back = TeoeMapConfig.load(file());
			assertFalse(back.elytraPredictTerrain);
			assertEquals(seed, back.elytraNetherSeed);
		}

		JsonObject json = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		assertTrue(json.has("elytraPredictTerrain"));
		assertTrue(json.has("elytraNetherSeed"));
		json.remove("elytraPredictTerrain");
		json.remove("elytraNetherSeed");
		json.addProperty("navRowGap", 7);
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertTrue(old.elytraPredictTerrain);
		assertEquals(146008555100680L, old.elytraNetherSeed);
		assertEquals(7, old.navRowGap);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/**
	 * WP-33: opzioni del volo con i default di Baritone, clamp, config del WP-32 senza i campi → default senza
	 * {@code .corrupt}.
	 */
	@Test
	void elytraFlightFieldsHaveDefaultsClampAndRoundTrip() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertTrue(d.elytraAutoSwap);
		assertEquals(5, d.elytraMinimumDurability);
		assertTrue(d.elytraAllowEmergencyLand);
		assertEquals(5, d.elytraMinFireworksBeforeLanding);
		assertFalse(d.elytraConserveFireworks);

		TeoeMapConfig c = new TeoeMapConfig();
		c.elytraAutoSwap = false;
		c.elytraMinimumDurability = 1000;
		c.elytraMinFireworksBeforeLanding = -3;
		c.write(file());
		TeoeMapConfig back = TeoeMapConfig.load(file());
		assertFalse(back.elytraAutoSwap);
		assertEquals(TeoeMapConfig.MAX_ELYTRA_MINIMUM_DURABILITY, back.elytraMinimumDurability);
		assertEquals(TeoeMapConfig.MIN_ELYTRA_MIN_FIREWORKS, back.elytraMinFireworksBeforeLanding);

		JsonObject wp32 = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		for (String f : new String[] {"elytraAutoSwap", "elytraMinimumDurability",
				"elytraAllowEmergencyLand", "elytraMinFireworksBeforeLanding", "elytraConserveFireworks"}) {
			assertTrue(wp32.has(f), f);
			wp32.remove(f);
		}
		wp32.addProperty("navRowGap", 9);
		Files.writeString(file(), wp32.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertTrue(old.elytraAutoSwap);
		assertEquals(5, old.elytraMinFireworksBeforeLanding);
		assertEquals(9, old.navRowGap);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
	}

	/** WP-59: protocollo dei setback spento di default, round-trip, config del WP-58 senza il campo → default. */
	@Test
	void elytraSetbackRecoveryHasDefaultAndRoundTrip() throws Exception {
		assertFalse(TeoeMapConfig.loadOrCreate(file()).elytraSetbackRecovery);
		assertFalse(FlightSettings.fromConfig(new TeoeMapConfig()).setbackRecovery());

		TeoeMapConfig c = new TeoeMapConfig();
		c.elytraSetbackRecovery = true;
		c.write(file());
		assertTrue(TeoeMapConfig.load(file()).elytraSetbackRecovery);

		JsonObject wp58 = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		assertTrue(wp58.has("elytraSetbackRecovery"));
		wp58.remove("elytraSetbackRecovery");
		wp58.addProperty("elytraAutoSwap", false);
		Files.writeString(file(), wp58.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertFalse(old.elytraSetbackRecovery);
		assertFalse(old.elytraAutoSwap);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(wp58.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/** WP-34: decollo automatico acceso di default, round-trip, config del WP-36 senza il campo → default. */
	@Test
	void elytraAutoTakeoffHasDefaultAndRoundTrip() throws Exception {
		assertTrue(TeoeMapConfig.loadOrCreate(file()).elytraAutoTakeoff);

		TeoeMapConfig c = new TeoeMapConfig();
		c.elytraAutoTakeoff = false;
		c.write(file());
		assertFalse(TeoeMapConfig.load(file()).elytraAutoTakeoff);

		JsonObject wp36 = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		assertTrue(wp36.has("elytraAutoTakeoff"));
		wp36.remove("elytraAutoTakeoff");
		wp36.addProperty("elytraRenderRaytraces", true);
		Files.writeString(file(), wp36.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertTrue(old.elytraAutoTakeoff);
		assertTrue(old.elytraRenderRaytraces);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(wp36.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/**
	 * WP-36: opzioni del disegno nel mondo con i default di Baritone, round-trip, config del WP-33 senza i campi →
	 * default senza {@code .corrupt}.
	 */
	@Test
	void elytraRenderFieldsHaveDefaultsAndRoundTrip() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertTrue(d.elytraRenderPath);
		assertTrue(d.elytraRenderSimulation);
		assertFalse(d.elytraRenderRaytraces);

		TeoeMapConfig c = new TeoeMapConfig();
		c.elytraRenderPath = false;
		c.elytraRenderSimulation = false;
		c.elytraRenderRaytraces = true;
		c.write(file());
		TeoeMapConfig back = TeoeMapConfig.load(file());
		assertFalse(back.elytraRenderPath);
		assertFalse(back.elytraRenderSimulation);
		assertTrue(back.elytraRenderRaytraces);

		JsonObject wp33 = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		for (String f : new String[] {"elytraRenderPath", "elytraRenderSimulation", "elytraRenderRaytraces"}) {
			assertTrue(wp33.has(f), f);
			wp33.remove(f);
		}
		wp33.addProperty("elytraAutoSwap", false);
		Files.writeString(file(), wp33.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertTrue(old.elytraRenderPath);
		assertTrue(old.elytraRenderSimulation);
		assertFalse(old.elytraRenderRaytraces);
		assertFalse(old.elytraAutoSwap);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(wp33.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
	}

	/**
	 * WP-37: modalità di volo {@code LEGIT} e 30 blocchi/s di default, round-trip, velocità riportata nell'intervallo,
	 * modalità sconosciuta → default, config del WP-36 senza i campi → default senza {@code .corrupt}.
	 */
	@Test
	void elytraFlightModeAndSpeedHaveDefaultsClampAndRoundTrip() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertEquals(FlightMode.LEGIT, d.elytraFlightMode);
		assertEquals(30, d.elytraFlightSpeed);
		assertEquals(1.5, FlightSettings.fromConfig(d).flightSpeed(), 1e-9, "blocchi/tick");

		TeoeMapConfig c = new TeoeMapConfig();
		c.elytraFlightMode = FlightMode.VANILLA;
		c.elytraFlightSpeed = 120;
		c.write(file());
		TeoeMapConfig back = TeoeMapConfig.load(file());
		assertEquals(FlightMode.VANILLA, back.elytraFlightMode);
		assertEquals(120, back.elytraFlightSpeed);
		assertEquals("VANILLA", JsonParser.parseString(Files.readString(file())).getAsJsonObject()
				.get("elytraFlightMode").getAsString());

		// WP-41: PACKET è una modalità vera
		c.elytraFlightMode = FlightMode.PACKET;
		c.write(file());
		assertEquals(FlightMode.PACKET, TeoeMapConfig.load(file()).elytraFlightMode);
		assertEquals("PACKET", JsonParser.parseString(Files.readString(file())).getAsJsonObject()
				.get("elytraFlightMode").getAsString());

		// WP-54: METEOR_PACKET (WP-44) è stata tolta: una config che la usa torna al default, senza .corrupt
		Files.writeString(file(), "{\"elytraFlightSpeed\": 80, \"elytraFlightMode\": \"METEOR_PACKET\"}",
				StandardCharsets.UTF_8);
		TeoeMapConfig meteor = TeoeMapConfig.loadOrCreate(file());
		assertEquals(FlightMode.LEGIT, meteor.elytraFlightMode, "modalità tolta");
		assertEquals(80, meteor.elytraFlightSpeed);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));

		Files.writeString(file(), "{\"elytraFlightSpeed\": 1000, \"elytraFlightMode\": \"TURBO\"}",
				StandardCharsets.UTF_8);
		TeoeMapConfig clamped = TeoeMapConfig.load(file());
		assertEquals(FlightSettings.MAX_FLIGHT_SPEED, clamped.elytraFlightSpeed);
		assertEquals(FlightMode.LEGIT, clamped.elytraFlightMode, "modalità sconosciuta");
		Files.writeString(file(), "{\"elytraFlightSpeed\": 0, \"elytraFlightMode\": null}", StandardCharsets.UTF_8);
		clamped = TeoeMapConfig.load(file());
		assertEquals(FlightSettings.MIN_FLIGHT_SPEED, clamped.elytraFlightSpeed);
		assertEquals(FlightMode.LEGIT, clamped.elytraFlightMode);

		JsonObject wp36 = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		for (String f : new String[] {"elytraFlightMode", "elytraFlightSpeed"}) {
			assertTrue(wp36.has(f), f);
			wp36.remove(f);
		}
		wp36.addProperty("elytraAutoTakeoff", false);
		Files.writeString(file(), wp36.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig old = TeoeMapConfig.loadOrCreate(file());
		assertEquals(FlightMode.LEGIT, old.elytraFlightMode);
		assertEquals(30, old.elytraFlightSpeed);
		assertFalse(old.elytraAutoTakeoff);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
	}

	/** WP-37: margine dai chunk non caricati: default, round-trip, intervallo, config senza il campo. */
	@Test
	void elytraChunkMarginHasDefaultClampAndRoundTrip() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertEquals(0, d.elytraUnloadedChunkMargin);

		TeoeMapConfig c = new TeoeMapConfig();
		c.elytraUnloadedChunkMargin = 3;
		c.write(file());
		TeoeMapConfig back = TeoeMapConfig.load(file());
		assertEquals(3, back.elytraUnloadedChunkMargin);
		assertEquals(3, FlightSettings.fromConfig(back).unloadedChunkMargin());

		Files.writeString(file(), "{\"elytraUnloadedChunkMargin\": 99}", StandardCharsets.UTF_8);
		assertEquals(FlightSettings.MAX_UNLOADED_CHUNK_MARGIN, TeoeMapConfig.load(file()).elytraUnloadedChunkMargin);
		Files.writeString(file(), "{\"elytraUnloadedChunkMargin\": -2}", StandardCharsets.UTF_8);
		assertEquals(0, TeoeMapConfig.load(file()).elytraUnloadedChunkMargin);

		JsonObject older = JsonParser.parseString(new TeoeMapConfig().toJson()).getAsJsonObject();
		assertTrue(older.has("elytraUnloadedChunkMargin"));
		older.remove("elytraUnloadedChunkMargin");
		Files.writeString(file(), older.toString(), StandardCharsets.UTF_8);
		assertEquals(0, TeoeMapConfig.loadOrCreate(file()).elytraUnloadedChunkMargin);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
	}

	/**
	 * WP-45: {@code FlightSettings} con la firma nuova; dalla config di default = {@link FlightSettings#defaults()}. Le
	 * tre impostazioni tolte dalla config sono costanti con il vecchio default.
	 */
	@Test
	void flightSettingsFromConfigAndDefaults() {
		assertEquals(FlightSettings.defaults(), FlightSettings.fromConfig(new TeoeMapConfig()));
		TeoeMapConfig c = new TeoeMapConfig();
		c.elytraAutoSwap = false;
		c.elytraMinimumDurability = 7;
		c.elytraAllowEmergencyLand = false;
		c.elytraMinFireworksBeforeLanding = 9;
		c.elytraConserveFireworks = true;
		c.elytraAutoTakeoff = false;
		c.elytraRenderPath = false;
		c.elytraRenderSimulation = false;
		c.elytraRenderRaytraces = true;
		c.elytraFlightMode = FlightMode.PACKET;
		c.elytraFlightSpeed = 100;
		c.elytraUnloadedChunkMargin = 2;
		c.elytraSetbackRecovery = true;
		assertEquals(new FlightSettings(false, 7, false, 9, true, false, false, false, true, FlightMode.PACKET, 5.0, 2, true),
				FlightSettings.fromConfig(c));
		assertEquals(0.2, FlightSettings.MINIMUM_AVOIDANCE);
		assertTrue(FlightSettings.FREE_LOOK);
		assertTrue(FlightSettings.RENDER_IGNORE_DEPTH);
	}

	/**
	 * WP-83: {@code navElytraEngine} di nuovo (tolto nel WP-35, stesso nome): default {@code TEOE}, round-trip, una config
	 * del WP-33 con {@code "BARITONE"} lo riprende, valore sconosciuto o {@code null} → default, config senza il campo →
	 * default; sempre senza {@code .corrupt}, altre opzioni conservate e file non riscritto alla lettura.
	 * {@code navBaritoneReachRadius} mantiene il nome.
	 */
	@Test
	void elytraEngineHasDefaultRoundTripAndAcceptsTheWp33Value() throws Exception {
		TeoeMapConfig d = TeoeMapConfig.loadOrCreate(file());
		assertEquals(ElytraEngine.TEOE, d.navElytraEngine);

		TeoeMapConfig c = new TeoeMapConfig();
		c.navElytraEngine = ElytraEngine.BARITONE;
		c.write(file());
		assertEquals(ElytraEngine.BARITONE, TeoeMapConfig.load(file()).navElytraEngine);
		assertEquals("BARITONE", JsonParser.parseString(Files.readString(file())).getAsJsonObject()
				.get("navElytraEngine").getAsString());

		TeoeMapConfig old = new TeoeMapConfig();
		old.navBaritoneReachRadius = 120;
		old.elytraAutoSwap = false;
		JsonObject json = JsonParser.parseString(old.toJson()).getAsJsonObject();
		assertTrue(json.has("navBaritoneReachRadius"), "nome storico del campo");
		json.remove("navElytraEngine");
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);
		TeoeMapConfig missing = TeoeMapConfig.loadOrCreate(file());
		assertEquals(ElytraEngine.TEOE, missing.navElytraEngine, "config senza il campo");
		assertEquals(120, missing.navBaritoneReachRadius);
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));

		for (String engine : new String[] {"BARITONE", "TEOE", "PIPPO", null}) {
			if (engine == null) {
				json.add("navElytraEngine", JsonNull.INSTANCE);
			} else {
				json.addProperty("navElytraEngine", engine);
			}
			Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);

			TeoeMapConfig e = TeoeMapConfig.loadOrCreate(file());
			ElytraEngine expected = "BARITONE".equals(engine) ? ElytraEngine.BARITONE : ElytraEngine.TEOE;
			assertEquals(expected, e.navElytraEngine, engine);
			assertEquals(120, e.navBaritoneReachRadius, engine);
			assertFalse(e.elytraAutoSwap, engine);
			assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")), engine);
			assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
			assertEquals(expected.name(), JsonParser.parseString(e.toJson()).getAsJsonObject()
					.get("navElytraEngine").getAsString(), "al salvataggio il valore normalizzato");
		}
	}

	/**
	 * WP-26: una config della V1 (3 stati, senza i campi nuovi) si legge senza {@code .corrupt}: colori di default del
	 * nuovo stato, file non riscritto; la priorità salvata si ignora (WP-45: fissa, con SOFT_OLD dopo OLD_GEN).
	 */
	@Test
	void v1ConfigWithThreeStatesIsCompleted() throws Exception {
		TeoeMapConfig current = new TeoeMapConfig();
		current.setColor(DimKey.NETHER, CellState.OLD, 0xFF00FF00);
		JsonObject json = JsonParser.parseString(current.toJson()).getAsJsonObject();
		for (var dimColors : json.getAsJsonObject("colors").entrySet()) {
			dimColors.getValue().getAsJsonObject().remove("SOFT_OLD");
		}
		// priorità della V1 con 3 stati: dal WP-45 il campo si ignora (priorità fissa)
		json.add("priority", JsonParser.parseString("[\"NEW\",\"OLD_GEN\",\"OLD\"]"));
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);

		TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
		assertEquals(ColorPalette.DEFAULT_PRIORITY, c.palette().priority());
		for (DimKey dim : TeoeMapConfig.KNOWN_DIMS) {
			assertEquals(ColorPalette.DEFAULT_SOFT_OLD, c.color(dim, CellState.SOFT_OLD), dim.id());
		}
		assertEquals(0xFF00FF00, c.color(DimKey.NETHER, CellState.OLD));
		assertEquals(List.of(CellState.OLD, CellState.OLD_GEN), c.navTrailStates, "SOFT_OLD non è una trail di default");
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file()));
		assertEquals(ColorPalette.DEFAULT_SOFT_OLD, c.palette().colorOf(DimKey.NETHER, CellState.SOFT_OLD));
	}

	/**
	 * WP-45: una config con tutti i 13 campi diventati costanti (valori diversi dalle costanti, più
	 * {@code recentOldWindowSec} del WP-26) si legge senza {@code .corrupt}: gli altri campi restano, il file non si
	 * riscrive alla lettura, al salvataggio i campi tolti spariscono e valgono le costanti.
	 */
	@Test
	void configWithTheRemovedOptionsLoadsWithoutCorrupt() throws Exception {
		TeoeMapConfig current = new TeoeMapConfig();
		current.showGrid = false;
		current.navRowGap = 20;
		current.navLookReachRadius = 100;
		current.elytraFlightSpeed = 90;
		current.elytraUnloadedChunkMargin = 2;
		current.setColor(DimKey.NETHER, CellState.NEW, 0xFF123456);
		JsonObject json = JsonParser.parseString(current.toJson()).getAsJsonObject();
		json.add("priority", JsonParser.parseString("[\"OLD\",\"NEW\",\"OLD_GEN\",\"SOFT_OLD\"]"));
		json.addProperty("hoverHighlight", false);
		json.addProperty("dataBudgetMb", 512);
		json.addProperty("textureBudget", 1024);
		json.addProperty("uploadsPerFrame", 3);
		json.addProperty("flushIntervalSec", 120);
		json.addProperty("screenshotMaxPx", 4096);
		json.addProperty("elytraMinimumAvoidance", 0.6f);
		json.addProperty("elytraFreeLook", false);
		json.addProperty("elytraRenderIgnoreDepth", false);
		json.addProperty("recentOldDetection", false);
		json.addProperty("recentOldMinSignals", 7);
		json.addProperty("recentOldPlayerRadius", 20);
		json.addProperty("recentOldWindowSec", 10);
		for (String f : REMOVED_FIELDS) {
			assertTrue(json.has(f), f);
		}
		Files.writeString(file(), json.toString(), StandardCharsets.UTF_8);

		TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(json.toString(), Files.readString(file()), "il file non viene riscritto alla lettura");
		assertFalse(c.showGrid);
		assertEquals(20, c.navRowGap);
		assertEquals(100, c.navLookReachRadius);
		assertEquals(90, c.elytraFlightSpeed);
		assertEquals(2, c.elytraUnloadedChunkMargin);
		assertEquals(0xFF123456, c.color(DimKey.NETHER, CellState.NEW));
		assertEquals(current.toJson(), c.toJson());
		assertEquals(ColorPalette.DEFAULT_PRIORITY, c.palette().priority(), "priorità salvata ignorata");

		c.write(file());
		JsonObject saved = JsonParser.parseString(Files.readString(file())).getAsJsonObject();
		for (String f : REMOVED_FIELDS) {
			assertFalse(saved.has(f), "al salvataggio il campo sparisce: " + f);
		}
		assertFalse(saved.has("recentOldWindowSec"));
		assertFalse(saved.get("showGrid").getAsBoolean());
		assertEquals(20, saved.get("navRowGap").getAsInt());
	}

	/** Il nome storico dello stato (fino al WP-75), come lo scriveva la V2 in {@code colors} e {@code navTrailStates}. */
	private static final String LEGACY_SOFT_OLD = "OLD_RECENT";

	/**
	 * WP-75: una config della V2, con il nome storico dello stato come chiave di {@code colors} e in
	 * {@code navTrailStates}, si legge identica (colore personalizzato e stato delle trail conservati), senza
	 * {@code .corrupt} e senza riscrivere il file; al salvataggio il file scrive {@code SOFT_OLD}.
	 */
	@Test
	void v2ConfigWithTheLegacyStateNameKeepsColorsAndTrailStates() throws Exception {
		TeoeMapConfig current = new TeoeMapConfig();
		current.setColor(DimKey.NETHER, CellState.SOFT_OLD, 0xFF112233);
		current.setColor(DimKey.OVERWORLD, CellState.SOFT_OLD, 0x80445566);
		current.navTrailStates = List.of(CellState.OLD, CellState.SOFT_OLD);
		String v2 = current.toJson().replace("\"SOFT_OLD\"", "\"" + LEGACY_SOFT_OLD + "\"");
		assertFalse(v2.contains("SOFT_OLD"), "la config di prova ha solo il nome storico");
		assertTrue(v2.contains(LEGACY_SOFT_OLD));
		Files.writeString(file(), v2, StandardCharsets.UTF_8);

		TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(v2, Files.readString(file()), "il file non viene riscritto alla lettura");
		assertEquals(0xFF112233, c.color(DimKey.NETHER, CellState.SOFT_OLD));
		assertEquals(0x80445566, c.color(DimKey.OVERWORLD, CellState.SOFT_OLD));
		assertEquals(ColorPalette.DEFAULT_SOFT_OLD, c.color(DimKey.END, CellState.SOFT_OLD));
		assertEquals(0xFF112233, c.palette().colorOf(DimKey.NETHER, CellState.SOFT_OLD));
		assertEquals(List.of(CellState.OLD, CellState.SOFT_OLD), c.navTrailStates);
		assertEquals(current.toJson(), c.toJson(), "identica alla config scritta col nome nuovo");

		c.write(file());
		String saved = Files.readString(file());
		assertFalse(saved.contains(LEGACY_SOFT_OLD), "al salvataggio il nome storico sparisce");
		JsonObject json = JsonParser.parseString(saved).getAsJsonObject();
		assertEquals("#FF112233", json.getAsJsonObject("colors").getAsJsonObject(DimKey.NETHER.id())
				.get("SOFT_OLD").getAsString());
		assertEquals("[\"OLD\",\"SOFT_OLD\"]", json.get("navTrailStates").toString());
	}

	/** WP-75: il nome storico vale anche da solo nella lista delle trail (le altre voci della config di default). */
	@Test
	void legacyStateNameAloneInTrailStates() throws Exception {
		Files.writeString(file(), "{ \"navTrailStates\": [\"" + LEGACY_SOFT_OLD + "\"] }", StandardCharsets.UTF_8);
		TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
		assertFalse(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(List.of(CellState.SOFT_OLD), c.navTrailStates);
	}

	/**
	 * WP-75: tutte e due le chiavi nella stessa dimensione (solo a mano) sono una chiave doppia per Gson, come
	 * {@code "NEW"} scritto due volte: il file va in {@code .corrupt} (recuperabile) e si riparte dai default. Nessuna
	 * regola in più.
	 */
	@Test
	void bothStateNamesInOneDimensionAreADuplicateKey() throws Exception {
		Files.writeString(file(), "{ \"colors\": { \"" + DimKey.NETHER.id() + "\": { \"" + LEGACY_SOFT_OLD
				+ "\": \"#FF000001\", \"SOFT_OLD\": \"#FF000002\" } } }", StandardCharsets.UTF_8);
		TeoeMapConfig c = TeoeMapConfig.loadOrCreate(file());
		assertTrue(Files.exists(dir.resolve(TeoeMapConfig.FILE_NAME + ".corrupt")));
		assertEquals(ColorPalette.DEFAULT_SOFT_OLD, c.color(DimKey.NETHER, CellState.SOFT_OLD));
	}
}
