package com.teoe.map.classify.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BlockSetsTest {
	@Test
	void setSizesMatchTheSpecification() {
		assertEquals(16, BlockSets.ORES.size());
		assertEquals(35, BlockSets.NEW_OVERWORLD_BLOCKS.size());
		assertEquals(18, BlockSets.NEW_NETHER_BLOCKS.size());
	}

	@Test
	void flagsOfSingleBlocks() {
		assertEquals(BlockSets.AIR, BlockSets.blockFlags("minecraft:air"));
		assertEquals(0, BlockSets.blockFlags("minecraft:cave_air"));
		assertEquals(0, BlockSets.blockFlags("minecraft:void_air"));
		assertEquals(BlockSets.BEDROCK, BlockSets.blockFlags("minecraft:bedrock"));
		assertEquals(BlockSets.ORE, BlockSets.blockFlags("minecraft:coal_ore"));
		assertEquals(BlockSets.ORE | BlockSets.NEW_OVERWORLD, BlockSets.blockFlags("minecraft:copper_ore"));
		assertEquals(BlockSets.ORE | BlockSets.NEW_OVERWORLD, BlockSets.blockFlags("minecraft:deepslate_iron_ore"));
		assertEquals(BlockSets.POWDER_SNOW | BlockSets.NEW_OVERWORLD, BlockSets.blockFlags("minecraft:powder_snow"));
		assertEquals(BlockSets.NEW_NETHER, BlockSets.blockFlags("minecraft:iron_chain"));
		assertEquals(BlockSets.NEW_NETHER, BlockSets.blockFlags("minecraft:obsidian"));
		assertEquals(0, BlockSets.blockFlags("minecraft:netherrack"));
		assertEquals(0, BlockSets.blockFlags("minecraft:nether_quartz_ore"), "non è tra i minerali dell'Overworld");
		assertEquals(0, BlockSets.blockFlags("minecraft:chain"));
	}

	@Test
	void entryMasks() {
		for (String id : new String[] {"minecraft:water", "minecraft:stone", "minecraft:grass_block",
				"minecraft:snow_block"}) {
			assertTrue((BlockSets.blockFlags(id) & BlockSets.SECOND_ENTRY_NEW) != 0, id);
		}
		for (String id : new String[] {"minecraft:snow_block", "minecraft:dirt", "minecraft:powder_snow"}) {
			assertTrue((BlockSets.blockFlags(id) & BlockSets.THIRD_ENTRY_NEW) != 0, id);
		}
		assertEquals(0, BlockSets.blockFlags("minecraft:dirt") & BlockSets.SECOND_ENTRY_NEW);
	}

	@Test
	void stateTableCountsAndBounds() {
		StateTable table = ScanTestData.TABLE;
		assertEquals(ScanTestData.BLOCKS.length, table.size());
		assertEquals(1, table.countWith(BlockSets.AIR));
		assertEquals(1, table.countWith(BlockSets.BEDROCK));
		assertEquals(2, table.countWith(BlockSets.FLOWING_FLUID));
		assertEquals(0, table.flags(-1));
		assertEquals(0, table.flags(table.size()));
		assertThrows(IllegalArgumentException.class, () -> table.countWith(BlockSets.AIR | BlockSets.BEDROCK));
		int[] flags = {BlockSets.AIR};
		StateTable copy = new StateTable(flags);
		flags[0] = 0;
		assertEquals(BlockSets.AIR, copy.flags(0), "l'array viene copiato");
	}

	@Test
	void dimensions() {
		assertEquals(ScanDimension.OVERWORLD, ScanDimension.of("minecraft:overworld"));
		assertEquals(ScanDimension.NETHER, ScanDimension.of("minecraft:the_nether"));
		assertEquals(ScanDimension.END, ScanDimension.of("minecraft:the_end"));
		assertEquals(ScanDimension.CUSTOM, ScanDimension.of("datapack:mining"));
	}
}
