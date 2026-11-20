package com.teoe.map.core;

/**
 * Conversioni Nether ↔ Overworld (SPEC §7.3). Lo spazio della vista overlay è quello dell'Overworld, in chunk:
 * il chunk Nether {@code (nx, nz)} copre i chunk Overworld {@code [8nx, 8nx+7] × [8nz, 8nz+7]}.
 */
public final class DimTransform {
	public static final int SCALE = 8;
	private static final int SCALE_SHIFT = 3;

	private DimTransform() {
	}

	/** Gli 8×8 chunk Overworld coperti dal chunk Nether {@code (nx, nz)}. */
	public static ChunkRect netherToOverworldChunks(int nx, int nz) {
		int minX = nx << SCALE_SHIFT;
		int minZ = nz << SCALE_SHIFT;
		return new ChunkRect(minX, minZ, minX + SCALE - 1, minZ + SCALE - 1);
	}

	/** Chunk Nether che contiene il chunk Overworld {@code (cx, cz)}. */
	public static ChunkXZ overworldToNetherChunk(int cx, int cz) {
		return new ChunkXZ(overworldToNether(cx), overworldToNether(cz));
	}

	/** Blocco Overworld corrispondente al blocco Nether {@code (x, z)}: ×8. */
	public static BlockXZ netherToOverworldBlock(int x, int z) {
		return new BlockXZ(netherToOverworld(x), netherToOverworld(z));
	}

	/** Blocco Nether corrispondente al blocco Overworld {@code (x, z)}: {@code floorDiv 8}. */
	public static BlockXZ overworldToNetherBlock(int x, int z) {
		return new BlockXZ(overworldToNether(x), overworldToNether(z));
	}

	/** Su un solo asse, per chunk o blocchi: ×8. */
	public static int netherToOverworld(int c) {
		return c << SCALE_SHIFT;
	}

	/** Su un solo asse, per chunk o blocchi: {@code floorDiv 8}. */
	public static int overworldToNether(int c) {
		return c >> SCALE_SHIFT;
	}

	/** Livello Nether da leggere quando l'Overworld è al livello {@code owLevel}. */
	public static int netherLevelFor(int owLevel) {
		return Math.max(0, owLevel - SCALE_SHIFT);
	}

	/** Lato, in celle Overworld, di una cella Nether quando l'Overworld è al livello {@code owLevel}. */
	public static int netherCellScale(int owLevel) {
		return owLevel < SCALE_SHIFT ? SCALE >> owLevel : 1;
	}
}
