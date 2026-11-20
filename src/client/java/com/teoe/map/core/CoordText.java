package com.teoe.map.core;

import com.teoe.map.nav.NavTask;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * I testi delle coordinate con la modalità <i>Nascondi coordinate</i> (WP-50, opzione {@code hideCoords}): con
 * l'opzione attiva ogni coordinata di blocco o di chunk mostrata dalla mappa diventa {@value #PLACEHOLDER}. Java puro:
 * chi disegna o manda un messaggio passa lo stato dell'opzione, letto dalla config a ogni uso
 * ({@code action.MapMessages.coordsHidden()}).
 * <p>
 * Le coordinate vere restano dappertutto (code, checkpoint, file, log, API, appunti di <i>Copia coordinate</i>): qui si
 * cambia solo il testo che si vede.
 */
public final class CoordText {
	/** Il segnaposto di una coordinata nascosta. */
	public static final String PLACEHOLDER = "???";
	/** Un numero intero nell'etichetta di un'azione in coda. */
	private static final Pattern INT = Pattern.compile("-?\\d+");
	/** Quanti numeri si mascherano in un'etichetta: X e Z dei modelli {@code goto}, {@code finish}, {@code spiral}. */
	private static final int MASKED_NUMBERS = 2;

	private CoordText() {
	}

	/** La coordinata {@code v} come testo, oppure {@value #PLACEHOLDER} con {@code hidden}. */
	public static String of(int v, boolean hidden) {
		return hidden ? PLACEHOLDER : Integer.toString(v);
	}

	/**
	 * L'etichetta di un'azione in coda da mostrare. Le etichette si salvano in {@code nav-queue.json} con le coordinate
	 * dentro ("Vai a 1200 -340") e su disco non cambiano: con {@code hidden}, per {@link NavTask.Kind#GOTO},
	 * {@link NavTask.Kind#FINISH} e {@link NavTask.Kind#SPIRAL} i primi due numeri interi ({@code -?\d+}, X e Z nei
	 * modelli it ed en) diventano {@value #PLACEHOLDER} ("Spirale da ??? ??? (5 giri)"). Vale anche per l'etichetta di
	 * un {@code GOTO} accodato da una mod: si mascherano i suoi primi due numeri, gli altri restano. Gli altri tipi non
	 * hanno coordinate nell'etichetta e restano come sono.
	 */
	public static String maskLabel(NavTask.Kind kind, String label, boolean hidden) {
		if (!hidden || !hasCoordinates(kind)) {
			return label;
		}
		Matcher m = INT.matcher(label);
		StringBuilder out = new StringBuilder(label.length());
		int masked = 0;
		while (masked < MASKED_NUMBERS && m.find()) {
			m.appendReplacement(out, PLACEHOLDER);
			masked++;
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
