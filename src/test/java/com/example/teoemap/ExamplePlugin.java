package com.example.teoemap;

import com.teoe.map.api.ChunkArea;
import com.teoe.map.api.ChunkState;
import com.teoe.map.api.MapCheckpoint;
import com.teoe.map.api.MapDimension;
import com.teoe.map.api.SessionInfo;
import com.teoe.map.api.Subscription;
import com.teoe.map.api.TeoeMapApi;
import com.teoe.map.api.TeoeMapPlugin;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The example of {@code API.md}: in every session it creates its own "Spawn" checkpoint (only once), queues a goal to
 * the spawn if the Overworld queue is empty and counts the classified NEW chunks, logged when leaving. It marks portals
 * with a pin and the mod's icon ({@link #markPortal}) and keeps count of its pins, also when the player removes one
 * from the map. In English like {@code API.md}, which shows it as it is.
 */
public class ExamplePlugin implements TeoeMapPlugin {
	private static final Logger LOGGER = LoggerFactory.getLogger("example");
	/** The portal icon: {@code assets/example_mod/textures/pin/portal.png} in the mod's jar (16 × 16). */
	private static final String PORTAL_ICON = "example_mod:textures/pin/portal.png";

	private TeoeMapApi api;
	private @Nullable Subscription counter;
	private int newChunks;
	private int portals;

	@Override
	public void onInitialize(TeoeMapApi api) {
		this.api = api;
		api.onSessionStart(this::onJoin);
		api.onSessionEnd(this::onLeave);
		// After every change to the pins, also by the player (who can remove ours from the map), and when loading ends.
		api.pins().onChange(() -> portals = api.pins().own().size());
	}

	/** Main thread, when joining a server or world. */
	private void onJoin(SessionInfo session) {
		newChunks = 0;
		// Events arrive on the main thread, thousands of them at login: the listener only counts.
		counter = api.chunks().onClassified(e -> {
			if (e.verdict() == ChunkState.NEW) {
				newChunks++;
			}
		});
		// Checkpoints are read from disk in the background: wait for loading (it completes on the main thread).
		api.checkpoints().loaded().thenRun(this::markSpawn);
	}

	private void markSpawn() {
		boolean hasSpawn = api.checkpoints().own().stream().map(MapCheckpoint::name).anyMatch("Spawn"::equals);
		if (!hasSpawn) {
			api.checkpoints().add(MapDimension.OVERWORLD, 0, 0, "Spawn", 0xFFFFD54F);
		}
		if (api.navigation().tasks(MapDimension.OVERWORLD).isEmpty()) {
			api.navigation().addGoal(MapDimension.OVERWORLD, 0, 0, "Back to spawn");
		}
	}

	/**
	 * Marks a portal in {@code dim} (for example when the player goes through one), unless one of ours is already
	 * nearby. Main thread, in a session. Pins stay saved in later sessions.
	 */
	public void markPortal(MapDimension dim, int x, int z) {
		// in(dim, area) uses the map's index: cheap even with thousands of pins.
		boolean known = api.pins().in(dim, ChunkArea.around(x >> 4, z >> 4, 1)).stream().anyMatch(api.pins()::isMine);
		if (!known) {
			api.pins().add(dim, x, z, PORTAL_ICON, "Portal");
		}
	}

	/** Main thread, when leaving. */
	private void onLeave(SessionInfo session) {
		if (counter != null) {
			counter.close();
			counter = null;
		}
		LOGGER.info("{}: {} NEW chunks in this session", session.worldId(), newChunks);
	}

	/** The NEW chunks of the current session. */
	public int newChunks() {
		return newChunks;
	}

	/** The portals marked by this mod. */
	public int portals() {
		return portals;
	}
}
