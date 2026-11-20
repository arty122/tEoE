package com.teoe.map.checkpoint;

import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Un segnaposto sulla mappa (SPEC §9). Definito dal WP08 perché compare in
 * {@link com.teoe.map.action.PointContext#checkpoint()}; store, layer e azioni arrivano col WP09.
 *
 * @param argb      colore del marker
 * @param dim       la dimensione in cui si trova
 * @param createdAt istante di creazione, in millisecondi epoch
 * @param source    il mod id della mod che l'ha creato con l'API pubblica (WP-49, {@link #isValidSource}); {@code null}
 *                  se l'ha creato il giocatore. Il giocatore può modificare ed eliminare tutti i checkpoint; una mod
 *                  solo i suoi
 */
public record Checkpoint(UUID id, String name, int argb, DimKey dim, int blockX, int blockZ, long createdAt,
		@Nullable String source) {
	/** Un mod id di Fabric. */
	private static final Pattern MOD_ID = Pattern.compile("[a-z][a-z0-9_-]{1,63}");

	public Checkpoint {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(name, "name");
		Objects.requireNonNull(dim, "dim");
		if (source != null && !isValidSource(source)) {
			throw new IllegalArgumentException("Mod id non valido: " + source);
		}
	}

	/** Un checkpoint del giocatore (o sintetico, come i goal della navigazione), senza {@code source}. */
	public Checkpoint(UUID id, String name, int argb, DimKey dim, int blockX, int blockZ, long createdAt) {
		this(id, name, argb, dim, blockX, blockZ, createdAt, null);
	}

	/** {@code true} se {@code s} è un mod id di Fabric valido ({@code [a-z][a-z0-9_-]{1,63}}). */
	public static boolean isValidSource(String s) {
		return MOD_ID.matcher(s).matches();
	}

	/** Lo stesso checkpoint con nome, colore e posizione nuovi (id, dimensione, creazione e {@code source} restano). */
	public Checkpoint with(String name, int argb, int blockX, int blockZ) {
		return new Checkpoint(id, name, argb, dim, blockX, blockZ, createdAt, source);
	}
}
