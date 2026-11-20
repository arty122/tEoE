package com.teoe.map.classify.scan;

import java.util.Set;

/**
 * Insiemi di blocchi usati dalle regole (WP-71, fatti del gioco) e flag per stato del blocco di {@link StateTable}.
 * Gli insiemi sono esattamente quelli della specifica: aggiungere un blocco cambia gli esiti.
 * <p>
 * Ogni stato del blocco ha un {@code int} di flag: quelli che dipendono dal blocco li dà {@link #blockFlags}, il flag
 * {@link #FLOWING_FLUID} dipende dallo stato (fluido non vuoto e non sorgente) e lo aggiunge chi costruisce la
 * tabella.
 */
public final class BlockSets {
	/** Il blocco è esattamente {@code minecraft:air} (non {@code cave_air} né {@code void_air}). */
	public static final int AIR = 1;
	public static final int BEDROCK = 1 << 1;
	/** Minerale dell'Overworld ({@link #ORES}). */
	public static final int ORE = 1 << 2;
	/** Blocco della generazione nuova dell'Overworld ({@link #NEW_OVERWORLD_BLOCKS}). */
	public static final int NEW_OVERWORLD = 1 << 3;
	/** Blocco della generazione nuova del Nether ({@link #NEW_NETHER_BLOCKS}). */
	public static final int NEW_NETHER = 1 << 4;
	public static final int WATER = 1 << 5;
	public static final int STONE = 1 << 6;
	public static final int GRASS_BLOCK = 1 << 7;
	public static final int SNOW_BLOCK = 1 << 8;
	public static final int DIRT = 1 << 9;
	public static final int POWDER_SNOW = 1 << 10;
	/** Lo stato ha un fluido che scorre: non vuoto e non sorgente (flag dello stato, non del blocco). */
	public static final int FLOWING_FLUID = 1 << 11;

	/** Blocchi che valgono un punto come voce 1 del palette ({@link ScanRules#sectionScore}). */
	public static final int SECOND_ENTRY_NEW = WATER | STONE | GRASS_BLOCK | SNOW_BLOCK;
	/** Blocchi che valgono un punto come voce 2 del palette ({@link ScanRules#sectionScore}). */
	public static final int THIRD_ENTRY_NEW = SNOW_BLOCK | DIRT | POWDER_SNOW;

	/** Tutti i minerali dell'Overworld, in pietra e in deepslate (16 blocchi). */
	public static final Set<String> ORES = Set.of(
			"minecraft:coal_ore", "minecraft:copper_ore", "minecraft:iron_ore", "minecraft:gold_ore",
			"minecraft:lapis_ore", "minecraft:diamond_ore", "minecraft:redstone_ore", "minecraft:emerald_ore",
			"minecraft:deepslate_coal_ore", "minecraft:deepslate_copper_ore", "minecraft:deepslate_iron_ore",
			"minecraft:deepslate_gold_ore", "minecraft:deepslate_lapis_ore", "minecraft:deepslate_diamond_ore",
			"minecraft:deepslate_redstone_ore", "minecraft:deepslate_emerald_ore");

	/**
	 * Blocchi che solo la generazione dalla 1.17/1.18 mette nel terreno dell'Overworld: deepslate, grotte, geodi, vene,
	 * neve polverosa (35 blocchi).
	 */
	public static final Set<String> NEW_OVERWORLD_BLOCKS = Set.of(
			"minecraft:deepslate",
			"minecraft:deepslate_coal_ore", "minecraft:deepslate_copper_ore", "minecraft:deepslate_iron_ore",
			"minecraft:deepslate_gold_ore", "minecraft:deepslate_lapis_ore", "minecraft:deepslate_diamond_ore",
			"minecraft:deepslate_redstone_ore", "minecraft:deepslate_emerald_ore",
			"minecraft:amethyst_block", "minecraft:budding_amethyst",
			"minecraft:azalea", "minecraft:flowering_azalea", "minecraft:azalea_leaves",
			"minecraft:flowering_azalea_leaves",
			"minecraft:big_dripleaf", "minecraft:big_dripleaf_stem", "minecraft:small_dripleaf",
			"minecraft:cave_vines", "minecraft:cave_vines_plant", "minecraft:spore_blossom",
			"minecraft:copper_ore", "minecraft:glow_lichen", "minecraft:raw_copper_block", "minecraft:raw_iron_block",
			"minecraft:dripstone_block", "minecraft:pointed_dripstone", "minecraft:moss_block", "minecraft:moss_carpet",
			"minecraft:smooth_basalt", "minecraft:tuff", "minecraft:calcite", "minecraft:hanging_roots",
			"minecraft:rooted_dirt", "minecraft:powder_snow");

	/**
	 * Blocchi che solo la generazione dalla 1.16 mette nel Nether: biomi nuovi, bastioni, portali in rovina, fossili
	 * (18 blocchi; {@code iron_chain} è la catena, {@code Blocks.IRON_CHAIN} in Mojmap).
	 */
	public static final Set<String> NEW_NETHER_BLOCKS = Set.of(
			"minecraft:ancient_debris", "minecraft:basalt", "minecraft:blackstone", "minecraft:gilded_blackstone",
			"minecraft:polished_blackstone_bricks", "minecraft:crimson_stem", "minecraft:crimson_nylium",
			"minecraft:warped_stem", "minecraft:warped_nylium", "minecraft:nether_gold_ore",
			"minecraft:twisting_vines", "minecraft:weeping_vines", "minecraft:bone_block", "minecraft:iron_chain",
			"minecraft:obsidian", "minecraft:crying_obsidian", "minecraft:soul_soil", "minecraft:soul_fire");

	private BlockSets() {
	}

	/**
	 * Flag che dipendono solo dal blocco, dal suo id di registro (per esempio {@code minecraft:stone}); mai
	 * {@link #FLOWING_FLUID}.
	 */
	public static int blockFlags(String blockId) {
		int flags = switch (blockId) {
			case "minecraft:air" -> AIR;
			case "minecraft:bedrock" -> BEDROCK;
			case "minecraft:water" -> WATER;
			case "minecraft:stone" -> STONE;
			case "minecraft:grass_block" -> GRASS_BLOCK;
			case "minecraft:snow_block" -> SNOW_BLOCK;
			case "minecraft:dirt" -> DIRT;
			case "minecraft:powder_snow" -> POWDER_SNOW;
			default -> 0;
		};
		if (ORES.contains(blockId)) {
			flags |= ORE;
		}
		if (NEW_OVERWORLD_BLOCKS.contains(blockId)) {
			flags |= NEW_OVERWORLD;
		}
		if (NEW_NETHER_BLOCKS.contains(blockId)) {
			flags |= NEW_NETHER;
		}
		return flags;
	}
}
