package com.teoe.map.debug;

import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.Lod;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;

import java.util.Arrays;
import java.util.concurrent.CompletableFuture;

/**
 * Scrittura di dati sintetici in un {@link DimensionStore} (WP12, {@code /teoemap fill} e benchmark). Java puro.
 * <p>
 * <b>Come scrive:</b> attraverso l'API normale dello store, {@link DimensionStore#reportInitial} cella per cella (vince
 * il dato già presente, come in gioco), seguita da {@link DimensionStore#onChunkUnload}: i chunk sintetici non devono
 * restare nell'insieme {@code upgradeable}, che altrimenti crescerebbe di un elemento per cella.
 * <p>
 * <b>Thread e batch:</b> tutto gira sul thread di IO, <b>un batch per task</b> (al massimo ~{@value #BATCH_MILLIS} ms di
 * tile, almeno un tile): ogni batch accoda il successivo in fondo alla coda, così le letture della mappa, i flush e gli
 * screenshot si intercalano. Dal thread di IO lo store legge i tile mancanti subito (niente merge asincrono).
 * <p>
 * <b>Ordine:</b> superblocchi di 8192 chunk ({@link SyntheticPattern#SUPER_SHIFT}), dentro blocchi di 16×16 tile L0
 * (un tile L4), dentro i tile per righe. Alla fine di ogni blocco si chiama {@link DimensionStore#flush()}: i tile dirty
 * in RAM restano limitati (256 L0 più ~90 antenati, circa 14 MB) e i livelli alti si riscrivono una volta per blocco,
 * non per tile. Un blocco più piccolo renderebbe i flush più brevi, ma ognuno riscrive anche {@code index.bin}, che con
 * centinaia di migliaia di tile pesa qualche MB (vedi {@code docs/GUIDE.md} §18).
 */
public final class SyntheticFill {
	static final long BATCH_MILLIS = 25;
	private static final int BLOCK_SHIFT = 4; // blocco = 16×16 tile L0 (un tile L4)
	private static final int SUPER_TILE_SHIFT = SyntheticPattern.SUPER_SHIFT - Lod.TILE_SHIFT;
	private static final CellState[] STATES = CellState.values();

	/** Avanzamento, notificato dal thread di IO. */
	public interface Listener {
		void progress(Progress p);
	}

	public record Progress(long tilesDone, long tilesTotal, long cellsWritten, long elapsedNanos) {
		public double fraction() {
			return tilesTotal == 0 ? 1 : tilesDone / (double) tilesTotal;
		}

		/** Stima del tempo che manca, in secondi ({@code -1} se non si può ancora stimare). */
		public long etaSeconds() {
			if (tilesDone == 0) {
				return -1;
			}
			return Math.round(elapsedNanos / 1e9 * (tilesTotal - tilesDone) / tilesDone);
		}
	}

	/**
	 * @param cancelled    true se interrotto con {@link #cancel()} (i dati scritti fin lì restano)
	 * @param patternNanos tempo speso a generare le celle ({@link SyntheticPattern#fillTile})
	 * @param reportNanos  tempo speso nei report allo store; il resto di {@code elapsedNanos} è soprattutto il flush
	 *                     (compressione e scrittura dei file), che gira sullo stesso thread tra un batch e l'altro
	 */
	public record Result(long tiles, long cellsWritten, long elapsedNanos, boolean cancelled, long patternNanos,
			long reportNanos) {
	}

	private final DimensionStore store;
	private final IoExecutor io;
	private final ChunkRect area;
	private final SyntheticPattern pattern;
	private final Listener listener;
	private final long progressIntervalNanos;
	private final CompletableFuture<Result> future = new CompletableFuture<>();
	private volatile boolean cancelled;

	// Stato del cursore, solo thread di IO.
	private final int tx0;
	private final int tz0;
	private final int tx1;
	private final int tz1;
	private final int sx0;
	private final int sx1;
	private final int sz1;
	private int sx;
	private int sz;
	private int[] superTiles = new int[0];
	private int superCount;
	private int superPos;
	private final long tilesTotal;
	private long tilesDone;
	private long cells;
	private long startedAt;
	private long lastProgressAt;
	private long patternNanos;
	private long reportNanos;
	private final byte[] buffer = new byte[Lod.TILE_SIZE * Lod.TILE_SIZE];

	private SyntheticFill(DimensionStore store, IoExecutor io, ChunkRect area, SyntheticPattern pattern,
			Listener listener, long progressIntervalNanos) {
		this.store = store;
		this.io = io;
		this.area = area;
		this.pattern = pattern;
		this.listener = listener;
		this.progressIntervalNanos = progressIntervalNanos;
		tx0 = Lod.tileCoord(0, area.minX());
		tz0 = Lod.tileCoord(0, area.minZ());
		tx1 = Lod.tileCoord(0, area.maxX());
		tz1 = Lod.tileCoord(0, area.maxZ());
		sx0 = tx0 >> SUPER_TILE_SHIFT;
		sx1 = tx1 >> SUPER_TILE_SHIFT;
		sz1 = tz1 >> SUPER_TILE_SHIFT;
		sx = sx0;
		sz = tz0 >> SUPER_TILE_SHIFT;
		tilesTotal = (long) (tx1 - tx0 + 1) * (tz1 - tz0 + 1);
	}

	/**
	 * Avvia il riempimento di {@code area} (estremi compresi) con {@code pattern}. Non blocca.
	 *
	 * @param listener              avanzamento (thread di IO), al massimo ogni {@code progressIntervalNanos}; può
	 *                              essere {@code null}
	 */
	public static SyntheticFill start(DimensionStore store, IoExecutor io, ChunkRect area, SyntheticPattern pattern,
			Listener listener, long progressIntervalNanos) {
		SyntheticFill fill = new SyntheticFill(store, io, area, pattern, listener, progressIntervalNanos);
		io.run(fill::batch).exceptionally(fill::fail);
		return fill;
	}

	public CompletableFuture<Result> future() {
		return future;
	}

	public long tilesTotal() {
		return tilesTotal;
	}

	public ChunkRect area() {
		return area;
	}

	public DimensionStore store() {
		return store;
	}

	/** Interrompe al prossimo batch; il future si completa con {@code cancelled = true} dopo un ultimo flush. */
	public void cancel() {
		cancelled = true;
	}

	private Void fail(Throwable t) {
		future.completeExceptionally(t);
		return null;
	}

	/** Thread di IO: un batch di tile, poi accoda il successivo (o chiude). */
	private void batch() {
		if (future.isDone()) {
			return;
		}
		long now = System.nanoTime();
		if (startedAt == 0) {
			startedAt = now;
			lastProgressAt = now;
		}
		long deadline = now + BATCH_MILLIS * 1_000_000L;
		boolean more = true;
		while (!cancelled) {
			int tile = nextTile();
			if (tile < 0) {
				more = false;
				break;
			}
			int tx = tx0 + (tile >>> 16);
			int tz = tz0 + (tile & 0xFFFF);
			fillTile(tx, tz);
			tilesDone++;
			if (endsBlock(tx, tz)) {
				store.flush();
				if (System.nanoTime() >= deadline) {
					break;
				}
			} else if (System.nanoTime() >= deadline + BATCH_MILLIS * 1_000_000L) {
				break; // blocco lento (pattern denso): si cede comunque il thread
			}
		}
		now = System.nanoTime();
		if (listener != null && now - lastProgressAt >= progressIntervalNanos) {
			lastProgressAt = now;
			listener.progress(progress(now));
		}
		if (more && !cancelled) {
			io.run(this::batch).exceptionally(this::fail);
			return;
		}
		long elapsed = now - startedAt;
		Result result = new Result(tilesDone, cells, elapsed, cancelled, patternNanos, reportNanos);
		store.flush().whenComplete((v, e) -> {
			if (e != null) {
				future.completeExceptionally(e);
			} else {
				future.complete(result);
			}
		});
	}

	public Progress progress() {
		return progress(System.nanoTime());
	}

	private Progress progress(long now) {
		return new Progress(tilesDone, tilesTotal, cells, startedAt == 0 ? 0 : now - startedAt);
	}

	/** Il tile è l'ultimo del suo blocco 16×16 dentro l'area. */
	private boolean endsBlock(int tx, int tz) {
		int bx = tx >> BLOCK_SHIFT;
		int bz = tz >> BLOCK_SHIFT;
		int lastX = Math.min(tx1, ((bx + 1) << BLOCK_SHIFT) - 1);
		int lastZ = Math.min(tz1, ((bz + 1) << BLOCK_SHIFT) - 1);
		return tx == lastX && tz == lastZ;
	}

	/**
	 * Il prossimo tile, come {@code (dx << 16) | dz} relativo a {@code (tx0, tz0)}; {@code -1} alla fine. Prepara i tile
	 * di un superblocco alla volta, ordinati per blocchi 16×16.
	 */
	private int nextTile() {
		while (superPos >= superCount) {
			if (sz > sz1) {
				return -1;
			}
			prepareSuperBlock(sx, sz);
			if (++sx > sx1) {
				sx = sx0;
				sz++;
			}
		}
		return superTiles[superPos++];
	}

	private void prepareSuperBlock(int sx, int sz) {
		int ax0 = Math.max(tx0, sx << SUPER_TILE_SHIFT);
		int az0 = Math.max(tz0, sz << SUPER_TILE_SHIFT);
		int ax1 = Math.min(tx1, ((sx + 1) << SUPER_TILE_SHIFT) - 1);
		int az1 = Math.min(tz1, ((sz + 1) << SUPER_TILE_SHIFT) - 1);
		superCount = 0;
		superPos = 0;
		if (ax0 > ax1 || az0 > az1) {
			return;
		}
		int n = (ax1 - ax0 + 1) * (az1 - az0 + 1);
		if (superTiles.length < n) {
			superTiles = new int[n];
		}
		for (int bz = az0 >> BLOCK_SHIFT; bz <= az1 >> BLOCK_SHIFT; bz++) {
			for (int bx = ax0 >> BLOCK_SHIFT; bx <= ax1 >> BLOCK_SHIFT; bx++) {
				for (int tz = Math.max(az0, bz << BLOCK_SHIFT); tz <= Math.min(az1, ((bz + 1) << BLOCK_SHIFT) - 1); tz++) {
					for (int tx = Math.max(ax0, bx << BLOCK_SHIFT); tx <= Math.min(ax1, ((bx + 1) << BLOCK_SHIFT) - 1); tx++) {
						superTiles[superCount++] = ((tx - tx0) << 16) | (tz - tz0);
					}
				}
			}
		}
		pattern.beginSuperBlock(sx, sz);
	}

	private void fillTile(int tx, int tz) {
		byte[] out = buffer;
		long t0 = System.nanoTime();
		Arrays.fill(out, (byte) 0);
		pattern.fillTile(tx, tz, area, out);
		long t1 = System.nanoTime();
		patternNanos += t1 - t0;
		int x0 = tx << Lod.TILE_SHIFT;
		int z0 = tz << Lod.TILE_SHIFT;
		for (int i = 0; i < out.length; i++) {
			int s = out[i];
			if (s == 0) {
				continue;
			}
			int cx = x0 + (i & (Lod.TILE_SIZE - 1));
			int cz = z0 + (i >> Lod.TILE_SHIFT);
			if (store.reportInitial(cx, cz, STATES[s])) {
				store.onChunkUnload(cx, cz);
				cells++;
			}
		}
		reportNanos += System.nanoTime() - t1;
	}
}
