package com.teoe.map.classify.scan;

import com.teoe.map.core.CellState;

/**
 * Segnali di un chunk ed esito della classificazione (WP-71, WP-101, GUIDE §6), in Java puro sulla descrizione neutra
 * {@link ScanChunk}.
 * <p>
 * Segnali: <b>G</b> generazione vecchia ({@link #oldGeneration}), <b>N</b> chunk nuovo dal palette
 * ({@link #paletteNew}), <b>U</b> chunk "being updated", old chunk a metà dell'aggiornamento del formato
 * ({@link #beingUpdated}), <b>F</b> fluidi che scorrono ({@link #flowingFluids}), <b>C</b> palette non compattati
 * (WP-101, {@link #compactedFresh}). Esito ({@link #classify}), vince la prima riga vera:
 * <ol>
 *   <li>End: N e non U; altre dimensioni: (N o C), non U e non G → {@link CellState#NEW};</li>
 *   <li>non N, non U e G → {@link CellState#OLD_GEN};</li>
 *   <li>U → {@link CellState#OLD};</li>
 *   <li>non N → {@link CellState#OLD};</li>
 *   <li>(resta N e G, non U, fuori dall'End) F → {@link CellState#OLD};</li>
 *   <li>altrimenti nessun esito.</li>
 * </ol>
 * C cambia un solo esito rispetto al WP-71: non N, non U, non G, C (fuori dall'End) passa da OLD (riga 4) a NEW. Si
 * spegne con {@link #classify(ScanChunk, boolean)}.
 */
public final class ScanRules {
	public static final String BIOME_THE_END = "minecraft:the_end";
	public static final String BIOME_PLAINS = "minecraft:plains";

	/** Sezioni guardate per G nell'Overworld: indici 0..16. */
	public static final int OVERWORLD_OLD_GEN_SECTIONS = 17;
	/** Prima sezione in cui i blocchi della generazione nuova dell'Overworld contano per intero. */
	public static final int OVERWORLD_NEW_BLOCKS_FROM_SECTION = 5;
	/** Sezione in cui i blocchi nuovi dell'Overworld contano solo negli strati {@link #PARTIAL_SECTION_LAYERS}. */
	public static final int OVERWORLD_PARTIAL_SECTION = 4;
	/** Strati locali y = 5..15 (y del mondo ≥ 5 nell'Overworld vanilla). */
	public static final int PARTIAL_SECTION_LAYERS = 0xFFE0;
	/** Sezioni guardate per G nel Nether: indici 0..7 (y del mondo 0..127). */
	public static final int NETHER_OLD_GEN_SECTIONS = 8;
	/** Punteggio da cui una sezione è "nuova" ({@link #sectionScore}). */
	public static final int NEW_SECTION_SCORE = 2;
	/** Percentuale minima di sezioni nuove tra le non vuote per N (Overworld e custom). */
	public static final int NEW_SECTIONS_PERCENT = 51;
	/** Sezione non vuota (contando dal basso, da 1) del cui palette conta {@code bedrock} per U (Overworld e custom). */
	public static final int BEDROCK_NON_EMPTY_SECTION = 5;
	/** Percentuale minima di sezioni "in aggiornamento" tra le non vuote per U (Nether ed End). */
	public static final int UPDATING_SECTIONS_PERCENT = 25;
	/** Sezioni fresche (non vuote, con un palette non compattato) da cui vale C (WP-101). */
	public static final int COMPACTED_FRESH_SECTIONS = 3;

	private ScanRules() {
	}

	/** Esito del chunk con C acceso, oppure {@code null} se nessuna regola lo classifica (nessun report). */
	public static CellState classify(ScanChunk chunk) {
		return classify(chunk, true);
	}

	/**
	 * Esito del chunk, oppure {@code null} se nessuna regola lo classifica.
	 *
	 * @param compacted C acceso; spento dà esattamente gli esiti del WP-71
	 */
	public static CellState classify(ScanChunk chunk, boolean compacted) {
		return evaluate(chunk).state(compacted);
	}

	/** Esito del WP-71 e se C lo cambia, per chi deve registrare i cambi (log del classificatore). */
	public static Outcome evaluate(ScanChunk chunk) {
		boolean end = chunk.dimension() == ScanDimension.END;
		boolean g = oldGeneration(chunk);
		boolean n = paletteNew(chunk);
		boolean u = beingUpdated(chunk);
		if (n && !u && (end || !g)) {
			return new Outcome(CellState.NEW, false);
		}
		if (!n && !u && g) {
			return new Outcome(CellState.OLD_GEN, false);
		}
		if (u) {
			return new Outcome(CellState.OLD, false);
		}
		if (!n) {
			// Riga 4, qui anche non U e non G: C si calcola solo qui (l'End non ha C).
			return new Outcome(CellState.OLD, compactedFresh(chunk));
		}
		// Resta solo N e G, non U, fuori dall'End: F si calcola solo qui.
		return new Outcome(flowingFluids(chunk) ? CellState.OLD : null, false);
	}

	/**
	 * Esito di {@link #evaluate}.
	 *
	 * @param withoutCompacted esito del WP-71 (C spento), {@code null} = nessun esito
	 * @param compactedNew C vale e cambia l'esito da OLD a NEW
	 */
	public record Outcome(CellState withoutCompacted, boolean compactedNew) {
		/** Esito con C acceso ({@code true}) o spento. */
		public CellState state(boolean compacted) {
			return compacted && compactedNew ? CellState.NEW : withoutCompacted;
		}
	}

	/**
	 * Segnale C (WP-101): almeno {@value #COMPACTED_FRESH_SECTIONS} sezioni fresche ({@link ScanSection#fresh()}).
	 * Sempre falso nell'End.
	 */
	public static boolean compactedFresh(ScanChunk chunk) {
		return chunk.dimension() != ScanDimension.END
				&& freshCount(chunk).fresh() >= COMPACTED_FRESH_SECTIONS;
	}

	/** Conteggio delle sezioni fresche di un chunk (WP-101), per C e per il log. */
	public static FreshCount freshCount(ScanChunk chunk) {
		int nonEmpty = 0;
		int fresh = 0;
		int blocks = 0;
		int biomes = 0;
		for (ScanSection section : chunk.sections()) {
			if (!section.nonEmpty()) {
				continue;
			}
			nonEmpty++;
			if (section.fresh()) {
				fresh++;
			}
			if (section.blocksUncompacted()) {
				blocks++;
			}
			if (section.biomesUncompacted()) {
				biomes++;
			}
		}
		return new FreshCount(fresh, nonEmpty, blocks, biomes);
	}

	/**
	 * Sezioni fresche di un chunk (WP-101), contando solo le non vuote.
	 *
	 * @param fresh sezioni con almeno un palette non compattato
	 * @param nonEmpty sezioni non vuote
	 * @param blocks sezioni con il palette dei blocchi non compattato
	 * @param biomes sezioni con il palette dei biomi non compattato (una sezione può contare anche in {@code blocks})
	 */
	public record FreshCount(int fresh, int nonEmpty, int blocks, int biomes) {
	}

	/** Segnale G: generazione vecchia. */
	public static boolean oldGeneration(ScanChunk chunk) {
		return switch (chunk.dimension()) {
			case OVERWORLD -> overworldOldGeneration(chunk);
			case NETHER -> netherOldGeneration(chunk);
			case END -> chunk.section(0).biomePaletteContains(BIOME_THE_END);
			case CUSTOM -> false;
		};
	}

	/**
	 * Overworld: nelle sezioni non vuote 0..16 è presente un minerale (qualunque altezza) e nessun blocco della
	 * generazione nuova (sezioni ≥ 5 per intero, sezione 4 negli strati locali 5..15).
	 */
	private static boolean overworldOldGeneration(ScanChunk chunk) {
		StateTable states = chunk.states();
		int count = Math.min(OVERWORLD_OLD_GEN_SECTIONS, chunk.sectionCount());
		boolean ore = false;
		for (int i = 0; i < count; i++) {
			ScanSection section = chunk.section(i);
			if (!section.nonEmpty()) {
				continue;
			}
			int newLayers = i >= OVERWORLD_NEW_BLOCKS_FROM_SECTION ? ScanSection.ALL_LAYERS
					: i == OVERWORLD_PARTIAL_SECTION ? PARTIAL_SECTION_LAYERS : 0;
			if (newLayers != 0 && section.present(states, BlockSets.NEW_OVERWORLD, newLayers)) {
				return false;
			}
			ore = ore || section.present(states, BlockSets.ORE, ScanSection.ALL_LAYERS);
		}
		return ore;
	}

	/** Nether: nessun blocco della generazione nuova nelle sezioni non vuote 0..7 (vero anche se sono tutte vuote). */
	private static boolean netherOldGeneration(ScanChunk chunk) {
		StateTable states = chunk.states();
		int count = Math.min(NETHER_OLD_GEN_SECTIONS, chunk.sectionCount());
		for (int i = 0; i < count; i++) {
			ScanSection section = chunk.section(i);
			if (section.nonEmpty() && section.present(states, BlockSets.NEW_NETHER, ScanSection.ALL_LAYERS)) {
				return false;
			}
		}
		return true;
	}

	/** Segnale N: chunk nuovo dal palette. */
	public static boolean paletteNew(ScanChunk chunk) {
		return switch (chunk.dimension()) {
			case OVERWORLD, CUSTOM -> firstNonEmptyStartsWithAir(chunk) || mostlyNewSections(chunk);
			case NETHER -> firstNonEmptyStartsWithAir(chunk);
			case END -> anySectionStartsWithPlains(chunk);
		};
	}

	/** Condizione (a): la voce 0 del palette dei blocchi della prima sezione non vuota è {@code air}. */
	static boolean firstNonEmptyStartsWithAir(ScanChunk chunk) {
		for (ScanSection section : chunk.sections()) {
			if (section.nonEmpty()) {
				return section.entryHas(chunk.states(), 0, BlockSets.AIR);
			}
		}
		return false;
	}

	/** Condizione (b): almeno il 51% delle sezioni non vuote ha punteggio ≥ 2 (con almeno una sezione non vuota). */
	static boolean mostlyNewSections(ScanChunk chunk) {
		int nonEmpty = 0;
		int fresh = 0;
		for (ScanSection section : chunk.sections()) {
			if (!section.nonEmpty()) {
				continue;
			}
			nonEmpty++;
			if (sectionScore(section, chunk.states()) >= NEW_SECTION_SCORE) {
				fresh++;
			}
		}
		return nonEmpty > 0 && 100 * fresh >= NEW_SECTIONS_PERCENT * nonEmpty;
	}

	/**
	 * Punteggio di una sezione: +2 voci inutilizzate (palette hash), +1 voce 0 {@code air}, +1 voce 1 {@code water},
	 * {@code stone}, {@code grass_block} o {@code snow_block}, +1 voce 2 {@code snow_block}, {@code dirt} o
	 * {@code powder_snow}. Una voce che non esiste non dà punti.
	 */
	public static int sectionScore(ScanSection section, StateTable states) {
		int score = 0;
		if (section.hasUnusedEntries()) {
			score += 2;
		}
		if (section.entryHas(states, 0, BlockSets.AIR)) {
			score++;
		}
		if (section.entryHas(states, 1, BlockSets.SECOND_ENTRY_NEW)) {
			score++;
		}
		if (section.entryHas(states, 2, BlockSets.THIRD_ENTRY_NEW)) {
			score++;
		}
		return score;
	}

	/** End: almeno una sezione decodificata, anche vuota, ha {@code minecraft:plains} come voce 0 dei biomi. */
	private static boolean anySectionStartsWithPlains(ScanChunk chunk) {
		for (ScanSection section : chunk.sections()) {
			if (BIOME_PLAINS.equals(section.biomeEntry(0))) {
				return true;
			}
		}
		return false;
	}

	/** Segnale U: chunk "being updated". */
	public static boolean beingUpdated(ScanChunk chunk) {
		return switch (chunk.dimension()) {
			case OVERWORLD, CUSTOM -> fifthNonEmptyHasBedrock(chunk);
			case NETHER, END -> mostlyUpdatingSections(chunk);
		};
	}

	/** Il palette dei blocchi della quinta sezione non vuota ha una voce {@code bedrock} (anche inutilizzata). */
	private static boolean fifthNonEmptyHasBedrock(ScanChunk chunk) {
		int seen = 0;
		for (ScanSection section : chunk.sections()) {
			if (section.nonEmpty() && ++seen == BEDROCK_NON_EMPTY_SECTION) {
				return section.paletteCount(chunk.states(), BlockSets.BEDROCK) > 0;
			}
		}
		return false;
	}

	/** Almeno il 25% delle sezioni non vuote ha 2 o più voci {@code air} nel palette dei blocchi. */
	private static boolean mostlyUpdatingSections(ScanChunk chunk) {
		int nonEmpty = 0;
		int updating = 0;
		for (ScanSection section : chunk.sections()) {
			if (!section.nonEmpty()) {
				continue;
			}
			nonEmpty++;
			if (section.paletteCount(chunk.states(), BlockSets.AIR) >= 2) {
				updating++;
			}
		}
		return nonEmpty > 0 && 100 * updating >= UPDATING_SECTIONS_PERCENT * nonEmpty;
	}

	/**
	 * Segnale F: un fluido che scorre è presente in qualche posizione con y del mondo da {@code minY} a
	 * {@code maxY - 1}; l'ultimo strato in alto ({@code maxY}) non si controlla.
	 */
	public static boolean flowingFluids(ScanChunk chunk) {
		StateTable states = chunk.states();
		int lastY = chunk.maxY() - 1;
		for (int i = 0; i < chunk.sectionCount(); i++) {
			int limit = lastY - (chunk.minY() + 16 * i);
			if (limit < 0) {
				break;
			}
			int layers = limit >= 15 ? ScanSection.ALL_LAYERS : (1 << (limit + 1)) - 1;
			if (chunk.section(i).present(states, BlockSets.FLOWING_FLUID, layers)) {
				return true;
			}
		}
		return false;
	}
}
