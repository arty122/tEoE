package com.teoe.map.checkpoint;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Lo {@link CheckpointStore} della sessione corrente. Si apre al JOIN (nella cartella dello storage della sessione,
 * {@code .minecraft/teoe_map/<worldId>}) e si lascia al DISCONNECT; le scritture già accodate sul thread di IO
 * terminano comunque (FIFO, e alla chiusura del client il thread di IO attende i task accodati).
 * <p>
 * Solo main/render thread.
 */
public final class Checkpoints {
	private static @Nullable CheckpointStore store;
	/** Chi vuole sapere quando si apre lo store di una sessione (WP-49: l'API pubblica vi aggancia i suoi listener). */
	private static final List<Consumer<CheckpointStore>> OPEN_LISTENERS = new CopyOnWriteArrayList<>();

	private Checkpoints() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@link SessionManager#init()}. */
	public static void init() {
		// Registrato dopo SessionManager: al JOIN la sessione è già aperta.
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(Checkpoints::current));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> store = null));
	}

	/**
	 * Lo store del mondo della sessione corrente, aperto (e caricato in modo asincrono) al primo uso dopo il JOIN;
	 * {@code null} senza sessione.
	 */
	public static @Nullable CheckpointStore current() {
		MapSession session = MapSession.current().orElse(null);
		if (session == null) {
			return null;
		}
		CheckpointStore s = store;
		if (s == null || !s.worldId().equals(session.worldId())) {
			CheckpointStore opened = CheckpointStore.open(session.worldId(), session.storage().root(),
					SessionManager.io(), Minecraft.getInstance());
			opened.loaded().thenRun(() -> TeoeMapClient.LOGGER.info("Checkpoint di {}: {}", opened.worldId().id(),
					opened.all().size()));
			store = opened;
			s = opened;
			for (Consumer<CheckpointStore> l : OPEN_LISTENERS) {
				try {
					l.accept(opened);
				} catch (RuntimeException e) {
					TeoeMapClient.LOGGER.error("Errore in un listener dell'apertura dei checkpoint", e);
				}
			}
		}
		return s;
	}

	/**
	 * {@code listener} si chiama sul main thread ogni volta che si apre lo store di una sessione, prima che il
	 * caricamento finisca (WP-49).
	 */
	public static void addOpenListener(Consumer<CheckpointStore> listener) {
		OPEN_LISTENERS.add(Objects.requireNonNull(listener, "listener"));
	}
}
