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

	/** {@code count} stati diversi, tutti non aria. */
	private static List<BlockState> manyStates(int count) {
		return java.util.stream.IntStream.range(1, Block.BLOCK_STATE_REGISTRY.size())
				.mapToObj(Block.BLOCK_STATE_REGISTRY::byId)
				.filter(s -> s != null && !s.isAir())
				.limit(count)
				.toList();
	}
}
