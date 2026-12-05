package com.teoe.map.bridge;

import com.teoe.map.api.BlockPos2;
import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.ChunkState;
import com.teoe.map.api.FollowResult;
import com.teoe.map.api.MapCheckpoint;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.MapPin;
import com.teoe.map.api.NavAction;
import com.teoe.map.api.ResumeResult;
import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavQueues;
import com.teoe.map.nav.NavTask;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.pin.Pin;

import java.util.ArrayList;
import java.util.List;

/**
 * Le conversioni tra i tipi interni e quelli dell'API pubblica (WP-49), ai bordi dell'API. Java puro.
 * <p>
 * <b>Stati</b> ({@link #toApi(CellState)}): {@code EMPTY} → {@code UNKNOWN}, gli altri con lo stesso nome. Uno stato
 * interno nuovo (id ≤ 8, GUIDE §4.2) senza costante pubblica va aggiunto qui con la costante più vicina; il compilatore
 * lo ricorda ({@code switch} senza {@code default}).
 */
public final class Conversions {
	private Conversions() {
	}

	// ------------------------------------------------------------------ dimensioni e coordinate

	/** Senza allocazioni per Overworld, Nether ed End. */
	public static MapDimension toApi(DimKey dim) {
		if (dim.equals(DimKey.OVERWORLD)) {
			return MapDimension.OVERWORLD;
		}
		if (dim.equals(DimKey.NETHER)) {
			return MapDimension.NETHER;
		}
		if (dim.equals(DimKey.END)) {
			return MapDimension.END;
		}
		return new MapDimension(dim.id());
	}

	public static DimKey toInternal(MapDimension dim) {
		if (dim.equals(MapDimension.OVERWORLD)) {
			return DimKey.OVERWORLD;
		}
		if (dim.equals(MapDimension.NETHER)) {
			return DimKey.NETHER;
		}
		if (dim.equals(MapDimension.END)) {
			return DimKey.END;
		}
		return new DimKey(dim.id());
	}

	public static BlockPos2 toApi(BlockXZ p) {
		return new BlockPos2(p.x(), p.z());
	}

	public static BlockXZ toInternal(BlockPos2 p) {
		return new BlockXZ(p.x(), p.z());
	}

	public static ChunkRect toInternal(ChunkArea a) {
		return new ChunkRect(a.minX(), a.minZ(), a.maxX(), a.maxZ());
	}

	public static ChunkArea toApi(ChunkRect r) {
		return new ChunkArea(r.minX(), r.minZ(), r.maxX(), r.maxZ());
	}

	// ------------------------------------------------------------------ stati

	public static ChunkState toApi(CellState s) {
		return switch (s) {
			case EMPTY -> ChunkState.UNKNOWN;
			case NEW -> ChunkState.NEW;
			case OLD -> ChunkState.OLD;
			case OLD_GEN -> ChunkState.OLD_GEN;
			case SOFT_OLD -> ChunkState.SOFT_OLD;
		};
	}

	// ------------------------------------------------------------------ checkpoint

	public static MapCheckpoint toApi(Checkpoint c) {
		return new MapCheckpoint(c.id(), c.name(), c.argb(), toApi(c.dim()), c.blockX(), c.blockZ(), c.createdAt(),
				c.source());
	}

	public static List<MapCheckpoint> toApiCheckpoints(List<Checkpoint> list) {
		List<MapCheckpoint> out = new ArrayList<>(list.size());
		for (Checkpoint c : list) {
			out.add(toApi(c));
		}
		return List.copyOf(out);
	}

	// ------------------------------------------------------------------ pin (WP-80)

	public static MapPin toApi(Pin p) {
		return new MapPin(p.id(), toApi(p.dim()), p.blockX(), p.blockZ(), p.icon(), p.label(), p.source(),
				p.createdAt(), p.worldSize());
	}

	/**
	 * Il pin interno con gli stessi campi.
	 *
	 * @throws IllegalArgumentException se {@code source}, {@code icon}, {@code label} o {@code worldSize} non sono
	 *                                  validi per un
	 *                                  {@link Pin}
	 */
	public static Pin toInternal(MapPin p) {
		return new Pin(p.id(), toInternal(p.dim()), p.x(), p.z(), p.createdAt(), p.source(), p.icon(), p.label(),
				p.worldSize());
	}

	public static List<MapPin> toApiPins(List<Pin> list) {
		List<MapPin> out = new ArrayList<>(list.size());
		for (Pin p : list) {
			out.add(toApi(p));
		}
		return List.copyOf(out);
	}

	// ------------------------------------------------------------------ navigazione

	public static NavAction.Kind toApi(NavTask.Kind k) {
		return switch (k) {
			case GOTO -> NavAction.Kind.GOTO;
			case SPIRAL -> NavAction.Kind.SPIRAL;
			case AREA_SCAN -> NavAction.Kind.AREA_SCAN;
			case TRAIL_SCAN -> NavAction.Kind.TRAIL_SCAN;
			case FINISH -> NavAction.Kind.FINISH;
			case TRAIL_FOLLOW -> NavAction.Kind.TRAIL_FOLLOW;
		};
	}

	/** @param position la posizione nella coda, da 0 */
	public static NavAction toApi(NavTask t, int position) {
		List<BlockPos2> goals = new ArrayList<>(t.waypoints().size());
		for (BlockXZ p : t.waypoints()) {
			goals.add(toApi(p));
		}
		return new NavAction(t.id(), toApi(t.kind()), toApi(t.dim()), t.label(), goals, t.index(), position);
	}

	public static List<NavAction> toApiTasks(List<NavTask> tasks) {
		List<NavAction> out = new ArrayList<>(tasks.size());
		for (int i = 0; i < tasks.size(); i++) {
			out.add(toApi(tasks.get(i), i));
		}
		return List.copyOf(out);
	}

	public static ResumeResult toApi(NavQueues.ResumeResult r) {
		return switch (r) {
			case STARTED -> ResumeResult.STARTED;
			case EMPTY -> ResumeResult.EMPTY;
			case NO_QUEUE -> ResumeResult.NO_QUEUE;
			case ALREADY_RUNNING -> ResumeResult.ALREADY_RUNNING;
		};
	}

	public static FollowResult toApi(TrailFollower.StartError e) {
		return switch (e) {
			case WRONG_DIM -> FollowResult.WRONG_DIM;
			case QUEUE_NOT_EMPTY -> FollowResult.QUEUE_NOT_EMPTY;
			// WP-58: solo dal menu (con il punto); dall'API la coda è già vuota. Nessuna costante nuova nell'API.
			case ALREADY_FOLLOWING -> FollowResult.QUEUE_NOT_EMPTY;
			// WP-92: solo dal menu (il punto cliccato in una vista di un'altra dimensione); dall'API non capita.
			case WRONG_VIEW -> FollowResult.WRONG_DIM;
			case NOT_LOADED -> FollowResult.NOT_LOADED;
			case WARMUP -> FollowResult.WARMUP;
			case NO_TRAIL -> FollowResult.NO_TRAIL;
		};
	}
}
