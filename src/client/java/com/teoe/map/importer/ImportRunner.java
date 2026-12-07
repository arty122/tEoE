package com.teoe.map.importer;

import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.Lod;
import com.teoe.map.importer.XaeroPlusSource.Database;
import com.teoe.map.importer.sqlite.BTreeCursor;
import com.teoe.map.importer.sqlite.Record;
import com.teoe.map.importer.sqlite.SqliteFormatException;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;
import com.teoe.map.storage.MapStorage;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Un import dei chunk di XaeroPlus nella mappa di un mondo (WP-98). Java puro: tutto gira sul thread di IO, a task
 * brevi, e scrive con {@link DimensionStore#reportInitial} (merge: vince la cella già presente, GUIDE §5.2).
 * <p>
 * <b>Fasi:</b> preparazione (apertura dei database scelti, tabelle e estremi di {@code x} per dimensione), backup
 * facoltativo ({@link ImportBackup}, dopo il flush della sessione accodato da {@link #start}), import, flush finale.
 * <p>
 * <b>Lettura:</b> per dimensione, a <b>bande</b> di una colonna di tile L0 (256 chunk di {@code x}). Le righe delle
 * tabelle sono ordinate per {@code (x, z)}: all'inizio della banda una ricerca per ogni {@code x} con dati trova la prima
 * {@code z} di ogni colonna (le bande e le colonne senza dati si saltano con una ricerca sola); poi la banda si percorre
 * <b>tile per tile</b> in ordine di {@code z}, e per ogni tile ogni colonna con dati lì si legge con una ricerca
 * {@code (x, z)} fino alla fine del tile. I segnali del tile ({@link XaeroPlusMerge}) stanno in un array di 64 KB, uno
 * solo: la memoria non dipende né dalla grandezza dei database né dalla forma dei dati (una highway lungo z attraversa
 * migliaia di tile della stessa banda). Alla fine del tile si calcola l'esito di ogni chunk e si scrive.
 * <p>
 * <b>Scrittura:</b> {@code reportInitial} e, se ha scritto, {@code onChunkUnload} (come {@code /teoemap fill}: le celle
 * importate non diventano upgradeable; una cella già presente, magari classificata in questa sessione, non si tocca).
 * Ogni {@value #FLUSH_TILES} tile un {@link DimensionStore#flush()}. L'import non passa da {@code MapSession.Sink}:
 * niente registro del trail follower né eventi dell'API.
 * <p>
 * <b>Thread:</b> un task dura al più ~{@value #BATCH_MILLIS} ms (almeno un tile) e accoda il successivo, così i
 * caricamenti dei tile della mappa e i flush si alternano. L'avanzamento si legge da qualsiasi thread
 * ({@link #progress()}, campi {@code volatile}); il risultato arriva da {@link #future()}. {@link #cancel()} ferma
 * l'import al prossimo task, con un flush di quello che è già scritto; uno store chiuso (DISCONNECT) lo ferma allo
 * stesso modo.
 */
public final class ImportRunner {
	static final long BATCH_MILLIS = 25;
	/** Tile scritti tra due flush. */
	static final int FLUSH_TILES = 16;
	/** Coordinate di chunk accettate: {@code |x|, |z| < 2^25} (il bordo del mondo è a ~1,9 milioni di chunk). */
	static final long COORD_LIMIT = 1L << 25;
	private static final int TILE = Lod.TILE_SIZE;
	private static final long NONE = Long.MAX_VALUE;

	/** Le fasi, nell'ordine; le ultime tre sono finali. */
	public enum Phase {
		PREPARING, BACKUP, IMPORTING, DONE, CANCELLED, FAILED;

		public boolean isFinal() {
			return ordinal() >= DONE.ordinal();
		}
	}

	/**
	 * @param folder    la cartella di XaeroPlus ({@link XaeroPlusSource.Folder#path()})
	 * @param databases i database da leggere (quelli assenti si ignorano)
	 * @param backup    copia di backup dei dati di tEoE prima di scrivere
	 */
	public record Options(Path folder, Set<Database> databases, boolean backup) {
		public Options {
			databases = databases.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(databases));
		}
	}

	/**
	 * L'esito di una dimensione.
	 *
	 * @param rows                righe lette dai database
	 * @param written             celle scritte per stato ({@code NEW}, {@code OLD}, {@code OLD_GEN})
	 * @param alreadyPresent      celle che tEoE aveva già (non toccate)
	 * @param discardedNewOldGen  chunk scartati: nuovi e di generazione vecchia
	 * @param discardedNewInverse chunk scartati: nuovi e non nuovi
	 */
	public record DimResult(DimKey dim, long rows, Map<CellState, Long> written, long alreadyPresent,
			long discardedNewOldGen, long discardedNewInverse) {
		public DimResult {
			written = Map.copyOf(written);
		}

		public long written(CellState s) {
			return written.getOrDefault(s, 0L);
		}

		public long writtenTotal() {
			return written.values().stream().mapToLong(Long::longValue).sum();
		}
	}

	/**
	 * @param phase    {@link Phase#DONE}, {@link Phase#CANCELLED} o {@link Phase#FAILED}
	 * @param dims     le dimensioni importate (anche in parte), nell'ordine
	 * @param backup   la cartella del backup, se è stato fatto (anche solo iniziato)
	 * @param error    il motivo di {@link Phase#FAILED}
	 */
	public record Result(Phase phase, List<DimResult> dims, List<String> warnings, @Nullable Path backup,
			long elapsedNanos, @Nullable String error) {
		public Result {
			dims = List.copyOf(dims);
			warnings = List.copyOf(warnings);
		}
	}

	/**
	 * Avanzamento.
	 *
	 * @param dim         la dimensione in corso ({@code null} prima dell'import)
	 * @param dimIndex    indice della dimensione in corso (da 0) su {@code dims}
	 * @param bandsDone   bande finite della dimensione in corso
	 * @param bandsTotal  bande della dimensione in corso (dagli estremi di {@code x}; quelle vuote si saltano)
	 * @param rows        righe lette in tutto
	 * @param backupFiles file copiati nel backup
	 */
	public record Progress(Phase phase, @Nullable DimKey dim, int dimIndex, int dims, long bandsDone, long bandsTotal,
			long rows, long backupFiles) {
	}

	/** Una tabella con righe trovata nella preparazione, con gli estremi di {@code x}. */
	private record Found(DimKey dim, BTreeCursor cursor, long minX, long maxX) {
	}

	/** Una tabella da leggere: il segnale del suo database e il cursore. */
	private record Source(int signal, BTreeCursor cursor) {
	}

	/** Una dimensione da importare: le sue tabelle e le bande (colonne di tile) da {@code firstBand} a {@code lastBand}. */
	private static final class DimPlan {
		final DimKey dim;
		final List<Source> sources = new ArrayList<>();
		long minX = NONE;
		long maxX = Long.MIN_VALUE;
		long firstBand;
		long lastBand;
		long rows;
		final long[] written = new long[CellState.values().length];
		long alreadyPresent;
		long discardedNewOldGen;
		long discardedNewInverse;

		DimPlan(DimKey dim) {
			this.dim = dim;
		}

		DimResult result() {
			Map<CellState, Long> w = new LinkedHashMap<>();
			for (CellState s : List.of(CellState.NEW, CellState.OLD, CellState.OLD_GEN)) {
				w.put(s, written[s.ordinal()]);
			}
			return new DimResult(dim, rows, w, alreadyPresent, discardedNewOldGen, discardedNewInverse);
		}
	}

	private final MapStorage storage;
	private final IoExecutor io;
	private final Options options;
	private final LocalDateTime time;
	private final CompletableFuture<Result> future = new CompletableFuture<>();
	private final List<String> warnings = new CopyOnWriteArrayList<>();
	private volatile boolean cancelled;

	// Avanzamento, scritto dal thread di IO.
	private volatile Phase phase = Phase.PREPARING;
	private volatile @Nullable DimKey progressDim;
	private volatile int progressDimIndex;
	private volatile int progressDims;
	private volatile long bandsDone;
	private volatile long bandsTotal;
	private volatile long rowsRead;
	private volatile long backupFiles;

	// Stato del thread di IO.
	private final List<XaeroPlusSource.Opened> opened = new ArrayList<>();
	private final List<DimPlan> plans = new ArrayList<>();
	private @Nullable ImportBackup backup;
	private boolean backupStarted;
	private boolean importStarted;
	private int planIndex;
	private @Nullable DimPlan plan;
	private @Nullable DimensionStore store;
	private long band;
	private boolean bandReady;
	private long[][] nextZ = new long[0][];
	private final byte[] flags = new byte[TILE * TILE];
	private int tilesSinceFlush;
	private long rows;
	private long startedAt;

	private ImportRunner(MapStorage storage, IoExecutor io, Options options, LocalDateTime time) {
		this.storage = storage;
		this.io = io;
		this.options = options;
		this.time = time;
	}

	/**
	 * Avvia l'import nel mondo di {@code storage}. Non blocca: prima accoda il flush di tutte le dimensioni (così il
	 * backup vede i dati in RAM), poi la preparazione.
	 *
	 * @param time data e ora dell'import (nome della cartella del backup)
	 */
	public static ImportRunner start(MapStorage storage, IoExecutor io, Options options, LocalDateTime time) {
		ImportRunner r = new ImportRunner(storage, io, options, time);
		if (options.backup()) {
			storage.flushAll().exceptionally(t -> {
				r.warnings.add("flush prima del backup non riuscito: " + rootMessage(t));
				return null;
			});
		}
		io.run(r::prepare).exceptionally(r::crash);
		return r;
	}

	public CompletableFuture<Result> future() {
		return future;
	}

	public Options options() {
		return options;
	}

	/** Ferma l'import al prossimo task (quello che è già scritto resta, con un flush). */
	public void cancel() {
		cancelled = true;
	}

	public boolean isDone() {
		return future.isDone();
	}

	public Progress progress() {
		return new Progress(phase, progressDim, progressDimIndex, progressDims, bandsDone, bandsTotal, rowsRead,
				backupFiles);
	}

	// ------------------------------------------------------------------ preparazione

	private void prepare() {
		startedAt = System.nanoTime();
		for (Database db : Database.values()) {
			if (!options.databases().contains(db)) {
				continue;
			}
			if (cancelled) {
				finish(Phase.CANCELLED, null);
				return;
			}
			if (!Files.isRegularFile(options.folder().resolve(db.fileName()))) {
				continue;
			}
			XaeroPlusSource.Opened o = null;
			try {
				o = XaeroPlusSource.open(options.folder(), db);
				// prima tutte le tabelle, poi i piani: un errore a metà non lascia tabelle di un database saltato
				List<Found> found = new ArrayList<>();
				for (DimKey dim : XaeroPlusSource.DIMS) {
					XaeroPlusSource.Table t = o.table(dim);
					if (t == null) {
						continue;
					}
					BTreeCursor c = new BTreeCursor(o.file(), t.root());
					if (!c.first()) {
						continue; // tabella vuota
					}
					long min = intColumn(c.record(), 0);
					c.last();
					long max = intColumn(c.record(), 0);
					found.add(new Found(dim, c, min, max));
				}
				for (Found f : found) {
					DimPlan p = plan(f.dim());
					p.sources.add(new Source(db.signal(), f.cursor()));
					p.minX = Math.min(p.minX, f.minX());
					p.maxX = Math.max(p.maxX, f.maxX());
				}
				for (String w : o.warnings()) {
					warnings.add(db.shortName() + ": " + w);
				}
				opened.add(o);
			} catch (IOException | RuntimeException e) {
				warnings.add(db.shortName() + ": database saltato (" + rootMessage(e) + ")");
				closeQuietly(o);
			}
		}
		plans.removeIf(p -> p.sources.isEmpty() || p.minX > COORD_LIMIT - 1 || p.maxX < -COORD_LIMIT);
		plans.sort((a, b) -> Integer.compare(XaeroPlusSource.DIMS.indexOf(a.dim), XaeroPlusSource.DIMS.indexOf(b.dim)));
		progressDims = plans.size();
		if (plans.isEmpty()) {
			warnings.add("niente da importare: nessuna tabella con righe nei database scelti");
			finish(Phase.DONE, null);
			return;
		}
		if (options.backup()) {
			List<String> folders = new ArrayList<>();
			for (DimPlan p : plans) {
				folders.add(p.dim.folderName());
			}
			backup = new ImportBackup(storage.root(), folders, time);
			backupStarted = true;
			phase = Phase.BACKUP;
			io.run(this::backupStep).exceptionally(this::crash);
		} else {
			startImport();
		}
	}

	private DimPlan plan(DimKey dim) {
		for (DimPlan p : plans) {
			if (p.dim.equals(dim)) {
				return p;
			}
		}
		DimPlan p = new DimPlan(dim);
		plans.add(p);
		return p;
	}

	// ------------------------------------------------------------------ backup

	private void backupStep() {
		if (cancelled) {
			finish(Phase.CANCELLED, null);
			return;
		}
		boolean done;
		try {
			done = backup.step(System.nanoTime() + BATCH_MILLIS * 1_000_000L);
		} catch (IOException | RuntimeException e) {
			backupFiles = backup.filesCopied();
			finish(Phase.FAILED, "backup non riuscito, import non avviato: " + rootMessage(e));
			return;
		}
		backupFiles = backup.filesCopied();
		if (done) {
			startImport();
		} else {
			io.run(this::backupStep).exceptionally(this::crash);
		}
	}

	// ------------------------------------------------------------------ import

	private void startImport() {
		importStarted = true;
		phase = Phase.IMPORTING;
		planIndex = 0;
		beginDim();
		io.run(this::importStep).exceptionally(this::crash);
	}

	private void beginDim() {
		plan = planIndex < plans.size() ? plans.get(planIndex) : null;
		if (plan == null) {
			return;
		}
		plan.firstBand = Math.floorDiv(Math.max(plan.minX, -COORD_LIMIT), TILE);
		plan.lastBand = Math.floorDiv(Math.min(plan.maxX, COORD_LIMIT - 1), TILE);
		band = plan.firstBand;
		bandReady = false;
		nextZ = new long[plan.sources.size()][TILE];
		progressDim = plan.dim;
		progressDimIndex = planIndex;
		bandsDone = 0;
		bandsTotal = plan.lastBand - plan.firstBand + 1;
		store = null;
	}

	private void importStep() {
		if (cancelled) {
			finish(Phase.CANCELLED, null);
			return;
		}
		long deadline = System.nanoTime() + BATCH_MILLIS * 1_000_000L;
		try {
			while (true) {
				if (plan == null) {
					finish(Phase.DONE, null);
					return;
				}
				if (store == null) {
					store = storage.dimension(plan.dim);
				}
				if (!bandReady) {
					if (!startBand()) {
						endDim();
						continue;
					}
					continue;
				}
				long tz = nextTileZ();
				if (tz == NONE) {
					band++;
					bandsDone = band - plan.firstBand;
					bandReady = false;
					if (band > plan.lastBand) {
						endDim();
					}
					continue;
				}
				readTile(tz);
				writeTile(tz);
				if (++tilesSinceFlush >= FLUSH_TILES) {
					tilesSinceFlush = 0;
					store.flush();
				}
				if (System.nanoTime() >= deadline) {
					break;
				}
			}
		} catch (IllegalStateException e) {
			// store o storage chiusi: la sessione è finita (DISCONNECT), l'import si ferma come con cancel()
			warnings.add("sessione chiusa durante l'import");
			finish(Phase.CANCELLED, null);
			return;
		} catch (IOException | RuntimeException e) {
			finish(Phase.FAILED, "lettura dei database interrotta: " + rootMessage(e));
			return;
		} finally {
			rowsRead = rows;
		}
		io.run(this::importStep).exceptionally(this::crash);
	}

	/** Fine della dimensione: flush e passaggio alla successiva. */
	private void endDim() {
		if (store != null) {
			store.flush();
		}
		tilesSinceFlush = 0;
		bandsDone = bandsTotal;
		planIndex++;
		beginDim();
	}

	/**
	 * Inizio della banda {@link #band}: la prima {@code z} di ogni colonna con dati, per ogni tabella. Se la banda non
	 * ha dati in nessuna tabella salta alla prima banda che ne ha.
	 *
	 * @return {@code false} se la dimensione non ha più dati
	 */
	private boolean startBand() throws IOException {
		while (band <= plan.lastBand) {
			long x0 = band * TILE;
			long x1 = x0 + TILE - 1;
			long nextX = NONE; // la prima x con dati ≥ x0, in tutte le tabelle
			boolean any = false;
			for (int s = 0; s < plan.sources.size(); s++) {
				long[] nz = nextZ[s];
				Arrays.fill(nz, NONE);
				BTreeCursor c = plan.sources.get(s).cursor();
				long x = x0;
				while (x <= x1 && c.seek(x, Long.MIN_VALUE)) {
					Record r = c.record();
					long rx = intColumn(r, 0);
					nextX = Math.min(nextX, rx);
					if (rx > x1) {
						break;
					}
					nz[(int) (rx - x0)] = intColumn(r, 1);
					any = true;
					x = rx + 1;
				}
			}
			if (any) {
				bandReady = true;
				return true;
			}
			if (nextX == NONE || nextX > plan.maxX) {
				return false;
			}
			band = Math.floorDiv(nextX, TILE); // bande vuote saltate
			bandsDone = band - plan.firstBand;
		}
		return false;
	}

	/** La riga di tile ({@code z} del tile) con la prossima {@code z} da leggere nella banda; {@link #NONE} alla fine. */
	private long nextTileZ() {
		long min = NONE;
		for (long[] nz : nextZ) {
			for (long z : nz) {
				if (z < min) {
					min = z;
				}
			}
		}
		return min == NONE ? NONE : Math.floorDiv(min, TILE);
	}

	/** Legge i segnali del tile {@code (band, tz)} da ogni tabella in {@link #flags}. */
	private void readTile(long tz) throws IOException {
		Arrays.fill(flags, (byte) 0);
		long x0 = band * TILE;
		long z0 = tz * TILE;
		long z1 = z0 + TILE - 1;
		for (int s = 0; s < plan.sources.size(); s++) {
			Source src = plan.sources.get(s);
			BTreeCursor c = src.cursor();
			long[] nz = nextZ[s];
			for (int i = 0; i < TILE; i++) {
				long z = nz[i];
				if (z > z1) {
					continue; // anche NONE
				}
				long x = x0 + i;
				long next = NONE;
				for (boolean ok = c.seek(x, z); ok; ok = c.next()) {
					Record r = c.record();
					if (intColumn(r, 0) != x) {
						break;
					}
					long rz = intColumn(r, 1);
					if (rz > z1) {
						next = rz;
						break;
					}
					flags[(int) ((rz - z0) << Lod.TILE_SHIFT) | i] |= (byte) src.signal();
					rows++;
					plan.rows++;
				}
				nz[i] = next;
			}
		}
	}

	/** Esito e scrittura di ogni chunk del tile {@code (band, tz)}. */
	private void writeTile(long tz) {
		long z0 = tz * TILE;
		if (z0 < -COORD_LIMIT || z0 + TILE > COORD_LIMIT) {
			return; // fuori dal mondo: le righe si leggono (per andare avanti) ma non si scrivono
		}
		int cx0 = (int) (band * TILE);
		int cz0 = (int) z0;
		DimensionStore st = store;
		DimPlan p = plan;
		for (int cell = 0; cell < flags.length; cell++) {
			int f = flags[cell];
			if (f == 0) {
				continue;
			}
			XaeroPlusMerge.Outcome o = XaeroPlusMerge.outcome(f);
			CellState s = o.state();
			if (s == null) {
				if (o == XaeroPlusMerge.Outcome.DISCARD_NEW_OLD_GEN) {
					p.discardedNewOldGen++;
				} else if (o == XaeroPlusMerge.Outcome.DISCARD_NEW_INVERSE) {
					p.discardedNewInverse++;
				}
				continue;
			}
			int cx = cx0 + (cell & (TILE - 1));
			int cz = cz0 + (cell >> Lod.TILE_SHIFT);
			if (st.reportInitial(cx, cz, s)) {
				st.onChunkUnload(cx, cz); // la cella importata non è upgradeable
				p.written[s.ordinal()]++;
			} else {
				p.alreadyPresent++;
			}
		}
	}

	private static long intColumn(Record r, int column) throws SqliteFormatException {
		if (r.columnCount() <= column || !r.isInteger(column)) {
			throw new SqliteFormatException("riga senza coordinate intere");
		}
		return r.getLong(column);
	}

	// ------------------------------------------------------------------ fine

	/** Thread di IO: chiude i database, accoda il flush e completa il future dopo il flush. */
	private void finish(Phase end, @Nullable String error) {
		for (XaeroPlusSource.Opened o : opened) {
			closeQuietly(o);
		}
		opened.clear();
		phase = end;
		List<DimResult> dims = new ArrayList<>();
		for (DimPlan p : plans) {
			if (p.rows > 0 || p == plan) {
				dims.add(p.result());
			}
		}
		Result result = new Result(end, dims, warnings, backupStarted && backup != null ? backup.dir() : null,
				System.nanoTime() - startedAt, error);
		CompletableFuture<Void> flushed = CompletableFuture.completedFuture(null);
		if (importStarted) {
			try {
				flushed = storage.flushAll();
			} catch (RuntimeException e) {
				// storage chiuso: la chiusura della sessione ha già fatto il flush
			}
		}
		flushed.whenComplete((v, e) -> future.complete(result));
	}

	/** Un task è fallito con un'eccezione non prevista. */
	private Void crash(Throwable t) {
		if (!future.isDone()) {
			io.run(() -> finish(Phase.FAILED, "errore inatteso: " + rootMessage(t)));
		}
		return null;
	}

	private static void closeQuietly(@Nullable XaeroPlusSource.Opened o) {
		if (o == null) {
			return;
		}
		try {
			o.close();
		} catch (IOException ignored) {
			// sola lettura: niente da perdere
		}
	}

	static String rootMessage(Throwable t) {
		while (t.getCause() != null && t.getCause() != t) {
			t = t.getCause();
		}
		return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
	}
}
