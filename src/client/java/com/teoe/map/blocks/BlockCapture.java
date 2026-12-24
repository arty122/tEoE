package com.teoe.map.blocks;

import com.teoe.map.compat.Chunks;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;

import org.jetbrains.annotations.Nullable;

/**
 * Lettura di un chunk visto dall'alto con i colori delle mappe di Minecraft a scala 1:1 (WP-127): le regole sono quelle
 * di {@code MapItem.update}, le ombre in {@link MapShade}. Main thread (legge il level).
 * <p>
 * Due scorciatoie che non cambiano il risultato: le sezioni di sola aria si saltano intere, e la profondità si conta solo
 * per il colore dell'acqua e fino a {@link MapShade#MAX_DEPTH}.
 */
public final class BlockCapture {
	/** Blocchi per lato di un chunk. */
	static final int SIDE = 16;

	private BlockCapture() {
	}

	/**
	 * I pixel delle prime {@code rows} righe del chunk (da nord), {@code 16 · z + x}, nessuno a
	 * {@link MapShade#NOT_CAPTURED}.
	 *
	 * @param level il level, per le forme dei blocchi che dipendono dalla posizione
	 * @param north il chunk a nord; {@code null} se non è caricato: la prima riga ha allora l'ombra {@code NORMAL}
	 *              (tranne l'acqua, che non guarda il nord)
	 */
	public static byte[] capture(BlockGetter level, ChunkAccess chunk, @Nullable ChunkAccess north, int rows) {
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int[] northHeights = new int[SIDE];
		if (north != null) {
			for (int x = 0; x < SIDE; x++) {
				northHeights[x] = height(column(level, north, x, SIDE - 1, pos));
			}
		}
		byte[] out = new byte[rows * SIDE];
		for (int z = 0; z < rows; z++) {
			for (int x = 0; x < SIDE; x++) {
				long column = column(level, chunk, x, z, pos);
				int height = height(column);
				int color = (int) column >>> 8;
				int shade;
				// La parità di x + z nel chunk è quella delle coordinate assolute (16 è pari).
				if (color == MapShade.WATER) {
					shade = MapShade.water((int) column & 0xFF, x, z);
				} else if (z == 0 && north == null) {
					shade = MapShade.NORMAL;
				} else {
					shade = MapShade.relief(height, northHeights[x], x, z);
				}
				northHeights[x] = height;
				out[z * SIDE + x] = MapShade.pack(color, shade);
			}
		}
		return out;
	}

	private static int height(long column) {
		return (int) (column >> 32);
	}

	/** Una colonna: altezza del blocco visto nei 32 bit alti, poi id del colore e profondità dell'acqua (8 bit). */
	private static long column(BlockGetter level, ChunkAccess chunk, int x, int z, BlockPos.MutableBlockPos pos) {
		int minY = chunk.getMinY();
		// La heightmap arriva dal server: un valore oltre il tetto del mondo si riporta dentro.
		int y = Math.min(chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + 1, minY + chunk.getHeight());
		if (y <= minY) {
			return pack(y, Blocks.BEDROCK.defaultMapColor().id, 0); // colonna vuota: vanilla usa la bedrock
		}
		int blockX = (Chunks.x(chunk.getPos()) << 4) + x;
		int blockZ = (Chunks.z(chunk.getPos()) << 4) + z;
		LevelChunkSection[] sections = chunk.getSections();
		BlockState state;
		MapColor color;
		do {
			y--;
			LevelChunkSection section = sections[(y - minY) >> 4];
			if (section.hasOnlyAir()) {
				y -= (y - minY) & 15; // il fondo della sezione: è aria fin lì
				state = Blocks.AIR.defaultBlockState();
				color = MapColor.NONE;
				continue;
			}
			state = section.getBlockState(x, (y - minY) & 15, z);
			color = state.getMapColor(level, pos.set(blockX, y, blockZ));
		} while (color == MapColor.NONE && y > minY);

		int depth = 0;
		if (y > minY) {
			FluidState fluid = state.getFluidState();
			if (!fluid.isEmpty()) {
				if (!state.isFaceSturdy(level, pos.set(blockX, y, blockZ), Direction.UP)) {
					color = fluid.createLegacyBlock().getMapColor(level, pos);
				}
				if (color == MapColor.WATER) {
					depth = depth(sections, x, y, z, minY);
				}
			}
		}
		return pack(y, color.id, depth);
	}

	/**
	 * La profondità come la conta vanilla: da sotto il blocco visto, uno per ogni blocco letto, compreso il primo senza
	 * fluido; il blocco a {@code minY} non si legge, se non è il primo.
	 */
	private static int depth(LevelChunkSection[] sections, int x, int y, int z, int minY) {
		int depth = 0;
		int below = y - 1;
		FluidState fluid;
		do {
			LevelChunkSection section = sections[(below - minY) >> 4];
			fluid = section.getFluidState(x, (below - minY) & 15, z);
			below--;
			depth++;
		} while (depth < MapShade.MAX_DEPTH && below > minY && !fluid.isEmpty());
		return depth;
	}

	private static long pack(int y, int colorId, int depth) {
		return (long) y << 32 | colorId << 8 | depth;
	}
}
