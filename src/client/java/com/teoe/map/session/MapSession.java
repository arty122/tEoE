package com.teoe.map.session;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.blocks.BlockStore;
import com.teoe.map.bridge.ChunkEvents;
import com.teoe.map.classify.ClassificationSink;
import com.teoe.map.classify.ClassifyContext;
import com.teoe.map.compat.Chunks;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.link.WorldLinkStore;
import com.teoe.map.nav.follow.TrailLogs;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.MapStorage;
import com.teoe.map.style.DiscoveryLog;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.LongConsumer;

/**
 * Sessione di gioco su un mondo (SPEC §6): dal JOIN al DISCONNECT. Ne esiste al massimo una, {@link #current()}.
 * <p>
 * Lo storage tiene aperte tutte le dimensioni con dati; {@link #activeDim()} è quella del {@code ClientLevel} attuale.
 * <p>
 * <b>Finestra degli upgrade tardivi</b> (SPEC §4.3): la sessione tiene l'insieme dei chunk caricati nel level attuale
 * (dall'arrivo del pacchetto del chunk fino al suo {@code CHUNK_UNLOAD}). Al cambio di level Fabric non emette
 * {@code CHUNK_UNLOAD}, quindi la sessione scarica da sé tutte le posizioni del level precedente. Una classificazione
 * iniziale che arriva quando il chunk non è più caricato (per esempio dal worker, in ritardo) non rende la posizione
 * upgradeable.
 * <p>
 * <b>Old chunk caricati da poco</b> (WP-26, GUIDE §5.2): nel Nether la sessione ricorda per ogni chunk classificato
 * OLD (ancora caricato) l'istante della classificazione e i segnali dei fluidi ricevuti ({@link SoftOldWindow}); il
 * chunk diventa {@code SOFT_OLD} quando riceve almeno {@link SoftOldWindow#MIN_SIGNALS} segnali entro 3 s
 * ({@link SoftOldWindow#WINDOW_NANOS}, WP-29). Dal WP-45 il segnale è sempre attivo e la soglia è una costante.
 * <p>
 * <b>Registro cronologico dei chunk</b> (WP-47, {@link TrailLogs}): ogni classificazione iniziale in Overworld, nel
 * Nether e (WP-92) nell'End entra nel registro della sua dimensione con lo stato del classificatore, anche quando il
 * tile ha già la cella (nei tile vince la prima classificazione, ma l'arrivo c'è). Il registro si salva con i tile
 * (flush periodico, cambio di dimensione, chiusura) e si carica al JOIN ({@link #startTrailLogs()}).
 * <p>
 * <b>Eventi dell'API pubblica</b> (WP-49, {@link ChunkEvents}): ogni classificazione iniziale (dopo
 * {@code reportInitial} e il registro, con l'esito del classificatore e se ha scritto la cella) e ogni upgrade tardivo
 * riuscito, sul main thread.
 * <p>
 * <b>Condivisione tra istanze</b> (WP-117, {@link LinkBinding}): ogni classificazione iniziale che
 * {@code reportInitial} scrive e ogni {@code SOFT_OLD} riuscito vanno alle altre istanze della stanza; le celle remote
 * entrano dallo store della condivisione ({@link #linkStore()}) e non passano dal sink.
 * <p>
 * <b>Thread:</b> lo stato dei chunk caricati si tocca solo dal main thread; il sink riaccoda sul main thread i report
 * che arrivano da altri thread. {@link #current()} e le chiusure sono thread-safe.
 */
public final class MapSession {
	private static volatile MapSession current;

	private final WorldId worldId;
	private final MapStorage storage;
	private final Executor worker;
	private final ClassificationSink sink = new Sink();
	private final TrailLogs trailLogs;
	/** I blocchi mappati (WP-127), solo delle dimensioni chieste. */
	private final Map<DimKey, BlockStore> blockStores = new ConcurrentHashMap<>();
	private volatile DimKey activeDim;
	private volatile boolean closed;

	// Solo main thread.
	private ClientLevel trackedLevel;
	private ClassifyContext trackedContext;
	private final LongOpenHashSet loaded = new LongOpenHashSet();
	private final SoftOldWindow softOldWindow = new SoftOldWindow();
	private long lastFlushNanos = System.nanoTime();
	/** La condivisione tra istanze su questo storage (WP-117): una sola, creata alla prima richiesta. */
	private WorldLinkStore linkStore;
	/** Le dimensioni dichiarate dal server al login (WP-136), per {@link #linkStore} e per i nomi nelle statistiche. */
	private Set<DimKey> serverDimensions = Set.of();

	MapSession(WorldId worldId, MapStorage storage, Executor worker, TrailLogs trailLogs) {
		this.worldId = worldId;
		this.storage = storage;
		this.worker = worker;
		this.trailLogs = trailLogs;
	}

	public static Optional<MapSession> current() {
		return Optional.ofNullable(current);
	}

	public WorldId worldId() {
		return worldId;
	}

	public MapStorage storage() {
		return storage;
	}

	/** I registri cronologici dei chunk di Overworld, Nether ed End (WP-47, End dal WP-92). Main thread. */
	public TrailLogs trailLogs() {
		return trailLogs;
	}

	/**
	 * Main thread: lo store della condivisione tra istanze su questo storage (WP-117, {@link LinkBinding}). Uno solo per
	 * sessione: il suo listener dei digest resta sugli store delle dimensioni finché questi vivono (WP-114).
	 */
	WorldLinkStore linkStore() {
		if (linkStore == null) {
			linkStore = new WorldLinkStore(storage, SessionManager.io());
			linkStore.setServerDimensions(serverDimensions);
		}
		return linkStore;
	}

	/**
	 * Main thread, a ogni login (anche il secondo sulla stessa connessione): le dimensioni che il server dichiara. Dalla
	 * condivisione tra istanze si accettano solo queste e le vanilla (WP-136).
	 */
	void setServerDimensions(Set<DimKey> dims) {
		serverDimensions = Set.copyOf(dims);
		if (linkStore != null) {
			linkStore.setServerDimensions(serverDimensions);
		}
	}

	/** Main thread: le dimensioni dichiarate dal server al login; vuoto prima. */
	public Set<DimKey> serverDimensions() {
		return serverDimensions;
	}

	/**
	 * I blocchi mappati di una dimensione (WP-127), aperti alla prima richiesta; salvati e chiusi con gli altri dati della
	 * sessione. Da qualsiasi thread.
	 */
	public BlockStore blocks(DimKey dim) {
		return blockStores.computeIfAbsent(dim,
				d -> new BlockStore(storage.root().resolve(d.folderName()), d, SessionManager.io()));
	}

	/**
	 * Main thread, subito prima di {@link MapStorage#wipe}: svuota i blocchi mappati della dimensione, che stanno nella
	 * cartella che il wipe cancella. Lo store resta lo stesso, con i suoi listener.
	 */
	public void wipeBlocks(DimKey dim) {
		BlockStore blocks = blockStores.get(dim);
		if (blocks != null) {
			blocks.clear().exceptionally(t -> {
				TeoeMapClient.LOGGER.error("Blocchi mappati di {} non cancellati", dim.id(), t);
				return null;
			});
		}
	}

	/** Main thread: le chiavi ({@link Chunks#asLong}) dei chunk caricati nel level attuale. */
	public void forEachLoaded(LongConsumer action) {
		loaded.forEach(action);
	}

	/** Main thread, al JOIN: avvia la lettura dei registri cronologici dal disco. */
	void startTrailLogs() {
		trailLogs.load().exceptionally(t -> {
			TeoeMapClient.LOGGER.error("Registri della trail non caricati per {}", worldId.id(), t);
			return null;
		});
	}

	/** Dimensione del level in cui si trova il giocatore; {@code null} solo prima del primo level. */
	public DimKey activeDim() {
		return activeDim;
	}

	// --- ciclo di vita (SessionManager) ---

	static void setCurrent(MapSession session) {
		current = session;
	}

	/** Toglie la sessione da {@link #current()} e avvia il flush finale; non blocca. Idempotente. */
	CompletableFuture<Void> close() {
		synchronized (MapSession.class) {
			if (current == this) {
				current = null;
			}
		}
		closed = true;
		CompletableFuture<Void> logs = trailLogs.flush();
		trailLogs.close();
		CompletableFuture<?> blocks = CompletableFuture.allOf(blockStores.values().stream().map(BlockStore::closeAsync)
				.toArray(CompletableFuture[]::new));
		return CompletableFuture.allOf(logs, blocks, storage.closeAsync());
	}

	/** Main thread. Ogni {@code intervalNanos} avvia un flush, senza attendere. */
	void tickFlush(long intervalNanos) {
		long now = System.nanoTime();
		if (now - lastFlushNanos >= intervalNanos) {
			flushNow();
		}
	}

	/** Main thread. Avvia un flush di tutte le dimensioni, senza attendere, e riparte il conteggio del periodico. */
	private void flushNow() {
		lastFlushNanos = System.nanoTime();
		trailLogs.flush();
		for (BlockStore blocks : blockStores.values()) {
			blocks.flush(); // gli errori li scrive nel log lo store, che riprova al flush dopo
		}
		storage.flushAll().exceptionally(t -> {
			TeoeMapClient.LOGGER.error("Flush fallito per {}", worldId.id(), t);
			return null;
		});
	}

	/**
	 * Main thread. Allinea la sessione al {@code ClientLevel} attuale: se è cambiato, le posizioni del level precedente
	 * escono da upgradeable e {@link #activeDim()} passa alla nuova dimensione. Gli store delle altre dimensioni restano
	 * aperti.
	 */
	void syncLevel(ClientLevel level) {
		if (level == null || level == trackedLevel || closed) {
			return;
		}
		if (trackedLevel != null && !loaded.isEmpty()) {
			DimensionStore store = storage.dimension(trackedContext.dim());
			for (LongIterator it = loaded.iterator(); it.hasNext(); ) {
				long pos = it.nextLong();
				store.onChunkUnload(ChunkPos.getX(pos), ChunkPos.getZ(pos));
			}
		}
		loaded.clear();
		softOldWindow.clear();
		DimKey dim = dimOf(level);
		trackedLevel = level;
		trackedContext = new Context(level, dim, worker, sink, storage);
		DimKey previous = activeDim;
		activeDim = dim;
		if (!dim.equals(previous)) {
			TeoeMapClient.LOGGER.info("Dimensione attiva: {}", dim.id());
			if (previous != null) {
				flushNow(); // SPEC §5.4: flush al cambio di dimensione
			}
		}
	}

	/** Main thread. Contesto per un pacchetto ricevuto da {@code level}. */
	ClassifyContext contextFor(ClientLevel level) {
		syncLevel(level);
		return trackedContext;
	}

	/** Main thread. Il chunk sta per essere inserito nel level attuale. */
	void onChunkData(int cx, int cz) {
		loaded.add(Chunks.asLong(cx, cz));
	}

	/** Main thread, da {@code ClientChunkEvents.CHUNK_UNLOAD}. */
	void onChunkUnload(ClientLevel level, int cx, int cz) {
		if (closed || level != trackedLevel) {
			return;
		}
		loaded.remove(Chunks.asLong(cx, cz));
		softOldWindow.remove(cx, cz);
		storage.dimension(trackedContext.dim()).onChunkUnload(cx, cz);
	}

	/** La dimensione di un level. */
	public static DimKey dimOf(ClientLevel level) {
		return dimOf(level.dimension());
	}

	static DimKey dimOf(ResourceKey<Level> dimension) {
		return new DimKey(dimension.identifier().toString());
	}

	private boolean isLoaded(DimKey dim, int cx, int cz) {
		return trackedContext != null && dim.equals(trackedContext.dim()) && loaded.contains(Chunks.asLong(cx, cz));
	}

	private boolean isLive() {
		return !closed && current == this;
	}

	/** {@code true} dopo {@link #close()}, da qualunque thread. */
	boolean isClosed() {
		return closed;
	}

	private record Context(ClientLevel level, DimKey dim, Executor worker, ClassificationSink sink, MapStorage storage)
			implements ClassifyContext {
		@Override
		public CellState stateAt(int cx, int cz) {
			return storage.dimension(dim).get(cx, cz);
		}
	}

	private final class Sink implements ClassificationSink {
		@Override
		public void initial(DimKey dim, int cx, int cz, CellState state) {
			if (state == CellState.EMPTY) {
				throw new IllegalArgumentException("Classificazione iniziale EMPTY per " + cx + ", " + cz);
			}
			onMainThread(() -> {
				DimensionStore store = storage.dimension(dim);
				boolean written = store.reportInitial(cx, cz, state);
				if (written) {
					LinkBinding.offerCell(dim, cx, cz, state); // WP-117: solo le classificazioni locali scritte
					DiscoveryLog.get().add(dim, cx, cz, state, System.nanoTime()); // WP-153: il chunk brilla
				}
				// WP-47: l'arrivo entra sempre nel registro (anche se il tile aveva già la cella).
				trailLogs.add(dim, cx, cz, state);
				if (!isLoaded(dim, cx, cz)) {
					// Il chunk è già stato scaricato (o il level è cambiato): fuori dalla finestra di SPEC §4.3.
					store.onChunkUnload(cx, cz);
				} else if (written && state == CellState.OLD && dim.isNether()) {
					softOldWindow.classified(cx, cz, System.nanoTime());
				}
				ChunkEvents.classified(dim, cx, cz, state, written); // WP-49
			});
		}

		@Override
		public void lateNew(DimKey dim, int cx, int cz) {
			onMainThread(() -> {
				DimensionStore store = storage.dimension(dim);
				CellState before = ChunkEvents.hasReclassifiedListeners() ? store.getIfLoaded(cx, cz) : null;
				if (store.reportLateNew(cx, cz)) {
					ChunkEvents.reclassified(dim, cx, cz, before == null ? CellState.EMPTY : before, CellState.NEW);
				}
			});
		}

		@Override
		public void softOld(DimKey dim, int cx, int cz) {
			onMainThread(() -> {
				if (!dim.isNether() || !isLoaded(dim, cx, cz)) {
					return;
				}
				if (softOldWindow.signal(cx, cz, System.nanoTime(), SoftOldWindow.MIN_SIGNALS)
						&& storage.dimension(dim).reportSoftOld(cx, cz)) {
					softOldWindow.remove(cx, cz); // un solo upgrade per chunk
					LinkBinding.offerCell(dim, cx, cz, CellState.SOFT_OLD); // WP-117
					ChunkEvents.reclassified(dim, cx, cz, CellState.OLD, CellState.SOFT_OLD); // WP-49
				}
			});
		}

		private void onMainThread(Runnable report) {
			Minecraft mc = Minecraft.getInstance();
			if (mc.isSameThread()) {
				apply(report);
			} else if (isLive()) {
				mc.execute(() -> apply(report));
			}
		}

		private void apply(Runnable report) {
			if (!isLive()) {
				return;
			}
			try {
				report.run();
			} catch (IllegalStateException e) {
				// Storage chiuso nel frattempo (disconnect da un altro thread): il report si scarta.
				TeoeMapClient.LOGGER.debug("Report scartato: storage chiuso", e);
			}
		}
	}
}
