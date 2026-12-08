package com.teoe.map.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.teoe.map.config.ConfigEntries.Action;
import com.teoe.map.config.ConfigEntries.BoolEntry;
import com.teoe.map.config.ConfigEntries.Category;
import com.teoe.map.config.ConfigEntries.ColorEntry;
import com.teoe.map.config.ConfigEntries.DoubleEntry;
import com.teoe.map.config.ConfigEntries.Draft;
import com.teoe.map.config.ConfigEntries.Entry;
import com.teoe.map.config.ConfigEntries.EnumEntry;
import com.teoe.map.config.ConfigEntries.Group;
import com.teoe.map.config.ConfigEntries.IntEntry;
import com.teoe.map.config.ConfigEntries.Joined;
import com.teoe.map.config.ConfigEntries.Key;
import com.teoe.map.config.ConfigEntries.Kind;
import com.teoe.map.config.ConfigEntries.Label;
import com.teoe.map.config.ConfigEntries.LongEntry;
import com.teoe.map.config.ConfigEntries.Node;
import com.teoe.map.config.ConfigEntries.Note;
import com.teoe.map.config.ConfigEntries.PercentEntry;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.elytra.FlightMode;
import com.teoe.map.minimap.MinimapPosition;
import com.teoe.map.nav.ElytraEngine;
import com.teoe.map.nav.follow.FollowNavigatorType;
import com.teoe.map.nav.follow.GoalSelector;
import com.teoe.map.nav.plan.TrailGapFiller;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Il modello delle voci della schermata di config (WP-76): ogni campo della tabella di GUIDE §14 ha la sua voce nella
 * categoria giusta, stesse voci e stesso ordine della schermata di Cloth Config, default, limiti uguali a
 * {@code sanitize}, parsing dei campi, percentuali × 100, ripristino, <i>Annulla</i> e <i>Fatto</i> sulla bozza,
 * chiavi tradotte.
 */
class ConfigEntriesTest {
	private static final double EPS = 1e-9;

	/** Campo della config → categoria (tabella di GUIDE §14). */
	private static final Map<String, String> CATEGORY_OF = new LinkedHashMap<>();

	static {
		CATEGORY_OF.put("colors", "colors");
		CATEGORY_OF.put("overlayNetherAlpha", "overlay");
		CATEGORY_OF.put("overlayInset", "overlay");
		CATEGORY_OF.put("backgroundOpacity", "map");
		CATEGORY_OF.put("showGrid", "map");
		CATEGORY_OF.put("showHighways", "map");
		CATEGORY_OF.put("highwayColor", "map");
		CATEGORY_OF.put("drawingLineColor", "map");
		CATEGORY_OF.put("drawingLineWidth", "map");
		CATEGORY_OF.put("drawingFillColor", "map");
		CATEGORY_OF.put("hideCoords", "map");
		CATEGORY_OF.put("showPins", "map");
		CATEGORY_OF.put("screenshotCheckpoints", "map");
		CATEGORY_OF.put("screenshotPins", "map");
		CATEGORY_OF.put("minimapEnabled", "minimap");
		CATEGORY_OF.put("minimapPosition", "minimap");
		CATEGORY_OF.put("minimapSize", "minimap");
		for (String f : List.of("navBaritoneReachRadius", "navLookReachRadius", "navRowGap", "navSpiralGap",
				"navSpiralTurns", "navTrailStates", "navTrailEdgeExclusion", "navTrailFill", "navTrailFillRadius",
				"navTrailFillMode", "navTrailSkipLoaded", "navFollowNavigator", "navFollowTrail", "navFollowLogSize",
				"navFollowPredictDistance", "navFollowHopWeight", "navFollowDirectionWindow", "navFollowRecencyWeight",
				"navFollowDirectionWeight", "navFollowAvoidWeight", "navFollowSkeletonGoalMargin",
				"navFollowSkeletonTurnTolerance")) {
			CATEGORY_OF.put(f, "nav");
		}
		for (String f : List.of("navElytraEngine", "elytraPredictTerrain", "elytraNetherSeed", "elytraAutoSwap", "elytraSetbackRecovery",
				"elytraMinimumDurability", "elytraAllowEmergencyLand", "elytraMinFireworksBeforeLanding",
				"elytraConserveFireworks", "elytraAutoTakeoff", "elytraFlightMode", "elytraFlightSpeed",
				"elytraUnloadedChunkMargin", "elytraRenderPath", "elytraRenderSimulation", "elytraRenderRaytraces")) {
			CATEGORY_OF.put(f, "elytra");
		}
	}

	private static Entry<?> entry(String id) {
		for (Entry<?> e : ConfigEntries.all()) {
			if (e.id().equals(id)) {
				return e;
			}
		}
		throw new AssertionError("voce mancante: " + id);
	}

	private static Category category(String id) {
		for (Category c : ConfigEntries.categories()) {
			if (c.id().equals(id)) {
				return c;
			}
		}
		throw new AssertionError("categoria mancante: " + id);
	}

	// ------------------------------------------------------------------ struttura

	@Test
	void categoriesInTheOrderOfTheOldScreen() {
		List<String> ids = new ArrayList<>();
		for (Category c : ConfigEntries.categories()) {
			ids.add(c.id());
			assertEquals(new Key(ConfigEntries.KEY + c.id()), c.title());
		}
		assertEquals(List.of("colors", "overlay", "map", "minimap", "nav", "elytra"), ids);
	}

	@Test
	void everyFieldOfTheGuideTableHasItsEntryInTheRightCategory() {
		for (Map.Entry<String, String> f : CATEGORY_OF.entrySet()) {
			List<String> found = new ArrayList<>();
			for (Category c : ConfigEntries.categories()) {
				for (Entry<?> e : c.entries()) {
					if (e.field().equals(f.getKey())) {
						found.add(c.id());
					}
				}
			}
			assertFalse(found.isEmpty(), "nessuna voce per " + f.getKey());
			for (String cat : found) {
				assertEquals(f.getValue(), cat, f.getKey());
			}
		}
	}

	@Test
	void everyConfigFieldIsInTheTableAndEveryEntryHasARealField() throws ReflectiveOperationException {
		Set<String> fields = new TreeSet<>();
		for (Field f : TeoeMapConfig.class.getDeclaredFields()) {
			if (!Modifier.isStatic(f.getModifiers()) && !f.getName().equals("configVersion")) {
				fields.add(f.getName());
			}
		}
		assertEquals(new TreeSet<>(CATEGORY_OF.keySet()), fields, "un campo nuovo vuole la sua voce (GUIDE §3)");
		for (Entry<?> e : ConfigEntries.all()) {
			assertNotNull(TeoeMapConfig.class.getDeclaredField(e.field()), e.id());
		}
	}

	@Test
	void sameEntriesInTheSameOrderAsTheOldScreen() {
		assertEquals(List.of("overlay.nether_alpha", "overlay.inset"), ids(category("overlay")));
		assertEquals(List.of("map.background", "map.grid", "map.show_highways", "map.highway_color",
				"map.drawing_line_color", "map.drawing_line_width", "map.drawing_fill_color",
				"map.hide_coords", "map.show_pins",
				"map.screenshot_checkpoints", "map.screenshot_pins"), ids(category("map")));
		assertEquals(List.of("minimap.enabled", "minimap.position", "minimap.size"), ids(category("minimap")));
		List<String> trail = new ArrayList<>();
		for (CellState s : TeoeMapConfig.STATES) {
			trail.add("nav.trail_states." + s.name().toLowerCase(java.util.Locale.ROOT));
		}
		List<String> nav = new ArrayList<>(List.of("nav.baritone_reach", "nav.look_reach", "nav.row_gap",
				"nav.spiral_gap", "nav.spiral_turns"));
		nav.addAll(trail);
		nav.addAll(List.of("nav.trail_edge_exclusion", "nav.trail_fill", "nav.trail_fill_radius",
				"nav.trail_fill_mode", "nav.trail_skip_loaded", "nav.follow_navigator", "nav.follow_trail",
				"nav.follow_skeleton_goal_margin", "nav.follow_skeleton_turn_tolerance", "nav.follow_predict_distance",
				"nav.follow_hop_weight", "nav.follow_direction_window", "nav.follow_recency_weight",
				"nav.follow_direction_weight", "nav.follow_avoid_weight", "nav.follow_log_size"));
		assertEquals(nav, ids(category("nav")));
		assertEquals(List.of("elytra.engine", "elytra.predict_terrain", "elytra.nether_seed", "elytra.flight_mode",
				"elytra.flight_speed", "elytra.unloaded_chunk_margin", "elytra.auto_swap", "elytra.setback_recovery",
				"elytra.minimum_durability", "elytra.emergency_land", "elytra.min_fireworks",
				"elytra.conserve_fireworks", "elytra.auto_takeoff", "elytra.render_path", "elytra.render_simulation",
				"elytra.render_raytraces"), ids(category("elytra")));
		// Colori: la nota, poi un gruppo per dimensione nota, una voce per stato
		List<Node> colors = category("colors").nodes();
		assertEquals(new Note(new Key(ConfigEntries.KEY + "colors.note")), colors.getFirst());
		assertEquals(1 + TeoeMapConfig.KNOWN_DIMS.size(), colors.size());
		for (int i = 0; i < TeoeMapConfig.KNOWN_DIMS.size(); i++) {
			Group g = (Group) colors.get(i + 1);
			assertEquals(TeoeMapConfig.STATES.size(), g.entries().size());
			assertEquals(TeoeMapConfig.KNOWN_DIMS.get(i).equals(DimKey.OVERWORLD), g.expanded(), g.id());
			for (int j = 0; j < g.entries().size(); j++) {
				Entry<?> e = g.entries().get(j);
				assertEquals(Kind.COLOR, e.kind());
				assertEquals(ConfigEntries.stateName(TeoeMapConfig.STATES.get(j)), e.name());
			}
		}
	}

	@Test
	void importFromXaeroPlusIsTheLastNodeOfTheMapTab() {
		// WP-98: un bottone, non una voce: nessun campo della config, nessun valore nella bozza
		List<Node> nodes = category("map").nodes();
		Action a = assertInstanceOf(Action.class, nodes.getLast());
		assertEquals(ConfigEntries.IMPORT_XAEROPLUS, a.id());
		assertEquals(new Key(ConfigEntries.KEY + "map.import_xaeroplus"), a.title());
		assertEquals(new Key(ConfigEntries.KEY + "map.import_xaeroplus.tooltip"), a.tooltip());
		assertEquals(new Key(ConfigEntries.KEY + "map.import_xaeroplus.unavailable"), a.unavailableTooltip());
		for (Category c : ConfigEntries.categories()) {
			assertEquals(c.id().equals("map") ? 1 : 0, c.nodes().stream().filter(n -> n instanceof Action).count());
		}
	}

	@Test
	void groupsAsInTheOldScreen() {
		Map<String, Group> groups = new LinkedHashMap<>();
		for (Category c : ConfigEntries.categories()) {
			for (Node n : c.nodes()) {
				if (n instanceof Group g) {
					groups.put(g.id(), g);
				}
			}
		}
		assertEquals(List.of("colors.overworld", "colors.the_nether", "colors.the_end", "map.highways", "map.drawings",
				"nav.trail_states", "nav.follow"), new ArrayList<>(groups.keySet()));
		assertFalse(groups.get("map.highways").expanded(), "le highway (WP-94) sono chiuse di default");
		assertEquals(List.of("map.show_highways", "map.highway_color"),
				groups.get("map.highways").entries().stream().map(Entry::id).toList());
		assertEquals(Kind.COLOR, groups.get("map.highways").entries().get(1).kind());
		// WP-95: il gruppo dei disegni, chiuso di default, dopo le highway; WP-97: tre voci, via Mostra i disegni
		assertFalse(groups.get("map.drawings").expanded(), "i disegni (WP-95) sono chiusi di default");
		assertEquals(List.of("map.drawing_line_color", "map.drawing_line_width", "map.drawing_fill_color"),
				groups.get("map.drawings").entries().stream().map(Entry::id).toList());
		assertEquals(List.of(Kind.COLOR, Kind.INT_SLIDER, Kind.COLOR),
				groups.get("map.drawings").entries().stream().map(Entry::kind).toList());
		IntEntry width = (IntEntry) groups.get("map.drawings").entries().get(1);
		assertEquals(TeoeMapConfig.MIN_DRAWING_LINE_WIDTH, width.min());
		assertEquals(TeoeMapConfig.MAX_DRAWING_LINE_WIDTH, width.max());
		assertTrue(groups.get("nav.trail_states").expanded());
		assertFalse(groups.get("nav.follow").expanded(), "il trail follower è chiuso di default");
		assertEquals(new Key(ConfigEntries.KEY + "nav.follow.tooltip"), groups.get("nav.follow").tooltip());
		assertEquals(11, groups.get("nav.follow").entries().size());
	}

	@Test
	void kindsOfTheControls() {
		assertEquals(Kind.PERCENT, entry("overlay.nether_alpha").kind());
		assertEquals(Kind.PERCENT, entry("map.background").kind());
		assertEquals(Kind.BOOL, entry("map.grid").kind());
		assertEquals(Kind.ENUM, entry("minimap.position").kind());
		assertEquals(Kind.INT_SLIDER, entry("minimap.size").kind());
		assertEquals(Kind.INT, entry("nav.row_gap").kind());
		assertEquals(Kind.DOUBLE, entry("nav.follow_hop_weight").kind());
		assertEquals(Kind.LONG, entry("elytra.nether_seed").kind());
		assertEquals(Kind.ENUM, entry("elytra.flight_mode").kind());
		assertEquals(Kind.ENUM, entry("elytra.engine").kind());
		assertEquals(Kind.ENUM, entry("nav.trail_fill_mode").kind());
		assertEquals(Kind.BOOL, entry("nav.trail_states.old").kind());
	}

	@Test
	void idsAreUnique() {
		Set<String> seen = new HashSet<>();
		for (Entry<?> e : ConfigEntries.all()) {
			assertTrue(seen.add(e.id()), "id doppio: " + e.id());
		}
	}

	@Test
	void tooltipsAsInTheOldScreen() {
		// senza tooltip: la griglia, i colori, gli stati delle trail
		assertNull(entry("map.grid").tooltip());
		assertNull(entry("colors.overworld.new").tooltip());
		assertNull(entry("nav.trail_states.old").tooltip());
		// con l'intervallo: interi (min, max) e decimali (0, max intero)
		assertEquals(new Key(ConfigEntries.KEY + "nav.row_gap.tooltip", TeoeMapConfig.MIN_NAV_GAP,
				TeoeMapConfig.MAX_NAV_GAP), entry("nav.row_gap").tooltip());
		assertEquals(new Key(ConfigEntries.KEY + "nav.follow_recency_weight.tooltip", 0, 5),
				entry("nav.follow_recency_weight").tooltip());
		assertEquals(new Key(ConfigEntries.KEY + "overlay.inset.tooltip"), entry("overlay.inset").tooltip());
	}

	// ------------------------------------------------------------------ default e limiti

	@Test
	void defaultsAreThoseOfANewConfig() {
		TeoeMapConfig d = new TeoeMapConfig();
		for (Entry<?> e : ConfigEntries.all()) {
			assertEquals(e.defaultValue(), e.get(d), e.id());
			assertTrue(e.isDefault(d), e.id());
		}
		assertEquals(TeoeMapConfig.defaultColor(CellState.NEW), entry("colors.the_nether.new").defaultValue());
		assertEquals(Boolean.TRUE, entry("nav.trail_states.old").defaultValue());
		assertEquals(Boolean.FALSE, entry("nav.trail_states.new").defaultValue());
	}

	@Test
	void intLimitsAreThoseOfSanitize() {
		int checked = 0;
		for (Entry<?> e : ConfigEntries.all()) {
			if (e instanceof IntEntry i) {
				checked++;
				TeoeMapConfig c = new TeoeMapConfig();
				i.set(c, i.min() - 1);
				c.sanitize();
				assertEquals(i.min(), i.get(c), i.id() + " sotto il minimo");
				i.set(c, i.max() + 1);
				c.sanitize();
				assertEquals(i.max(), i.get(c), i.id() + " sopra il massimo");
				i.set(c, i.min());
				c.sanitize();
				assertEquals(i.min(), i.get(c), i.id());
				i.set(c, i.max());
				c.sanitize();
				assertEquals(i.max(), i.get(c), i.id());
				assertEquals(i.min(), i.parse(Integer.toString(i.min())), i.id());
				assertEquals(i.max(), i.parse(Integer.toString(i.max())), i.id());
				assertNull(i.parse(Integer.toString(i.min() - 1)), i.id());
				assertNull(i.parse(Integer.toString(i.max() + 1)), i.id());
			}
		}
		assertEquals(18, checked); // WP-95: drawingLineWidth
	}

	@Test
	void doubleLimitsAreThoseOfSanitize() {
		int checked = 0;
		for (Entry<?> e : ConfigEntries.all()) {
			if (e instanceof DoubleEntry d) {
				checked++;
				TeoeMapConfig c = new TeoeMapConfig();
				d.set(c, d.min() - 1);
				c.sanitize();
				assertEquals(d.min(), d.get(c), EPS, d.id());
				d.set(c, d.max() + 1);
				c.sanitize();
				assertEquals(d.max(), d.get(c), EPS, d.id());
				assertNull(d.parse(Double.toString(d.max() + 0.01)), d.id());
				assertNull(d.parse("-0.01"), d.id());
				assertEquals(d.max(), d.parse(Double.toString(d.max())), EPS, d.id());
			}
		}
		assertEquals(4, checked);
	}

	@Test
	void percentLimitsAreThoseOfSanitize() {
		int checked = 0;
		for (Entry<?> e : ConfigEntries.all()) {
			if (e instanceof PercentEntry p) {
				checked++;
				TeoeMapConfig c = new TeoeMapConfig();
				p.set(c, p.sliderMin() / 100f - 0.05f);
				c.sanitize();
				assertEquals(p.sliderMin(), p.sliderValue(c), p.id());
				p.set(c, 1.5f);
				c.sanitize();
				assertEquals(100, p.sliderValue(c), p.id());
				assertEquals(100, p.sliderMax(), p.id());
			}
		}
		assertEquals(3, checked);
		assertEquals(Math.round(TeoeMapConfig.MIN_OVERLAY_INSET * 100),
				((PercentEntry) entry("overlay.inset")).sliderMin());
		assertEquals(0, ((PercentEntry) entry("map.background")).sliderMin());
	}

	@Test
	void minimapSizeSliderInPixels() {
		IntEntry size = (IntEntry) entry("minimap.size");
		assertEquals(TeoeMapConfig.MIN_MINIMAP_SIZE, size.sliderMin());
		assertEquals(TeoeMapConfig.MAX_MINIMAP_SIZE, size.sliderMax());
		assertEquals("128 px", size.sliderText(128));
		TeoeMapConfig c = new TeoeMapConfig();
		size.setSliderValue(c, 1000);
		assertEquals(TeoeMapConfig.MAX_MINIMAP_SIZE, c.minimapSize);
	}

	@Test
	void enumsListAllTheirValues() {
		assertEquals(List.of(MinimapPosition.values()), ((EnumEntry<?>) entry("minimap.position")).values());
		assertEquals(List.of(FlightMode.values()), ((EnumEntry<?>) entry("elytra.flight_mode")).values());
		@SuppressWarnings("unchecked")
		EnumEntry<GoalSelector.TrailType> trail = (EnumEntry<GoalSelector.TrailType>) entry("nav.follow_trail");
		Label both = trail.valueName(GoalSelector.TrailType.BOTH);
		assertEquals(new Joined(List.of(ConfigEntries.stateName(CellState.OLD),
				ConfigEntries.stateName(CellState.OLD_GEN)), " + "), both);
		@SuppressWarnings("unchecked")
		EnumEntry<FlightMode> mode = (EnumEntry<FlightMode>) entry("elytra.flight_mode");
		assertEquals(new Key(ConfigEntries.KEY + "elytra.flight_mode.packet"), mode.valueName(FlightMode.PACKET));
		@SuppressWarnings("unchecked")
		EnumEntry<ElytraEngine> engine = (EnumEntry<ElytraEngine>) entry("elytra.engine");
		assertEquals(List.of(ElytraEngine.TEOE, ElytraEngine.BARITONE), engine.values());
		assertEquals(ElytraEngine.TEOE, engine.defaultValue());
		assertEquals(new Key(ConfigEntries.KEY + "elytra.engine.baritone"), engine.valueName(ElytraEngine.BARITONE));
		// WP-103: la modalità del riempimento dei buchi, per buco di default
		@SuppressWarnings("unchecked")
		EnumEntry<TrailGapFiller.Mode> fill = (EnumEntry<TrailGapFiller.Mode>) entry("nav.trail_fill_mode");
		assertEquals(List.of(TrailGapFiller.Mode.GLOBAL, TrailGapFiller.Mode.PER_HOLE), fill.values());
		assertEquals(TrailGapFiller.Mode.PER_HOLE, fill.defaultValue());
		assertEquals(new Key(ConfigEntries.KEY + "nav.trail_fill_mode.per_hole"),
				fill.valueName(TrailGapFiller.Mode.PER_HOLE));
		assertEquals(new Key(ConfigEntries.KEY + "nav.trail_fill_mode.global"),
				fill.valueName(TrailGapFiller.Mode.GLOBAL));
	}

	/**
	 * WP-83: senza Baritone (i test girano senza) il motore dell'elytra non si può cambiare, con il suo tooltip; il
	 * valore resta e la bozza lo copia; tutte le altre voci si cambiano sempre.
	 */
	@Test
	void theElytraEngineIsUnavailableWithoutBaritone() {
		Entry<?> engine = entry("elytra.engine");
		assertFalse(engine.isAvailable());
		assertEquals(new Key(ConfigEntries.KEY + "elytra.engine.unavailable"), engine.unavailableTooltip());
		assertEquals(new Key(ConfigEntries.KEY + "elytra.engine.tooltip"), engine.tooltip());
		for (Entry<?> e : ConfigEntries.all()) {
			if (e != engine) {
				assertTrue(e.isAvailable(), e.id());
				assertNull(e.unavailableTooltip(), e.id());
			}
		}
		TeoeMapConfig c = new TeoeMapConfig();
		c.navElytraEngine = ElytraEngine.BARITONE;
		Draft draft = new Draft(c);
		TeoeMapConfig target = new TeoeMapConfig();
		draft.applyTo(target);
		assertEquals(ElytraEngine.BARITONE, target.navElytraEngine, "scelto prima, resta salvato");
		assertFalse(draft.isDefault(engine), "il ripristino resta attivo: si torna a TEOE");
	}

	// ------------------------------------------------------------------ parsing

	@Test
	void parsesIntegers() {
		IntEntry gap = (IntEntry) entry("nav.row_gap");
		assertEquals(12, gap.parse("12"));
		assertEquals(12, gap.parse(" 12 "));
		assertEquals(1, gap.parse("01"));
		assertNull(gap.parse(""));
		assertNull(gap.parse("-"));
		assertNull(gap.parse("abc"));
		assertNull(gap.parse("1.5"));
		assertNull(gap.parse("1,5"));
		assertNull(gap.parse("+5"));
		assertNull(gap.parse("99999999999999999999"));
		assertNull(gap.parse("0"));
		assertNull(gap.parse("65"));
		assertTrue(((IntEntry) entry("elytra.unloaded_chunk_margin")).parse("0") == 0);
	}

	@Test
	void parsesDecimalsWithCommaAndDot() {
		DoubleEntry hop = (DoubleEntry) entry("nav.follow_hop_weight");
		assertEquals(0.5, hop.parse("0.5"), EPS);
		assertEquals(0.5, hop.parse("0,5"), EPS);
		assertEquals(0.5, hop.parse(".5"), EPS);
		assertEquals(0.5, hop.parse(",5"), EPS);
		assertEquals(1.0, hop.parse("1"), EPS);
		assertEquals(1.0, hop.parse("1."), EPS);
		assertNull(hop.parse("1.5"));
		assertNull(hop.parse("0.5.1"));
		assertNull(hop.parse("0,5,1"));
		assertNull(hop.parse("1e-1"));
		assertNull(hop.parse("NaN"));
		assertNull(hop.parse(""));
		assertNull(hop.parse("."));
		assertNull(hop.parse("abc"));
		assertEquals(-2.25, ConfigEntries.parseDecimal("-2,25"), EPS);
	}

	@Test
	void parsesNegativeLongs() {
		LongEntry seed = (LongEntry) entry("elytra.nether_seed");
		TeoeMapConfig c = new TeoeMapConfig();
		assertTrue(seed.setText(c, "-146008555100680"));
		assertEquals(-146008555100680L, c.elytraNetherSeed);
		assertTrue(seed.setText(c, String.valueOf(Long.MIN_VALUE)));
		assertEquals(Long.MIN_VALUE, c.elytraNetherSeed);
		assertTrue(seed.setText(c, String.valueOf(Long.MAX_VALUE)));
		assertFalse(seed.setText(c, "9223372036854775808"));
		assertFalse(seed.setText(c, "12a"));
		assertFalse(seed.setText(c, "--1"));
		assertFalse(seed.setText(c, ""));
		assertEquals(Long.MAX_VALUE, c.elytraNetherSeed, "un testo non valido non cambia il valore");
		assertEquals(Long.toString(Long.MAX_VALUE), seed.text(c));
	}

	@Test
	void parsesColors() {
		assertEquals(0xB0FF3030, ConfigEntries.parseColor("#B0FF3030"));
		assertEquals(0xB0FF3030, ConfigEntries.parseColor("#b0ff3030"));
		assertEquals(0xB0FF3030, ConfigEntries.parseColor("B0FF3030"));
		assertEquals(0xFFFF3030, ConfigEntries.parseColor("#FF3030"), "#RRGGBB è opaco");
		assertNull(ConfigEntries.parseColor("#FFF"));
		assertNull(ConfigEntries.parseColor("#FF30300"));
		assertNull(ConfigEntries.parseColor("#GG3030"));
		assertNull(ConfigEntries.parseColor("+FFFFF"));
		assertNull(ConfigEntries.parseColor("##FF3030"));
		assertNull(ConfigEntries.parseColor(""));
		ColorEntry nether = (ColorEntry) entry("colors.the_nether.old");
		TeoeMapConfig c = new TeoeMapConfig();
		assertTrue(nether.setText(c, "#80123456"));
		assertEquals(0x80123456, c.color(DimKey.NETHER, CellState.OLD));
		assertEquals("#80123456", nether.text(c));
		assertEquals(TeoeMapConfig.defaultColor(CellState.OLD), c.color(DimKey.OVERWORLD, CellState.OLD));
		assertFalse(nether.setText(c, "rosso"));
		assertEquals(0x80123456, c.color(DimKey.NETHER, CellState.OLD));
	}

	@Test
	void formatsDecimals() {
		assertEquals("0.5", ConfigEntries.formatDecimal(0.5));
		assertEquals("1", ConfigEntries.formatDecimal(1.0));
		assertEquals("1.5", ConfigEntries.formatDecimal(1.5));
		assertEquals("0", ConfigEntries.formatDecimal(0));
		assertEquals("0.333", ConfigEntries.formatDecimal(1 / 3.0));
		assertEquals("2", ConfigEntries.formatDecimal(2.0));
	}

	@Test
	void charactersAllowedInTheFields() {
		IntEntry gap = (IntEntry) entry("nav.row_gap");
		assertTrue(gap.allowed('7'));
		assertFalse(gap.allowed('-'));
		assertFalse(gap.allowed('.'));
		LongEntry seed = (LongEntry) entry("elytra.nether_seed");
		assertTrue(seed.allowed('-'));
		assertFalse(seed.allowed('.'));
		DoubleEntry hop = (DoubleEntry) entry("nav.follow_hop_weight");
		assertTrue(hop.allowed(','));
		assertTrue(hop.allowed('.'));
		assertFalse(hop.allowed('-'));
		assertFalse(hop.allowed('e'));
		ColorEntry color = (ColorEntry) entry("colors.overworld.new");
		assertTrue(color.allowed('#'));
		assertTrue(color.allowed('a'));
		assertTrue(color.allowed('F'));
		assertFalse(color.allowed('g'));
	}

	// ------------------------------------------------------------------ percentuali

	@Test
	void percentagesAreTheValueTimesOneHundred() {
		PercentEntry alpha = (PercentEntry) entry("overlay.nether_alpha");
		TeoeMapConfig c = new TeoeMapConfig();
		assertEquals(45, alpha.sliderValue(c));
		assertEquals("45%", alpha.sliderText(45));
		alpha.setSliderValue(c, 30);
		assertEquals(0.30f, c.overlayNetherAlpha, 1e-6);
		alpha.setSliderValue(c, 130);
		assertEquals(1f, c.overlayNetherAlpha, 1e-6);
		PercentEntry bg = (PercentEntry) entry("map.background");
		assertEquals(82, bg.sliderValue(c)); // 0xD0 / 255 = 0,816
		c.backgroundOpacity = 0.82f;
		assertTrue(bg.isDefault(c), "uguale al default come si vede nello slider");
	}

	@Test
	void anUntouchedPercentKeepsItsExactValue() {
		TeoeMapConfig target = new TeoeMapConfig();
		Draft draft = new Draft(target);
		draft.set((BoolEntry) entry("map.grid"), false);
		draft.applyTo(target);
		assertEquals(TeoeMapConfig.DEFAULT_BACKGROUND_OPACITY, target.backgroundOpacity, 0);
	}

	// ------------------------------------------------------------------ bozza: ripristino, Annulla, Fatto

	@Test
	void resetRestoresTheDefault() {
		Draft draft = new Draft(new TeoeMapConfig());
		IntEntry gap = (IntEntry) entry("nav.row_gap");
		assertTrue(draft.isDefault(gap));
		assertTrue(draft.setText(gap, "20"));
		assertFalse(draft.isDefault(gap));
		draft.reset(gap);
		assertTrue(draft.isDefault(gap));
		assertEquals(TeoeMapConfig.DEFAULT_NAV_ROW_GAP, draft.work().navRowGap);

		ColorEntry color = (ColorEntry) entry("colors.the_end.old_gen");
		draft.setText(color, "#00000000");
		assertFalse(draft.isDefault(color));
		draft.reset(color);
		assertEquals(TeoeMapConfig.defaultColor(CellState.OLD_GEN), draft.work().color(DimKey.END, CellState.OLD_GEN));
	}

	@Test
	void invalidTextBlocksDoneUntilFixedOrReset() {
		Draft draft = new Draft(new TeoeMapConfig());
		IntEntry gap = (IntEntry) entry("nav.row_gap");
		assertTrue(draft.canApply());
		assertFalse(draft.setText(gap, "abc"));
		assertFalse(draft.canApply());
		assertFalse(draft.isValid(gap));
		assertFalse(draft.isDefault(gap), "un campo non valido si può ripristinare");
		assertEquals("abc", draft.text(gap), "il campo tiene il testo scritto");
		assertEquals(TeoeMapConfig.DEFAULT_NAV_ROW_GAP, draft.work().navRowGap, "la bozza tiene l'ultimo valido");
		assertThrows(IllegalStateException.class, () -> draft.applyTo(new TeoeMapConfig()));
		assertFalse(draft.setText(gap, "100")); // fuori intervallo
		assertFalse(draft.canApply());
		assertTrue(draft.setText(gap, "30"));
		assertTrue(draft.canApply());
		assertEquals("30", draft.text(gap));
		draft.setText(gap, "");
		draft.reset(gap);
		assertTrue(draft.canApply());
		assertEquals("12", draft.text(gap));
	}

	@Test
	void cancelLeavesTheConfigUntouched() {
		TeoeMapConfig config = new TeoeMapConfig();
		String before = config.toJson();
		Draft draft = new Draft(config);
		draft.setText((IntEntry) entry("nav.row_gap"), "40");
		draft.set((BoolEntry) entry("map.grid"), false);
		draft.setSlider((PercentEntry) entry("overlay.nether_alpha"), 10);
		draft.setText((ColorEntry) entry("colors.overworld.new"), "#FF000000");
		draft.set((BoolEntry) entry("nav.trail_states.old"), false);
		draft.setText((LongEntry) entry("elytra.nether_seed"), "-1");
		// Annulla: la bozza si butta
		assertEquals(before, config.toJson());
	}

	@Test
	@SuppressWarnings("unchecked")
	void doneCopiesTheValues() {
		TeoeMapConfig target = new TeoeMapConfig();
		target.setColor(new DimKey("othermod:moon"), CellState.NEW, 0xFF123456); // non ha una voce: resta
		Draft draft = new Draft(target);
		draft.setText((IntEntry) entry("nav.row_gap"), "40");
		draft.set((BoolEntry) entry("map.grid"), false);
		draft.setSlider((PercentEntry) entry("overlay.nether_alpha"), 10);
		draft.setSlider((IntEntry) entry("minimap.size"), 200);
		draft.setText((ColorEntry) entry("colors.overworld.new"), "#FF000000");
		draft.setText((DoubleEntry) entry("nav.follow_avoid_weight"), "1,25");
		draft.setText((LongEntry) entry("elytra.nether_seed"), "-1");
		draft.set((EnumEntry<MinimapPosition>) entry("minimap.position"), MinimapPosition.BOTTOM_LEFT);
		draft.set((EnumEntry<FlightMode>) entry("elytra.flight_mode"), FlightMode.PACKET);
		draft.applyTo(target);
		target.sanitize();
		assertEquals(40, target.navRowGap);
		assertFalse(target.showGrid);
		assertEquals(0.10f, target.overlayNetherAlpha, 1e-6);
		assertEquals(200, target.minimapSize);
		assertEquals(0xFF000000, target.color(DimKey.OVERWORLD, CellState.NEW));
		assertEquals(TeoeMapConfig.defaultColor(CellState.NEW), target.color(DimKey.NETHER, CellState.NEW));
		assertEquals(0xFF123456, target.color(new DimKey("othermod:moon"), CellState.NEW));
		assertEquals(1.25, target.navFollowAvoidWeight, EPS);
		assertEquals(-1L, target.elytraNetherSeed);
		assertEquals(MinimapPosition.BOTTOM_LEFT, target.minimapPosition);
		assertEquals(FlightMode.PACKET, target.elytraFlightMode);
		// i campi senza modifiche restano uguali
		TeoeMapConfig d = new TeoeMapConfig();
		assertEquals(d.navSpiralGap, target.navSpiralGap);
		assertEquals(d.elytraAutoTakeoff, target.elytraAutoTakeoff);
	}

	@Test
	void trailStatesAreOneToggleEach() {
		TeoeMapConfig target = new TeoeMapConfig();
		Draft draft = new Draft(target);
		draft.set((BoolEntry) entry("nav.trail_states.old"), false);
		draft.set((BoolEntry) entry("nav.trail_states.new"), true);
		draft.applyTo(target);
		target.sanitize();
		assertEquals(List.of(CellState.NEW, CellState.OLD_GEN), target.navTrailStates);
		// nessuno scelto → default (lo decide sanitize, come con Cloth Config)
		Draft none = new Draft(target);
		for (CellState s : TeoeMapConfig.STATES) {
			none.set((BoolEntry) entry("nav.trail_states." + s.name().toLowerCase(java.util.Locale.ROOT)), false);
		}
		none.applyTo(target);
		target.sanitize();
		assertEquals(TeoeMapConfig.DEFAULT_NAV_TRAIL_STATES, target.navTrailStates);
	}

	// ------------------------------------------------------------------ voci visibili per navigatore (WP-90)

	/** Le voci del gruppo del trail follower visibili sulla bozza, per id. */
	private static List<String> shownFollow(Draft draft) {
		List<String> out = new ArrayList<>();
		for (Entry<?> e : followGroup().shownEntries(draft.work())) {
			assertTrue(draft.isShown(e), e.id());
			out.add(e.id());
		}
		return out;
	}

	private static Group followGroup() {
		for (Node n : category("nav").nodes()) {
			if (n instanceof Group g && g.id().equals("nav.follow")) {
				return g;
			}
		}
		throw new AssertionError("gruppo nav.follow mancante");
	}

	@Test
	@SuppressWarnings("unchecked")
	void followEntriesDependOnTheNavigatorOfTheDraft() {
		TeoeMapConfig saved = new TeoeMapConfig();
		saved.navFollowNavigator = FollowNavigatorType.PREDICTIVE;
		Draft draft = new Draft(saved);
		EnumEntry<FollowNavigatorType> nav = (EnumEntry<FollowNavigatorType>) entry("nav.follow_navigator");
		assertEquals(List.of("nav.follow_navigator", "nav.follow_trail", "nav.follow_predict_distance",
				"nav.follow_hop_weight", "nav.follow_direction_window", "nav.follow_recency_weight",
				"nav.follow_direction_weight", "nav.follow_avoid_weight", "nav.follow_log_size"), shownFollow(draft));
		draft.set(nav, FollowNavigatorType.FRONTIER);
		assertEquals(List.of("nav.follow_navigator", "nav.follow_trail", "nav.follow_direction_window",
				"nav.follow_recency_weight", "nav.follow_direction_weight", "nav.follow_avoid_weight",
				"nav.follow_log_size"), shownFollow(draft));
		draft.set(nav, FollowNavigatorType.SKELETON);
		assertEquals(List.of("nav.follow_navigator", "nav.follow_trail", "nav.follow_skeleton_goal_margin",
				"nav.follow_skeleton_turn_tolerance", "nav.follow_direction_window", "nav.follow_log_size"),
				shownFollow(draft));
		// la visibilità è quella della bozza, non della config salvata
		assertEquals(FollowNavigatorType.PREDICTIVE, saved.navFollowNavigator);
		assertFalse(entry("nav.follow_predict_distance").isShown(draft.work()));
		assertTrue(entry("nav.follow_predict_distance").isShown(saved));
		// fuori dal trail follower tutto si vede sempre, con qualsiasi navigatore
		for (FollowNavigatorType t : FollowNavigatorType.values()) {
			draft.set(nav, t);
			for (Entry<?> e : ConfigEntries.all()) {
				if (!e.id().startsWith("nav.follow_")) {
					assertTrue(draft.isShown(e), t + " " + e.id());
				}
			}
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	void aHiddenEntryKeepsItsValueAndIsSaved() {
		TeoeMapConfig target = new TeoeMapConfig();
		target.navFollowNavigator = FollowNavigatorType.PREDICTIVE;
		Draft draft = new Draft(target);
		EnumEntry<FollowNavigatorType> nav = (EnumEntry<FollowNavigatorType>) entry("nav.follow_navigator");
		IntEntry predict = (IntEntry) entry("nav.follow_predict_distance");
		assertTrue(draft.setText(predict, "750"));
		draft.set(nav, FollowNavigatorType.SKELETON);
		assertFalse(draft.isShown(predict));
		assertEquals(750, draft.get(predict), "nascosta non si azzera");
		IntEntry margin = (IntEntry) entry("nav.follow_skeleton_goal_margin");
		assertTrue(draft.setText(margin, "600"));
		draft.applyTo(target);
		target.sanitize();
		assertEquals(750, target.navFollowPredictDistance, "la voce nascosta si salva");
		assertEquals(600, target.navFollowSkeletonGoalMargin);
		assertEquals(FollowNavigatorType.SKELETON, target.navFollowNavigator);
		// riaperta con Predictive: lo stesso valore
		target.navFollowNavigator = FollowNavigatorType.PREDICTIVE;
		Draft again = new Draft(target);
		assertTrue(again.isShown(predict));
		assertEquals("750", again.text(predict));
		assertFalse(again.isShown(margin));
		assertEquals(600, again.get(margin));
	}

	@Test
	@SuppressWarnings("unchecked")
	void invalidTextOfAnEntryThatGetsHiddenIsDropped() {
		Draft draft = new Draft(new TeoeMapConfig());
		EnumEntry<FollowNavigatorType> nav = (EnumEntry<FollowNavigatorType>) entry("nav.follow_navigator");
		draft.set(nav, FollowNavigatorType.PREDICTIVE);
		IntEntry predict = (IntEntry) entry("nav.follow_predict_distance");
		assertTrue(draft.setText(predict, "500"));
		assertFalse(draft.setText(predict, "5")); // fuori intervallo
		IntEntry window = (IntEntry) entry("nav.follow_direction_window");
		assertFalse(draft.setText(window, "abc")); // voce comune: resta visibile
		assertFalse(draft.canApply());
		draft.set(nav, FollowNavigatorType.SKELETON);
		assertTrue(draft.isValid(predict), "il testo non valido di una voce nascosta si scarta");
		assertEquals("500", draft.text(predict), "resta l'ultimo valore valido");
		assertFalse(draft.isValid(window), "una voce visibile tiene il suo testo non valido");
		assertFalse(draft.canApply());
		assertTrue(draft.setText(window, "300"));
		assertTrue(draft.canApply());
		// tornando a Predictive il campo mostra l'ultimo valore valido
		draft.set(nav, FollowNavigatorType.PREDICTIVE);
		assertEquals("500", draft.text(predict));
	}

	@Test
	void skeletonOptionsAreIntegerFieldsWithTheRangeInTheTooltip() {
		IntEntry margin = (IntEntry) entry("nav.follow_skeleton_goal_margin");
		assertEquals(Kind.INT, margin.kind());
		assertEquals(TeoeMapConfig.MIN_NAV_FOLLOW_SKELETON_GOAL_MARGIN, margin.min());
		assertEquals(TeoeMapConfig.MAX_NAV_FOLLOW_SKELETON_GOAL_MARGIN, margin.max());
		assertEquals(290, margin.defaultValue());
		assertEquals(new Key(ConfigEntries.KEY + "nav.follow_skeleton_goal_margin.tooltip", 50, 1000), margin.tooltip());
		IntEntry tol = (IntEntry) entry("nav.follow_skeleton_turn_tolerance");
		assertEquals(Kind.INT, tol.kind());
		assertEquals(5, tol.min());
		assertEquals(45, tol.max());
		assertEquals(10, tol.defaultValue());
		assertEquals(new Key(ConfigEntries.KEY + "nav.follow_skeleton_turn_tolerance.tooltip", 5, 45), tol.tooltip());
	}

	// ------------------------------------------------------------------ traduzioni

	@Test
	void everyLabelIsTranslatedWithItsArguments() throws IOException {
		List<Key> keys = new ArrayList<>();
		for (Category c : ConfigEntries.categories()) {
			collect(c.title(), keys);
			for (Node n : c.nodes()) {
				switch (n) {
					case Note note -> collect(note.text(), keys);
					case Group g -> {
						collect(g.title(), keys);
						collect(g.tooltip(), keys);
					}
					case Entry<?> e -> {
					}
					case Action a -> {
						collect(a.title(), keys);
						collect(a.tooltip(), keys);
						collect(a.unavailableTooltip(), keys);
					}
				}
			}
			for (Entry<?> e : c.entries()) {
				collect(e.name(), keys);
				collect(e.tooltip(), keys);
				if (e instanceof EnumEntry<?> en) {
					collectValues(en, keys);
				}
			}
		}
		keys.add(new Key(ConfigEntries.KEY + "reset"));
		keys.add(new Key(ConfigEntries.KEY + "title"));
		for (String file : List.of("it_it", "en_us")) {
			JsonObject lang = lang(file);
			for (Key k : keys) {
				assertTrue(lang.has(k.key()), file + ": manca " + k.key());
				String text = lang.get(k.key()).getAsString();
				int placeholders = text.split("%s", -1).length - 1;
				assertEquals(k.args().size(), placeholders, file + ": argomenti di " + k.key());
			}
		}
	}

	private static <E extends Enum<E>> void collectValues(EnumEntry<E> e, List<Key> out) {
		for (E v : e.values()) {
			collect(e.valueName(v), out);
		}
	}

	private static void collect(Label label, List<Key> out) {
		switch (label) {
			case null -> {
			}
			case Key k -> out.add(k);
			case Joined j -> j.parts().forEach(p -> collect(p, out));
		}
	}

	private static List<String> ids(Category c) {
		List<String> out = new ArrayList<>();
		for (Entry<?> e : c.entries()) {
			out.add(e.id());
		}
		return out;
	}

	private static JsonObject lang(String name) throws IOException {
		String path = "/assets/teoe_map/lang/" + name + ".json";
		try (InputStream in = ConfigEntriesTest.class.getResourceAsStream(path)) {
			assertNotNull(in, path);
			return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}
}
