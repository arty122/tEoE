package com.teoe.map.classify.scan;

import static com.teoe.map.classify.scan.ScanTestData.AIR;
import static com.teoe.map.classify.scan.ScanTestData.BEDROCK;
import static com.teoe.map.classify.scan.ScanTestData.COAL_ORE;
import static com.teoe.map.classify.scan.ScanTestData.DIRT;
import static com.teoe.map.classify.scan.ScanTestData.FOREST;
import static com.teoe.map.classify.scan.ScanTestData.GRANITE;
import static com.teoe.map.classify.scan.ScanTestData.PLAINS;
import static com.teoe.map.classify.scan.ScanTestData.STONE;
import static com.teoe.map.classify.scan.ScanTestData.TABLE;
import static com.teoe.map.classify.scan.ScanTestData.WATER_FLOWING;
import static com.teoe.map.classify.scan.ScanTestData.global;
import static com.teoe.map.classify.scan.ScanTestData.hash;
import static com.teoe.map.classify.scan.ScanTestData.linear;
import static com.teoe.map.classify.scan.ScanTestData.single;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class ScanSectionBuilderTest {
	@Test
	void singleValuePaletteWithoutIndexes() {
		ScanSection section = new ScanSectionBuilder(TABLE).build(true, ScanSection.PaletteKind.SINGLE,
				new int[] {STONE}, null, new String[] {"minecraft:forest"});
		assertEquals(1, section.paletteSize());
		assertEquals(STONE, section.entry(0));
		assertEquals(-1, section.entry(1));
		assertEquals(1, section.distinctStates());
		assertTrue(section.present(TABLE, BlockSets.STONE, ScanSection.ALL_LAYERS));
		assertTrue(section.present(TABLE, BlockSets.STONE, 1 << 15));
		assertTrue(section.nonEmpty());
		assertEquals("minecraft:forest", section.biomeEntry(0));
		assertNull(section.biomeEntry(1));
	}

	@Test
	void presenceComesFromUsedIndexesWithTheirLayers() {
		ScanSection section = linear(STONE, COAL_ORE, BEDROCK).at(1, 3, 2, 1).at(15, 12, 15, 1).build();
		assertEquals(2, section.distinctStates(), "stone e coal_ore; bedrock solo nel palette");
		assertTrue(section.present(TABLE, BlockSets.ORE, 1 << 3));
		assertTrue(section.present(TABLE, BlockSets.ORE, 1 << 12));
		assertFalse(section.present(TABLE, BlockSets.ORE, ~((1 << 3) | (1 << 12)) & ScanSection.ALL_LAYERS));
		assertFalse(section.present(TABLE, BlockSets.BEDROCK, ScanSection.ALL_LAYERS), "voce inutilizzata");
		assertEquals(1, section.paletteCount(TABLE, BlockSets.BEDROCK));
	}

	@Test
	void duplicateEntriesMergeIntoOneState() {
		ScanSection section = linear(AIR, STONE, AIR).fill(1).at(0, 0, 0, 0).at(0, 9, 0, 2).build();
		assertEquals(2, section.distinctStates(), "air (voci 0 e 2) e stone");
		assertEquals(2, section.paletteCount(TABLE, BlockSets.AIR));
		assertTrue(section.present(TABLE, BlockSets.AIR, 1));
		assertTrue(section.present(TABLE, BlockSets.AIR, 1 << 9));
		assertFalse(section.present(TABLE, BlockSets.AIR, 1 << 5));
	}

	@Test
	void indexesOutsideThePaletteAreIgnored() {
		ScanSection section = linear(STONE, DIRT).fill(7).at(0, 0, 0, 1).build();
		assertEquals(1, section.distinctStates());
		assertTrue(section.present(TABLE, BlockSets.DIRT, ScanSection.ALL_LAYERS));
		assertFalse(section.present(TABLE, BlockSets.STONE, ScanSection.ALL_LAYERS));
	}

	@Test
	void unusedEntriesOnlyForHashWithAtLeastTwoDistinctStates() {
		assertFalse(hash(STONE, GRANITE, DIRT).fill(9).build().hasUnusedEntries(), "0 stati distinti");
		assertFalse(hash(STONE, GRANITE, DIRT).fill(0).build().hasUnusedEntries(), "1 stato distinto");
		assertTrue(hash(STONE, GRANITE, DIRT).fill(0).at(1, 1, 1, 1).build().hasUnusedEntries(), "2 su 3 voci");
		assertFalse(hash(STONE, GRANITE).fill(0).at(1, 1, 1, 1).build().hasUnusedEntries(), "tutte usate");
		assertFalse(linear(STONE, GRANITE, DIRT).fill(0).at(1, 1, 1, 1).build().hasUnusedEntries(),
				"palette lineare");
		assertTrue(hash(STONE, STONE, GRANITE).fill(0).at(1, 1, 1, 2).build().hasUnusedEntries(),
				"si contano gli stati distinti, non le voci usate");
	}

	@Test
	void globalPaletteIsTheWholeRegistry() {
		ScanSection section = global().fill(STONE).at(4, 4, 4, WATER_FLOWING).build();
		assertEquals(ScanSection.PaletteKind.GLOBAL, section.kind());
		assertEquals(TABLE.size(), section.paletteSize());
		assertEquals(AIR, section.entry(0));
		assertEquals(STONE, section.entry(1));
		assertEquals(BEDROCK, section.entry(BEDROCK));
		assertEquals(-1, section.entry(TABLE.size()));
		assertEquals(1, section.paletteCount(TABLE, BlockSets.BEDROCK));
		assertEquals(2, section.distinctStates());
		assertTrue(section.present(TABLE, BlockSets.FLOWING_FLUID, 1 << 4));
		assertFalse(section.hasUnusedEntries());
	}

	@Test
	void builderLeavesNoStateBetweenSections() {
		ScanSectionBuilder builder = new ScanSectionBuilder(TABLE);
		int[] indexes = new int[ScanSectionBuilder.POSITIONS];
		indexes[100] = 1;
		ScanSection first = builder.build(true, ScanSection.PaletteKind.LINEAR, new int[] {STONE, COAL_ORE}, indexes,
				new String[0]);
		Arrays.fill(indexes, 0);
		ScanSection second = builder.build(true, ScanSection.PaletteKind.LINEAR, new int[] {STONE, COAL_ORE},
				indexes, new String[0]);
		assertTrue(first.present(TABLE, BlockSets.ORE, ScanSection.ALL_LAYERS));
		assertFalse(second.present(TABLE, BlockSets.ORE, ScanSection.ALL_LAYERS));
		assertTrue(second.present(TABLE, BlockSets.STONE, ScanSection.ALL_LAYERS));
		assertEquals(1, second.distinctStates());
	}

	@Test
	void missingSectionIsEmpty() {
		ScanSection missing = ScanSection.MISSING;
		assertFalse(missing.nonEmpty());
		assertEquals(0, missing.paletteSize());
		assertEquals(0, missing.distinctStates());
		assertEquals(0, missing.biomePaletteSize());
	}

	@Test
	void rejectsShortIndexArraysAndInconsistentPalettes() {
		ScanSectionBuilder builder = new ScanSectionBuilder(TABLE);
		assertThrows(IllegalArgumentException.class,
				() -> builder.build(true, ScanSection.PaletteKind.LINEAR, new int[] {STONE}, new int[10],
						new String[0]));
		assertThrows(IllegalArgumentException.class,
				() -> builder.build(true, ScanSection.PaletteKind.GLOBAL, new int[] {STONE}, null, new String[0]));
		assertThrows(IllegalArgumentException.class,
				() -> builder.build(true, ScanSection.PaletteKind.LINEAR, null, null, new String[0]));
	}

	@Test
	void singleWithUnknownStateHasNothingPresent() {
		ScanSection section = single(999).build();
		assertEquals(0, section.distinctStates());
	}

	// ------------------------------------------------------------------ palette compattati (WP-101)

	@Test
	void linearBlocksUsedInOrderAreCompacted() {
		ScanSection section = linear(STONE, DIRT).at(1, 0, 0, 1).build();
		assertFalse(section.blocksUncompacted(), "stone in posizione 0, poi dirt");
		assertFalse(section.fresh());
		assertFalse(linear(STONE, DIRT, GRANITE).at(15, 15, 15, 2).at(3, 0, 0, 1).build().blocksUncompacted(),
				"conta la prima comparsa, non le altre");
	}

	@Test
	void linearBlocksOutOfOrderAreNotCompacted() {
		ScanSection section = linear(AIR, STONE).fill(1).at(5, 5, 5, 0).build();
		assertTrue(section.blocksUncompacted(), "[air, stone] con stone per primo");
		assertTrue(section.fresh());
		assertFalse(section.biomesUncompacted());
	}

	@Test
	void unusedLinearEntriesAreNotCompacted() {
		assertTrue(linear(STONE, DIRT, AIR).at(1, 0, 0, 1).build().blocksUncompacted(), "voce inutilizzata in fondo");
		assertTrue(linear(STONE, AIR, DIRT).at(1, 0, 0, 2).build().blocksUncompacted(),
				"voce inutilizzata in mezzo");
		assertTrue(linear(AIR, STONE).fill(1).build().blocksUncompacted(), "air della generazione riempita");
	}

	@Test
	void repeatedEntriesAreNotCompacted() {
		assertTrue(linear(STONE, DIRT, STONE).at(1, 0, 0, 1).build().blocksUncompacted(),
				"la seconda stone non è usata");
	}

	@Test
	void hashBlocksCompactedAndNot() {
		assertFalse(hash(STONE, GRANITE, DIRT).at(1, 0, 0, 1).at(2, 0, 0, 2).build().blocksUncompacted());
		assertTrue(hash(STONE, GRANITE, DIRT).at(1, 0, 0, 2).at(2, 0, 0, 1).build().blocksUncompacted(),
				"fuori ordine");
		assertTrue(hash(STONE, GRANITE, DIRT).at(1, 0, 0, 1).build().blocksUncompacted(), "voce inutilizzata");
	}

	@Test
	void singleAndGlobalBlocksAreNeverNotCompacted() {
		assertFalse(single(STONE).build().blocksUncompacted());
		assertFalse(global().fill(STONE).at(0, 0, 0, DIRT).build().blocksUncompacted());
		assertFalse(global().fill(DIRT).build().blocksUncompacted(), "il globale non ha voci inutilizzate");
	}

	@Test
	void linearWithoutIndexesIsCompactedOnlyWithOneEntry() {
		ScanSectionBuilder builder = new ScanSectionBuilder(TABLE);
		assertTrue(builder.build(true, ScanSection.PaletteKind.LINEAR, new int[] {STONE, DIRT}, null, new String[0])
				.blocksUncompacted(), "tutte le posizioni sulla voce 0: dirt inutilizzata");
		assertFalse(builder.build(true, ScanSection.PaletteKind.LINEAR, new int[] {STONE}, null, new String[0])
				.blocksUncompacted());
	}

	@Test
	void blockIndexesOutsideThePaletteAreIgnoredForCompaction() {
		assertFalse(linear(STONE, DIRT).fill(7).at(0, 0, 0, 0).at(1, 0, 0, 1).build().blocksUncompacted());
		assertTrue(linear(STONE, DIRT).fill(7).at(0, 0, 0, 1).at(1, 0, 0, 0).build().blocksUncompacted());
	}

	@Test
	void biomesPlainsReplacedByForestAreNotCompacted() {
		ScanSection section = single(STONE).biomes(PLAINS, FOREST).biomeCells(1).build();
		assertTrue(section.biomesUncompacted(), "[plains, forest] tutto forest");
		assertFalse(section.blocksUncompacted());
		assertTrue(section.fresh());
	}

	@Test
	void biomesSingleValueIsNeverNotCompacted() {
		assertFalse(single(STONE).biomes(FOREST).build().biomesUncompacted(), "valore unico: niente indici");
	}

	@Test
	void biomesInOrderAreCompactedOutOfOrderAreNot() {
		assertFalse(single(STONE).biomes(FOREST, PLAINS).biomeCells(1).biomeAt(0, 0, 0, 0).build()
				.biomesUncompacted(), "forest nella cella 0, plains dopo");
		assertTrue(single(STONE).biomes(FOREST, PLAINS).biomeCells(0).biomeAt(0, 0, 0, 1).build()
				.biomesUncompacted(), "plains nella cella 0, forest dopo");
		assertFalse(single(STONE).biomes(FOREST, PLAINS).biomeCells(5).biomeAt(0, 1, 0, 0).biomeAt(3, 3, 3, 1)
				.build().biomesUncompacted(), "indici fuori dal palette ignorati");
	}

	@Test
	void biomeCompactionChecksLengthAndLargePalettes() {
		assertThrows(IllegalArgumentException.class, () -> ScanSectionBuilder.biomesUncompacted(2, new int[10]));
		int[] cells = new int[ScanSectionBuilder.BIOME_CELLS];
		for (int i = 0; i < cells.length; i++) {
			cells[i] = i;
		}
		assertFalse(ScanSectionBuilder.biomesUncompacted(64, cells), "64 voci, tutte in ordine");
		assertTrue(ScanSectionBuilder.biomesUncompacted(65, cells), "più voci che celle");
	}

	@Test
	void emptySectionsAreNeverFresh() {
		ScanSection empty = linear(AIR, STONE).fill(1).empty().biomes(PLAINS, FOREST).biomeCells(1).build();
		assertTrue(empty.blocksUncompacted());
		assertTrue(empty.biomesUncompacted());
		assertFalse(empty.fresh(), "contatore a zero");
		assertFalse(ScanSection.MISSING.fresh());
		assertFalse(ScanSection.MISSING.blocksUncompacted());
		assertFalse(ScanSection.MISSING.biomesUncompacted());
	}
}
