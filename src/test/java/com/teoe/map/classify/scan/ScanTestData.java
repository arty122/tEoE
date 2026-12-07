package com.teoe.map.classify.scan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Registro di stati finto e costruttori di sezioni e chunk per i test di {@code classify.scan}. */
final class ScanTestData {
	static final int AIR = 0;
	static final int STONE = 1;
	static final int GRANITE = 2;
	static final int BEDROCK = 3;
	static final int WATER = 4;
	static final int WATER_FLOWING = 5;
	static final int DIRT = 6;
	static final int GRASS_BLOCK = 7;
	static final int SNOW_BLOCK = 8;
	static final int POWDER_SNOW = 9;
	static final int COAL_ORE = 10;
	static final int DEEPSLATE = 11;
	static final int NETHERRACK = 12;
	static final int BASALT = 13;
	static final int LAVA = 14;
	static final int LAVA_FLOWING = 15;
	static final int CAVE_AIR = 16;
	static final int COPPER_ORE = 17;
	static final int END_STONE = 18;
	static final int IRON_CHAIN = 19;

	/** Blocco di ogni stato, in ordine di id (come il registro globale). */
	static final String[] BLOCKS = {
			"minecraft:air", "minecraft:stone", "minecraft:granite", "minecraft:bedrock", "minecraft:water",
			"minecraft:water", "minecraft:dirt", "minecraft:grass_block", "minecraft:snow_block",
			"minecraft:powder_snow", "minecraft:coal_ore", "minecraft:deepslate", "minecraft:netherrack",
			"minecraft:basalt", "minecraft:lava", "minecraft:lava", "minecraft:cave_air", "minecraft:copper_ore",
			"minecraft:end_stone", "minecraft:iron_chain"};

	static final StateTable TABLE = table();

	static final String FOREST = "minecraft:forest";
	static final String NETHER_WASTES = "minecraft:nether_wastes";
	static final String PLAINS = ScanRules.BIOME_PLAINS;

	private ScanTestData() {
	}

	private static StateTable table() {
		int[] flags = new int[BLOCKS.length];
		for (int id = 0; id < flags.length; id++) {
			flags[id] = BlockSets.blockFlags(BLOCKS[id]);
		}
		flags[WATER_FLOWING] |= BlockSets.FLOWING_FLUID;
		flags[LAVA_FLOWING] |= BlockSets.FLOWING_FLUID;
		return new StateTable(flags);
	}

	static Sec linear(int... palette) {
		return new Sec(ScanSection.PaletteKind.LINEAR, palette);
	}

	static Sec single(int state) {
		return new Sec(ScanSection.PaletteKind.SINGLE, new int[] {state});
	}

	static Sec hash(int... palette) {
		return new Sec(ScanSection.PaletteKind.HASH, palette);
	}

	/** Palette globale: gli indici delle posizioni sono id degli stati. */
	static Sec global() {
		return new Sec(ScanSection.PaletteKind.GLOBAL, null);
	}

	/** Sezione vuota (contatore a zero), sola aria. */
	static ScanSection emptySection() {
		return single(AIR).empty().build();
	}

	/** Sezione di pietra senza nulla: voce 0 {@code stone}, punteggio 0. */
	static ScanSection stoneSection() {
		return single(STONE).build();
	}

	/** Sezione di pietra con un minerale presente. */
	static ScanSection oreSection() {
		return linear(STONE, COAL_ORE).at(3, 7, 3, 1).build();
	}

	/** Sezione "nuova" dal palette: voce 0 {@code air}, voce 1 {@code stone}, voce 2 {@code dirt}. */
	static ScanSection newSection() {
		return linear(AIR, STONE, DIRT).fill(1).build();
	}

	/** Sezione hash con voci inutilizzate (solo i 2 punti di queste) e voce 0 {@code stone}. */
	static ScanSection unusedHashSection() {
		return hash(STONE, GRANITE, CAVE_AIR, END_STONE, NETHERRACK).fill(0).at(0, 0, 0, 1).build();
	}

	/**
	 * Sezione di pietra fresca solo per i biomi (WP-101): palette lineare {@code [plains, forest]} con tutte le celle
	 * {@code forest}; voce 0 {@code stone}, punteggio 0, nessun minerale.
	 */
	static ScanSection freshBiomeSection() {
		return single(STONE).biomes(PLAINS, FOREST).biomeCells(1).build();
	}

	/**
	 * Sezione fresca solo per i blocchi (WP-101): palette lineare {@code [stone, dirt]} con {@code dirt} per primo;
	 * voce 0 {@code stone}, punteggio 0.
	 */
	static ScanSection freshBlockSection() {
		return linear(STONE, DIRT).at(0, 0, 0, 1).build();
	}

	static ScanChunk chunk(ScanDimension dimension, int minY, int maxY, List<ScanSection> sections) {
		return new ScanChunk(dimension, minY, maxY, TABLE, sections);
	}

	/** Overworld vanilla: y da -64 a 319 (24 sezioni). */
	static ScanChunk overworld(ScanSection... sections) {
		return chunk(ScanDimension.OVERWORLD, -64, 319, Arrays.asList(sections));
	}

	/** Nether vanilla: y da 0 a 255 (16 sezioni). */
	static ScanChunk nether(ScanSection... sections) {
		return chunk(ScanDimension.NETHER, 0, 255, Arrays.asList(sections));
	}

	/** End vanilla: y da 0 a 255 (16 sezioni). */
	static ScanChunk end(ScanSection... sections) {
		return chunk(ScanDimension.END, 0, 255, Arrays.asList(sections));
	}

	static ScanChunk custom(ScanSection... sections) {
		return chunk(ScanDimension.CUSTOM, 0, 255, Arrays.asList(sections));
	}

	/** {@code count} copie di {@code section}. */
	static List<ScanSection> times(int count, ScanSection section) {
		List<ScanSection> list = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			list.add(section);
		}
		return list;
	}

	static ScanSection[] concat(List<ScanSection> a, List<ScanSection> b) {
		List<ScanSection> all = new ArrayList<>(a);
		all.addAll(b);
		return all.toArray(new ScanSection[0]);
	}

	/** Costruttore di una sezione di prova: tutte le posizioni partono dalla voce 0. */
	static final class Sec {
		private final ScanSection.PaletteKind kind;
		private final int[] palette;
		private final int[] indexes = new int[ScanSectionBuilder.POSITIONS];
		private boolean nonEmpty = true;
		private String[] biomes = {FOREST};
		private int[] biomeIndexes;

		private Sec(ScanSection.PaletteKind kind, int[] palette) {
			this.kind = kind;
			this.palette = palette;
		}

		/** Tutte le posizioni con l'indice {@code index}. */
		Sec fill(int index) {
			Arrays.fill(indexes, index);
			return this;
		}

		/** Posizione locale {@code (x, y, z)} con l'indice {@code index}. */
		Sec at(int x, int y, int z, int index) {
			indexes[(y << 8) | (z << 4) | x] = index;
			return this;
		}

		Sec empty() {
			nonEmpty = false;
			return this;
		}

		Sec biomes(String... biomes) {
			this.biomes = biomes;
			return this;
		}

		/** Palette dei biomi lineare (WP-101): tutte le 64 celle con l'indice {@code index}. */
		Sec biomeCells(int index) {
			biomeIndexes = new int[ScanSectionBuilder.BIOME_CELLS];
			Arrays.fill(biomeIndexes, index);
			return this;
		}

		/** Cella dei biomi {@code (x, y, z)} (0..3) con l'indice {@code index}; dopo {@link #biomeCells}. */
		Sec biomeAt(int x, int y, int z, int index) {
			biomeIndexes[(y << 4) | (z << 2) | x] = index;
			return this;
		}

		ScanSection build() {
			return new ScanSectionBuilder(TABLE).build(nonEmpty, kind, palette, indexes.clone(), biomes,
					biomeIndexes == null ? null : biomeIndexes.clone());
		}
	}
}
