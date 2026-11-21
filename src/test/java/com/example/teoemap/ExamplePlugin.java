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
 * L'esempio di {@code docs/API.md}: in ogni sessione crea il proprio checkpoint "Spawn" (una volta sola), accoda un
 * goal verso lo spawn se la coda dell'Overworld è vuota e conta i chunk NEW classificati, scritti nel log all'uscita.
 * Segna i portali con un pin e la sua icona ({@link #markPortal}, WP-80) e tiene il conto dei suoi pin, anche quando
 * il giocatore ne toglie uno dalla mappa.
 */
public class ExamplePlugin implements TeoeMapPlugin {
	private static final Logger LOGGER = LoggerFactory.getLogger("example");
	/** L'icona dei portali: {@code assets/example_mod/textures/pin/portal.png} nel jar della mod (16 × 16). */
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
		// Dopo ogni modifica ai pin, anche del giocatore (che può togliere i nostri dalla mappa) e a fine caricamento.
		api.pins().onChange(() -> portals = api.pins().own().size());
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

	/**
	 * Segna un portale in {@code dim} (per esempio quando il giocatore ne attraversa uno), se lì vicino non ce n'è già
	 * uno nostro. Main thread, in una sessione. I pin restano salvati nelle sessioni successive.
	 */
	public void markPortal(MapDimension dim, int x, int z) {
		// in(dim, area) usa l'indice della mappa: costa poco anche con migliaia di pin.
		boolean known = api.pins().in(dim, ChunkArea.around(x >> 4, z >> 4, 1)).stream().anyMatch(api.pins()::isMine);
		if (!known) {
			api.pins().add(dim, x, z, PORTAL_ICON, "Portale");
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

	/** I portali segnati da questa mod. */
	public int portals() {
		return portals;
	}
}
