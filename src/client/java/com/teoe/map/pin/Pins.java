package com.teoe.map.pin;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.Event;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Il {@link PinStore} della sessione corrente (WP-79), come {@link com.teoe.map.checkpoint.Checkpoints}: si apre al
 * JOIN (nella cartella dello storage della sessione) e si lascia al DISCONNECT.
 * <p>
 * <b>Scritture raggruppate:</b> a ogni {@code END_CLIENT_TICK} {@link PinStore#tick()} avvia la scrittura in sospeso
 * dopo {@link PinStore#WRITE_DELAY} dall'ultima modifica. Al DISCONNECT (che arriva dal thread di rete) la scrittura in
 * sospeso parte subito ({@link PinStore#flushNow()}, thread-safe), poi sul main thread lo store si lascia
 * ({@link PinStore#release()}). Alla chiusura del client ({@code CLIENT_STOPPING}) la scrittura in sospeso parte in una
 * fase che precede quella di default, quindi prima che {@code SessionManager} chiuda il thread di IO (che attende i
 * task già accodati).
 * <p>
 * {@link #current()} solo dal main/render thread.
 */
public final class Pins {
	/** La fase di {@code CLIENT_STOPPING} che scrive i pin prima della chiusura del thread di IO. */
	private static final Identifier STOPPING_PHASE = Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "pins");
	private static volatile @Nullable PinStore store;
	/** Chi vuole sapere quando si apre lo store di una sessione (WP-80: l'API pubblica vi aggancia i suoi listener). */
	private static final List<Consumer<PinStore>> OPEN_LISTENERS = new CopyOnWriteArrayList<>();

	private Pins() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@code Checkpoints.init()}. */
	public static void init() {
		// Registrato dopo SessionManager: al JOIN la sessione è già aperta.
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(Pins::current));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			PinStore s = store;
			if (s != null) {
				s.flushNow(); // subito: il task accodato qui sotto può essere scartato mentre il mondo si chiude
			}
			client.execute(Pins::releaseCurrent);
		});
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			PinStore s = store;
			if (s != null) {
				s.tick();
			}
		});
		ClientLifecycleEvents.CLIENT_STOPPING.addPhaseOrdering(STOPPING_PHASE, Event.DEFAULT_PHASE);
		ClientLifecycleEvents.CLIENT_STOPPING.register(STOPPING_PHASE, client -> {
			PinStore s = store;
			if (s != null) {
				s.release();
			}
		});
	}

	/**
	 * Lo store del mondo della sessione corrente, aperto (e caricato in modo asincrono) al primo uso dopo il JOIN;
	 * {@code null} senza sessione.
	 */
	public static @Nullable PinStore current() {
		MapSession session = MapSession.current().orElse(null);
		if (session == null) {
			return null;
		}
		PinStore s = store;
		if (s == null || !s.worldId().equals(session.worldId())) {
			if (s != null) {
				s.release();
			}
			PinStore opened = PinStore.open(session.worldId(), session.storage().root(), SessionManager.io(),
					Minecraft.getInstance());
			opened.loaded().thenRun(() -> TeoeMapClient.LOGGER.info("Pin di {}: {}", opened.worldId().id(),
					opened.all().size()));
			store = opened;
			s = opened;
			for (Consumer<PinStore> l : OPEN_LISTENERS) {
				try {
					l.accept(opened);
				} catch (RuntimeException e) {
					TeoeMapClient.LOGGER.error("Errore in un listener dell'apertura dei pin", e);
				}
			}
		}
		return s;
	}

	/**
	 * {@code listener} si chiama sul main thread ogni volta che si apre lo store di una sessione, prima che il
	 * caricamento finisca (WP-80, come {@code Checkpoints.addOpenListener}).
	 */
	public static void addOpenListener(Consumer<PinStore> listener) {
		OPEN_LISTENERS.add(Objects.requireNonNull(listener, "listener"));
	}

	private static void releaseCurrent() {
		PinStore s = store;
		if (s != null) {
			s.release();
		}
		store = null;
	}
}
