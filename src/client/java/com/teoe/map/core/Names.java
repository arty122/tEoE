package com.teoe.map.core;

import java.util.Locale;
import java.util.regex.Pattern;

/** Sanificazione dei nomi per il filesystem (SPEC §6.1): minuscolo, poi {@code [^a-z0-9._-]} → {@code _}. */
final class Names {
	private static final Pattern UNSAFE = Pattern.compile("[^a-z0-9._-]");

	private Names() {
	}

	static String sanitize(String s) {
		return UNSAFE.matcher(s.toLowerCase(Locale.ROOT)).replaceAll("_");
	}

	static boolean isSanitized(String s) {
		return !s.isEmpty() && !UNSAFE.matcher(s).find();
	}
}
