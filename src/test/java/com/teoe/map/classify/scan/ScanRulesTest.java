package com.teoe.map.classify.scan;

import static com.teoe.map.classify.scan.ScanTestData.AIR;
import static com.teoe.map.classify.scan.ScanTestData.BASALT;
import static com.teoe.map.classify.scan.ScanTestData.BEDROCK;
import static com.teoe.map.classify.scan.ScanTestData.COAL_ORE;
import static com.teoe.map.classify.scan.ScanTestData.DEEPSLATE;
import static com.teoe.map.classify.scan.ScanTestData.DIRT;
import static com.teoe.map.classify.scan.ScanTestData.END_STONE;
import static com.teoe.map.classify.scan.ScanTestData.FOREST;
import static com.teoe.map.classify.scan.ScanTestData.IRON_CHAIN;
import static com.teoe.map.classify.scan.ScanTestData.LAVA;
import static com.teoe.map.classify.scan.ScanTestData.LAVA_FLOWING;
import static com.teoe.map.classify.scan.ScanTestData.NETHERRACK;
import static com.teoe.map.classify.scan.ScanTestData.NETHER_WASTES;
import static com.teoe.map.classify.scan.ScanTestData.STONE;
import static com.teoe.map.classify.scan.ScanTestData.TABLE;
import static com.teoe.map.classify.scan.ScanTestData.WATER;
import static com.teoe.map.classify.scan.ScanTestData.WATER_FLOWING;
import static com.teoe.map.classify.scan.ScanTestData.concat;
import static com.teoe.map.classify.scan.ScanTestData.emptySection;
import static com.teoe.map.classify.scan.ScanTestData.end;
import static com.teoe.map.classify.scan.ScanTestData.freshBiomeSection;
import static com.teoe.map.classify.scan.ScanTestData.freshBlockSection;
import static com.teoe.map.classify.scan.ScanTestData.global;
import static com.teoe.map.classify.scan.ScanTestData.hash;
import static com.teoe.map.classify.scan.ScanTestData.linear;
import static com.teoe.map.classify.scan.ScanTestData.nether;
import static com.teoe.map.classify.scan.ScanTestData.newSection;
import static com.teoe.map.classify.scan.ScanTestData.oreSection;
import static com.teoe.map.classify.scan.ScanTestData.overworld;
import static com.teoe.map.classify.scan.ScanTestData.single;
import static com.teoe.map.classify.scan.ScanTestData.stoneSection;
import static com.teoe.map.classify.scan.ScanTestData.times;
import static com.teoe.map.classify.scan.ScanTestData.unusedHashSection;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.CellState;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class ScanRulesTest {
	private static final String THE_END = ScanRules.BIOME_THE_END;
	private static final String PLAINS = ScanRules.BIOME_PLAINS;

	/** Sezione con {@code bedrock} nel palette ma in nessuna posizione. */
	private static ScanSection unusedBedrockSection() {
		return linear(STONE, BEDROCK).build();
	}

	@Nested
	class Overworld {
		@Test
		void row1NewFromFirstEntryAir() {
			ScanChunk chunk = overworld(newSection(), stoneSection(), stoneSection(), stoneSection());
			assertTrue(ScanRules.paletteNew(chunk));
			assertFalse(ScanRules.oldGeneration(chunk));
			assertFalse(ScanRules.beingUpdated(chunk));
			assertEquals(CellState.NEW, ScanRules.classify(chunk));
		}

		@Test
		void row1NewFromMostlyNewSections() {
			ScanChunk chunk = overworld(unusedHashSection(), unusedHashSection(), stoneSection());
			assertFalse(ScanRules.firstNonEmptyStartsWithAir(chunk));
			assertTrue(ScanRules.mostlyNewSections(chunk), "2 su 3 = 66%");
			assertEquals(CellState.NEW, ScanRules.classify(chunk));
		}

		@Test
		void row2OldGenWithOresAndNoNewBlocks() {
			ScanChunk chunk = overworld(oreSection(), stoneSection(), stoneSection(), stoneSection(), stoneSection(),
					stoneSection());
			assertTrue(ScanRules.oldGeneration(chunk));
			assertFalse(ScanRules.paletteNew(chunk));
			assertFalse(ScanRules.beingUpdated(chunk));
			assertEquals(CellState.OLD_GEN, ScanRules.classify(chunk));
		}

		@Test
		void row3BeingUpdatedIsOldEvenIfItLooksNewOrOldGen() {
			ScanChunk looksNew = overworld(newSection(), stoneSection(), stoneSection(), stoneSection(),
					unusedBedrockSection());
			assertTrue(ScanRules.paletteNew(looksNew));
			assertTrue(ScanRules.beingUpdated(looksNew), "basta la voce bedrock, anche inutilizzata");
			assertEquals(CellState.OLD, ScanRules.classify(looksNew));

			ScanChunk looksOldGen = overworld(oreSection(), stoneSection(), stoneSection(), stoneSection(),
					unusedBedrockSection());
			assertTrue(ScanRules.oldGeneration(looksOldGen));
			assertEquals(CellState.OLD, ScanRules.classify(looksOldGen));
		}

		@Test
		void row4NotNewIsOld() {
			ScanChunk chunk = overworld(stoneSection(), stoneSection(), stoneSection());
			assertFalse(ScanRules.paletteNew(chunk));
			assertFalse(ScanRules.oldGeneration(chunk), "senza minerali G è falso (mondo piatto)");
			assertEquals(CellState.OLD, ScanRules.classify(chunk));
		}

		@Test
		void row5NewWithOldGenerationAndFlowingFluidIsOld() {
			ScanSection section = linear(AIR, STONE, COAL_ORE, WATER_FLOWING).fill(1).at(1, 3, 1, 2)
					.at(2, 8, 2, 3).build();
			ScanChunk chunk = overworld(section, stoneSection());
			assertTrue(ScanRules.paletteNew(chunk));
			assertTrue(ScanRules.oldGeneration(chunk));
			assertTrue(ScanRules.flowingFluids(chunk));
			assertEquals(CellState.OLD, ScanRules.classify(chunk));
		}

		@Test
		void row6NewWithOldGenerationWithoutFluidHasNoResult() {
			ScanSection section = linear(AIR, STONE, COAL_ORE, WATER).fill(1).at(1, 3, 1, 2).at(2, 8, 2, 3).build();
			ScanChunk chunk = overworld(section, stoneSection());
			assertFalse(ScanRules.flowingFluids(chunk), "acqua sorgente: non scorre");
			assertNull(ScanRules.classify(chunk));
		}

		@Test
		void newBlocksCountFromSection5AndInSection4FromLayer5() {
			List<ScanSection> below = times(4, stoneSection());
			ScanSection layer4 = linear(STONE, DEEPSLATE, COAL_ORE).at(0, 4, 0, 1).at(5, 4, 5, 2).build();
			ScanSection layer5 = linear(STONE, DEEPSLATE, COAL_ORE).at(0, 5, 0, 1).at(5, 4, 5, 2).build();
			assertTrue(ScanRules.oldGeneration(overworld(concat(below, List.of(layer4)))),
					"deepslate a y locale 4 della sezione 4: non conta");
			assertFalse(ScanRules.oldGeneration(overworld(concat(below, List.of(layer5)))),
					"deepslate a y locale 5 della sezione 4: conta");

			ScanSection deepslateLow = linear(STONE, DEEPSLATE).at(0, 15, 0, 1).build();
			assertTrue(ScanRules.oldGeneration(overworld(deepslateLow, oreSection())),
					"nelle sezioni 0..3 i blocchi nuovi non contano");
			ScanSection deepslateHigh = linear(STONE, DEEPSLATE).at(0, 0, 0, 1).build();
			assertFalse(ScanRules.oldGeneration(overworld(concat(times(5, oreSection()), List.of(deepslateHigh)))),
					"sezione 5: conta a qualunque strato");
		}

		@Test
		void oresCountInAllSeventeenSectionsAtAnyHeight() {
			ScanSection oreAtBottom = linear(STONE, COAL_ORE).at(0, 0, 0, 1).build();
			assertTrue(ScanRules.oldGeneration(overworld(concat(times(4, stoneSection()), List.of(oreAtBottom)))));
			// Sezioni vuote: non contano, ma tengono il posto per gli indici.
			List<ScanSection> empty16 = times(16, emptySection());
			assertTrue(ScanRules.oldGeneration(overworld(concat(empty16, List.of(oreSection())))),
					"minerale nella sezione 16");
			List<ScanSection> empty17 = times(17, emptySection());
			assertFalse(ScanRules.oldGeneration(overworld(concat(empty17, List.of(oreSection())))),
					"minerale nella sezione 17: fuori");
		}

		@Test
		void newBlockInAnEmptySectionDoesNotCount() {
			ScanSection emptyWithDeepslate = linear(AIR, DEEPSLATE).fill(1).empty().build();
			ScanChunk chunk = overworld(concat(times(5, oreSection()), List.of(emptyWithDeepslate)));
			assertTrue(ScanRules.oldGeneration(chunk));
		}

		@Test
		void copperOreIsAlsoANewBlock() {
			ScanSection copper = linear(STONE, ScanTestData.COPPER_ORE).at(0, 0, 0, 1).build();
			assertFalse(ScanRules.oldGeneration(overworld(concat(times(5, stoneSection()), List.of(copper)))));
		}

		@Test
		void globalPaletteSectionIsNewAndBeingUpdated() {
			ScanSection globalSection = global().fill(STONE).build();
			assertEquals(2, ScanRules.sectionScore(globalSection, TABLE), "voce 0 air + voce 1 stone");
			ScanChunk mostlyGlobal = overworld(stoneSection(), globalSection, globalSection);
			assertFalse(ScanRules.firstNonEmptyStartsWithAir(mostlyGlobal));
			assertTrue(ScanRules.mostlyNewSections(mostlyGlobal));
			ScanChunk fifthGlobal = overworld(stoneSection(), stoneSection(), stoneSection(), stoneSection(),
					globalSection);
			assertTrue(ScanRules.beingUpdated(fifthGlobal), "bedrock è tra le voci del palette globale");
			assertEquals(CellState.OLD, ScanRules.classify(fifthGlobal));
		}

		@Test
		void fifthNonEmptySectionMissingOrEmptySectionsSkipped() {
			ScanChunk four = overworld(stoneSection(), stoneSection(), stoneSection(), unusedBedrockSection());
			assertFalse(ScanRules.beingUpdated(four), "senza una quinta sezione non vuota U è falso");

			ScanSection emptyWithBedrock = linear(AIR, BEDROCK).empty().build();
			ScanChunk skipped = overworld(stoneSection(), emptyWithBedrock, stoneSection(), stoneSection(),
					stoneSection(), stoneSection());
			assertFalse(ScanRules.beingUpdated(skipped), "la sezione vuota non è la quinta non vuota");
			ScanChunk fifth = overworld(stoneSection(), emptyWithBedrock, stoneSection(), stoneSection(),
					stoneSection(), unusedBedrockSection());
			assertTrue(ScanRules.beingUpdated(fifth));
		}

		@Test
		void threshold51PercentExact() {
			assertTrue(ScanRules.paletteNew(overworld(mix(51, 49))), "51%");
			assertFalse(ScanRules.paletteNew(overworld(mix(50, 50))), "50%: appena sotto");
			assertTrue(ScanRules.paletteNew(overworld(mix(52, 48))), "52%: appena sopra");
			assertEquals(CellState.NEW, ScanRules.classify(overworld(mix(51, 49))));
			// Le sezioni hash con voci inutilizzate sono anche non compattate (WP-101): la riga 4 si vede con C spento.
			assertEquals(CellState.OLD, ScanRules.classify(overworld(mix(50, 50)), false));
			assertEquals(CellState.NEW, ScanRules.classify(overworld(mix(50, 50))), "C: 50 sezioni fresche");
		}

		@Test
		void emptySectionsDoNotCountForThePercentage() {
			ScanSection[] sections = concat(List.of(stoneSection(), unusedHashSection()), times(10, emptySection()));
			assertFalse(ScanRules.mostlyNewSections(overworld(sections)), "1 su 2 non vuote = 50%");
			ScanSection[] more = concat(List.of(stoneSection(), unusedHashSection(), unusedHashSection()),
					times(10, emptySection()));
			assertTrue(ScanRules.mostlyNewSections(overworld(more)));
			assertFalse(ScanRules.mostlyNewSections(overworld(emptySection(), emptySection())),
					"senza sezioni non vuote");
			assertFalse(ScanRules.firstNonEmptyStartsWithAir(overworld(emptySection())));
		}

		@Test
		void firstNonEmptySectionSkipsEmptyOnes() {
			ScanChunk chunk = overworld(emptySection(), newSection(), stoneSection());
			assertTrue(ScanRules.firstNonEmptyStartsWithAir(chunk), "la prima sezione vuota (voce 0 air) non conta");
			ScanChunk stoneFirst = overworld(emptySection(), stoneSection(), newSection(), stoneSection());
			assertFalse(ScanRules.firstNonEmptyStartsWithAir(stoneFirst));
		}

		@Test
		void lastLayerIsExcludedFromFlowingFluids() {
			List<ScanSection> sections = new ArrayList<>(times(23, stoneSection()));
			sections.add(linear(AIR, WATER_FLOWING).at(4, 15, 4, 1).build());
			ScanChunk top = overworld(sections.toArray(new ScanSection[0]));
			assertFalse(ScanRules.flowingFluids(top), "y = maxY (319) non si controlla");
			sections.set(23, linear(AIR, WATER_FLOWING).at(4, 14, 4, 1).build());
			assertTrue(ScanRules.flowingFluids(overworld(sections.toArray(new ScanSection[0]))), "y = 318");
			assertTrue(ScanRules.flowingFluids(overworld(linear(STONE, WATER_FLOWING).at(0, 0, 0, 1).build())),
					"y = minY conta");
		}

		@Test
		void flowingFluidOnlyInPaletteDoesNotCount() {
			ScanChunk chunk = overworld(linear(AIR, STONE, COAL_ORE, WATER_FLOWING).fill(1).at(1, 1, 1, 2).build());
			assertFalse(ScanRules.flowingFluids(chunk), "voce inutilizzata: il fluido non è presente");
			assertNull(ScanRules.classify(chunk));
		}

		@Test
		void interruptedDecodingUsesTheSectionsRead() {
			ScanChunk chunk = overworld(oreSection(), stoneSection());
			assertSame(ScanSection.MISSING, chunk.section(5));
			assertEquals(2, chunk.sectionCount());
			assertEquals(CellState.OLD_GEN, ScanRules.classify(chunk));
			assertFalse(ScanRules.flowingFluids(chunk));
		}

		/** {@code fresh} sezioni hash con voci inutilizzate (punteggio 2) e {@code old} sezioni di pietra. */
		private ScanSection[] mix(int fresh, int old) {
			return concat(times(fresh, unusedHashSection()), times(old, stoneSection()));
		}
	}

	@Nested
	class Nether {
		@Test
		void row1NewWithAirFirstAndNewBlocks() {
			ScanChunk chunk = nether(linear(AIR, NETHERRACK, BASALT).fill(1).at(3, 3, 3, 2).build());
			assertTrue(ScanRules.paletteNew(chunk));
			assertFalse(ScanRules.oldGeneration(chunk));
			assertEquals(CellState.NEW, ScanRules.classify(chunk));
		}

		@Test
		void row2OldGenWithoutNewBlocksAndWithoutAirFirst() {
			ScanChunk chunk = nether(times(8, single(NETHERRACK).build()).toArray(new ScanSection[0]));
			assertTrue(ScanRules.oldGeneration(chunk));
			assertFalse(ScanRules.paletteNew(chunk));
			assertEquals(CellState.OLD_GEN, ScanRules.classify(chunk));
		}

		@Test
		void allEmptyIsOldGeneration() {
			ScanChunk chunk = nether(emptySection(), emptySection());
			assertTrue(ScanRules.oldGeneration(chunk));
			assertFalse(ScanRules.beingUpdated(chunk), "senza sezioni non vuote U è falso");
			assertEquals(CellState.OLD_GEN, ScanRules.classify(chunk));
		}

		@Test
		void newBlocksAboveSection7DoNotCount() {
			ScanSection basalt = linear(NETHERRACK, BASALT).at(0, 0, 0, 1).build();
			List<ScanSection> low = times(8, single(NETHERRACK).build());
			assertTrue(ScanRules.oldGeneration(nether(concat(low, List.of(basalt)))), "sezione 8: fuori");
			assertFalse(ScanRules.oldGeneration(nether(concat(times(7, single(NETHERRACK).build()), List.of(basalt)))),
					"sezione 7: dentro");
			ScanSection chain = linear(NETHERRACK, IRON_CHAIN).at(0, 0, 0, 1).build();
			assertFalse(ScanRules.oldGeneration(nether(chain)), "iron_chain è un blocco nuovo del Nether");
		}

		@Test
		void row3BeingUpdatedWithTwoAirEntries() {
			ScanSection updating = linear(AIR, NETHERRACK, AIR).fill(1).build();
			ScanChunk chunk = nether(updating, single(NETHERRACK).build(), single(NETHERRACK).build(),
					single(NETHERRACK).build());
			assertTrue(ScanRules.paletteNew(chunk));
			assertTrue(ScanRules.beingUpdated(chunk), "1 su 4 = 25%");
			assertEquals(CellState.OLD, ScanRules.classify(chunk));
		}

		@Test
		void row4NotNewWithNewBlocksIsOld() {
			ScanChunk chunk = nether(single(NETHERRACK).build(), linear(NETHERRACK, BASALT).at(0, 0, 0, 1).build());
			assertFalse(ScanRules.paletteNew(chunk));
			assertFalse(ScanRules.oldGeneration(chunk));
			assertEquals(CellState.OLD, ScanRules.classify(chunk));
		}

		@Test
		void row5And6NewWithOldGeneration() {
			ScanChunk flowing = nether(linear(AIR, NETHERRACK, LAVA_FLOWING).fill(1).at(2, 2, 2, 2).build());
			assertTrue(ScanRules.paletteNew(flowing));
			assertTrue(ScanRules.oldGeneration(flowing));
			assertEquals(CellState.OLD, ScanRules.classify(flowing));
			ScanChunk still = nether(linear(AIR, NETHERRACK, LAVA).fill(1).at(2, 2, 2, 2).build());
			assertNull(ScanRules.classify(still));
		}

		@Test
		void onlyConditionAMakesNew() {
			ScanChunk chunk = nether(unusedHashSection(), unusedHashSection());
			assertFalse(ScanRules.paletteNew(chunk), "nel Nether la percentuale di sezioni nuove non conta");
		}

		@Test
		void globalPaletteHasASingleAirEntry() {
			ScanSection globalSection = global().fill(NETHERRACK).build();
			assertEquals(1, globalSection.paletteCount(TABLE, BlockSets.AIR));
			ScanChunk chunk = nether(globalSection, globalSection);
			assertFalse(ScanRules.beingUpdated(chunk));
			assertTrue(ScanRules.paletteNew(chunk), "voce 0 del globale = air");
		}

		@Test
		void threshold25PercentExact() {
			ScanSection updating = linear(NETHERRACK, AIR, AIR).build();
			ScanSection plain = single(NETHERRACK).build();
			assertTrue(ScanRules.beingUpdated(nether(concat(times(25, updating), times(75, plain)))), "25%");
			assertFalse(ScanRules.beingUpdated(nether(concat(times(24, updating), times(76, plain)))),
					"24%: appena sotto");
			assertTrue(ScanRules.beingUpdated(nether(concat(times(26, updating), times(74, plain)))),
					"26%: appena sopra");
			assertFalse(ScanRules.beingUpdated(nether(concat(times(1, updating), times(4, plain)))), "20%");
			assertTrue(ScanRules.beingUpdated(nether(concat(times(1, updating), times(3, plain)))), "25% su 4");
		}

		@Test
		void emptySectionsDoNotCountForUpdating() {
			ScanSection updating = linear(NETHERRACK, AIR, AIR).build();
			ScanSection emptyUpdating = linear(AIR, AIR).empty().build();
			ScanSection plain = single(NETHERRACK).build();
			assertFalse(ScanRules.beingUpdated(nether(emptyUpdating, plain, plain)));
			assertTrue(ScanRules.beingUpdated(nether(concat(List.of(updating, plain, plain, plain),
					times(8, emptySection())))), "1 su 4 non vuote");
		}
	}

	@Nested
	class End {
		@Test
		void row1NewWithPlains() {
			ScanChunk chunk = end(single(END_STONE).biomes(PLAINS).build());
			assertTrue(ScanRules.paletteNew(chunk));
			assertFalse(ScanRules.oldGeneration(chunk));
			assertEquals(CellState.NEW, ScanRules.classify(chunk));
		}

		@Test
		void oldGenerationDoesNotPreventNew() {
			ScanChunk chunk = end(single(END_STONE).biomes(THE_END).build(), single(AIR).empty().biomes(THE_END).build(),
					single(AIR).empty().biomes(PLAINS).build());
			assertTrue(ScanRules.oldGeneration(chunk));
			assertTrue(ScanRules.paletteNew(chunk), "plains in una sezione vuota");
			assertEquals(CellState.NEW, ScanRules.classify(chunk));
		}

		@Test
		void row2OldGenWithTheEndBiome() {
			ScanChunk chunk = end(single(END_STONE).biomes(THE_END).build(), emptySection());
			assertEquals(CellState.OLD_GEN, ScanRules.classify(chunk));
		}

		@Test
		void theEndBiomeOnlyInSection0() {
			ScanChunk chunk = end(single(END_STONE).biomes("minecraft:end_highlands").build(),
					single(END_STONE).biomes(THE_END).build());
			assertFalse(ScanRules.oldGeneration(chunk));
			ScanChunk anyEntry = end(single(END_STONE).biomes("minecraft:small_end_islands", THE_END).build());
			assertTrue(ScanRules.oldGeneration(anyEntry), "basta una voce del palette dei biomi");
		}

		@Test
		void plainsOnlyAsFirstBiomeEntry() {
			ScanChunk chunk = end(single(END_STONE).biomes(THE_END, PLAINS).build());
			assertFalse(ScanRules.paletteNew(chunk));
		}

		@Test
		void row3BeingUpdated() {
			ScanChunk chunk = end(linear(AIR, END_STONE, AIR).fill(1).biomes(PLAINS).build());
			assertTrue(ScanRules.beingUpdated(chunk));
			assertEquals(CellState.OLD, ScanRules.classify(chunk));
		}

		@Test
		void row4NotNewIsOld() {
			ScanChunk chunk = end(single(END_STONE).biomes("minecraft:end_highlands").build());
			assertEquals(CellState.OLD, ScanRules.classify(chunk));
		}

		@Test
		void conditionADoesNotApply() {
			ScanChunk chunk = end(linear(AIR, END_STONE).fill(1).biomes(THE_END).build());
			assertFalse(ScanRules.paletteNew(chunk));
			assertEquals(CellState.OLD_GEN, ScanRules.classify(chunk));
		}

		@Test
		void biomeWithoutKeyMatchesNothing() {
			ScanChunk chunk = end(single(END_STONE).biomes((String) null).build(),
					single(AIR).empty().biomes(null, PLAINS).build());
			assertFalse(ScanRules.oldGeneration(chunk));
			assertFalse(ScanRules.paletteNew(chunk));
			assertEquals(CellState.OLD, ScanRules.classify(chunk));
		}

		@Test
		void missingSectionsHaveNoBiomes() {
			ScanChunk none = end();
			assertFalse(ScanRules.oldGeneration(none));
			assertFalse(ScanRules.paletteNew(none));
			assertEquals(CellState.OLD, ScanRules.classify(none));
		}
	}

	@Nested
	class Custom {
		@Test
		void row1New() {
			assertEquals(CellState.NEW, ScanRules.classify(ScanTestData.custom(newSection(), stoneSection())));
		}

		@Test
		void neverOldGeneration() {
			ScanChunk chunk = ScanTestData.custom(oreSection(), stoneSection());
			assertFalse(ScanRules.oldGeneration(chunk));
			assertEquals(CellState.OLD, ScanRules.classify(chunk), "riga 4, non OLD_GEN");
			ScanSection newWithOre = linear(AIR, STONE, COAL_ORE).fill(1).at(0, 0, 0, 2).build();
			assertEquals(CellState.NEW, ScanRules.classify(ScanTestData.custom(newWithOre)));
		}

		@Test
		void row3BeingUpdated() {
			ScanChunk chunk = ScanTestData.custom(newSection(), stoneSection(), stoneSection(), stoneSection(),
					unusedBedrockSection());
			assertEquals(CellState.OLD, ScanRules.classify(chunk));
		}

		@Test
		void row4NotNew() {
			assertEquals(CellState.OLD, ScanRules.classify(ScanTestData.custom(stoneSection())));
		}

		@Test
		void mostlyNewSectionsCount() {
			ScanChunk chunk = ScanTestData.custom(unusedHashSection(), unusedHashSection(), stoneSection());
			assertEquals(CellState.NEW, ScanRules.classify(chunk));
		}
	}

	@Nested
	class Score {
		@Test
		void pointsPerEntry() {
			assertEquals(0, ScanRules.sectionScore(stoneSection(), TABLE));
			assertEquals(1, ScanRules.sectionScore(single(AIR).build(), TABLE));
			assertEquals(2, ScanRules.sectionScore(linear(AIR, WATER).build(), TABLE));
			assertEquals(3, ScanRules.sectionScore(linear(AIR, ScanTestData.GRASS_BLOCK, ScanTestData.SNOW_BLOCK)
					.build(), TABLE));
			assertEquals(2, ScanRules.sectionScore(linear(STONE, ScanTestData.SNOW_BLOCK, ScanTestData.POWDER_SNOW)
					.build(), TABLE), "voce 1 snow_block e voce 2 powder_snow");
			assertEquals(1, ScanRules.sectionScore(linear(ScanTestData.CAVE_AIR, STONE).build(), TABLE),
					"cave_air non è air: solo il punto della voce 1");
			assertEquals(1, ScanRules.sectionScore(linear(STONE, BEDROCK, ScanTestData.DIRT).build(), TABLE));
		}

		@Test
		void unusedEntriesGiveTwoPoints() {
			assertEquals(2, ScanRules.sectionScore(unusedHashSection(), TABLE));
			ScanSection all = hash(STONE, ScanTestData.GRANITE, BEDROCK).fill(0).at(0, 0, 0, 1).at(1, 0, 0, 2)
					.build();
			assertEquals(0, ScanRules.sectionScore(all, TABLE), "tutte le voci usate");
		}

		@Test
		void netherWastesBiomeIsIrrelevantOutsideTheEnd() {
			ScanChunk chunk = nether(single(NETHERRACK).biomes(NETHER_WASTES).build());
			assertEquals(CellState.OLD_GEN, ScanRules.classify(chunk));
		}
	}

	/** Segnale C, palette non compattati (WP-101): cambia solo la riga 4 fuori dall'End. */
	@Nested
	class Compacted {
		private static final String END_HIGHLANDS = "minecraft:end_highlands";

		/** Sezione del Nether fresca per i biomi: {@code [plains, nether_wastes]} tutto {@code nether_wastes}. */
		private static ScanSection freshNetherSection() {
			return single(NETHERRACK).biomes(PLAINS, NETHER_WASTES).biomeCells(1).build();
		}

		/** Sezione del Nether compattata con un blocco nuovo (basalt): G falso. */
		private static ScanSection basaltSection() {
			return linear(NETHERRACK, BASALT).at(0, 0, 0, 1).build();
		}

		private void assertTurnsNew(ScanChunk chunk) {
			assertFalse(ScanRules.paletteNew(chunk));
			assertFalse(ScanRules.beingUpdated(chunk));
			assertFalse(ScanRules.oldGeneration(chunk));
			assertTrue(ScanRules.compactedFresh(chunk));
			assertEquals(CellState.NEW, ScanRules.classify(chunk));
			assertEquals(CellState.OLD, ScanRules.classify(chunk, false), "C spento: riga 4 del WP-71");
			ScanRules.Outcome outcome = ScanRules.evaluate(chunk);
			assertEquals(CellState.OLD, outcome.withoutCompacted());
			assertTrue(outcome.compactedNew());
		}

		@Test
		void overworldRow4BecomesNew() {
			assertTurnsNew(overworld(freshBiomeSection(), freshBiomeSection(), freshBiomeSection(), stoneSection(),
					stoneSection()));
			ScanChunk blocks = overworld(freshBlockSection(), freshBlockSection(), freshBlockSection());
			assertTurnsNew(blocks);
			assertEquals(new ScanRules.FreshCount(3, 3, 3, 0), ScanRules.freshCount(blocks));
		}

		@Test
		void netherRow4BecomesNew() {
			assertTurnsNew(nether(basaltSection(), freshNetherSection(), freshNetherSection(), freshNetherSection()));
		}

		@Test
		void customRow4BecomesNew() {
			assertTurnsNew(ScanTestData.custom(freshBiomeSection(), freshBiomeSection(), freshBiomeSection()));
		}

		@Test
		void thresholdIsThreeFreshSections() {
			ScanChunk two = overworld(freshBiomeSection(), freshBiomeSection(), stoneSection());
			assertFalse(ScanRules.compactedFresh(two));
			assertEquals(CellState.OLD, ScanRules.classify(two));
			assertFalse(ScanRules.evaluate(two).compactedNew());
			ScanChunk three = overworld(freshBiomeSection(), freshBiomeSection(), freshBlockSection(), stoneSection());
			assertEquals(new ScanRules.FreshCount(3, 4, 1, 2), ScanRules.freshCount(three));
			assertEquals(CellState.NEW, ScanRules.classify(three));
		}

		@Test
		void sectionFreshForBothPalettesCountsOnce() {
			ScanSection both = linear(STONE, DIRT).at(0, 0, 0, 1).biomes(PLAINS, FOREST).biomeCells(1).build();
			ScanChunk chunk = overworld(both, both, stoneSection());
			assertEquals(new ScanRules.FreshCount(2, 3, 2, 2), ScanRules.freshCount(chunk));
			assertEquals(CellState.OLD, ScanRules.classify(chunk));
		}

		@Test
		void emptyFreshSectionsDoNotCount() {
			ScanSection emptyFresh = single(AIR).empty().biomes(PLAINS, FOREST).biomeCells(1).build();
			ScanChunk chunk = overworld(stoneSection(), freshBiomeSection(), freshBiomeSection(), emptyFresh,
					emptyFresh, emptyFresh);
			assertEquals(new ScanRules.FreshCount(2, 3, 0, 2), ScanRules.freshCount(chunk));
			assertEquals(CellState.OLD, ScanRules.classify(chunk));
		}

		@Test
		void oldGenerationWinsOverC() {
			ScanChunk overworld = overworld(oreSection(), freshBiomeSection(), freshBiomeSection(),
					freshBiomeSection());
			assertTrue(ScanRules.oldGeneration(overworld));
			assertEquals(CellState.OLD_GEN, ScanRules.classify(overworld));
			ScanChunk nether = nether(freshNetherSection(), freshNetherSection(), freshNetherSection());
			assertTrue(ScanRules.oldGeneration(nether));
			assertEquals(CellState.OLD_GEN, ScanRules.classify(nether));
			assertFalse(ScanRules.evaluate(nether).compactedNew());
		}

		@Test
		void beingUpdatedWinsOverC() {
			ScanChunk overworld = overworld(freshBiomeSection(), freshBiomeSection(), freshBiomeSection(),
					freshBiomeSection(), unusedBedrockSection());
			assertTrue(ScanRules.beingUpdated(overworld));
			assertTrue(ScanRules.compactedFresh(overworld));
			assertEquals(CellState.OLD, ScanRules.classify(overworld));
			assertFalse(ScanRules.evaluate(overworld).compactedNew());

			ScanSection updating = linear(NETHERRACK, AIR, AIR).build();
			ScanChunk nether = nether(updating, basaltSection(), freshNetherSection(), freshNetherSection());
			assertFalse(ScanRules.paletteNew(nether));
			assertTrue(ScanRules.beingUpdated(nether), "1 su 4 = 25%");
			assertTrue(ScanRules.compactedFresh(nether), "la sezione con le due air e le due fresche");
			assertEquals(CellState.OLD, ScanRules.classify(nether));
		}

		@Test
		void newFromPaletteIsUnchanged() {
			ScanChunk chunk = overworld(newSection(), freshBiomeSection(), freshBiomeSection(), freshBiomeSection());
			assertTrue(ScanRules.paletteNew(chunk));
			assertEquals(CellState.NEW, ScanRules.classify(chunk));
			assertEquals(CellState.NEW, ScanRules.classify(chunk, false));
			assertFalse(ScanRules.evaluate(chunk).compactedNew());
		}

		@Test
		void endIsUnchanged() {
			ScanSection fresh = single(END_STONE).biomes(END_HIGHLANDS, "minecraft:end_midlands").biomeCells(1)
					.build();
			ScanChunk chunk = end(fresh, fresh, fresh, fresh);
			assertFalse(ScanRules.compactedFresh(chunk), "C non si calcola nell'End");
			assertEquals(CellState.OLD, ScanRules.classify(chunk));
			assertFalse(ScanRules.evaluate(chunk).compactedNew());
		}

		@Test
		void outcomeStateWithAndWithoutC() {
			assertEquals(CellState.NEW, new ScanRules.Outcome(CellState.OLD, true).state(true));
			assertEquals(CellState.OLD, new ScanRules.Outcome(CellState.OLD, true).state(false));
			assertNull(new ScanRules.Outcome(null, false).state(true));
		}
	}
}
