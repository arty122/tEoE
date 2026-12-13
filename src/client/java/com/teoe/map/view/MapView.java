package com.teoe.map.view;

import com.teoe.map.core.DimKey;
import com.teoe.map.core.DimTransform;
import com.teoe.map.render.ChunkLayer;
import com.teoe.map.render.MapLayer;

import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Una vista della mappa (SPEC §3, §7.3): lo spazio delle coordinate ({@link #spaceDim()}, in chunk) e i layer in
 * ordine dal basso verso l'alto. La camera, unica per tutte le viste (WP-112), la tiene {@link MapController}.
 */
public final class MapView {
	private final String id;
	private final Component name;
	private final DimKey spaceDim;
	private final List<MapLayer> layers;
	private final Set<DimKey> dataDims;

	public MapView(String id, Component name, DimKey spaceDim, List<MapLayer> layers) {
		this.id = Objects.requireNonNull(id);
		this.name = Objects.requireNonNull(name);
		this.spaceDim = Objects.requireNonNull(spaceDim);
		this.layers = List.copyOf(layers);
		Set<DimKey> dims = new LinkedHashSet<>();
		for (MapLayer l : this.layers) {
			if (l instanceof ChunkLayer c) {
				dims.add(c.dataDim());
			}
		}
		this.dataDims = Set.copyOf(dims);
	}

	/** Identificativo stabile, es. {@code "teoe_map:minecraft:overworld"}. */
	public String id() {
		return id;
	}

	public Component name() {
		return name;
	}

	/** La dimensione delle coordinate della vista: per l'overlay è l'Overworld. */
	public DimKey spaceDim() {
		return spaceDim;
	}

	public List<MapLayer> layers() {
		return layers;
	}

	/** Le dimensioni di cui la vista mostra i chunk (quelle dei suoi {@link ChunkLayer}). */
	public Set<DimKey> dataDims() {
		return dataDims;
	}

	/** {@code true} se la vista mostra i chunk di {@code dim}: l'overlay mostra Overworld e Nether. */
	public boolean shows(DimKey dim) {
		return dataDims.contains(dim);
	}

	/**
	 * {@code true} se è l'overlay OW+Nether: spazio dell'Overworld e chunk del Nether (stesso criterio della barra
	 * informativa). I disegni dell'overlay sono suoi e basta (WP-110).
	 */
	public boolean isOverlay() {
		return spaceDim.equals(DimKey.OVERWORLD) && shows(DimKey.NETHER);
	}

	/**
	 * Converte una posizione in chunk della dimensione {@code dim} nello spazio della vista: identità nella stessa
	 * dimensione, ×8 o ÷8 tra Nether e Overworld (SPEC §7.3).
	 *
	 * @return {@code {x, z}}, oppure {@code null} se {@code dim} non ha un corrispondente nello spazio della vista
	 */
	public double @Nullable [] toViewSpace(DimKey dim, double chunkX, double chunkZ) {
		if (dim.equals(spaceDim)) {
			return new double[] {chunkX, chunkZ};
		}
		if (dim.isNether() && spaceDim.equals(DimKey.OVERWORLD)) {
			return new double[] {chunkX * DimTransform.SCALE, chunkZ * DimTransform.SCALE};
		}
		if (dim.equals(DimKey.OVERWORLD) && spaceDim.isNether()) {
			return new double[] {chunkX / DimTransform.SCALE, chunkZ / DimTransform.SCALE};
		}
		return null;
	}

	@Override
	public String toString() {
		return "MapView[" + id + "]";
	}
}
