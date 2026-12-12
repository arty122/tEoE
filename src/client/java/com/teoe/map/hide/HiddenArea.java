package com.teoe.map.hide;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.ChunkShape;
import com.teoe.map.core.DimKey;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Un'area nascosta della mappa (WP-108): una forma ({@link ChunkShape}, rettangolo o poligono) in chunk della sua
 * dimensione, con un nome scelto dal giocatore. Con {@code hidden} i chunk, le celle presunte, i checkpoint e i pin
 * dentro non si disegnano ({@link HiddenMask}); i dati della mappa restano quelli veri. Immutabile, Java puro.
 *
 * @param id        il nome ({@link #isValidId}): unico nel mondo senza distinguere maiuscole e minuscole
 *                  ({@link #key}), si conserva com'è scritto
 * @param dim       la dimensione della forma (overlay → Overworld)
 * @param shape     la forma, in chunk di {@code dim}, entro ±{@value #MAX_COORD} chunk
 * @param hidden    {@code true} = nascosta; {@code false} = mostrata (l'area resta nell'elenco per {@code hide})
 * @param createdAt millisecondi dall'epoch
 */
public record HiddenArea(String id, DimKey dim, ChunkShape shape, boolean hidden, long createdAt) {
	/** La lunghezza massima del nome. */
	public static final int MAX_ID_LENGTH = 32;
	/**
	 * Il limite delle coordinate della forma, in chunk (circa 268 milioni di blocchi, oltre il bordo del mondo): un'area
	 * del Nether ×8 resta dentro un {@code int}.
	 */
	public static final int MAX_COORD = 1 << 24;
	private static final Pattern ID = Pattern.compile("[A-Za-z0-9_.-]{1," + MAX_ID_LENGTH + "}");

	public HiddenArea {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(dim, "dim");
		Objects.requireNonNull(shape, "shape");
		if (!isValidId(id)) {
			throw new IllegalArgumentException("nome non valido: " + id);
		}
		if (!withinLimits(shape)) {
			throw new IllegalArgumentException("forma oltre ±" + MAX_COORD + " chunk: " + shape);
		}
	}

	/**
	 * {@code true} se {@code id} è un nome valido: da 1 a {@value #MAX_ID_LENGTH} caratteri tra {@code A–Z a–z 0–9 _ - .}
	 * (un sottoinsieme di {@code StringArgumentType.word()}: nel comando non servono le virgolette).
	 */
	public static boolean isValidId(String id) {
		return id != null && ID.matcher(id).matches();
	}

	/** {@code true} se {@code c} è un carattere ammesso nel nome (per il campo della schermata). */
	public static boolean isIdChar(int c) {
		return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '-'
				|| c == '.';
	}

	/** La chiave del nome senza maiuscole: due aree con la stessa chiave non possono stare nello stesso mondo. */
	public static String key(String id) {
		return id.toLowerCase(Locale.ROOT);
	}

	/** {@code true} se tutti i chunk della forma stanno entro ±{@value #MAX_COORD}. */
	public static boolean withinLimits(ChunkShape shape) {
		ChunkRect b = shape.bounds();
		return b.minX() >= -MAX_COORD && b.minZ() >= -MAX_COORD && b.maxX() < MAX_COORD && b.maxZ() < MAX_COORD;
	}

	/** La stessa area nascosta o mostrata. */
	public HiddenArea withHidden(boolean h) {
		return h == hidden ? this : new HiddenArea(id, dim, shape, h, createdAt);
	}
}
