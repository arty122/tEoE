package com.teoe.map.blocks;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.TileKey;
import com.teoe.map.hide.HiddenMask;
import com.teoe.map.render.ColorPalette;
import com.teoe.map.storage.TileSnapshot;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;

/**
 * La cache delle texture dei blocchi mappati (WP-128), senza GPU: le texture sono handle {@code H} di un
 * {@link Backend}, come in {@code render.TileCache}. Un tile mancante si legge dalla {@link Source}, si converte
 * sull'executor dato ({@link BlockPixels}) e si carica in {@link #tick}, pochi per frame.
 * <p>
 * <b>Cambi:</b> un tile coi blocchi cambiati resta visibile e si ricarica al più ogni {@value #RELOAD_MS} ms (in volo ne
 * arrivano di continuo). Quando cambiano gli stati di un tile L0..L2 si ricaricano solo i tile in cui è cambiato
 * l'insieme delle celle nuove. Con altri colori si ricarica tutto; con altre aree nascoste le texture si scartano subito, così un
 * chunk appena nascosto non si vede per nessun frame.
 * <p>
 * <b>Thread:</b> tutto dal render thread, tranne {@link #blocksChanged} e {@link #statesChanged} (qualsiasi thread).
 */
final class BlockTileCache<H> {
	/** Intervallo minimo tra due ricariche dello stesso tile, e tra due controlli degli stati. */
	static final long RELOAD_MS = 250;
	static final int MAX_IN_FLIGHT = 8;
	static final int UPLOADS_PER_FRAME = 4;

	/** I dati di una dimensione. Un'istanza nuova quando cambia uno dei suoi store. */
	interface Source {
		boolean hasTile(BlockTile.Key key);

		CompletableFuture<BlockTile> blocks(BlockTile.Key key);

		/** Il tile degli stati, di livello 0..2. */
		CompletableFuture<TileSnapshot> states(TileKey key);
	}

	/** Le texture; l'array dei pixel si riusa, quindi va copiato. */
	interface Backend<H> {
		H create(int[] abgr);

		void update(H handle, int[] abgr);

		void release(H handle);
	}

	private record Id(DimKey dim, BlockTile.Key key) {
	}

	private record StateId(DimKey dim, TileKey key) {
	}

	private static final class Entry<H> {
		/** {@code null} se la lettura è fallita: si riprova come una ricarica. */
		@Nullable H handle;
		long[] news = new long[0];
		boolean stale;
		int gen;
		long loadedAt;
		long lastUsed;
	}

	/** Un caricamento; {@code changed} se i dati sono cambiati dopo la richiesta. */
	private static final class Request {
		final Id id;
		final Source source;
		final int gen;
		final HiddenMask mask;
		boolean changed;
		// scritti dalla conversione, prima di entrare in completed
		int @Nullable [] pixels;
		long[] news = new long[0];

		Request(Id id, Source source, int gen, HiddenMask mask) {
			this.id = id;
			this.source = source;
			this.gen = gen;
			this.mask = mask;
		}
	}

	private final Backend<H> backend;
	private final Executor converter;
	private final int[] argb;
	private final int budget;
	private final Map<DimKey, Source> sources = new HashMap<>();
	private final LinkedHashMap<Id, Entry<H>> entries = new LinkedHashMap<>(64, 0.75f, true);
	private final Map<Id, Request> inFlight = new HashMap<>();
	private ColorPalette palette = ColorPalette.defaults();
	private HiddenMask mask = HiddenMask.EMPTY;
	private int gen;
	private long frame;
	private long now;
	private long statesCheckedAt;

	// da altri thread
	private final Set<Id> changedBlocks = ConcurrentHashMap.newKeySet();
	private final Set<StateId> changedStates = ConcurrentHashMap.newKeySet();
	private final ConcurrentLinkedQueue<Request> completed = new ConcurrentLinkedQueue<>();
	private final ConcurrentLinkedQueue<int[]> buffers = new ConcurrentLinkedQueue<>();

	/**
	 * @param argb   i colori dei 256 valori di un pixel
	 * @param budget texture tenute al massimo, oltre a quelle dell'ultimo frame
	 */
	BlockTileCache(Backend<H> backend, Executor converter, int[] argb, int budget) {
		this.backend = backend;
		this.converter = converter;
		this.argb = argb;
		this.budget = budget;
	}

	/** I dati di {@code dim}: con un'istanza diversa da prima le texture della dimensione si scartano. */
	void setSource(DimKey dim, Source source) {
		if (sources.put(dim, source) != source) {
			drop(dim);
		}
	}

	void blocksChanged(DimKey dim, BlockTile.Key key) {
		changedBlocks.add(new Id(dim, key));
	}

	void statesChanged(DimKey dim, TileKey key) {
		if (key.level() <= BlockPixels.cellLevel(BlockTile.LEVELS - 1)) {
			changedStates.add(new StateId(dim, key));
		}
	}

	/** Una volta per frame, prima delle {@link #get}: cambi, upload ed espulsioni. */
	void tick(ColorPalette newPalette, HiddenMask newMask, long nowMillis) {
		frame++;
		now = nowMillis;
		if (newPalette != palette) {
			palette = newPalette;
			gen++;
		}
		if (newMask != mask) {
			mask = newMask;
			drop(null);
		}
		for (Iterator<Id> it = changedBlocks.iterator(); it.hasNext(); ) {
			Id id = it.next();
			it.remove();
			markChanged(id);
		}
		if (now - statesCheckedAt >= RELOAD_MS) {
			statesCheckedAt = now;
			for (Iterator<StateId> it = changedStates.iterator(); it.hasNext(); ) {
				StateId id = it.next();
				it.remove();
				checkStates(id);
			}
		}
		for (int uploads = 0; uploads < UPLOADS_PER_FRAME; ) {
			Request r = completed.poll();
			if (r == null) {
				break;
			}
			if (apply(r)) {
				uploads++;
			}
		}
		evict();
	}

	/**
	 * La texture del tile, anche se in attesa di una ricarica; {@code null} se non è pronta (il caricamento parte) o se il
	 * tile non ha dati.
	 */
	@Nullable H get(DimKey dim, BlockTile.Key key) {
		Source source = sources.get(dim);
		if (source == null || !source.hasTile(key)) {
			return null;
		}
		Id id = new Id(dim, key);
		Entry<H> e = entries.get(id);
		if (e == null) {
			request(id, source);
			return null;
		}
		e.lastUsed = frame;
		if ((e.stale || e.gen != gen) && now - e.loadedAt >= RELOAD_MS) {
			request(id, source);
		}
		return e.handle;
	}

	/** La texture già pronta del tile, senza chiedere nulla: per coprire i tile non pronti con altri livelli. */
	@Nullable H peek(DimKey dim, BlockTile.Key key) {
		Entry<H> e = entries.get(new Id(dim, key));
		if (e == null) {
			return null;
		}
		e.lastUsed = frame;
		return e.handle;
	}

	/** Rilascia tutto (disconnessione). */
	void clear() {
		drop(null);
		sources.clear();
		changedBlocks.clear();
		changedStates.clear();
	}

	int size() {
		return entries.size();
	}

	// ------------------------------------------------------------------ interno

	private void request(Id id, Source source) {
		if (inFlight.size() >= MAX_IN_FLIGHT || inFlight.containsKey(id)) {
			return; // il layer lo richiede al prossimo frame
		}
		Request r = new Request(id, source, gen, mask);
		inFlight.put(id, r);
		int veil = BlockPixels.veil(palette.colorOf(id.dim, CellState.NEW));
		CompletableFuture<BlockTile> blocks;
		CompletableFuture<TileSnapshot> cellStates;
		ColorPalette colors = palette;
		try {
			blocks = source.blocks(id.key);
			cellStates = source.states(BlockPixels.stateTile(id.key));
		} catch (RuntimeException e) { // store chiuso
			completed.add(r);
			return;
		}
		blocks.thenCombineAsync(cellStates, (tile, states) -> {
			long[] hidden = BlockPixels.hiddenCells(id.key, id.dim, r.mask);
			int[] out = buffers.poll();
			if (out == null) {
				out = new int[BlockPixels.COUNT];
			}
			r.news = BlockPixels.newCells(id.key, states, colors.priority());
			BlockPixels.fill(tile, argb, r.news, veil, hidden, out);
			r.pixels = out;
			return null;
		}, converter).whenComplete((v, error) -> completed.add(r));
	}

	/** @return {@code true} se ha caricato una texture */
	private boolean apply(Request r) {
		if (!inFlight.remove(r.id, r)) { // scartata nel frattempo
			recycle(r);
			return false;
		}
		Entry<H> e = entries.computeIfAbsent(r.id, k -> new Entry<>());
		e.loadedAt = now;
		e.lastUsed = frame;
		e.gen = r.gen;
		e.stale = r.changed || r.pixels == null;
		if (r.pixels == null) {
			return false;
		}
		e.news = r.news;
		if (e.handle == null) {
			e.handle = backend.create(r.pixels);
		} else {
			backend.update(e.handle, r.pixels);
		}
		recycle(r);
		return true;
	}

	private void recycle(Request r) {
		if (r.pixels != null && buffers.size() < MAX_IN_FLIGHT) {
			buffers.add(r.pixels);
		}
	}

	private void markChanged(Id id) {
		Entry<H> e = entries.get(id);
		if (e != null) {
			e.stale = true;
		}
		Request r = inFlight.get(id);
		if (r != null) {
			r.changed = true;
		}
	}

	/** Rilegge un tile degli stati e segna cambiati i tile dei blocchi con le celle nuove diverse. */
	private void checkStates(StateId state) {
		Source source = sources.get(state.dim);
		if (source == null) {
			return;
		}
		Map<Id, long[]> known = new HashMap<>();
		entries.forEach((id, e) -> {
			if (id.dim.equals(state.dim) && BlockPixels.stateTile(id.key).equals(state.key)) {
				known.put(id, e.news);
			}
		});
		for (Request r : inFlight.values()) {
			if (r.id.dim.equals(state.dim) && BlockPixels.stateTile(r.id.key).equals(state.key)) {
				r.changed = true;
			}
		}
		if (known.isEmpty()) {
			return;
		}
		CompletableFuture<TileSnapshot> read;
		ColorPalette colors = palette; // con un'altra priorità i tile si ricaricano comunque
		try {
			read = source.states(state.key);
		} catch (RuntimeException e) { // store chiuso
			return;
		}
		read.thenAcceptAsync(states -> known.forEach((id, news) -> {
			if (!Arrays.equals(news, BlockPixels.newCells(id.key, states, colors.priority()))) {
				changedBlocks.add(id);
			}
		}), converter);
	}

	/** Scarta texture e caricamenti di {@code dim}, o di tutte le dimensioni con {@code null}. */
	private void drop(@Nullable DimKey dim) {
		List<Id> gone = new ArrayList<>();
		entries.forEach((id, e) -> {
			if (dim == null || id.dim.equals(dim)) {
				gone.add(id);
			}
		});
		for (Id id : gone) {
			release(entries.remove(id));
		}
		inFlight.keySet().removeIf(id -> dim == null || id.dim.equals(dim));
	}

	private void evict() {
		for (Iterator<Entry<H>> it = entries.values().iterator(); entries.size() > budget && it.hasNext(); ) {
			Entry<H> e = it.next();
			if (e.lastUsed >= frame - 1) {
				return; // dal meno recente: anche i successivi servono
			}
			it.remove();
			release(e);
		}
	}

	private void release(Entry<H> e) {
		if (e.handle != null) {
			backend.release(e.handle);
		}
	}
}
