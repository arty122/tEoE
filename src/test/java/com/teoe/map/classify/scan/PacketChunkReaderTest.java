package com.teoe.map.classify.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.CellState;

import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.IdMap;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.material.Fluids;

import java.util.Iterator;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Adattatore sul formato vero delle sezioni: si scrivono sezioni con le classi di Minecraft (registro dei blocchi
 * vanilla, registro dei biomi finto) e si rileggono con {@link PacketChunkReader}.
 */
class PacketChunkReaderTest {
	private static PalettedContainerFactory factory;
	private static List<Holder<Biome>> biomes;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		HolderOwner<Biome> owner = new HolderOwner<>() {
		};
		biomes = List.of(biome(owner, "plains"), biome(owner, "the_end"), biome(owner, "forest"));
		IdMap<Holder<Biome>> map = new IdMap<>() {
			@Override
			public int getId(Holder<Biome> value) {
				return biomes.indexOf(value);
			}

			@Override
			public Holder<Biome> byId(int id) {
				return id >= 0 && id < biomes.size() ? biomes.get(id) : null;
			}

			@Override
			public int size() {
				return biomes.size();
			}

			@Override
			public Iterator<Holder<Biome>> iterator() {
				return biomes.iterator();
			}
		};
		factory = new PalettedContainerFactory(Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY),
				Blocks.AIR.defaultBlockState(), null, Strategy.createForBiomes(map), biomes.get(0), null);
	}

	private static Holder<Biome> biome(HolderOwner<Biome> owner, String name) {
		return Holder.Reference.createStandAlone(owner,
				ResourceKey.create(Registries.BIOME, Identifier.withDefaultNamespace(name)));
	}

	private static int id(BlockState state) {
		return Block.BLOCK_STATE_REGISTRY.getId(state);
	}

	@Test
	void readsPalettesPresenceAndBiomes() {
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		LevelChunkSection empty = new LevelChunkSection(factory);
		empty.write(buf);
		LevelChunkSection mixed = new LevelChunkSection(factory);
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				mixed.setBlockState(x, 0, z, Blocks.STONE.defaultBlockState());
			}
		}
		mixed.setBlockState(3, 7, 3, Blocks.COAL_ORE.defaultBlockState());
		BlockState flowing = Fluids.FLOWING_WATER.getFlowing(3, false).createLegacyBlock();
		mixed.setBlockState(5, 15, 5, flowing);
		mixed.write(buf);

		ScanChunk chunk = new PacketChunkReader().read(buf, factory, 2, ScanDimension.OVERWORLD, 0, 31, 0, 0);
		StateTable states = chunk.states();
		assertEquals(2, chunk.sectionCount());

		ScanSection first = chunk.section(0);
		assertFalse(first.nonEmpty());
		assertEquals(ScanSection.PaletteKind.SINGLE, first.kind());
		assertEquals(id(Blocks.AIR.defaultBlockState()), first.entry(0));
		assertEquals("minecraft:plains", first.biomeEntry(0));

		ScanSection second = chunk.section(1);
		assertTrue(second.nonEmpty());
		assertEquals(ScanSection.PaletteKind.LINEAR, second.kind());
		assertTrue(second.entryHas(states, 0, BlockSets.AIR), "voce 0 = air, il valore iniziale della sezione");
		assertEquals(4, second.distinctStates());
		assertTrue(second.present(states, BlockSets.STONE, 1));
		assertTrue(second.present(states, BlockSets.ORE, 1 << 7));
		assertFalse(second.present(states, BlockSets.ORE, ~(1 << 7) & ScanSection.ALL_LAYERS));
		assertTrue(second.present(states, BlockSets.FLOWING_FLUID, 1 << 15));
		assertFalse(ScanRules.flowingFluids(chunk), "y = 31 = maxY: ultimo strato escluso");
		assertNull(ScanRules.classify(chunk), "N (voce 0 air) e G (minerale), senza fluidi controllati");
	}

	@Test
	void hashAndGlobalPalettes() {
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		LevelChunkSection hash = new LevelChunkSection(factory);
		List<BlockState> many = manyStates(20);
		for (int i = 0; i < many.size(); i++) {
			hash.setBlockState(i, 0, 0, many.get(i));
		}
		hash.write(buf);
		LevelChunkSection global = new LevelChunkSection(factory);
		List<BlockState> lots = manyStates(300);
		for (int i = 0; i < lots.size(); i++) {
			global.setBlockState(i & 15, i >> 8, (i >> 4) & 15, lots.get(i));
		}
		global.write(buf);

		ScanChunk chunk = new PacketChunkReader().read(buf, factory, 2, ScanDimension.OVERWORLD, 0, 31, 0, 0);
		assertEquals(ScanSection.PaletteKind.HASH, chunk.section(0).kind());
		assertEquals(21, chunk.section(0).paletteSize(), "air più 20 stati");
		assertEquals(ScanSection.PaletteKind.GLOBAL, chunk.section(1).kind());
		assertEquals(Block.BLOCK_STATE_REGISTRY.size(), chunk.section(1).paletteSize());
		assertEquals(1, chunk.section(1).paletteCount(chunk.states(), BlockSets.AIR));
	}

	@Test
	void interruptedDecodingKeepsTheSectionsRead() {
		FriendlyByteBuf full = new FriendlyByteBuf(Unpooled.buffer());
		LevelChunkSection stone = new LevelChunkSection(factory);
		stone.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState());
		stone.write(full);
		int firstEnd = full.writerIndex();
		stone.write(full);
		FriendlyByteBuf truncated = new FriendlyByteBuf(full.copy(0, firstEnd + 5));

		ScanChunk chunk = new PacketChunkReader().read(truncated, factory, 4, ScanDimension.OVERWORLD, 0, 63, 0, 0);
		assertEquals(1, chunk.sectionCount(), "la sezione rotta e le successive mancano");
		assertTrue(chunk.section(0).nonEmpty());
		assertEquals(CellState.NEW, ScanRules.classify(chunk));
	}

	/**
	 * WP-101: una sezione riempita come fa la generazione (voci aggiunte in fondo, {@code air} e {@code plains}
	 * iniziali che restano nel palette) è fresca; la stessa sezione passata dalla codifica del disco
	 * ({@code pack}/{@code unpack}, quello che fa il codec del chunk salvato) non lo è più.
	 */
	@Test
	void generatedSectionIsFreshAndSavedOneIsNot() {
		LevelChunkSection linear = new LevelChunkSection(factory);
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				linear.setBlockState(x, 15, z, Blocks.DIRT.defaultBlockState());
			}
		}
		for (int y = 0; y < 15; y++) {
			for (int x = 0; x < 16; x++) {
				for (int z = 0; z < 16; z++) {
					linear.setBlockState(x, y, z, Blocks.STONE.defaultBlockState());
				}
			}
		}
		PalettedContainer<Holder<Biome>> biomeCells = (PalettedContainer<Holder<Biome>>) linear.getBiomes();
		for (int cell = 0; cell < 63; cell++) {
			biomeCells.set(cell & 3, cell >> 4, (cell >> 2) & 3, biomes.get(2)); // plains resta solo nell'ultima cella
		}
		LevelChunkSection hash = new LevelChunkSection(factory);
		List<BlockState> many = manyStates(20);
		for (int i = 0; i < many.size(); i++) {
			int position = 19 - i; // prima comparsa in ordine inverso
			hash.setBlockState(position & 15, 0, position >> 4, many.get(i));
		}

		FriendlyByteBuf generated = new FriendlyByteBuf(Unpooled.buffer());
		linear.write(generated);
		hash.write(generated);
		ScanChunk fresh = new PacketChunkReader().read(generated, factory, 2, ScanDimension.OVERWORLD, 0, 31, 0, 0);
		assertEquals(ScanSection.PaletteKind.LINEAR, fresh.section(0).kind());
		assertTrue(fresh.section(0).blocksUncompacted(), "[air, dirt, stone]: air inutilizzata, stone per prima");
		assertTrue(fresh.section(0).biomesUncompacted(), "[plains, forest] con forest per primo");
		assertEquals(ScanSection.PaletteKind.HASH, fresh.section(1).kind());
		assertTrue(fresh.section(1).blocksUncompacted());
		assertFalse(fresh.section(1).biomesUncompacted(), "biomi a valore unico");
		assertEquals(new ScanRules.FreshCount(2, 2, 2, 1), ScanRules.freshCount(fresh));

		FriendlyByteBuf saved = new FriendlyByteBuf(Unpooled.buffer());
		disk(linear).write(saved);
		disk(hash).write(saved);
		ScanChunk old = new PacketChunkReader().read(saved, factory, 2, ScanDimension.OVERWORLD, 0, 31, 0, 0);
		assertEquals(ScanSection.PaletteKind.LINEAR, old.section(0).kind());
		assertEquals(2, old.section(0).paletteSize(), "[stone, dirt]");
		assertEquals(2, old.section(0).biomePaletteSize(), "[forest, plains], palette lineare");
		assertEquals("minecraft:forest", old.section(0).biomeEntry(0));
		assertEquals(ScanSection.PaletteKind.HASH, old.section(1).kind());
		assertEquals(21, old.section(1).paletteSize(), "20 stati e air");
		assertEquals(new ScanRules.FreshCount(0, 2, 0, 0), ScanRules.freshCount(old));
	}

	/** La sezione come la rilegge il server da un chunk salvato: palette ricostruiti da {@code pack}/{@code unpack}. */
	private static LevelChunkSection disk(LevelChunkSection section) {
		PalettedContainer<BlockState> states = PalettedContainer.unpack(factory.blockStatesStrategy(),
				section.getStates().pack(factory.blockStatesStrategy())).getOrThrow();
		PalettedContainer<Holder<Biome>> biomeCells = PalettedContainer.unpack(factory.biomeStrategy(),
				((PalettedContainer<Holder<Biome>>) section.getBiomes()).pack(factory.biomeStrategy())).getOrThrow();
		return new LevelChunkSection(states, biomeCells);
	}

	/** {@code count} stati diversi, tutti non aria. */
	private static List<BlockState> manyStates(int count) {
		return java.util.stream.IntStream.range(1, Block.BLOCK_STATE_REGISTRY.size())
				.mapToObj(Block.BLOCK_STATE_REGISTRY::byId)
				.filter(s -> s != null && !s.isAir())
				.limit(count)
				.toList();
	}
}
