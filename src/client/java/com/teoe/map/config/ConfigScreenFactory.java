package com.teoe.map.config;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.elytra.FlightMode;
import com.teoe.map.elytra.FlightSettings;
import com.teoe.map.minimap.MinimapPosition;
import com.teoe.map.nav.Navigation;
import com.teoe.map.nav.follow.FollowNavigatorType;
import com.teoe.map.nav.follow.GoalSelector;
import com.teoe.map.view.ViewManager;

import me.shedaniel.clothconfig2.api.AbstractConfigListEntry;
import me.shedaniel.clothconfig2.api.ConfigBuilder;
import me.shedaniel.clothconfig2.api.ConfigCategory;
import me.shedaniel.clothconfig2.api.ConfigEntryBuilder;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Schermata di Cloth Config per {@link TeoeMapConfig} (SPEC §11), con le categorie Colori, Overlay, Mappa, Minimappa,
 * Navigazione ed Elytra (WP-45: tolte Priorità, Prestazioni, Screenshot e Classificazione, le loro opzioni sono
 * costanti). Al salvataggio i valori vanno nella config e {@link TeoeMapConfig#save()} li applica subito (la mappa non
 * va riaperta). Le percentuali della schermata sono i valori 0..1 della config × 100. I tooltip sono brevi (al massimo
 * 100 caratteri in inglese, 120 in italiano, {@code ConfigTooltipLengthTest}): le spiegazioni stanno nel README.
 */
public final class ConfigScreenFactory {
	private static final String KEY = "teoe_map.config.";

	private ConfigScreenFactory() {
	}

	public static Screen create(Screen parent) {
		TeoeMapConfig c = TeoeMapConfig.get();
		TeoeMapConfig d = new TeoeMapConfig(); // default
		ConfigBuilder builder = ConfigBuilder.create()
				.setParentScreen(parent)
				.setTitle(Component.translatable(KEY + "title"))
				.setSavingRunnable(TeoeMapConfig::save);
		ConfigEntryBuilder eb = builder.entryBuilder();

		ConfigCategory colors = builder.getOrCreateCategory(Component.translatable(KEY + "colors"));
		colors.addEntry(eb.startTextDescription(Component.translatable(KEY + "colors.note")).build());
		for (DimKey dim : TeoeMapConfig.KNOWN_DIMS) {
			var sub = eb.startSubCategory(ViewManager.dimName(dim)).setExpanded(dim.equals(DimKey.OVERWORLD));
			for (CellState s : TeoeMapConfig.STATES) {
				sub.add(eb.startAlphaColorField(stateName(s), c.color(dim, s))
						.setDefaultValue(TeoeMapConfig.defaultColor(s))
						.setSaveConsumer(argb -> c.setColor(dim, s, argb))
						.build());
			}
			colors.addEntry(sub.build());
		}

		ConfigCategory overlay = builder.getOrCreateCategory(Component.translatable(KEY + "overlay"));
		overlay.addEntry(percent(eb, "overlay.nether_alpha", c.overlayNetherAlpha, d.overlayNetherAlpha, 0,
				v -> c.overlayNetherAlpha = v));
		overlay.addEntry(percent(eb, "overlay.inset", c.overlayInset, d.overlayInset,
				Math.round(TeoeMapConfig.MIN_OVERLAY_INSET * 100), v -> c.overlayInset = v));

		ConfigCategory map = builder.getOrCreateCategory(Component.translatable(KEY + "map"));
		map.addEntry(percent(eb, "map.background", c.backgroundOpacity, d.backgroundOpacity, 0,
				v -> c.backgroundOpacity = v));
		map.addEntry(eb.startBooleanToggle(Component.translatable(KEY + "map.grid"), c.showGrid)
				.setDefaultValue(d.showGrid)
				.setSaveConsumer(v -> c.showGrid = v)
				.build());
		map.addEntry(eb.startBooleanToggle(Component.translatable(KEY + "map.hide_coords"), c.hideCoords)
				.setDefaultValue(d.hideCoords)
				.setTooltip(Component.translatable(KEY + "map.hide_coords.tooltip"))
				.setSaveConsumer(v -> c.hideCoords = v)
				.build());

		ConfigCategory minimap = builder.getOrCreateCategory(Component.translatable(KEY + "minimap"));
		minimap.addEntry(eb.startBooleanToggle(Component.translatable(KEY + "minimap.enabled"), c.minimapEnabled)
				.setDefaultValue(d.minimapEnabled)
				.setTooltip(Component.translatable(KEY + "minimap.enabled.tooltip"))
				.setSaveConsumer(v -> c.minimapEnabled = v)
				.build());
		minimap.addEntry(eb.startEnumSelector(Component.translatable(KEY + "minimap.position"), MinimapPosition.class,
						c.minimapPosition)
				.setDefaultValue(d.minimapPosition)
				.setEnumNameProvider(p -> Component.translatable(
						KEY + "minimap.position." + p.name().toLowerCase(Locale.ROOT)))
				.setTooltip(Component.translatable(KEY + "minimap.position.tooltip"))
				.setSaveConsumer(v -> c.minimapPosition = v)
				.build());
		minimap.addEntry(eb.startIntSlider(Component.translatable(KEY + "minimap.size"), c.minimapSize,
						TeoeMapConfig.MIN_MINIMAP_SIZE, TeoeMapConfig.MAX_MINIMAP_SIZE)
				.setDefaultValue(d.minimapSize)
				.setTextGetter(v -> Component.literal(v + " px"))
				.setTooltip(Component.translatable(KEY + "minimap.size.tooltip"))
				.setSaveConsumer(v -> c.minimapSize = v)
				.build());

		ConfigCategory nav = builder.getOrCreateCategory(Component.translatable(KEY + "nav"));
		nav.addEntry(intField(eb, "nav.baritone_reach", c.navBaritoneReachRadius, d.navBaritoneReachRadius,
				TeoeMapConfig.MIN_NAV_REACH_RADIUS, TeoeMapConfig.MAX_NAV_REACH_RADIUS,
				v -> c.navBaritoneReachRadius = v));
		nav.addEntry(intField(eb, "nav.look_reach", c.navLookReachRadius, d.navLookReachRadius,
				TeoeMapConfig.MIN_NAV_REACH_RADIUS, TeoeMapConfig.MAX_NAV_REACH_RADIUS, v -> c.navLookReachRadius = v));
		nav.addEntry(intField(eb, "nav.row_gap", c.navRowGap, d.navRowGap, TeoeMapConfig.MIN_NAV_GAP,
				TeoeMapConfig.MAX_NAV_GAP, v -> c.navRowGap = v));
		nav.addEntry(intField(eb, "nav.spiral_gap", c.navSpiralGap, d.navSpiralGap, TeoeMapConfig.MIN_NAV_GAP,
				TeoeMapConfig.MAX_NAV_GAP, v -> c.navSpiralGap = v));
		nav.addEntry(intField(eb, "nav.spiral_turns", c.navSpiralTurns, d.navSpiralTurns,
				TeoeMapConfig.MIN_NAV_SPIRAL_TURNS, TeoeMapConfig.MAX_NAV_SPIRAL_TURNS, v -> c.navSpiralTurns = v));
		// Gli stati delle trail: un interruttore per stato; la lista si ricompone al salvataggio (nessuno → default).
		var trails = eb.startSubCategory(Component.translatable(KEY + "nav.trail_states"))
				.setTooltip(Component.translatable(KEY + "nav.trail_states.tooltip"))
				.setExpanded(true);
		List<CellState> chosen = new ArrayList<>();
		builder.setSavingRunnable(() -> {
			c.navTrailStates = new ArrayList<>(chosen);
			chosen.clear();
			TeoeMapConfig.save();
		});
		for (CellState s : TeoeMapConfig.STATES) {
			trails.add(eb.startBooleanToggle(stateName(s), c.navTrailStates.contains(s))
					.setDefaultValue(d.navTrailStates.contains(s))
					.setSaveConsumer(v -> {
						if (v) {
							chosen.add(s);
						}
					})
					.build());
		}
		nav.addEntry(trails.build());
		nav.addEntry(intField(eb, "nav.trail_edge_exclusion", c.navTrailEdgeExclusion, d.navTrailEdgeExclusion,
				TeoeMapConfig.MIN_NAV_TRAIL_EDGE_EXCLUSION, TeoeMapConfig.MAX_NAV_TRAIL_EDGE_EXCLUSION,
				v -> c.navTrailEdgeExclusion = v));
		nav.addEntry(eb.startBooleanToggle(Component.translatable(KEY + "nav.trail_fill"), c.navTrailFill)
				.setDefaultValue(d.navTrailFill)
				.setTooltip(Component.translatable(KEY + "nav.trail_fill.tooltip"))
				.setSaveConsumer(v -> c.navTrailFill = v)
				.build());
		nav.addEntry(intField(eb, "nav.trail_fill_radius", c.navTrailFillRadius, d.navTrailFillRadius,
				TeoeMapConfig.MIN_NAV_TRAIL_FILL_RADIUS, TeoeMapConfig.MAX_NAV_TRAIL_FILL_RADIUS,
				v -> c.navTrailFillRadius = v));
		nav.addEntry(eb.startBooleanToggle(Component.translatable(KEY + "nav.trail_skip_loaded"), c.navTrailSkipLoaded)
				.setDefaultValue(d.navTrailSkipLoaded)
				.setTooltip(Component.translatable(KEY + "nav.trail_skip_loaded.tooltip"))
				.setSaveConsumer(v -> c.navTrailSkipLoaded = v)
				.build());
		// Trail follower (WP-47): tutte le sue opzioni in una sottocategoria chiusa.
		var follow = eb.startSubCategory(Component.translatable(KEY + "nav.follow"))
				.setTooltip(Component.translatable(KEY + "nav.follow.tooltip"))
				.setExpanded(false);
		follow.add(eb.startEnumSelector(Component.translatable(KEY + "nav.follow_navigator"),
						FollowNavigatorType.class, c.navFollowNavigator)
				.setDefaultValue(d.navFollowNavigator)
				.setEnumNameProvider(m -> Component.translatable(
						KEY + "nav.follow_navigator." + m.name().toLowerCase(Locale.ROOT)))
				.setTooltip(Component.translatable(KEY + "nav.follow_navigator.tooltip"))
				.setSaveConsumer(v -> c.navFollowNavigator = v)
				.build());
		follow.add(eb.startEnumSelector(Component.translatable(KEY + "nav.follow_trail"),
						GoalSelector.TrailType.class, c.navFollowTrail)
				.setDefaultValue(d.navFollowTrail)
				.setEnumNameProvider(t -> Navigation.trailName((GoalSelector.TrailType) t))
				.setTooltip(Component.translatable(KEY + "nav.follow_trail.tooltip"))
				.setSaveConsumer(v -> c.navFollowTrail = v)
				.build());
		follow.add(intField(eb, "nav.follow_predict_distance", c.navFollowPredictDistance,
				d.navFollowPredictDistance, TeoeMapConfig.MIN_NAV_FOLLOW_PREDICT_DISTANCE,
				TeoeMapConfig.MAX_NAV_FOLLOW_PREDICT_DISTANCE, v -> c.navFollowPredictDistance = v));
		follow.add(doubleField(eb, "nav.follow_hop_weight", c.navFollowHopWeight, d.navFollowHopWeight, 1,
				v -> c.navFollowHopWeight = v));
		follow.add(intField(eb, "nav.follow_direction_window", c.navFollowDirectionWindow,
				d.navFollowDirectionWindow, TeoeMapConfig.MIN_NAV_FOLLOW_DIRECTION_WINDOW,
				TeoeMapConfig.MAX_NAV_FOLLOW_DIRECTION_WINDOW, v -> c.navFollowDirectionWindow = v));
		follow.add(doubleField(eb, "nav.follow_recency_weight", c.navFollowRecencyWeight,
				d.navFollowRecencyWeight, TeoeMapConfig.MAX_NAV_FOLLOW_WEIGHT, v -> c.navFollowRecencyWeight = v));
		follow.add(doubleField(eb, "nav.follow_direction_weight", c.navFollowDirectionWeight,
				d.navFollowDirectionWeight, TeoeMapConfig.MAX_NAV_FOLLOW_WEIGHT, v -> c.navFollowDirectionWeight = v));
		follow.add(doubleField(eb, "nav.follow_avoid_weight", c.navFollowAvoidWeight, d.navFollowAvoidWeight,
				TeoeMapConfig.MAX_NAV_FOLLOW_AVOID_WEIGHT, v -> c.navFollowAvoidWeight = v));
		follow.add(intField(eb, "nav.follow_log_size", c.navFollowLogSize, d.navFollowLogSize,
				TeoeMapConfig.MIN_NAV_FOLLOW_LOG_SIZE, TeoeMapConfig.MAX_NAV_FOLLOW_LOG_SIZE,
				v -> c.navFollowLogSize = v));
		nav.addEntry(follow.build());

		ConfigCategory elytra = builder.getOrCreateCategory(Component.translatable(KEY + "elytra"));
		elytra.addEntry(eb.startBooleanToggle(Component.translatable(KEY + "elytra.predict_terrain"),
						c.elytraPredictTerrain)
				.setDefaultValue(d.elytraPredictTerrain)
				.setTooltip(Component.translatable(KEY + "elytra.predict_terrain.tooltip"))
				.setSaveConsumer(v -> c.elytraPredictTerrain = v)
				.build());
		elytra.addEntry(eb.startLongField(Component.translatable(KEY + "elytra.nether_seed"), c.elytraNetherSeed)
				.setDefaultValue(d.elytraNetherSeed)
				.setTooltip(Component.translatable(KEY + "elytra.nether_seed.tooltip"))
				.setSaveConsumer(v -> c.elytraNetherSeed = v)
				.build());
		elytra.addEntry(eb.startEnumSelector(Component.translatable(KEY + "elytra.flight_mode"), FlightMode.class,
						c.elytraFlightMode)
				.setDefaultValue(d.elytraFlightMode)
				.setEnumNameProvider(m -> Component.translatable(
						KEY + "elytra.flight_mode." + m.name().toLowerCase(Locale.ROOT)))
				.setTooltip(Component.translatable(KEY + "elytra.flight_mode.tooltip"))
				.setSaveConsumer(v -> c.elytraFlightMode = v)
				.build());
		elytra.addEntry(intField(eb, "elytra.flight_speed", c.elytraFlightSpeed, d.elytraFlightSpeed,
				FlightSettings.MIN_FLIGHT_SPEED, FlightSettings.MAX_FLIGHT_SPEED, v -> c.elytraFlightSpeed = v));
		elytra.addEntry(intField(eb, "elytra.unloaded_chunk_margin", c.elytraUnloadedChunkMargin,
				d.elytraUnloadedChunkMargin, 0, FlightSettings.MAX_UNLOADED_CHUNK_MARGIN,
				v -> c.elytraUnloadedChunkMargin = v));
		elytra.addEntry(toggle(eb, "elytra.auto_swap", c.elytraAutoSwap, d.elytraAutoSwap, v -> c.elytraAutoSwap = v));
		elytra.addEntry(toggle(eb, "elytra.setback_recovery", c.elytraSetbackRecovery, d.elytraSetbackRecovery,
				v -> c.elytraSetbackRecovery = v));
		elytra.addEntry(intField(eb, "elytra.minimum_durability", c.elytraMinimumDurability, d.elytraMinimumDurability,
				TeoeMapConfig.MIN_ELYTRA_MINIMUM_DURABILITY, TeoeMapConfig.MAX_ELYTRA_MINIMUM_DURABILITY,
				v -> c.elytraMinimumDurability = v));
		elytra.addEntry(toggle(eb, "elytra.emergency_land", c.elytraAllowEmergencyLand, d.elytraAllowEmergencyLand,
				v -> c.elytraAllowEmergencyLand = v));
		elytra.addEntry(intField(eb, "elytra.min_fireworks", c.elytraMinFireworksBeforeLanding,
				d.elytraMinFireworksBeforeLanding, TeoeMapConfig.MIN_ELYTRA_MIN_FIREWORKS,
				TeoeMapConfig.MAX_ELYTRA_MIN_FIREWORKS, v -> c.elytraMinFireworksBeforeLanding = v));
		elytra.addEntry(toggle(eb, "elytra.conserve_fireworks", c.elytraConserveFireworks, d.elytraConserveFireworks,
				v -> c.elytraConserveFireworks = v));
		elytra.addEntry(toggle(eb, "elytra.auto_takeoff", c.elytraAutoTakeoff, d.elytraAutoTakeoff,
				v -> c.elytraAutoTakeoff = v));
		elytra.addEntry(toggle(eb, "elytra.render_path", c.elytraRenderPath, d.elytraRenderPath,
				v -> c.elytraRenderPath = v));
		elytra.addEntry(toggle(eb, "elytra.render_simulation", c.elytraRenderSimulation, d.elytraRenderSimulation,
				v -> c.elytraRenderSimulation = v));
		elytra.addEntry(toggle(eb, "elytra.render_raytraces", c.elytraRenderRaytraces, d.elytraRenderRaytraces,
				v -> c.elytraRenderRaytraces = v));

		return builder.build();
	}

	private static AbstractConfigListEntry<?> percent(ConfigEntryBuilder eb, String key,
			float value, float def, int min, Consumer<Float> save) {
		return eb.startIntSlider(Component.translatable(KEY + key), Math.round(value * 100), min, 100)
				.setDefaultValue(Math.round(def * 100))
				.setTextGetter(v -> Component.literal(v + "%"))
				.setTooltip(Component.translatable(KEY + key + ".tooltip"))
				.setSaveConsumer(v -> save.accept(v / 100f))
				.build();
	}

	private static AbstractConfigListEntry<?> toggle(ConfigEntryBuilder eb, String key, boolean value, boolean def,
			Consumer<Boolean> save) {
		return eb.startBooleanToggle(Component.translatable(KEY + key), value)
				.setDefaultValue(def)
				.setTooltip(Component.translatable(KEY + key + ".tooltip"))
				.setSaveConsumer(save)
				.build();
	}

	private static AbstractConfigListEntry<?> intField(ConfigEntryBuilder eb,
			String key, int value, int def, int min, int max, Consumer<Integer> save) {
		return eb.startIntField(Component.translatable(KEY + key), value)
				.setDefaultValue(def)
				.setMin(min)
				.setMax(max)
				.setTooltip(Component.translatable(KEY + key + ".tooltip", min, max))
				.setSaveConsumer(save)
				.build();
	}

	/** Un campo decimale da 0 a {@code max}, con l'intervallo nel tooltip. */
	private static AbstractConfigListEntry<?> doubleField(ConfigEntryBuilder eb, String key, double value, double def,
			double max, Consumer<Double> save) {
		return eb.startDoubleField(Component.translatable(KEY + key), value)
				.setDefaultValue(def)
				.setMin(0)
				.setMax(max)
				.setTooltip(Component.translatable(KEY + key + ".tooltip", 0, (int) max))
				.setSaveConsumer(save)
				.build();
	}

	private static Component stateName(CellState s) {
		return Component.translatable("teoe_map.state." + s.name().toLowerCase(Locale.ROOT));
	}
}
