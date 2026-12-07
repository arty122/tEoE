package com.teoe.map.classify.scan;

import java.util.Objects;

/**
 * Descrizione neutra di una sezione di 16×16×16 come l'ha mandata il server (WP-71): contatore dei blocchi, palette
 * dei blocchi e dei biomi nell'ordine del pacchetto, stati presenti con gli strati in cui compaiono. Immutabile; la
 * costruisce {@link ScanSectionBuilder}.
 * <p>
 * WP-101: un palette è <b>non compattato</b> se la sequenza dei suoi indici nell'ordine della prima comparsa
 * (posizioni da 0 a 4095, o le 64 celle dei biomi) non è esattamente {@code 0, 1, …, n − 1}: voci inutilizzate o fuori
 * dall'ordine. Il server compatta i palette quando salva un chunk; una sezione non vuota con un palette non compattato
 * è <b>fresca</b> ({@link #fresh()}), cioè mai salvata.
 * <p>
 * Gli stati dei blocchi sono id del registro globale degli stati, da leggere con una {@link StateTable}. Il palette
 * globale non ha un elenco: le sue voci sono tutto il registro in ordine di id (voce {@code i} = stato {@code i}).
 */
public final class ScanSection {
	/** Tipo del palette dei blocchi della sezione. */
	public enum PaletteKind {
		/** Valore unico (0 bit): una voce. */
		SINGLE,
		/** Lineare (1–4 bit): le voci del pacchetto. */
		LINEAR,
		/** Hash (5–8 bit): le voci del pacchetto; è l'unico tipo che può avere "voci inutilizzate". */
		HASH,
		/** Globale (oltre 8 bit): le voci sono tutto il registro degli stati. */
		GLOBAL
	}

	/** Bit di tutti i 16 strati locali (y = 0..15). */
	public static final int ALL_LAYERS = 0xFFFF;

	/**
	 * Sezione che il pacchetto non ha (decodifica interrotta): vuota, sola aria, senza voci né biomi né stati presenti.
	 */
	public static final ScanSection MISSING = new ScanSection(false, PaletteKind.SINGLE, new int[0], 0, new int[0],
			new int[0], new String[0], false, false);

	private final boolean nonEmpty;
	private final PaletteKind kind;
	private final int[] palette;
	private final int paletteSize;
	private final int[] presentStates;
	private final int[] presentLayers;
	private final String[] biomePalette;
	private final boolean blocksUncompacted;
	private final boolean biomesUncompacted;

	/**
	 * Uso interno ({@link ScanSectionBuilder} e test): gli array non vengono copiati e non vanno modificati dopo.
	 *
	 * @param palette id degli stati delle voci in ordine; {@code null} per {@link PaletteKind#GLOBAL}
	 * @param paletteSize numero di voci (per il globale la dimensione del registro)
	 * @param presentStates stati distinti usati da almeno una posizione
	 * @param presentLayers per ogni stato di {@code presentStates}, bit {@code y} = presente nello strato locale y
	 * @param biomePalette voci del palette dei biomi in ordine, come id ({@code minecraft:plains}); {@code null} per un
	 * bioma senza chiave di registro
	 * @param blocksUncompacted palette dei blocchi lineare o hash non compattato (WP-101)
	 * @param biomesUncompacted palette lineare dei biomi non compattato (WP-101)
	 */
	ScanSection(boolean nonEmpty, PaletteKind kind, int[] palette, int paletteSize, int[] presentStates,
			int[] presentLayers, String[] biomePalette, boolean blocksUncompacted, boolean biomesUncompacted) {
		this.nonEmpty = nonEmpty;
		this.kind = Objects.requireNonNull(kind, "kind");
		if (kind == PaletteKind.GLOBAL ? palette != null : palette == null || palette.length != paletteSize) {
			throw new IllegalArgumentException("Palette incoerente con il tipo " + kind);
		}
		if (presentStates.length != presentLayers.length) {
			throw new IllegalArgumentException("Stati e strati presenti di lunghezza diversa");
		}
		this.palette = palette;
		this.paletteSize = paletteSize;
		this.presentStates = presentStates;
		this.presentLayers = presentLayers;
		this.biomePalette = Objects.requireNonNull(biomePalette, "biomePalette");
		this.blocksUncompacted = blocksUncompacted;
		this.biomesUncompacted = biomesUncompacted;
	}

	/** La sezione ha almeno un blocco che non è aria secondo il suo contatore. */
	public boolean nonEmpty() {
		return nonEmpty;
	}

	public PaletteKind kind() {
		return kind;
	}

	/** Numero di voci del palette dei blocchi, comprese quelle che nessuna posizione usa. */
	public int paletteSize() {
		return paletteSize;
	}

	/** Stato della voce {@code index} del palette dei blocchi, {@code -1} se la voce non esiste. */
	public int entry(int index) {
		if (index < 0 || index >= paletteSize) {
			return -1;
		}
		return palette == null ? index : palette[index];
	}

	/** La voce {@code index} del palette dei blocchi esiste e ha uno dei flag di {@code mask}. */
	public boolean entryHas(StateTable states, int index, int mask) {
		int state = entry(index);
		return state >= 0 && states.has(state, mask);
	}

	/** Quante voci del palette dei blocchi (anche inutilizzate) hanno il flag {@code flag}. */
	public int paletteCount(StateTable states, int flag) {
		if (palette == null) {
			return states.countWith(flag);
		}
		int count = 0;
		for (int state : palette) {
			if (states.has(state, flag)) {
				count++;
			}
		}
		return count;
	}

	/** Numero di stati distinti presenti (usati da almeno una delle 4096 posizioni). */
	public int distinctStates() {
		return presentStates.length;
	}

	/** Palette hash con almeno 2 stati distinti presenti e meno stati presenti che voci. */
	public boolean hasUnusedEntries() {
		int distinct = presentStates.length;
		return kind == PaletteKind.HASH && distinct >= 2 && distinct < paletteSize;
	}

	/**
	 * È presente uno stato con uno dei flag di {@code mask} in almeno uno degli strati locali di {@code layers} (bit
	 * {@code y}, {@link #ALL_LAYERS} per tutta la sezione).
	 */
	public boolean present(StateTable states, int mask, int layers) {
		for (int i = 0; i < presentStates.length; i++) {
			if ((presentLayers[i] & layers) != 0 && states.has(presentStates[i], mask)) {
				return true;
			}
		}
		return false;
	}

	/** Numero di voci del palette dei biomi. */
	public int biomePaletteSize() {
		return biomePalette.length;
	}

	/** Id del bioma della voce {@code index}; {@code null} se la voce non esiste o il bioma non ha una chiave. */
	public String biomeEntry(int index) {
		return index >= 0 && index < biomePalette.length ? biomePalette[index] : null;
	}

	/** Il palette dei biomi ha una voce con l'id {@code biomeId}. */
	public boolean biomePaletteContains(String biomeId) {
		for (String biome : biomePalette) {
			if (biomeId.equals(biome)) {
				return true;
			}
		}
		return false;
	}

	/** Il palette dei blocchi (lineare o hash) non è compattato (WP-101); mai per valore unico e globale. */
	public boolean blocksUncompacted() {
		return blocksUncompacted;
	}

	/** Il palette dei biomi (lineare) non è compattato (WP-101); mai per valore unico e globale. */
	public boolean biomesUncompacted() {
		return biomesUncompacted;
	}

	/** Sezione non vuota con almeno uno dei due palette non compattato (WP-101): mai salvata dal server. */
	public boolean fresh() {
		return nonEmpty && (blocksUncompacted || biomesUncompacted);
	}
}
