package com.example.teoemap;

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
 * L'esempio di {@code docs/API.md}: in ogni sessione crea il proprio checkpoint "Spawn" (una volta sola), accoda un
 * goal verso lo spawn se la coda dell'Overworld è vuota e conta i chunk NEW classificati, scritti nel log all'uscita.
 */
public class ExamplePlugin implements TeoeMapPlugin {
	private static final Logger LOGGER = LoggerFactory.getLogger("example");

	private TeoeMapApi api;
	private @Nullable Subscription counter;
	private int newChunks;

	@Override
	public void onInitialize(TeoeMapApi api) {
		this.api = api;
		api.onSessionStart(this::onJoin);
		api.onSessionEnd(this::onLeave);
	}

	/** Main thread, all'ingresso in un server o mondo. */
	private void onJoin(SessionInfo session) {
		newChunks = 0;
		// Gli eventi arrivano sul main thread, a migliaia al login: il listener fa solo un conteggio.
		counter = api.chunks().onClassified(e -> {
			if (e.verdict() == ChunkState.NEW) {
				newChunks++;
			}
		});
		// I checkpoint si leggono dal disco in sottofondo: si aspetta il caricamento (si completa sul main thread).
		api.checkpoints().loaded().thenRun(this::markSpawn);
	}

	private void markSpawn() {
		boolean hasSpawn = api.checkpoints().own().stream().map(MapCheckpoint::name).anyMatch("Spawn"::equals);
		if (!hasSpawn) {
			api.checkpoints().add(MapDimension.OVERWORLD, 0, 0, "Spawn", 0xFFFFD54F);
		}
		if (api.navigation().tasks(MapDimension.OVERWORLD).isEmpty()) {
			api.navigation().addGoal(MapDimension.OVERWORLD, 0, 0, "Torna allo spawn");
		}
	}

	/** Main thread, all'uscita. */
	private void onLeave(SessionInfo session) {
		if (counter != null) {
			counter.close();
			counter = null;
		}
		LOGGER.info("{}: {} chunk NEW in questa sessione", session.worldId(), newChunks);
	}

	/** I chunk NEW della sessione corrente. */
	public int newChunks() {
		return newChunks;
	}
}
