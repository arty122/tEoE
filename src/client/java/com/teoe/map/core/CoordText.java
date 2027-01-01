package com.teoe.map.core;

import com.teoe.map.nav.NavTask;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * I testi delle coordinate mostrate dalla mappa. Ogni coordinata di blocco o di chunk disegnata o mandata in chat o
 * nell'action bar si legge con il punto ogni tre cifre ({@code 1.234.567}; WP-121: sempre il punto, in tutte le
 * lingue); con la modalità <i>Nascondi coordinate</i> (WP-50, opzione {@code hideCoords}) diventa
 * {@value #PLACEHOLDER}. Java puro, senza {@code Locale}: chi disegna o manda un messaggio passa lo stato dell'opzione,
 * letto dalla config a ogni uso ({@code action.MapMessages.coordsHidden()}).
 * <p>
 * Le coordinate vere restano dappertutto (code, checkpoint, file, log, API, appunti di <i>Copia coordinate</i>, campi
 * di testo da modificare, argomenti dei comandi): qui si cambia solo il testo che si vede.
 */
public final class CoordText {
	/** Il segnaposto di una coordinata nascosta. */
	public static final String PLACEHOLDER = "???";
	/** Il separatore delle migliaia (WP-121): il punto, in tutte le lingue. */
	public static final char THOUSANDS = '.';
	/** Un numero intero nell'etichetta di un'azione in coda. */
	private static final Pattern INT = Pattern.compile("-?\\d+");
	/** Quanti numeri di un'etichetta sono coordinate: X e Z dei modelli {@code goto}, {@code finish}, {@code spiral}. */
	private static final int COORD_NUMBERS = 2;

	private CoordText() {
	}

	/**
	 * La coordinata {@code v} come testo, con il punto ogni tre cifre ({@link #group(int)}: "-1.234"), oppure
	 * {@value #PLACEHOLDER} con {@code hidden}.
	 */
	public static String of(int v, boolean hidden) {
		return hidden ? PLACEHOLDER : group(v);
	}

	/**
	 * {@code v} con le cifre raggruppate a tre da destra con {@value #THOUSANDS} e il segno davanti: "0", "999", "1.000",
	 * "-1.234.567", "-2.147.483.648". Non dipende dalla lingua.
	 */
	public static String group(int v) {
		return group(Integer.toString(v));
	}

	/** Come {@link #group(int)} per un {@code long} (WP-157, le statistiche). */
	public static String group(long v) {
		return group(Long.toString(v));
	}

	/**
	 * Un intero già scritto in cifre ({@code -?\d+}, anche più lungo di un {@code int}) con il punto ogni tre cifre da
	 * destra; il segno resta davanti e gli zeri iniziali restano ("007").
	 */
	static String group(String number) {
		int sign = number.startsWith("-") ? 1 : 0;
		int digits = number.length() - sign;
		if (digits <= 3) {
			return number;
		}
		StringBuilder out = new StringBuilder(number.length() + (digits - 1) / 3);
		out.append(number, 0, sign);
		int first = digits % 3 == 0 ? 3 : digits % 3;
		out.append(number, sign, sign + first);
		for (int i = sign + first; i < number.length(); i += 3) {
			out.append(THOUSANDS).append(number, i, i + 3);
		}
		return out.toString();
	}

	/**
	 * L'etichetta di un'azione in coda da mostrare. Le etichette si salvano in {@code nav-queue.json} con le coordinate
	 * dentro ("Vai a 1200 -340") e su disco non cambiano: per {@link NavTask.Kind#GOTO}, {@link NavTask.Kind#FINISH} e
	 * {@link NavTask.Kind#SPIRAL} i primi due numeri interi ({@code -?\d+}, X e Z nei modelli it ed en) si mostrano come
	 * le altre coordinate: con il punto delle migliaia ("Vai a 1.200 -340", WP-121) oppure, con {@code hidden},
	 * {@value #PLACEHOLDER} ("Spirale da ??? ??? (5 giri)", WP-50). Vale anche per l'etichetta di un {@code GOTO}
	 * accodato da una mod: cambiano i suoi primi due numeri, gli altri restano. Gli altri tipi non hanno coordinate
	 * nell'etichetta e restano come sono.
	 */
	public static String label(NavTask.Kind kind, String label, boolean hidden) {
		if (!hasCoordinates(kind)) {
			return label;
		}
		Matcher m = INT.matcher(label);
		StringBuilder out = new StringBuilder(label.length() + 4);
		int done = 0;
		while (done < COORD_NUMBERS && m.find()) {
			m.appendReplacement(out, Matcher.quoteReplacement(hidden ? PLACEHOLDER : group(m.group())));
			done++;
		}
		m.appendTail(out);
		return out.toString();
	}

	/** {@code true} per i tipi di azione con le coordinate nell'etichetta. */
	static boolean hasCoordinates(NavTask.Kind kind) {
		return switch (kind) {
			case GOTO, FINISH, SPIRAL -> true;
			case AREA_SCAN, TRAIL_SCAN, TRAIL_FOLLOW -> false;
		};
	}
}
