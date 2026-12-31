package com.teoe.map.stats;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.DimKey;
import com.teoe.map.elytra.ElytraPilot;
import com.teoe.map.nav.NavQueue;
import com.teoe.map.nav.NavQueues;
import com.teoe.map.nav.NavTask;
import com.teoe.map.nav.Navigation;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.session.MapSession;
import com.teoe.map.session.SessionManager;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.Event;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.Identifier;

import org.jetbrains.annotations.Nullable;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Le statistiche del mondo della sessione corrente (WP-157): collega gioco e navigazione a {@link WorldStats},
 * {@link FlightStats} e {@link ChunkCounter}, e apre {@link WorldStatsStore} al JOIN come {@code pin.Pins}.
 * <p>
 * Chi avvisa: {@link Navigation} a ogni tick prima di follower e runner ({@link #navigationTick}), così il tick in cui si
 * arriva all'ultimo goal conta ancora, e a ogni goal raggiunto ({@link #goalReached}); le code per i punti accodati
 * ({@link NavQueues#addTaskAddedListener}); {@link ElytraPilot} per i setback.
 * <p>
 * I contatori si scrivono al massimo ogni {@link WorldStatsStore#WRITE_INTERVAL}, al cambio di dimensione e all'uscita. Al
 * DISCONNECT la scrittura parte dal thread di rete, perché il task accodato sul main thread può essere scartato mentre il
 * mondo si chiude; alla chiusura del client parte prima che {@code SessionManager} chiuda il thread di IO. Negli stessi
 * momenti si salvano i conteggi dei chunk ({@link ChunkCounter#save}).
 * <p>
 * Solo main thread.
 */
public final class Stats {
	private static final Identifier STOPPING_PHASE = Identifier.fromNamespaceAndPath(TeoeMapClient.MOD_ID, "stats");
	/** Il thread che conta i chunk, un lavoro alla volta. */
	private static final Executor COUNT_THREAD = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "teoe-map-stats");
		t.setDaemon(true);
		t.setPriority(Thread.MIN_PRIORITY);
		return t;
	});
	private static final FlightStats FLIGHT = new FlightStats();

	private static volatile @Nullable WorldStatsStore store;
	private static @Nullable MapSession session;
	private static volatile @Nullable ChunkCounter chunks;
	private static @Nullable DimKey lastDim;

	private Stats() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@link SessionManager}, {@link Navigation} e il pilota. */
	public static void init() {
		Navigation.addOpenListener(queues -> queues.queues().addTaskAddedListener(Stats::taskAdded));
		ElytraPilot.setSetbackListener(Stats::setback);
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(Stats::current));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			WorldStatsStore s = store;
			if (s != null) {
				s.flushNow();
			}
			ChunkCounter c = chunks;
			if (c != null) {
				c.save();
			}
			client.execute(Stats::closeIfStale);
		});
		ClientTickEvents.END_CLIENT_TICK.register(client -> tick());
		ClientLifecycleEvents.CLIENT_STOPPING.addPhaseOrdering(STOPPING_PHASE, Event.DEFAULT_PHASE);
		ClientLifecycleEvents.CLIENT_STOPPING.register(STOPPING_PHASE, client -> {
			WorldStatsStore s = store;
			if (s != null) {
				s.release();
			}
			ChunkCounter c = chunks;
			if (c != null) {
				c.save();
			}
		});
	}

	/** Lo store della sessione corrente, aperto al primo uso; {@code null} senza sessione. */
	static @Nullable WorldStatsStore current() {
		MapSession now = MapSession.current().orElse(null);
		if (now == null) {
			return null;
		}
		WorldStatsStore s = store;
		if (s == null || session != now) {
			close();
			s = WorldStatsStore.open(now.worldId(), now.storage().root(), SessionManager.io(), Minecraft.getInstance());
			store = s;
			session = now;
			chunks = new ChunkCounter(now.storage(), SessionManager.io(), now::blocks,
					() -> MapSession.current().orElse(null) != now, COUNT_THREAD);
		}
		return s;
	}

	/** La schermata del mondo corrente, con il conteggio dei chunk avviato; {@code null} senza sessione. */
	public static @Nullable StatsScreen openScreen() {
		WorldStatsStore s = current();
		MapSession now = session;
		ChunkCounter counter = chunks;
		if (s == null || now == null || counter == null) {
			return null;
		}
		counter.refresh(now.serverDimensions());
		return new StatsScreen(s, counter);
	}

	// ------------------------------------------------------------------ dalla navigazione

	/**
	 * Un tick della navigazione, prima di follower e runner.
	 *
	 * @param levelChanged {@code true} al primo tick di un {@code ClientLevel} nuovo, anche nella stessa dimensione
	 */
	public static void navigationTick(NavQueues queues, DimKey dim, LocalPlayer player, boolean levelChanged) {
		WorldStatsStore s = current();
		if (s == null) {
			return;
		}
		if (levelChanged) {
			FLIGHT.interrupt();
		}
		FLIGHT.tick(s.stats(), dim, player.getX(), player.getZ(), leg(queues, dim),
				ElytraPilot.get().isGliding(player), System.nanoTime() / 1_000_000);
	}

	/** L'azione che si sta eseguendo in {@code dim}; {@code null} in pausa, senza goal o in una dimensione senza coda. */
	static FlightStats.@Nullable Leg leg(NavQueues queues, DimKey dim) {
		NavQueue queue = queues.get(dim);
		NavTask head = queue == null || !queues.isRunning() ? null : queue.head();
		return head == null ? null
				: new FlightStats.Leg(head.mode() == NavTask.Mode.ELYTRA, TrailFollower.isFollow(head));
	}

	/** La navigazione non può lavorare (fuori dal mondo, code in caricamento): il volo in corso finisce. */
	public static void navigationIdle() {
		FLIGHT.interrupt();
	}

	/** Un goal di {@code task} raggiunto. */
	public static void goalReached(NavTask task) {
		WorldStatsStore s = current();
		if (s != null) {
			s.stats().goalReached(TrailFollower.isFollow(task));
		}
	}

	private static void taskAdded(NavTask task) {
		WorldStatsStore s = current();
		if (s != null) {
			s.stats().goalsAdded(task.remainingGoals(), TrailFollower.isFollow(task));
		}
	}

	/**
	 * Un setback del server col giocatore in volo: conta se vola il pilota della mod, o se all'ultimo tick si volava con la
	 * modalità {@code ELYTRA} (il motore Baritone).
	 */
	private static void setback(boolean modPilot) {
		WorldStatsStore s = current();
		if (s != null && (modPilot || FLIGHT.pilotFlying())) {
			s.stats().setback();
		}
	}

	// ------------------------------------------------------------------ sessione

	private static void tick() {
		WorldStatsStore s = store;
		MapSession now = session;
		if (s == null || now == null) {
			return;
		}
		DimKey dim = now.activeDim();
		if (lastDim != null && dim != null && !dim.equals(lastDim)) {
			s.flushNow();
		}
		lastDim = dim;
		s.tick();
	}

	private static void closeIfStale() {
		if (session != null && MapSession.current().orElse(null) != session) {
			close();
		}
	}

	private static void close() {
		WorldStatsStore s = store;
		if (s != null) {
			s.release();
		}
		ChunkCounter c = chunks;
		if (c != null) {
			c.save();
		}
		store = null;
		session = null;
		chunks = null;
		lastDim = null;
		FLIGHT.interrupt();
	}
}
