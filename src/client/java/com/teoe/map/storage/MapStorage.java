package com.teoe.map.storage;

import com.teoe.map.core.DimKey;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Storage di un mondo: {@code root = .minecraft/teoe_map/<worldId>}, una cartella per dimensione (SPEC §5.2).
 * Thread-safe. L'{@link IoExecutor} è condiviso e non viene chiuso da qui.
 */
public final class MapStorage implements AutoCloseable {
	private final Path root;
	private final IoExecutor io;
	private final StorageOptions options;
	private final Map<DimKey, TileStore> dims = new ConcurrentHashMap<>();
	private volatile CompletableFuture<Void> closeFuture;

	public MapStorage(Path root, IoExecutor io) {
		this(root, io, StorageOptions.DEFAULT);
	}

	public MapStorage(Path root, IoExecutor io, StorageOptions options) {
		this.root = root;
		this.io = io;
		this.options = options;
	}

	public Path root() {
		return root;
	}

	/** Lo store della dimensione, aperto in modo lazy (la lettura dell'indice avviene sul thread di IO). */
	public DimensionStore dimension(DimKey dim) {
		if (closeFuture != null) {
			throw new IllegalStateException("MapStorage chiuso");
		}
		return dims.computeIfAbsent(dim, d -> new TileStore(root.resolve(d.folderName()), d, io, options));
	}

	/** Le dimensioni il cui store è aperto (WP-114: le custom si conoscono solo così, la cartella non ha l'id). */
	public Set<DimKey> openDimensions() {
		return Set.copyOf(dims.keySet());
	}

	/**
	 * Cancella i dati di una dimensione (WP12, {@code /teoemap wipe}): chiude il suo store (con il flush finale), poi
	 * sul thread di IO cancella la sua cartella. I file fuori dalla cartella della dimensione (es.
	 * {@code checkpoints.json}) non si toccano. La prossima {@link #dimension} riparte da uno store vuoto: la sua lettura
	 * dell'indice è accodata dopo la cancellazione (thread di IO FIFO). Chi tiene il vecchio store riceve
	 * {@link IllegalStateException} ai report.
	 *
	 * @return si completa quando la cartella è stata cancellata
	 */
	public CompletableFuture<Void> wipe(DimKey dim) {
		Path dir = root.resolve(dim.folderName());
		CompletableFuture<Void> closed;
		synchronized (this) {
			if (closeFuture != null) {
				throw new IllegalStateException("MapStorage chiuso");
			}
			TileStore old = dims.remove(dim);
			closed = old != null ? old.closeAsync() : CompletableFuture.completedFuture(null);
		}
		// Accodata dopo il flush finale del vecchio store: si cancella anche ciò che ha appena scritto.
		CompletableFuture<Void> deleted = io.run(() -> AtomicFiles.deleteRecursively(dir));
		return closed.handle((v, e) -> null).thenCompose(v -> deleted);
	}

	public CompletableFuture<Void> flushAll() {
		return CompletableFuture.allOf(dims.values().stream().map(TileStore::flush).toArray(CompletableFuture[]::new));
	}

	/** Flush finale e chiusura di tutte le dimensioni; il future si completa quando i dati sono su disco. */
	public synchronized CompletableFuture<Void> closeAsync() {
		if (closeFuture == null) {
			closeFuture = CompletableFuture.allOf(dims.values().stream().map(TileStore::closeAsync).toArray(CompletableFuture[]::new));
		}
		return closeFuture;
	}

	/** Equivale a {@link #closeAsync()} senza attendere. */
	@Override
	public void close() {
		closeAsync();
	}
}
