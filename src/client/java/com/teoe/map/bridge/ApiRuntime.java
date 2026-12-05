package com.teoe.map.bridge;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.api.SessionInfo;
import com.teoe.map.checkpoint.CheckpointStore;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavQueueStore;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.pin.PinStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Lo stato dell'API pubblica condiviso da tutte le mod (WP-49): le dipendenze ({@link Host}), i listener di checkpoint,
 * pin, code e sessione, le scansioni delle trail in corso e la sessione per cui sono già stati emessi gli eventi. In gioco
 * ce n'è uno ({@link GameHost}); nei test uno per test, con un {@link Host} finto.
 */
final class ApiRuntime {
	/**
	 * Quello che serve all'API dalla mod e da Minecraft. In gioco {@link GameHost}; nei test un finto.
	 */
	interface Host {
		/** {@code true} sul main thread del client. */
		boolean isMainThread();

		/** La sessione corrente; {@code null} fuori da un mondo. Qualsiasi thread. */
		@Nullable SessionInfo session();

		/** Lo store dei checkpoint della sessione; {@code null} senza sessione. Qualsiasi thread (dal main lo apre). */
		@Nullable CheckpointStore checkpoints();

		/** Lo store dei pin della sessione (WP-80); {@code null} senza sessione. Qualsiasi thread (dal main lo apre). */
		@Nullable PinStore pins();

		/** Lo store delle code della sessione; {@code null} senza sessione. Qualsiasi thread (dal main lo apre). */
		@Nullable NavQueueStore navigation();

		/** I dati della mappa della sessione; {@code null} senza sessione. Qualsiasi thread. */
		@Nullable MapStorage storage();

		/** Il thread di IO; {@code null} prima dell'inizializzazione. */
		@Nullable IoExecutor io();

		/** Esegue sul main thread (in gioco {@code Minecraft::execute}). */
		Executor mainThread();

		/** La dimensione del giocatore; {@code null} senza giocatore. Main thread. */
		@Nullable DimKey playerDim();

		/** La posizione del giocatore; {@code null} senza giocatore. Main thread. */
		@Nullable BlockXZ playerPos();

		/** {@code Navigation.tryStartFollow(null)}: {@code null} senza sessione o giocatore. Main thread. */
		TrailFollower.@Nullable Start startFollow();

		/**
		 * {@code NavActions.scanNetherTrails} con il planner che parte da {@code start} (blocchi dell'Overworld):
		 * {@code false} senza sessione. Main thread.
		 */
		boolean scanNetherTrails(ChunkRect netherRect, BlockXZ start, CompletableFuture<UUID> result);

		/** Millisecondi epoch, per {@code createdAt}. */
		long currentTimeMillis();
	}

	final Host host;
	final ListenerList<Runnable> checkpointChanges = new ListenerList<>("checkpoints.onChange");
	final ListenerList<Runnable> pinChanges = new ListenerList<>("pins.onChange");
	final ListenerList<Runnable> navigationChanges = new ListenerList<>("navigation.onChange");
	final ListenerList<Consumer<SessionInfo>> sessionStarts = new ListenerList<>("onSessionStart");
	final ListenerList<Consumer<SessionInfo>> sessionEnds = new ListenerList<>("onSessionEnd");
	/** Le scansioni delle trail chieste dall'API e non ancora finite: a fine sessione falliscono. */
	private final Set<CompletableFuture<UUID>> pendingScans = ConcurrentHashMap.newKeySet();

	// Solo main thread: la sessione per cui è stato emesso onSessionStart.
	private @Nullable Object activeSession;
	private @Nullable SessionInfo activeInfo;

	ApiRuntime(Host host) {
		this.host = Objects.requireNonNull(host, "host");
	}

	/** Lancia {@link IllegalStateException} fuori dal main thread. */
	void requireMainThread() {
		if (!host.isMainThread()) {
			throw new IllegalStateException("Le modifiche dell'API di tEoE Map si fanno solo dal main thread del client");
		}
	}

	/** Lo store dei checkpoint della sessione dal main thread, oppure {@link IllegalStateException}. */
	CheckpointStore requireCheckpoints() {
		requireMainThread();
		CheckpointStore s = host.checkpoints();
		if (s == null) {
			throw noSession();
		}
		return s;
	}

	/** Lo store dei pin della sessione dal main thread, oppure {@link IllegalStateException} (WP-80). */
	PinStore requirePins() {
		requireMainThread();
		PinStore s = host.pins();
		if (s == null) {
			throw noSession();
		}
		return s;
	}

	/** Lo store delle code della sessione dal main thread, oppure {@link IllegalStateException}. */
	NavQueueStore requireNavigation() {
		requireMainThread();
		NavQueueStore s = host.navigation();
		if (s == null) {
			throw noSession();
		}
		return s;
	}

	static IllegalStateException noSession() {
		return new IllegalStateException("Nessuna sessione di tEoE Map: entra in un mondo");
	}

	/** Una scansione delle trail dell'API: fallisce se la sessione finisce prima. */
	void trackScan(CompletableFuture<UUID> scan) {
		pendingScans.add(scan);
		scan.whenComplete((id, e) -> pendingScans.remove(scan));
	}

	/**
	 * Main thread: allinea gli eventi di sessione alla sessione {@code session} (l'oggetto della sessione interna, o
	 * {@code null}): se è cambiata emette {@code onSessionEnd} della precedente (e fa fallire le sue scansioni in corso),
	 * poi {@code onSessionStart} della nuova. Chiamato al JOIN, al DISCONNECT e a ogni tick: un evento accodato e perso
	 * durante la disconnessione si recupera al tick dopo.
	 */
	void syncSession(@Nullable Object session, @Nullable SessionInfo info) {
		if (session == activeSession) {
			return;
		}
		if (activeSession != null) {
			SessionInfo ended = Objects.requireNonNull(activeInfo);
			activeSession = null;
			activeInfo = null;
			for (CompletableFuture<UUID> scan : pendingScans) {
				scan.completeExceptionally(new IllegalStateException("Sessione finita prima della scansione"));
			}
			TeoeMapClient.LOGGER.debug("API: fine della sessione {}", ended.worldId());
			sessionEnds.dispatch(l -> l.accept(ended));
		}
		if (session != null && info != null) {
			activeSession = session;
			activeInfo = info;
			TeoeMapClient.LOGGER.debug("API: inizio della sessione {}", info.worldId());
			sessionStarts.dispatch(l -> l.accept(info));
		}
	}
}
