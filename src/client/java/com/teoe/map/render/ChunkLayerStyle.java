package com.teoe.map.render;

import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimTransform;
import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;

/**
 * Aspetto di un {@link ChunkLayer} (SPEC §7.3) e geometria tra lo spazio dei dati e quello della vista.
 *
 * @param alpha      opacità del layer, 0..1 (moltiplica l'alpha dei colori della palette)
 * @param inset      lato di ogni cella disegnata rispetto al lato pieno, 0 < inset ≤ 1 (1 = cella piena; l'overlay usa
 *                   {@code overlayInset}, default 0,4, per le tracce sottili dell'Overworld). Con inset < 1 le celle si
 *                   ritagliano nello shader ({@link TilePipelines}): la texture del tile resta la stessa
 * @param coordScale chunk della vista per ogni chunk dei dati, potenza di 2: 1 se dati e vista sono nella stessa
 *                   dimensione, {@link DimTransform#SCALE} per il Nether nello spazio dell'Overworld
 */
public record ChunkLayerStyle(float alpha, float inset, int coordScale) {
	public static final ChunkLayerStyle DEFAULT = new ChunkLayerStyle(1f, 1f, 1);

	public ChunkLayerStyle {
		if (!(alpha >= 0 && alpha <= 1)) {
			throw new IllegalArgumentException("alpha fuori da [0, 1]: " + alpha);
		}
		if (!(inset > 0 && inset <= 1)) {
			throw new IllegalArgumentException("inset fuori da (0, 1]: " + inset);
		}
		if (coordScale <= 0 || Integer.bitCount(coordScale) != 1) {
			throw new IllegalArgumentException("coordScale deve essere una potenza di 2: " + coordScale);
		}
	}

	/** {@code log2(coordScale)}: di quanti livelli i dati stanno sotto la vista. */
	public int scaleShift() {
		return Integer.numberOfTrailingZeros(coordScale);
	}

	/** Tinta ARGB da passare a {@link TileBlit}: bianco con l'alpha del layer. */
	public int tint() {
		return (Math.round(alpha * 255) << 24) | 0xFFFFFF;
	}

	/**
	 * Livello dei dati da leggere quando la vista è al livello {@code viewLevel}: {@code max(0, viewLevel − shift)}.
	 * Per il Nether nell'overlay è {@link DimTransform#netherLevelFor}.
	 */
	public int dataLevel(int viewLevel) {
		return Math.max(0, viewLevel - scaleShift());
	}

	/** Il rettangolo di chunk dei dati che copre il rettangolo {@code view} della vista (÷ coordScale, per difetto). */
	public ChunkRect toDataRect(ChunkRect view) {
		int s = scaleShift();
		return new ChunkRect(view.minX() >> s, view.minZ() >> s, view.maxX() >> s, view.maxZ() >> s);
	}

	/** Il rettangolo della vista coperto dal tile dei dati {@code dataTile} (× coordScale). */
	public ChunkRect toViewRect(TileKey dataTile) {
		int s = scaleShift();
		int minX = dataTile.minChunkX() << s;
		int minZ = dataTile.minChunkZ() << s;
		int span = (Lod.TILE_SIZE << dataTile.level()) << s;
		return new ChunkRect(minX, minZ, minX + span - 1, minZ + span - 1);
	}

	/** Il rettangolo della vista coperto dalla cella {@code (cellX, cellZ)} del livello {@code dataLevel} dei dati. */
	public ChunkRect cellToViewRect(int dataLevel, int cellX, int cellZ) {
		int s = scaleShift();
		int side = (1 << dataLevel) << s;
		int minX = (cellX << dataLevel) << s;
		int minZ = (cellZ << dataLevel) << s;
		return new ChunkRect(minX, minZ, minX + side - 1, minZ + side - 1);
	}
}
