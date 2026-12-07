package com.teoe.map.classify.scan;

import com.teoe.map.TeoeMapClient;

import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.core.IdMapper;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.GlobalPalette;
import net.minecraft.world.level.chunk.HashMapPalette;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.SingleValuePalette;
import net.minecraft.world.level.material.FluidState;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Adattatore sottile tra il pacchetto del chunk e la descrizione neutra {@link ScanChunk} (WP-71). Gira sul worker:
 * decodifica le sezioni dal buffer del pacchetto (dal basso, come {@code LevelChunkSection.read}) in sezioni
 * temporanee, senza un {@code LevelChunk} e senza toccare il {@code ClientLevel}; poi ne legge contatore, palette dei
 * blocchi e dei biomi, indici delle posizioni e, per un palette lineare dei biomi, indici delle 64 celle (WP-101).
 * <p>
 * Non thread-safe (array di lavoro riusati): un'istanza per thread.
 */
final class PacketChunkReader {
	private final StateTable states;
	private final ScanSectionBuilder builder;
	private final int[] indexes = new int[ScanSectionBuilder.POSITIONS];
	private final int[] biomeIndexes = new int[ScanSectionBuilder.BIOME_CELLS];
	private IdMap<Holder<Biome>> biomeMap;
	private String[] biomeNames;

	PacketChunkReader() {
		this.states = buildStateTable();
		this.builder = new ScanSectionBuilder(states);
	}

	/**
	 * Decodifica il chunk. Se la decodifica si interrompe a metà, warning nel log e il chunk ha le sezioni lette fino
	 * a lì (la sezione rotta non conta).
	 *
	 * @param data dati del pacchetto (immutabili: {@code getReadBuffer()} crea ogni volta un buffer nuovo)
	 * @param factory fabbrica dei contenitori del level (registri dei blocchi e dei biomi)
	 * @param sectionCount sezioni del level
	 */
	ScanChunk read(ClientboundLevelChunkPacketData data, PalettedContainerFactory factory, int sectionCount,
			ScanDimension dimension, int minY, int maxY, int cx, int cz) {
		return read(data.getReadBuffer(), factory, sectionCount, dimension, minY, maxY, cx, cz);
	}

	/** Come l'altro {@code read}, ma dal buffer delle sezioni (anche per i test). */
	ScanChunk read(FriendlyByteBuf buf, PalettedContainerFactory factory, int sectionCount, ScanDimension dimension,
			int minY, int maxY, int cx, int cz) {
		List<ScanSection> sections = new ArrayList<>(sectionCount);
		for (int i = 0; i < sectionCount; i++) {
			LevelChunkSection section = new LevelChunkSection(factory);
			try {
				section.read(buf);
			} catch (RuntimeException e) {
				TeoeMapClient.LOGGER.warn("scan: decodifica del chunk {}, {} interrotta alla sezione {} di {}: {}", cx,
						cz, i, sectionCount, e.toString());
				break;
			}
			sections.add(describe(section, factory));
		}
		return new ScanChunk(dimension, minY, maxY, states, sections);
	}

	private ScanSection describe(LevelChunkSection section, PalettedContainerFactory factory) {
		PalettedContainer.Data<BlockState> data = section.getStates().data;
		Palette<BlockState> palette = data.palette();
		ScanSection.PaletteKind kind;
		int[] entries = null;
		if (palette instanceof GlobalPalette) {
			kind = ScanSection.PaletteKind.GLOBAL;
		} else {
			kind = palette instanceof SingleValuePalette ? ScanSection.PaletteKind.SINGLE
					: palette instanceof HashMapPalette ? ScanSection.PaletteKind.HASH : ScanSection.PaletteKind.LINEAR;
			IdMapper<BlockState> registry = Block.BLOCK_STATE_REGISTRY;
			entries = new int[palette.getSize()];
			for (int i = 0; i < entries.length; i++) {
				entries[i] = registry.getId(palette.valueFor(i));
			}
		}
		BitStorage storage = data.storage();
		int[] positions = null;
		if (storage.getBits() != 0) {
			storage.unpack(indexes);
			positions = indexes;
		}
		return builder.build(!section.hasOnlyAir(), kind, entries, positions, biomePalette(section, factory),
				biomeIndexes(section));
	}

	/** Indici delle celle dei biomi per un palette lineare; {@code null} per il valore unico e il globale (WP-101). */
	private int[] biomeIndexes(LevelChunkSection section) {
		if (!(section.getBiomes() instanceof PalettedContainer<Holder<Biome>> container)) {
			return null;
		}
		PalettedContainer.Data<Holder<Biome>> data = container.data;
		if (!(data.palette() instanceof LinearPalette) || data.storage().getBits() == 0) {
			return null;
		}
		data.storage().unpack(biomeIndexes);
		return biomeIndexes;
	}

	/** Voci del palette dei biomi come id; per il palette globale tutto il registro in ordine di id. */
	private String[] biomePalette(LevelChunkSection section, PalettedContainerFactory factory) {
		PalettedContainerRO<Holder<Biome>> biomes = section.getBiomes();
		if (!(biomes instanceof PalettedContainer<Holder<Biome>> container)) {
			return new String[0];
		}
		IdMap<Holder<Biome>> map = factory.biomeStrategy().globalMap();
		String[] names = biomeNames(map);
		Palette<Holder<Biome>> palette = container.data.palette();
		if (palette instanceof GlobalPalette) {
			return names;
		}
		String[] entries = new String[palette.getSize()];
		for (int i = 0; i < entries.length; i++) {
			entries[i] = biomeName(palette.valueFor(i), map, names);
		}
		return entries;
	}

	/** Id dei biomi del registro in ordine di id; ricalcolati solo se cambia il registro (un'altra connessione). */
	private String[] biomeNames(IdMap<Holder<Biome>> map) {
		if (map != biomeMap) {
			String[] names = new String[map.size()];
			for (int id = 0; id < names.length; id++) {
				Holder<Biome> holder = map.byId(id);
				names[id] = holder == null || holder.unwrapKey().isEmpty() ? null : holder.getRegisteredName();
			}
			biomeNames = names;
			biomeMap = map;
		}
		return biomeNames;
	}

	/** Id del bioma; {@code null} se non ha una chiave di registro. */
	private static String biomeName(Holder<Biome> holder, IdMap<Holder<Biome>> map, String[] names) {
		if (holder == null || holder.unwrapKey().isEmpty()) {
			return null;
		}
		int id = map.getId(holder);
		return id >= 0 && id < names.length && names[id] != null ? names[id] : holder.getRegisteredName();
	}

	/** Flag di ogni stato del registro globale degli stati (una volta per thread: poi solo letture di array). */
	private static StateTable buildStateTable() {
		IdMapper<BlockState> registry = Block.BLOCK_STATE_REGISTRY;
		int[] flags = new int[registry.size()];
		Map<Block, Integer> byBlock = new IdentityHashMap<>();
		for (int id = 0; id < flags.length; id++) {
			BlockState state = registry.byId(id);
			if (state == null) {
				continue;
			}
			int f = byBlock.computeIfAbsent(state.getBlock(),
					block -> BlockSets.blockFlags(BuiltInRegistries.BLOCK.getKey(block).toString()));
			FluidState fluid = state.getFluidState();
			if (!fluid.isEmpty() && !fluid.isSource()) {
				f |= BlockSets.FLOWING_FLUID;
			}
			flags[id] = f;
		}
		return new StateTable(flags);
	}
}
