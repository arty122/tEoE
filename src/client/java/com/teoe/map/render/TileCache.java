package com.teoe.map.render;

import com.teoe.map.core.Lod;
import com.teoe.map.core.TileKey;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.lod.LodPyramid;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.TileSnapshot;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Logica della cache dei tile (SPEC §7.2), separata dalla GPU: le texture sono handle opachi di tipo {@code H} creati
 * da un {@link Backend}. {@link TileTextureCache} la usa con le texture di Minecraft; i test con un backend finto.
 * <p>
 * <b>Due livelli LRU:</b> snapshot dallo storage (budget in byte) e texture (budget in numero; un tile vuoto non ha
 * texture e non conta). <b>Pipeline:</b> {@link #get} mancante → {@code store.loadTile} sul thread di IO (o lo snapshot
 * già nella cache dati) → conversione in pixel sull'executor dei tile → coda → {@link #tickUploads} crea o aggiorna la
 * texture, al massimo {@code uploadsPerFrame} per frame.
 * <p>
 * <b>Deduplica e annullamento:</b> al massimo un caricamento per chiave, dall'avvio fino all'upload o allo scarto, e
 * al massimo {@code maxInFlight} in tutto. Un caricamento non più richiesto da {@value #CANCEL_AFTER_FRAMES} frame
 * viene annullato: la conversione si salta e il risultato si scarta (lo snapshot entra comunque nella cache dati).
 * <p>
 * <b>Invalidazione:</b> il {@link com.teoe.map.storage.TileChangeListener} accoda la chiave; al {@code tickUploads}
 * successivo lo snapshot si toglie dalla cache dati e la texture diventa stale: resta visibile e la prossima
 * {@link #get} la ricarica. Un cambio di palette rende stale tutte le texture, non i dati.
 * <p>
 * <b>Aree nascoste</b> (WP-108, {@link #setHiddenMask}): la conversione rende trasparenti le celle nascoste della
 * {@link HiddenMask} della richiesta. Quando l'insieme cresce le texture dei tile toccati dalle aree nuove si scartano
 * subito (mai un frame con i chunk nascosti); quando cala diventano stale come per la palette.
 * <p>
 * <b>Thread:</b> tutti i metodi pubblici vanno chiamati dal render thread; solo il listener e la conversione girano
 * altrove e comunicano con code concorrenti.
 */
public final class TileCache<H> implements AutoCloseable {
	/** Frame senza richieste dopo i quali un caricamento viene annullato. */
	static final int CANCEL_AFTER_FRAMES = 3;
	private static final long EMPTY_SNAPSHOT_BYTES = 64;
	private static final long SNAPSHOT_OVERHEAD_BYTES = 64;

	/** Crea, aggiorna e rilascia le texture. Tutti i metodi sono chiamati dal render thread. */
	public interface Backend<H> {
		/** Nuova texture con i pixel ABGR ({@link TilePixels#COUNT} valori, da copiare: l'array viene riusato). */
		H create(TileKey key, int[] abgr);

		/** Sostituisce i pixel di una texture esistente. */
		void update(H handle, int[] abgr);

		void release(H handle);

		/** Una lettura dallo storage è fallita. */
		default void loadFailed(TileKey key, Throwable error) {
		}
	}

	private TileCacheOptions options;
	/** Opzioni nuove da applicare al prossimo {@link #tickUploads} (le espulsioni avvengono lì). */
	private TileCacheOptions pendingOptions;
	private final Executor converter;
	private final Backend<H> backend;
	private final H emptyValue;

	private final LruCache<Key, TileSnapshot> data;
	private final LruCache<Key, Entry<H>> textures;
	private final Map<Key, Request> inFlight = new HashMap<>();
	private final ArrayDeque<Done> pendingUploads = new ArrayDeque<>();
	private final Set<DimensionStore> listened = Collections.newSetFromMap(new WeakHashMap<>());

	// Scritti da altri thread.
	private final Set<Key> invalidated = ConcurrentHashMap.newKeySet();
	private final ConcurrentLinkedQueue<Done> completed = new ConcurrentLinkedQueue<>();
	private final ConcurrentLinkedQueue<int[]> buffers = new ConcurrentLinkedQueue<>();

	private ColorPalette palette;
	private int paletteGen;
	private HiddenMask hiddenMask = HiddenMask.EMPTY;
	private int maskGen;
	/** Cambia a ogni {@link #clear}: i risultati delle epoche precedenti si ignorano. */
	private int epoch;
	private long frame;
	private boolean closed;

	private int uploadsLastFrame;
	private long loads;
	private long uploads;
	private long discarded;
	private long errors;
	private long hits;
	private long misses;
	private long dataHits;

	/**
	 * @param converter  executor per la conversione in pixel (non il render thread)
	 * @param emptyValue handle restituito per i tile senza dati (nessuna texture: il renderer non disegna nulla)
	 */
	public TileCache(TileCacheOptions options, ColorPalette palette, Executor converter, Backend<H> backend,
			H emptyValue) {
		this.options = options;
		this.palette = Objects.requireNonNull(palette);
		this.converter = converter;
		this.backend = backend;
		this.emptyValue = emptyValue;
		this.data = new LruCache<>(options.dataBudgetBytes(), TileCache::weightOf, (k, s) -> {
		});
		this.textures = new LruCache<>(options.textureBudget(), e -> e.handle == null ? 0 : 1, (k, e) -> {
			if (e.handle != null) {
				backend.release(e.handle);
			}
		});
	}

	/**
	 * Non blocca mai. Restituisce la texture se pronta (anche se stale: la ricarica è già programmata), il valore
	 * vuoto se il tile non ha dati, altrimenti programma il caricamento e restituisce {@code null}.
	 */
	public H get(DimensionStore store, TileKey key) {
		checkOpen();
		if (!store.hasTile(key)) {
			return emptyValue;
		}
		listen(store);
		Key k = new Key(store, key);
		Entry<H> e = textures.get(k);
		if (e != null) {
			hits++;
			if (e.stale || e.gen != paletteGen) {
				request(k);
			}
			return e.empty ? emptyValue : e.handle;
		}
		misses++;
		request(k);
		return null;
	}

	/** Come {@link #get}; se il tile non è pronto, il più vicino antenato già pronto (non ne programma il caricamento). */
	public H getBestAvailable(DimensionStore store, TileKey key) {
		H ready = get(store, key);
		if (ready != null) {
			return ready;
		}
		for (TileKey k = key; k.level() < Lod.MAX_LEVEL; ) {
			k = k.parent();
			Entry<H> e = textures.get(new Key(store, k));
			if (e != null) {
				return e.empty ? emptyValue : e.handle;
			}
		}
		return null;
	}

	/** Cambia i colori: tutte le texture diventano stale e restano visibili finché non vengono ricaricate. */
	public void setPalette(ColorPalette p) {
		checkOpen();
		palette = Objects.requireNonNull(p);
		paletteGen++;
		for (Done d : pendingUploads) {
			discard(d);
		}
		pendingUploads.clear();
	}

	public ColorPalette palette() {
		return palette;
	}

	/**
	 * Cambia le aree nascoste (WP-108; render thread, all'inizio del frame: le texture si rilasciano qui). Le texture
	 * dei tile toccati dalle aree nuove si scartano subito (il tile torna mancante: si vede il fallback o il vuoto, mai
	 * le celle nascoste), quelle dei tile toccati dalle aree tolte diventano stale; i caricamenti in corso e gli upload in
	 * coda si scartano. Con lo stesso oggetto non fa nulla.
	 */
	public void setHiddenMask(HiddenMask m) {
		checkOpen();
		Objects.requireNonNull(m);
		if (m == hiddenMask) {
			return;
		}
		HiddenMask added = m.addedSince(hiddenMask);
		HiddenMask removed = hiddenMask.addedSince(m);
		hiddenMask = m;
		maskGen++;
		for (Done d : pendingUploads) {
			discard(d);
		}
		pendingUploads.clear();
		for (Key k : textures.keys()) {
			Entry<H> e = textures.peek(k);
			TileKey t = k.tile;
			if (!added.isEmpty() && added.maskTile(k.store.dim(), t.level(), t.x(), t.z()) != null) {
				textures.remove(k);
				if (e.handle != null) {
					backend.release(e.handle);
				}
			} else if (!removed.isEmpty() && removed.maskTile(k.store.dim(), t.level(), t.x(), t.z()) != null) {
				e.stale = true;
			}
		}
	}

	public HiddenMask hiddenMask() {
		return hiddenMask;
	}

	/**
	 * Cambia budget e upload per frame (config del WP07). Si applica al prossimo {@link #tickUploads}: se un budget
	 * scende, le voci meno usate vengono espulse lì, all'inizio del frame.
	 */
	public void setOptions(TileCacheOptions o) {
		checkOpen();
		pendingOptions = Objects.requireNonNull(o);
	}

	public TileCacheOptions options() {
		return pendingOptions != null ? pendingOptions : options;
	}

	/**
	 * Da chiamare una volta per frame, prima di disegnare: applica le invalidazioni, raccoglie i caricamenti terminati,
	 * annulla quelli non più richiesti ed esegue al massimo {@code uploadsPerFrame} upload.
	 */
	public void tickUploads() {
		checkOpen();
		frame++;
		applyOptions();
		applyInvalidations();
		collectCompleted();
		cancelUnwanted();
		uploadsLastFrame = 0;
		while (!pendingUploads.isEmpty()) {
			Done d = pendingUploads.peek();
			if (!isWanted(d.request)) {
				pendingUploads.poll();
				discard(d);
				continue;
			}
			boolean costly = d.pixels != null;
			if (costly && uploadsLastFrame >= options.uploadsPerFrame()) {
				break;
			}
			pendingUploads.poll();
			apply(d);
			if (costly) {
				uploadsLastFrame++;
			}
		}
	}

	public CacheStats stats() {
		return new CacheStats(data.size(), data.weight(), data.budget(), (int) textures.weight(),
				(int) textures.budget(), inFlight.size(), pendingUploads.size(), uploadsLastFrame, loads, uploads,
				discarded, textures.evictions(), errors);
	}

	/**
	 * Richieste di {@link #get} (anche tramite {@link #getBestAvailable}) per tile con dati che hanno trovato una
	 * texture (anche stale o vuota), dall'avvio (WP12). Non conta i tile senza dati ({@code hasTile} falso).
	 */
	public long hits() {
		return hits;
	}

	/** Richieste di {@link #get} per tile con dati senza texture: il tile non era pronto (WP12). */
	public long misses() {
		return misses;
	}

	/** Caricamenti avviati serviti dalla cache dati invece che dallo storage (sottoinsieme di {@code loads}, WP12). */
	public long dataHits() {
		return dataHits;
	}

	/** Rilascia tutte le texture e svuota le cache; i caricamenti in corso vengono ignorati. */
	public void clear() {
		epoch++;
		for (Entry<H> e : textures.clear()) {
			if (e.handle != null) {
				backend.release(e.handle);
			}
		}
		data.clear();
		for (Request r : inFlight.values()) {
			r.cancelled = true;
		}
		inFlight.clear();
		for (Done d : pendingUploads) {
			recycle(d.pixels);
		}
		pendingUploads.clear();
		completed.clear();
		invalidated.clear();
	}

	/** Come {@link #clear}; dopo la chiusura i metodi lanciano {@link IllegalStateException}. Idempotente. */
	@Override
	public void close() {
		if (!closed) {
			clear();
			closed = true;
		}
	}

	// ------------------------------------------------------------------ interni

	private void listen(DimensionStore store) {
		if (listened.add(store)) {
			store.addListener(key -> invalidated.add(new Key(store, key)));
		}
	}

	private void request(Key k) {
		Request r = inFlight.get(k);
		if (r != null) {
			r.lastWanted = frame;
			return;
		}
		if (inFlight.size() >= options.maxInFlight()) {
			return; // il renderer lo richiederà al prossimo frame
		}
		TileSnapshot cached = data.get(k);
		if (cached != null) {
			dataHits++;
		}
		r = new Request(k, frame, paletteGen, epoch, palette, maskGen, hiddenMask, cached != null);
		inFlight.put(k, r);
		loads++;
		Request req = r;
		CompletableFuture<TileSnapshot> source = cached != null
				? CompletableFuture.completedFuture(cached)
				: k.store.loadTile(k.tile);
		source.whenComplete((snapshot, error) -> {
			if (error != null) {
				completed.add(new Done(req, null, null, error));
				return;
			}
			try {
				converter.execute(() -> convert(req, snapshot));
			} catch (RejectedExecutionException e) {
				completed.add(new Done(req, snapshot, null, null)); // executor chiuso: si scarterà
			}
		});
	}

	/** Thread dei tile. */
	private void convert(Request r, TileSnapshot snapshot) {
		int[] pixels = null;
		if (!r.cancelled && !snapshot.isEmpty()) {
			pixels = buffers.poll();
			if (pixels == null) {
				pixels = new int[TilePixels.COUNT];
			}
			TileKey t = r.key.tile;
			long[] hidden = r.mask.maskTile(r.key.store.dim(), t.level(), t.x(), t.z());
			TilePixels.fill(snapshot, r.key.store.dim(), r.palette, hidden, pixels);
		}
		completed.add(new Done(r, snapshot, pixels, null));
	}

	private void applyOptions() {
		if (pendingOptions != null) {
			options = pendingOptions;
			pendingOptions = null;
			data.setBudget(options.dataBudgetBytes());
			textures.setBudget(options.textureBudget());
		}
	}

	private void applyInvalidations() {
		for (Iterator<Key> it = invalidated.iterator(); it.hasNext(); ) {
			Key k = it.next();
			it.remove();
			data.remove(k);
			Entry<H> e = textures.peek(k);
			if (e != null) {
				e.stale = true;
			}
			Request r = inFlight.get(k);
			if (r != null) {
				r.reloadAfter = true;
			}
		}
	}

	private void collectCompleted() {
		for (Done d; (d = completed.poll()) != null; ) {
			Request r = d.request;
			if (r.epoch != epoch) {
				recycle(d.pixels);
				continue;
			}
			if (d.error != null) {
				inFlight.remove(r.key, r);
				errors++;
				backend.loadFailed(r.key.tile, d.error);
				continue;
			}
			if (!r.fromData && !r.reloadAfter) {
				data.put(r.key, d.snapshot);
			}
			boolean unusable = r.cancelled || r.gen != paletteGen || r.maskGen != maskGen
					|| (d.pixels == null && !d.snapshot.isEmpty());
			if (unusable) {
				discard(d);
			} else {
				pendingUploads.add(d);
			}
		}
	}

	private void cancelUnwanted() {
		for (Request r : inFlight.values()) {
			if (!r.cancelled && !isWanted(r)) {
				r.cancelled = true; // resta in volo fino al completamento: un solo caricamento per chiave
			}
		}
	}

	private boolean isWanted(Request r) {
		return frame - r.lastWanted <= CANCEL_AFTER_FRAMES;
	}

	private void apply(Done d) {
		Request r = d.request;
		inFlight.remove(r.key, r);
		Entry<H> e = textures.peek(r.key);
		if (e == null) {
			e = new Entry<>();
		}
		if (d.pixels == null) {
			if (e.handle != null) {
				backend.release(e.handle);
				e.handle = null;
			}
			e.empty = true;
		} else {
			if (e.handle != null) {
				backend.update(e.handle, d.pixels);
			} else {
				e.handle = backend.create(r.key.tile, d.pixels);
			}
			e.empty = false;
			uploads++;
			recycle(d.pixels);
		}
		e.stale = r.reloadAfter;
		e.gen = r.gen;
		textures.put(r.key, e); // ricalcola il peso e rientra nel budget
	}

	private void discard(Done d) {
		inFlight.remove(d.request.key, d.request);
		recycle(d.pixels);
		discarded++;
	}

	private void recycle(int[] pixels) {
		if (pixels != null && buffers.size() < options.maxInFlight()) {
			buffers.add(pixels);
		}
	}

	private void checkOpen() {
		if (closed) {
			throw new IllegalStateException("TileCache chiusa");
		}
	}

	private static long weightOf(TileSnapshot s) {
		return s.isEmpty() ? EMPTY_SNAPSHOT_BYTES : LodPyramid.bytesFor(s.key().level()) + SNAPSHOT_OVERHEAD_BYTES;
	}

	/** Lo store si confronta per identità ({@code DimensionStore} non ridefinisce {@code equals}). */
	private record Key(DimensionStore store, TileKey tile) {
	}

	private static final class Entry<H> {
		H handle;
		boolean empty;
		boolean stale;
		int gen;
	}

	private static final class Request {
		final Key key;
		final int gen;
		final int epoch;
		final ColorPalette palette;
		final int maskGen;
		/** Le aree nascoste della richiesta (immutabili: la conversione le legge dal thread dei tile). */
		final HiddenMask mask;
		final boolean fromData;
		long lastWanted;
		/** I dati sono cambiati durante il caricamento: dopo l'upload la texture resta stale. */
		boolean reloadAfter;
		volatile boolean cancelled;

		Request(Key key, long frame, int gen, int epoch, ColorPalette palette, int maskGen, HiddenMask mask,
				boolean fromData) {
			this.key = key;
			this.lastWanted = frame;
			this.gen = gen;
			this.epoch = epoch;
			this.palette = palette;
			this.maskGen = maskGen;
			this.mask = mask;
			this.fromData = fromData;
		}
	}

	private record Done(Request request, TileSnapshot snapshot, int[] pixels, Throwable error) {
	}
}
