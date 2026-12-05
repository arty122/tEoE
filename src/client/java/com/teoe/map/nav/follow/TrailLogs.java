package com.teoe.map.nav.follow;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.storage.IoExecutor;

import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * I registri cronologici dei chunk di una sessione (WP-47): uno per Overworld, Nether ed End ({@link #tracks}; l'End
 * dal WP-92), con il loro file {@code <dimFolder>/trail-log.bin} ({@link TrailLogFile}, stesso formato per tutte e
 * tre). Li possiede la {@code MapSession}, che li alimenta a ogni classificazione iniziale, li salva agli stessi momenti
 * del flush dei tile e li carica al JOIN.
 * <p>
 * <b>Thread:</b> {@link #add}, {@link #log}, {@link #isLoaded}, {@link #load} e {@link #wipe} dal main thread; il
 * caricamento legge sul thread di IO e applica il risultato con {@code mainThread}. {@link #flush} prende la
 * fotografia delle code sotto il lock (si può chiamare anche dal thread di rete del DISCONNECT) e scrive sul thread di
 * IO, solo per i registri cambiati dall'ultima scrittura.
 */
public final class TrailLogs {
	/** Le dimensioni con un registro, nell'ordine di caricamento e scrittura (WP-92: anche l'End). */
	private static final List<DimKey> DIMS = List.of(DimKey.OVERWORLD, DimKey.NETHER, DimKey.END);

	private final Path root;
	private final IoExecutor io;
	private final Executor mainThread;
	private final Map<DimKey, Entry> logs = new LinkedHashMap<>();
	private volatile boolean closed;

	/**
	 * @param root       la cartella del mondo ({@code MapStorage.root()})
	 * @param capacity   le voci per stato di ogni registro ({@code navFollowLogSize}, letto al JOIN)
	 * @param mainThread dove si applica il risultato della lettura (in gioco {@code Minecraft::execute})
	 */
	public TrailLogs(Path root, IoExecutor io, int capacity, Executor mainThread) {
		this.root = root;
		this.io = io;
		this.mainThread = mainThread;
		for (DimKey dim : DIMS) {
			logs.put(dim, new Entry(new TrailChunkLog(capacity)));
		}
	}

	/** {@code true} per le dimensioni con un registro: Overworld, Nether ed End (WP-92); le dimensioni custom no. */
	public static boolean tracks(@Nullable DimKey dim) {
		return dim != null && DIMS.contains(dim);
	}

	/** Il file del registro di {@code dim}. */
	public Path file(DimKey dim) {
		return TrailLogFile.in(root.resolve(dim.folderName()));
	}

	/** Il registro di {@code dim}; {@code null} per una dimensione senza registro. Main thread. */
	public @Nullable TrailChunkLog log(@Nullable DimKey dim) {
		Entry e = dim == null ? null : logs.get(dim);
		return e == null ? null : e.log;
	}

	/** {@code true} se il file del registro di {@code dim} è stato letto (o mancava). Main thread. */
	public boolean isLoaded(@Nullable DimKey dim) {
		Entry e = dim == null ? null : logs.get(dim);
		return e != null && e.loaded;
	}

	/** L'arrivo di un chunk classificato: entra nel registro della sua dimensione, se ne ha uno. Main thread. */
	public void add(DimKey dim, int cx, int cz, CellState state) {
		Entry e = logs.get(dim);
		if (e != null) {
			synchronized (this) {
				e.log.add(state, cx, cz);
			}
		}
	}

	/**
	 * Avvia la lettura dei file (JOIN): sul thread di IO, poi sul main thread prima le voci del file e dopo quelle
	 * arrivate nel frattempo ({@link TrailChunkLog#restore}). File mancante o illeggibile → registro com'è.
	 *
	 * @return si completa quando tutti i registri sono caricati
	 */
	public CompletableFuture<Void> load() {
		List<CompletableFuture<Void>> all = new ArrayList<>();
		for (Map.Entry<DimKey, Entry> me : logs.entrySet()) {
			DimKey dim = me.getKey();
			Entry e = me.getValue();
			Path file = file(dim);
			CompletableFuture<Void> done = new CompletableFuture<>();
			io.submit(() -> TrailLogFile.read(file)).whenComplete((data, err) -> mainThread.execute(() -> {
				try {
					if (closed) {
						return;
					}
					if (err != null) {
						TeoeMapClient.LOGGER.warn("Registro della trail di {} non letto", dim.id(), err);
					} else if (data != null) {
						synchronized (this) {
							e.log.restore(data);
							// Il file contiene già le voci lette: si riscrive solo se ne arrivano altre.
							e.written = e.log.size() == sizeOf(data) ? e.log.changes() : e.written;
						}
					}
					e.loaded = true;
					TeoeMapClient.LOGGER.info("Registro della trail di {}: NEW {}, OLD {}, OLD_GEN {}", dim.id(),
							e.log.size(CellState.NEW), e.log.size(CellState.OLD), e.log.size(CellState.OLD_GEN));
				} finally {
					done.complete(null);
				}
			}));
			all.add(done);
		}
		return CompletableFuture.allOf(all.toArray(CompletableFuture[]::new));
	}

	/**
	 * Scrive i registri cambiati dall'ultima scrittura (fotografia sotto il lock, scrittura sul thread di IO). Un
	 * registro non ancora caricato non si scrive: sovrascriverebbe il file con le sole voci della sessione.
	 */
	public CompletableFuture<Void> flush() {
		List<CompletableFuture<Void>> all = new ArrayList<>();
		for (Map.Entry<DimKey, Entry> me : logs.entrySet()) {
			Entry e = me.getValue();
			TrailChunkLog.Snapshot snapshot;
			synchronized (this) {
				if (!e.loaded || e.log.changes() == e.written) {
					continue;
				}
				e.written = e.log.changes();
				snapshot = e.log.snapshot();
			}
			Path file = file(me.getKey());
			all.add(io.run(() -> TrailLogFile.write(file, snapshot)).exceptionally(t -> {
				TeoeMapClient.LOGGER.error("Registro della trail non scritto: {}", file, t);
				return null;
			}));
		}
		return CompletableFuture.allOf(all.toArray(CompletableFuture[]::new));
	}

	/**
	 * {@code /teoemap wipe} della dimensione: il registro si svuota; il file sparisce con la cartella della dimensione
	 * ({@code MapStorage.wipe}), quindi non si riscrive finché non arrivano voci nuove. Main thread.
	 */
	public void wipe(DimKey dim) {
		Entry e = logs.get(dim);
		if (e != null) {
			synchronized (this) {
				e.log.clear();
				e.written = e.log.changes();
			}
		}
	}

	/** Fine della sessione: le letture in corso non si applicano più. Il flush finale lo chiede chi chiude. */
	public void close() {
		closed = true;
	}

	private static int sizeOf(TrailChunkLog.Snapshot data) {
		int n = 0;
		for (long[] a : data.entries()) {
			n += a.length;
		}
		return n;
	}

	private static final class Entry {
		final TrailChunkLog log;
		/** Il valore di {@link TrailChunkLog#changes()} all'ultima scrittura (o lettura) del file. */
		long written;
		volatile boolean loaded;

		Entry(TrailChunkLog log) {
			this.log = log;
			this.written = log.changes();
		}
	}
}
