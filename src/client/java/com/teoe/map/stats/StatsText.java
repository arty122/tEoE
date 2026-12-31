package com.teoe.map.stats;

import com.teoe.map.core.CoordText;

import java.util.List;

/**
 * I numeri della schermata delle statistiche come chiave di traduzione e argomenti (WP-157). Java puro.
 * <p>
 * Le migliaia hanno il punto in tutte le lingue ({@link CoordText#group(long)}), quindi anche i decimi di km hanno sempre
 * la virgola: {@code 1.234,5 km}.
 */
public final class StatsText {
	static final String KEY = "teoe_map.stats.";
	/** Da qui in su una distanza si scrive in km. */
	static final long KM_FROM = 10_000;
	private static final long MILLIS_PER_MINUTE = 60_000;

	private StatsText() {
	}

	/** Una traduzione con i suoi argomenti. */
	public record Text(String key, List<String> args) {
		Text(String key, String... args) {
			this(key, List.of(args));
		}
	}

	/** Una distanza in blocchi interi, da {@link #KM_FROM} in su in km con un decimo. */
	public static Text distance(double blocks) {
		long whole = Math.round(blocks);
		if (whole < KM_FROM) {
			return new Text(KEY + "blocks", CoordText.group(whole));
		}
		long tenths = Math.round(blocks / 100);
		return new Text(KEY + "km", CoordText.group(tenths / 10) + "," + tenths % 10);
	}

	/** Un tempo in ore e minuti interi, per difetto; sotto l'ora solo i minuti. */
	public static Text time(long millis) {
		long minutes = millis / MILLIS_PER_MINUTE;
		if (minutes < 60) {
			return new Text(KEY + "minutes", Long.toString(minutes));
		}
		long rest = minutes % 60;
		return new Text(KEY + "hours_minutes", CoordText.group(minutes / 60), (rest < 10 ? "0" : "") + rest);
	}
}
