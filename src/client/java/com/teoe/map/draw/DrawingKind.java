package com.teoe.map.draw;

import org.jetbrains.annotations.Nullable;

/**
 * Il tipo di una forma disegnata sulla mappa (WP-95): due linee (segmento, retta) con colore e spessore, due aree
 * (rettangolo, cerchio) con il colore di riempimento. Java puro.
 */
public enum DrawingKind {
	/** Dal centro della prima cella al centro della seconda. */
	SEGMENT("segment"),
	/** La linea infinita per i centri delle due celle. */
	LINE("line"),
	/** Le celle da una cella all'altra, estremi compresi. */
	RECT("rect"),
	/** Le celle col centro entro il raggio: centro nella prima cella, raggio fino al centro della seconda. */
	CIRCLE("circle");

	private final String id;

	DrawingKind(String id) {
		this.id = id;
	}

	/** Il nome nel file ({@code "segment"}, …) e nelle chiavi delle traduzioni. */
	public String id() {
		return id;
	}

	/** {@code true} per segmento e retta: colore della linea e spessore; {@code false} per le aree (riempimento). */
	public boolean isLine() {
		return this == SEGMENT || this == LINE;
	}

	/** La chiave del nome, {@code teoe_map.draw.tool.<id>}. */
	public String translationKey() {
		return "teoe_map.draw.tool." + id;
	}

	/** Il tipo col nome {@code id}; {@code null} se non c'è. */
	public static @Nullable DrawingKind fromId(@Nullable String id) {
		for (DrawingKind k : values()) {
			if (k.id.equals(id)) {
				return k;
			}
		}
		return null;
	}
}
