package com.teoe.map.pin;

import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Un pin sulla mappa (WP-79): una posizione segnata al volo, senza nome né colore, più semplice di un
 * {@link Checkpoint}. Il giocatore lo mette con Ctrl + rotellina e lo toglie con la rotellina; dal WP-80 lo mettono
 * anche le altre mod, con un'icona loro.
 *
 * @param dim       la dimensione in cui si trova
 * @param blockX    X del blocco segnato, in {@code dim}
 * @param blockZ    Z del blocco segnato, in {@code dim}
 * @param createdAt istante di creazione, in millisecondi epoch
 * @param source    il mod id della mod che l'ha messo (WP-80, come {@link Checkpoint#source()}); {@code null} = il
 *                  giocatore
 * @param icon      l'id dell'icona ({@code namespace:percorso}, {@link #isValidIcon}, WP-80); {@code null} = la
 *                  bandierina della mod
 * @param label     il testo facoltativo del tooltip (WP-80), al massimo {@link #MAX_LABEL_LENGTH} caratteri;
 *                  {@code null} = nessuno
 * @param worldSize il lato massimo dell'icona nel mondo, in blocchi (WP-86, almeno 1): da lontano l'icona copre al
 *                  più tanti blocchi e rimpicciolisce con la mappa ({@link PinDrawPlan#iconSize});
 *                  {@link #UNLIMITED_SIZE} = sempre grande {@value PinDrawPlan#ICON_SIZE} px
 */
public record Pin(UUID id, DimKey dim, int blockX, int blockZ, long createdAt, @Nullable String source,
		@Nullable String icon, @Nullable String label, int worldSize) {
	/** Lunghezza massima della {@link #label}. */
	public static final int MAX_LABEL_LENGTH = 64;
	/** {@link #worldSize} senza limite: il pin ha la stessa grandezza a ogni zoom (il default, WP-86). */
	public static final int UNLIMITED_SIZE = Integer.MAX_VALUE;
	/** Un id di risorsa di Minecraft: {@code namespace:percorso}, minuscole, cifre e {@code _ - .} ({@code /} nel percorso). */
	private static final Pattern ICON_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

	public Pin {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(dim, "dim");
		if (source != null && !Checkpoint.isValidSource(source)) {
			throw new IllegalArgumentException("Mod id non valido: " + source);
		}
		if (icon != null && !isValidIcon(icon)) {
			throw new IllegalArgumentException("Id dell'icona non valido: " + icon);
		}
		if (label != null && label.length() > MAX_LABEL_LENGTH) {
			throw new IllegalArgumentException("Etichetta più lunga di " + MAX_LABEL_LENGTH + " caratteri");
		}
		if (worldSize < 1) {
			throw new IllegalArgumentException("Grandezza nel mondo non valida: " + worldSize + " (almeno 1 blocco)");
		}
	}

	/** Un pin con {@link #worldSize} = {@link #UNLIMITED_SIZE}. */
	public Pin(UUID id, DimKey dim, int blockX, int blockZ, long createdAt, @Nullable String source,
			@Nullable String icon, @Nullable String label) {
		this(id, dim, blockX, blockZ, createdAt, source, icon, label, UNLIMITED_SIZE);
	}

	/**
	 * Un pin del giocatore, con un id nuovo: {@code source}, {@code icon} e {@code label} nulli, grandezza senza limite
	 * (WP-86).
	 */
	public static Pin ofPlayer(DimKey dim, int blockX, int blockZ, long createdAt) {
		return new Pin(UUID.randomUUID(), dim, blockX, blockZ, createdAt, null, null, null);
	}

	/** {@code true} se {@code s} è un id di risorsa {@code namespace:percorso} valido per un'icona. */
	public static boolean isValidIcon(String s) {
		return ICON_ID.matcher(s).matches();
	}

	/** Il testo di un'etichetta senza spazi ai lati e al massimo {@link #MAX_LABEL_LENGTH} caratteri; vuoto → {@code null}. */
	public static @Nullable String sanitizeLabel(@Nullable String label) {
		if (label == null) {
			return null;
		}
		String s = label.strip();
		if (s.isEmpty()) {
			return null;
		}
		return s.length() > MAX_LABEL_LENGTH ? s.substring(0, MAX_LABEL_LENGTH) : s;
	}

	/** {@code true} se il pin ha la stessa grandezza a ogni zoom ({@link #UNLIMITED_SIZE}). */
	public boolean unlimitedSize() {
		return worldSize == UNLIMITED_SIZE;
	}

	/** Il chunk X del blocco segnato. */
	public int chunkX() {
		return blockX >> 4;
	}

	/** Il chunk Z del blocco segnato. */
	public int chunkZ() {
		return blockZ >> 4;
	}
}
