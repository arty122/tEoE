package com.teoe.map.action;

import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.core.WorldId;
import com.teoe.map.pin.Pin;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Set;

/**
 * Click destro su un punto della mappa. La precisione è il chunk: le coordinate sono quelle del blocco al centro del
 * chunk sotto il cursore; solo i pin (WP-79) usano il blocco esatto ({@code cursorX}, {@code cursorZ}).
 *
 * @param world      il server o mondo della sessione
 * @param viewDim    la dimensione delle coordinate della vista (per l'overlay è l'Overworld)
 * @param dataDims   le dimensioni di cui la vista mostra i chunk: per l'overlay Overworld e Nether, altrimenti solo
 *                   {@code viewDim}
 * @param blockX     X del blocco, in {@code viewDim}
 * @param blockZ     Z del blocco, in {@code viewDim}
 * @param state      lo stato del chunk in {@code viewDim}, letto dai dati già in RAM ({@link CellState#EMPTY} se non è
 *                   noto)
 * @param checkpoint il marker sotto il cursore (un checkpoint o un goal sintetico), se c'è
 * @param pin        il pin sotto il cursore, se c'è (WP-79). Vale l'ordine dei layer dall'alto: con un checkpoint o un
 *                   goal sopra il pin, {@code checkpoint} è quello e {@code pin} è {@code null}, e viceversa
 * @param cursorX    X del blocco esatto sotto il cursore, in {@code viewDim} ({@code floor(chunkX * 16)}, la formula
 *                   della barra; WP-79, per i pin), non il centro del chunk
 * @param cursorZ    Z del blocco esatto sotto il cursore, in {@code viewDim}
 */
public record PointContext(WorldId world, DimKey viewDim, Set<DimKey> dataDims, int blockX, int blockZ,
		CellState state, @Nullable Checkpoint checkpoint, @Nullable Pin pin, int cursorX, int cursorZ)
		implements ActionContext {
	public PointContext {
		Objects.requireNonNull(world, "world");
		Objects.requireNonNull(viewDim, "viewDim");
		dataDims = Set.copyOf(dataDims);
		Objects.requireNonNull(state, "state");
	}

	/** Senza pin, con il blocco sotto il cursore uguale a {@code (blockX, blockZ)} (per i test e i contesti sintetici). */
	public PointContext(WorldId world, DimKey viewDim, Set<DimKey> dataDims, int blockX, int blockZ, CellState state,
			@Nullable Checkpoint checkpoint) {
		this(world, viewDim, dataDims, blockX, blockZ, state, checkpoint, null, blockX, blockZ);
	}

	/** {@code true} se la vista mostra i chunk di {@code dim} (l'overlay mostra Overworld e Nether). */
	public boolean shows(DimKey dim) {
		return dataDims.contains(dim);
	}

	/**
	 * Le coordinate del punto in un'altra dimensione: identità in {@code viewDim}, ÷8 da Overworld a Nether
	 * ({@code floorDiv}), ×8 da Nether a Overworld.
	 *
	 * @throws IllegalArgumentException se tra {@code viewDim} e {@code dim} non c'è una conversione (es. l'End)
	 */
	public BlockXZ in(DimKey dim) {
		if (dim.equals(viewDim)) {
			return new BlockXZ(blockX, blockZ);
		}
		if (viewDim.equals(DimKey.OVERWORLD) && dim.isNether()) {
			return DimTransform.overworldToNetherBlock(blockX, blockZ);
		}
		if (viewDim.isNether() && dim.equals(DimKey.OVERWORLD)) {
			return DimTransform.netherToOverworldBlock(blockX, blockZ);
		}
		throw new IllegalArgumentException("Nessuna conversione da " + viewDim.id() + " a " + dim.id());
	}
}
