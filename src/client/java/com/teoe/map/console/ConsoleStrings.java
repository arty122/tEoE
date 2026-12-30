package com.teoe.map.console;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** Le chiavi di traduzione che la pagina della console riceve (WP-134); in {@code app.js} si usano per intero. */
public final class ConsoleStrings {
	private static final String PAGE = "teoe_map.console.page.";

	public static final List<String> KEYS = List.of(
			PAGE + "title", PAGE + "token", PAGE + "token.hint", PAGE + "enter", PAGE + "error.token",
			PAGE + "error.blocked", PAGE + "error.network", PAGE + "error.browser", PAGE + "exit", PAGE + "players",
			PAGE + "you", PAGE + "hidden", PAGE + "follow", PAGE + "following", PAGE + "lost", PAGE + "loading",
			PAGE + "select", PAGE + "queues.title", PAGE + "queues.none",
			PAGE + "queues.unknown", PAGE + "queues.hidden", PAGE + "queues.more", PAGE + "queues.gone",
			PAGE + "queues.show", PAGE + "queues.toggle", PAGE + "activity.none", PAGE + "activity.unknown", PAGE + "goal", PAGE + "goals", PAGE + "goal.hidden",
			PAGE + "send.map", PAGE + "send.title", PAGE + "send.player", PAGE + "send.choose", PAGE + "send.overlay",
			PAGE + "send.start", PAGE + "send.follower", PAGE + "send.add", PAGE + "send.cancel", PAGE + "send.wait",
			PAGE + "result.added", PAGE + "result.queue", PAGE + "result.now", PAGE + "result.after",
			PAGE + "result.enter", PAGE + "result.paused", PAGE + "result.follower", PAGE + "result.disabled",
			PAGE + "result.notready", PAGE + "result.wrongdim", PAGE + "result.toomany", PAGE + "result.gone",
			PAGE + "result.refused", PAGE + "result.timeout",
			// strumenti d'area (WP-151): dove il testo del gioco è lo stesso si usa quello
			PAGE + "goals.area.gap", PAGE + "goals.area.scan", PAGE + "goals.area.trails", PAGE + "goals.area.delete",
			PAGE + "goals.area.first", PAGE + "goals.area.second", PAGE + "goals.area.wait", PAGE + "goals.area.hidden",
			PAGE + "goals.area.done", "teoe_map.action.nav_scan_area", "teoe_map.action.nav_scan_nether_trails",
			"teoe_map.goals.tool.delete", "teoe_map.goals.unavailable.overlay_only", "teoe_map.goals.remote.planning",
			"teoe_map.goals.remote.busy", "teoe_map.goals.remote.too_large", "teoe_map.goals.remote.no_trail",
			"teoe_map.goals.deleted", "teoe_map.goals.deleted.none", "teoe_map.select.size",
			PAGE + "kind.other", "teoe_map.nav.kind.goto", "teoe_map.nav.kind.spiral", "teoe_map.nav.kind.area_scan",
			"teoe_map.nav.kind.trail_scan", "teoe_map.nav.kind.finish", "teoe_map.action.nav_follow",
			"teoe_map.nav.state.running", "teoe_map.nav.state.paused", "teoe_map.nav.state.waiting",
			"teoe_map.nav.distance.km", "teoe_map.nav.distance.min", "teoe_map.nav.eta.under_minute",
			"teoe_map.nav.eta.minutes", "teoe_map.nav.eta.hours_minutes", "teoe_map.nav.eta.hours",
			"teoe_map.view.overworld", "teoe_map.view.the_nether", "teoe_map.view.overlay",
			"teoe_map.view.the_end");

	private ConsoleStrings() {
	}

	/** Chiave → testo, coi segnaposto {@code %s} ancora dentro. */
	public static Map<String, String> texts(UnaryOperator<String> language) {
		Map<String, String> out = new LinkedHashMap<>();
		for (String key : KEYS) {
			out.put(key, language.apply(key));
		}
		return out;
	}
}
