package com.teoe.map.nav;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapMessages;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.ChunkRect;
import com.teoe.map.core.TileKey;
import com.teoe.map.nav.NavActions.TrailScanAction;
import com.teoe.map.nav.plan.TrailAngle;
import com.teoe.map.nav.plan.TrailGapFiller;
import com.teoe.map.nav.plan.TrailGrid;
import com.teoe.map.nav.plan.TrailLinePlanner;
import com.teoe.map.nav.plan.TrailLoadedFilter;
import com.teoe.map.storage.DimensionStore;
import com.teoe.map.storage.IoExecutor;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Una scansione delle trail del Nether (WP-19), dalla selezione al task in coda. Una sola alla volta: una seconda
 * richiesta viene rifiutata con un errore in chat (WP-50: niente toast; errori e rifiuti in chat, avanzamento
 * nell'action bar, {@link MapMessages}).
 * <p>
 * <b>Thread</b> (come {@code select.ScreenshotJob}): {@link #start} sul main thread prepara il lettore
 * ({@link TrailGridReader}, con i chunk NEW se c'è l'esclusione del bordo); la lettura gira sul thread di IO <b>un tile per task</b> (ogni tile accoda il successivo
 * in fondo alla coda, così i caricamenti della mappa non aspettano), con l'avanzamento nell'action bar. Poi, con
 * {@code navTrailFill}, il riempimento dei buchi ({@link TrailGapFiller}, WP-27: oltre
 * {@link TrailGapFiller#MAX_FILL_CELLS} chunk la richiesta si rifiuta in {@link #start}), l'esclusione del
 * bordo ({@link TrailGrid#excludeNearNew}), la stima dell'angolo delle trail ({@link #estimateAngle}, WP-65) e il
 * planner a linee ({@link TrailLinePlanner}, WP-23) girano su un thread
 * suo ({@value #PLANNER_THREAD}) e il task {@code TRAIL_SCAN} si accoda sul main thread nella <b>coda Overworld</b>, che
 * non parte da sola.
 * <p>
 * <b>Zone già caricate in Overworld</b> (WP-66, {@code navTrailSkipLoaded}): il planner si ferma ai
 * tratti, i tile dell'Overworld attorno ai tratti si leggono sul thread di IO ({@link TrailLoadedReader}, un tile per
 * task, con l'avanzamento nell'action bar) e su {@value #PLANNER_THREAD} si tagliano i tratti
 * ({@link TrailLoadedFilter}) e si calcola l'ordine del resto. {@link #MAX_WAYPOINTS} vale dopo il taglio, prima
 * {@link #MAX_CUT_GOALS}. Senza filtro tratti e ordine si fanno di seguito, con il limite di sempre.
 * <p>
 * <b>Chi ha chiesto</b> riceve avanzamento ed esito da un {@link Listener}: il menu li mostra ({@link Menu}); per l'API
 * pubblica (WP-49, {@link Api}) l'esito completa un {@code result} senza messaggi; un'altra istanza (WP-146,
 * {@link RemoteCommands}) riceve la risposta al suo comando.
 * <p>
 * <b>Poligono</b> (WP-84, {@link TrailGridReader.Mask}): la griglia, i limiti d'area e l'etichetta sono quelli del
 * rettangolo che lo contiene; le celle fuori contano vuote prima di riempimento ed esclusione, e le celle presunte fuori
 * si tolgono ({@link TrailGridReader#maskFill}).
 */
final class TrailScanJob {
	static final String PLANNER_THREAD = "teoe-map-nav-plan";
	/**
	 * Il limite dei goal di una scansione delle trail: la coda si salva su disco a ogni goal raggiunto, quindi un
	 * percorso enorme (centinaia di migliaia di goal) renderebbe ogni salvataggio lento. Oltre, errore e niente in
	 * coda.
	 */
	static final int MAX_WAYPOINTS = 20_000;
	/**
	 * Il limite dei goal prima del taglio delle zone già caricate (WP-66): un'area grande quasi tutta caricata non si
	 * rifiuta per i goal che il taglio toglierà, ma i tratti stanno in memoria (17 byte a goal: 136 MB al massimo). Su
	 * 20.000² chunk di trail sintetiche i goal sono 3,5–4,6 milioni (misure in GUIDE §18).
	 */
	static final int MAX_CUT_GOALS = 8_000_000;
	/**
	 * I tile dell'Overworld letti al massimo per il taglio (WP-66), 8 KB ciascuno in memoria: 133 MB. Una selezione di
	 * 4.096² chunk del Nether, il massimo con il riempimento dei buchi, tocca al più 130² tile.
	 */
	static final int MAX_LOADED_TILES = 17_000;
	/**
	 * Le sorgenti al massimo della stima dell'angolo (WP-65): ognuna costa {@link TrailAngle#READS_PER_SOURCE} letture,
	 * e sulle aree grandi basta un campione (misure in GUIDE §18).
	 */
	static final int MAX_ANGLE_SOURCES = 65_536;
	private static final long PROGRESS_INTERVAL_NANOS = 250_000_000L;
	private static final AtomicBoolean RUNNING = new AtomicBoolean();

	private final IoExecutor io;
	private final TrailGridReader reader;
	private final int gapChunks;
	private final BlockXZ start;
	/** Il raggio della chiusura del riempimento dei buchi ({@code navTrailFillRadius}, WP-57). */
	private final int fillRadius;
	/** La modalità del riempimento dei buchi ({@code navTrailFillMode}, WP-103). */
	private final TrailGapFiller.Mode fillMode;
	/** I dati dell'Overworld per il filtro delle zone già caricate (WP-66); {@code null} se è spento. */
	private final @Nullable DimensionStore overworld;
	/** Dove entra il percorso nella coda Overworld (WP-144): letto alla selezione, applicato alla fine. */
	private final InsertPoint at;
	/** Le code in cui mettere il percorso, lette alla fine; {@code null} se intanto si è cambiato mondo (WP-146). */
	private final Supplier<@Nullable NavQueues> queues;
	private final Listener listener;
	private long lastProgress;

	/** Perché non c'è un percorso in coda. */
	enum Reason {
		/** Una scansione è già in corso. */
		BUSY,
		/** L'area non sta nei limiti di lettura: si sa subito, in {@link #start}. */
		AREA_TOO_LARGE,
		/** Troppi goal, o troppi tile dell'Overworld da leggere: si sa a metà del calcolo. */
		TOO_MANY,
		/** Nessuna trail nell'area, o tutte già caricate in Overworld. */
		NO_TRAIL,
		/** Non c'è più la sessione, o è di un altro mondo. */
		NO_SESSION
	}

	/** Un rifiuto e il suo messaggio. */
	record Refusal(Reason reason, Component title, @Nullable Component detail) {
		Refusal(Reason reason, Component title) {
			this(reason, title, null);
		}

		String text() {
			return detail == null ? title.getString() : title.getString() + ": " + detail.getString();
		}
	}

	/** Chi ha chiesto la scansione. Sul main thread, salvo {@link #failed}. */
	interface Listener {
		/** L'avanzamento, per l'action bar. */
		default void progress(Component title, @Nullable Component detail) {
		}

		/** Il percorso è in coda. */
		void queued(NavActions.Queued q);

		void refused(Refusal r);

		/** Un errore durante la scansione. Da qualunque thread. */
		void failed(Throwable cause);
	}

	/**
	 * Il menu e il Goal Manager: avanzamento nell'action bar, rifiuti in chat.
	 *
	 * @param confirm riceve l'azione accodata (la conferma)
	 */
	record Menu(Consumer<NavActions.Queued> confirm) implements Listener {
		@Override
		public void progress(Component title, @Nullable Component detail) {
			MapMessages.info(MapMessages.withDetail(title, detail));
		}

		@Override
		public void queued(NavActions.Queued q) {
			confirm.accept(q);
		}

		@Override
		public void refused(Refusal r) {
			MapMessages.error(MapMessages.withDetail(r.title(), r.detail()));
		}

		@Override
		public void failed(Throwable cause) {
			String message = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
			onMain(() -> MapMessages.error(MapMessages.withDetail(Component.translatable("teoe_map.nav.trails.failed"),
					Component.literal(message))));
		}
	}

	/**
	 * L'API pubblica (WP-49): nessun messaggio; {@code result} si completa con l'id dell'azione o con
	 * {@link IllegalStateException}. Un'area troppo grande lancia {@link IllegalArgumentException} da {@link #start}.
	 */
	record Api(CompletableFuture<UUID> result) implements Listener {
		@Override
		public void queued(NavActions.Queued q) {
			result.complete(q.task().id());
		}

		@Override
		public void refused(Refusal r) {
			if (r.reason() == Reason.AREA_TOO_LARGE) {
				throw new IllegalArgumentException(r.text());
			}
			result.completeExceptionally(new IllegalStateException(r.text()));
		}

		@Override
		public void failed(Throwable cause) {
			result.completeExceptionally(cause);
		}
	}

	private TrailScanJob(IoExecutor io, TrailGridReader reader, int gapChunks, BlockXZ start, int fillRadius,
			TrailGapFiller.Mode fillMode, @Nullable DimensionStore overworld, InsertPoint at,
			Supplier<@Nullable NavQueues> queues, Listener listener) {
		this.io = io;
		this.reader = reader;
		this.gapChunks = gapChunks;
		this.start = start;
		this.fillRadius = fillRadius;
		this.fillMode = fillMode;
		this.overworld = overworld;
		this.at = at;
		this.queues = queues;
		this.listener = listener;
	}

	/**
	 * Avvia la scansione (main thread).
	 *
	 * @param nether     i dati del Nether
	 * @param io         il thread di IO
	 * @param netherRect l'area in chunk del Nether
	 * @param gapChunks  la distanza tra le righe in chunk dell'Overworld ({@code navRowGap})
	 * @param states     gli stati delle trail ({@code navTrailStates})
	 * @param edgeChunks l'esclusione del bordo in chunk del Nether ({@code navTrailEdgeExclusion}, 0 = nessuna)
	 * @param start      la partenza del planner in blocchi dell'Overworld ({@link NavActions#trailScanStart}, letta al
	 *                   click: dal menu l'ultimo goal della coda Overworld, WP-91); resta questa anche se la coda
	 *                   cambia mentre il piano si calcola (limite accettato)
	 * @param fill      il riempimento dei buchi ({@code navTrailFill})
	 * @param fillRadius il raggio della chiusura del riempimento ({@code navTrailFillRadius}, WP-57)
	 * @param fillMode  la modalità del riempimento ({@code navTrailFillMode}, WP-103)
	 * @param overworld con i dati dell'Overworld (WP-66) il percorso salta le zone già caricate, con il raggio di
	 *                  {@link TrailLoadedFilter#radiusFor}
	 * @param mask      le celle fuori dal poligono contano vuote (WP-84)
	 * @param at        dove entra il percorso nella coda Overworld (WP-144)
	 * @param queues    le code, chieste quando il percorso è pronto; {@code null} = {@link Reason#NO_SESSION}
	 */
	static void start(DimensionStore nether, IoExecutor io, ChunkRect netherRect, TrailGridReader.@Nullable Mask mask,
			int gapChunks, List<CellState> states, int edgeChunks, BlockXZ start, boolean fill, int fillRadius,
			TrailGapFiller.Mode fillMode, @Nullable DimensionStore overworld, InsertPoint at,
			Supplier<@Nullable NavQueues> queues, Listener listener) {
		if (RUNNING.get()) {
			listener.refused(new Refusal(Reason.BUSY, Component.translatable("teoe_map.nav.trails.busy"),
					Component.translatable("teoe_map.nav.trails.busy.detail")));
			return;
		}
		int level = TrailGridReader.levelFor(netherRect, gapChunks, edgeChunks);
		if (fill && fillTooLarge(netherRect, level)) {
			listener.refused(new Refusal(Reason.AREA_TOO_LARGE,
					Component.translatable("teoe_map.nav.trails.fill_too_large"),
					Component.translatable("teoe_map.nav.trails.fill_too_large.detail", netherRect.width(),
							netherRect.height(), FILL_LIMIT_SIDE, FILL_LIMIT_SIDE)));
			return;
		}
		if (level < 0) {
			listener.refused(new Refusal(Reason.AREA_TOO_LARGE, Component.translatable("teoe_map.nav.trails.too_large"),
					Component.translatable("teoe_map.nav.trails.too_large.detail", netherRect.width(),
							netherRect.height(), gapChunks)));
			return;
		}
		TrailGridReader reader = new TrailGridReader(nether, netherRect, mask, level, states, edgeChunks, fill);
		RUNNING.set(true);
		TeoeMapClient.LOGGER.info("Trail del Nether: area {} ({}×{} chunk){}, livello {}, {} tile da leggere, gap {}, "
				+ "esclusione del bordo {} chunk ({} celle), riempimento dei buchi {}, zone già caricate {}", netherRect,
				netherRect.width(), netherRect.height(), mask == null ? "" : ", poligono " + mask.shape(), level,
				reader.tiles(), gapChunks, edgeChunks,
				reader.edgeCells(), fill ? "sì (raggio " + fillRadius + " chunk, " + fillMode + ")" : "no",
				overworld != null ? "saltate (raggio " + TrailLoadedFilter.radiusFor(gapChunks) + " chunk)" : "no");
		TrailScanJob job = new TrailScanJob(io, reader, gapChunks, start, fillRadius, fillMode, overworld, at, queues,
				listener);
		listener.progress(Component.translatable("teoe_map.nav.trails.progress", 0), job.sizeMessage());
		job.scheduleNext();
	}

	static boolean isRunning() {
		return RUNNING.get();
	}

	/** Il lato del quadrato di {@link TrailGapFiller#MAX_FILL_CELLS} celle, per il messaggio del limite. */
	static final int FILL_LIMIT_SIDE = (int) Math.sqrt((double) TrailGapFiller.MAX_FILL_CELLS);

	/**
	 * {@code true} se con il riempimento dei buchi (WP-27) la selezione va rifiutata: più di
	 * {@link TrailGapFiller#MAX_FILL_CELLS} chunk del Nether, oppure (selezioni lunghe e sottili) una griglia che non sta
	 * al livello 0, l'unico del riempimento.
	 */
	static boolean fillTooLarge(ChunkRect netherRect, int level) {
		return (long) netherRect.width() * netherRect.height() > TrailGapFiller.MAX_FILL_CELLS || level != 0;
	}

	/**
	 * L'esito di una scansione fuori dal main thread: il piano e, con il riempimento dei buchi, le celle presunte.
	 *
	 * @param plan il piano
	 * @param fill le celle presunte; {@code null} senza {@code navTrailFill}
	 * @param cut  il taglio delle zone già caricate; {@code null} se non c'è stato (WP-66)
	 */
	record Scan(TrailLinePlanner.Plan plan, TrailGapFiller.@Nullable Result fill, @Nullable Cut cut) {
	}

	/**
	 * Il taglio delle zone già caricate (WP-66), per il log.
	 *
	 * @param radius         il raggio in chunk dell'Overworld
	 * @param tiles          i tile dell'Overworld letti
	 * @param segmentsBefore i tratti prima del taglio
	 * @param segmentsAfter  i tratti dopo
	 * @param goalsBefore    i goal prima del taglio
	 * @param goalsAfter     i goal dopo
	 * @param removedBlocks  la lunghezza tolta alle coppie in blocchi (0 con troppi goal)
	 * @param readNanos      il tempo della lettura dei tile
	 * @param cutNanos       il tempo del taglio
	 */
	record Cut(int radius, int tiles, long segmentsBefore, long segmentsAfter, long goalsBefore, long goalsAfter,
			double removedBlocks, long readNanos, long cutNanos) {
		/** {@code true} se c'erano tratti e il taglio li ha tolti tutti. */
		boolean allLoaded() {
			return segmentsBefore > 0 && segmentsAfter == 0;
		}
	}

	private Component sizeMessage() {
		ChunkRect r = reader.rect();
		if (reader.level() == 0) {
			return Component.translatable("teoe_map.nav.trails.size", r.width(), r.height());
		}
		int cell = 1 << reader.level();
		return Component.translatable("teoe_map.nav.trails.size.reduced", r.width(), r.height(), reader.level(), cell,
				cell);
	}

	private void scheduleNext() {
		io.run(this::step).whenComplete((v, e) -> {
			if (e != null) {
				fail(e); // executor chiuso (uscita dal gioco)
			}
		});
	}

	/** Un tile, sul thread di IO; poi accoda il successivo oppure avvia il planner. */
	private void step() {
		try {
			if (!reader.done()) {
				reader.readNext();
			}
			if (!reader.done()) {
				progress();
				scheduleNext();
				return;
			}
			onMain(() -> listener.progress(Component.translatable("teoe_map.nav.trails.planning"), sizeMessage()));
			onPlanner(this::stretches);
		} catch (Throwable e) {
			fail(e);
		}
	}

	/** Esegue {@code work} su un thread {@value #PLANNER_THREAD}. */
	private void onPlanner(Runnable work) {
		Thread t = new Thread(() -> {
			try {
				work.run();
			} catch (Throwable e) {
				fail(e);
			}
		}, PLANNER_THREAD);
		t.setDaemon(true);
		t.start();
	}

	/**
	 * Su {@value #PLANNER_THREAD}, finita la lettura del Nether: i tratti. Senza filtro, o senza nulla da tagliare, anche
	 * l'ordine; altrimenti avvia la lettura dell'Overworld.
	 */
	private void stretches() {
		TrailGrid grid = reader.grid();
		TrailGapFiller.Result fill = fill(grid, reader.fillCells(), fillRadius, fillMode, reader);
		TrailLinePlanner.Stretches stretches = stretches(grid, reader.edgeCells(), gapChunks,
				overworld != null ? MAX_CUT_GOALS : MAX_WAYPOINTS);
		if (overworld == null || stretches.isEmpty() || stretches.tooMany()) {
			Scan scan = new Scan(order(stretches, start), fill, null);
			onMain(() -> done(scan));
			return;
		}
		List<TileKey> tiles = TrailLoadedFilter.tiles(stretches, TrailLoadedFilter.radiusFor(gapChunks), overworld::hasTile);
		if (tiles.size() > MAX_LOADED_TILES) {
			onMain(() -> {
				RUNNING.set(false);
				listener.refused(new Refusal(Reason.TOO_MANY,
						Component.translatable("teoe_map.nav.trails.loaded_too_large"),
						Component.translatable("teoe_map.nav.trails.loaded_too_large.detail", tiles.size(),
								MAX_LOADED_TILES)));
			});
			return;
		}
		TrailLoadedReader loaded = new TrailLoadedReader(overworld, tiles);
		TeoeMapClient.LOGGER.info("Trail del Nether: {} tratti, {} tile dell'Overworld da leggere", stretches.segments(),
				loaded.tiles());
		onMain(() -> listener.progress(Component.translatable("teoe_map.nav.trails.progress_loaded", 0), sizeMessage()));
		scheduleLoaded(loaded, stretches, fill, System.nanoTime());
	}

	private void scheduleLoaded(TrailLoadedReader loaded, TrailLinePlanner.Stretches stretches,
			TrailGapFiller.@Nullable Result fill, long readStart) {
		io.run(() -> stepLoaded(loaded, stretches, fill, readStart)).whenComplete((v, e) -> {
			if (e != null) {
				fail(e); // executor chiuso (uscita dal gioco)
			}
		});
	}

	/** Un tile dell'Overworld, sul thread di IO; poi accoda il successivo oppure avvia il taglio. */
	private void stepLoaded(TrailLoadedReader loaded, TrailLinePlanner.Stretches stretches,
			TrailGapFiller.@Nullable Result fill, long readStart) {
		try {
			if (!loaded.done()) {
				loaded.readNext();
			}
			if (!loaded.done()) {
				progress("teoe_map.nav.trails.progress_loaded", loaded.read(), loaded.tiles());
				scheduleLoaded(loaded, stretches, fill, readStart);
				return;
			}
			long readNanos = System.nanoTime() - readStart;
			onMain(() -> listener.progress(Component.translatable("teoe_map.nav.trails.planning"), sizeMessage()));
			onPlanner(() -> {
				Scan scan = cut(stretches, loaded.chunks(), gapChunks, start, fill, loaded.tiles(), readNanos);
				onMain(() -> done(scan));
			});
		} catch (Throwable e) {
			fail(e);
		}
	}

	/**
	 * Fuori dal main thread: prima l'esclusione del bordo ({@link TrailGrid#excludeNearNew}, {@code edgeCells} passi;
	 * niente con 0), poi la stima dell'angolo sulla griglia finale ({@link #estimateAngle}; senza stima le linee sono
	 * orizzontali) e il planner a linee ({@link TrailLinePlanner}, WP-23), che con più di {@link #MAX_WAYPOINTS} goal
	 * rinuncia prima dell'ordinamento; angolo, continuità, linee e tempi vanno nel log (WP-30, WP-65).
	 */
	static TrailLinePlanner.Plan plan(TrailGrid grid, int edgeCells, int gapChunks, BlockXZ start) {
		return order(stretches(grid, edgeCells, gapChunks, MAX_WAYPOINTS), start);
	}

	/** L'esclusione del bordo, la stima dell'angolo e i tratti del planner a linee, con al più {@code maxGoals} goal. */
	static TrailLinePlanner.Stretches stretches(TrailGrid grid, int edgeCells, int gapChunks, int maxGoals) {
		exclude(grid, edgeCells);
		long t0 = System.nanoTime();
		TrailGapFiller.Angle angle = estimateAngle(grid);
		long t1 = System.nanoTime();
		int degrees = angle != null ? angle.degrees() : TrailLinePlanner.HORIZONTAL;
		TrailLinePlanner.Stretches stretches = TrailLinePlanner.stretches(grid, gapChunks, maxGoals, degrees);
		TeoeMapClient.LOGGER.info("Trail del Nether: {}", angleSummary(angle, stretches.lines()));
		TeoeMapClient.LOGGER.info("Trail del Nether: stima dell'angolo in {} ms, linee e tratti in {} ms",
				(t1 - t0) / 1_000_000, (System.nanoTime() - t1) / 1_000_000);
		return stretches;
	}

	/** L'ordine dei tratti {@code stretches}: il piano, con il tempo nel log. */
	static TrailLinePlanner.Plan order(TrailLinePlanner.Stretches stretches, BlockXZ start) {
		long t0 = System.nanoTime();
		TrailLinePlanner.Plan plan = TrailLinePlanner.order(stretches, start);
		TeoeMapClient.LOGGER.info("Trail del Nether: ordine e miglioramento in {} ms", (System.nanoTime() - t0) / 1_000_000);
		return plan;
	}

	/**
	 * Fuori dal main thread (WP-66): taglia {@code before} sui chunk caricati {@code chunks}, con {@link #MAX_WAYPOINTS}
	 * che vale da qui in poi, e mette in ordine il resto; tratti e goal prima e dopo, km tolti, tile letti e tempi vanno
	 * nel log.
	 *
	 * @param tiles     i tile dell'Overworld letti
	 * @param readNanos il tempo della lettura
	 */
	static Scan cut(TrailLinePlanner.Stretches before, TrailLoadedFilter.Chunks chunks, int gapChunks, BlockXZ start,
			TrailGapFiller.@Nullable Result fill, int tiles, long readNanos) {
		int radius = TrailLoadedFilter.radiusFor(gapChunks);
		long t0 = System.nanoTime();
		TrailLinePlanner.Stretches after = TrailLoadedFilter.cut(before, chunks, radius, gapChunks, MAX_WAYPOINTS);
		long cutNanos = System.nanoTime() - t0;
		double removed = after.tooMany() ? 0 : before.length() - after.length();
		Cut cut = new Cut(radius, tiles, before.segments(), after.segments(), before.goals(), after.goals(), removed,
				readNanos, cutNanos);
		TeoeMapClient.LOGGER.info("Trail del Nether: {}", cutSummary(cut));
		return new Scan(order(after, start), fill, cut);
	}

	/**
	 * L'angolo delle trail di {@code grid}, una stima per selezione (WP-65): {@link TrailAngle#estimate} con sorgenti un
	 * campione dei bersagli ({@link #MAX_ANGLE_SOURCES}); un bersaglio è trail, una cella NEW è nota, il resto non conta.
	 * Va chiamato sulla griglia finale, dopo riempimento ed esclusione.
	 *
	 * @return l'angolo; {@code null} se a nessun angolo c'è una coppia di celle note
	 */
	static TrailGapFiller.@Nullable Angle estimateAngle(TrailGrid grid) {
		TrailGrid.Sample sample = grid.sampleTargets(MAX_ANGLE_SOURCES);
		return TrailAngle.estimate(sample.xs(), sample.zs(), sample.count(), grid::angleClass);
	}

	/**
	 * Fuori dal main thread, con il riempimento dei buchi (WP-27): prima il riempimento di {@code fillCells} con il
	 * raggio {@code fillRadius} ({@link TrailGapFiller}, WP-57; le OLD presunte diventano bersagli, le NEW presunte
	 * celle NEW con {@link TrailGrid#addFilled}), poi l'esclusione del bordo e il planner come
	 * {@link #plan(TrailGrid, int, int, BlockXZ)}. Senza {@code fillCells} è quello.
	 */
	static Scan plan(TrailGrid grid, TrailGapFiller.@Nullable Cells fillCells, int fillRadius, int edgeCells,
			int gapChunks, BlockXZ start) {
		TrailGapFiller.Result fill = fill(grid, fillCells, fillRadius, TrailGapFiller.Mode.GLOBAL, null);
		return new Scan(plan(grid, edgeCells, gapChunks, start), fill, null);
	}

	/**
	 * Come {@link #plan(TrailGrid, TrailGapFiller.Cells, int, int, int, BlockXZ)} sulla lettura finita {@code reader},
	 * con le celle presunte fuori dal suo poligono tolte (WP-84, {@link TrailGridReader#maskFill}): quello che fa la
	 * scansione senza il filtro delle zone già caricate.
	 */
	static Scan plan(TrailGridReader reader, int fillRadius, int gapChunks, BlockXZ start) {
		return plan(reader, fillRadius, TrailGapFiller.Mode.GLOBAL, gapChunks, start);
	}

	/** Come {@link #plan(TrailGridReader, int, int, BlockXZ)} con la modalità del riempimento {@code fillMode} (WP-103). */
	static Scan plan(TrailGridReader reader, int fillRadius, TrailGapFiller.Mode fillMode, int gapChunks,
			BlockXZ start) {
		TrailGapFiller.Result fill = fill(reader.grid(), reader.fillCells(), fillRadius, fillMode, reader);
		return new Scan(plan(reader.grid(), reader.edgeCells(), gapChunks, start), fill, null);
	}

	/**
	 * Il riempimento dei buchi di {@code grid} (WP-27); {@code null} senza {@code fillCells}. Con {@code reader} le celle
	 * presunte fuori dal suo poligono si tolgono prima di aggiungerle alla griglia (WP-84) e le OLD presunte diventano
	 * bersagli secondo i suoi stati delle trail (WP-104: le pre-1.12 con {@code OLD_GEN}, le altre con {@code OLD} o
	 * {@code SOFT_OLD}); senza, tutte.
	 */
	private static TrailGapFiller.@Nullable Result fill(TrailGrid grid, TrailGapFiller.@Nullable Cells fillCells,
			int fillRadius, TrailGapFiller.Mode fillMode, @Nullable TrailGridReader reader) {
		if (fillCells == null) {
			return null;
		}
		TrailGapFiller.Result fill = TrailGapFiller.fill(fillCells, fillRadius, fillMode);
		if (reader != null) {
			fill = reader.maskFill(fill);
			grid.addFilled(fill, reader.fillOldTargets(), reader.fillGenTargets());
		} else {
			grid.addFilled(fill);
		}
		TeoeMapClient.LOGGER.info("Trail del Nether: {}", fillSummary(fill));
		return fill;
	}

	/**
	 * La riga del log del piano; con i waypoint riporta anche l'ordine (WP-30): lunghezza del nearest-neighbour, lunghezza
	 * finale e guadagno.
	 */
	static String summary(TrailLinePlanner.Plan p) {
		String order = p.waypoints().isEmpty() ? ""
				: String.format(Locale.ROOT, ", ordine: nearest-neighbour %.1f km, finale %.1f km (-%.1f%%)",
						p.baselineLength() / 1000, p.length() / 1000, p.gainPercent());
		return String.format(Locale.ROOT, "%d linee, %d tratti, %d goal%s%s", p.lines(), p.segments(), p.goals(),
				p.tooMany() ? " (troppi, non ordinati)" : "", order);
	}

	/** La riga del log dell'angolo (WP-65): angolo stimato, continuità e linee, oppure il ripiego sulle orizzontali. */
	static String angleSummary(TrailGapFiller.@Nullable Angle angle, int lines) {
		if (angle == null) {
			return String.format(Locale.ROOT, "nessuna stima dell'angolo della trail, %d linee orizzontali (%d°)", lines,
					TrailLinePlanner.HORIZONTAL);
		}
		return String.format(Locale.ROOT, "angolo della trail %d° (continuità %.3f su %d coppie note), %d linee "
				+ "perpendicolari", angle.degrees(), angle.continuity(), angle.pairs(), lines);
	}

	/** La riga del log del taglio (WP-66): raggio, tile letti, tratti e goal prima e dopo, km tolti, tempi. */
	static String cutSummary(Cut c) {
		return String.format(Locale.ROOT, "zone già caricate in Overworld (raggio %d chunk): %d tile letti in %d ms, "
						+ "tratti da %d a %d, goal da %d a %d (-%d), -%.1f km, taglio in %d ms", c.radius(), c.tiles(),
				c.readNanos() / 1_000_000, c.segmentsBefore(), c.segmentsAfter(), c.goalsBefore(), c.goalsAfter(),
				c.goalsBefore() - c.goalsAfter(), c.removedBlocks() / 1000, c.cutNanos() / 1_000_000);
	}

	/** La riga del log del riempimento: angolo stimato e continuità, area, celle presunte (WP-104: le pre-1.12), tempo. */
	static String fillSummary(TrailGapFiller.Result fill) {
		TrailGapFiller.Angle a = fill.angle();
		if (a == null) {
			return "riempimento dei buchi: nessuna coppia di celle note per stimare l'angolo, niente riempimento";
		}
		String mode = fill.mode() == TrailGapFiller.Mode.PER_HOLE
				? String.format(Locale.ROOT, "angolo per buco (globale %d°, continuità %.3f su %d coppie note), "
						+ "%d OLD tolte dal ponte", a.degrees(), a.continuity(), a.pairs(), fill.bridged())
				: String.format(Locale.ROOT, "angolo %d° (continuità %.3f su %d coppie note)", a.degrees(),
						a.continuity(), a.pairs());
		return String.format(Locale.ROOT, "riempimento dei buchi, %s, area da coprire %d celle, %d OLD presunte "
				+ "(%d pre-1.12), %d NEW presunte, %d ms", mode, fill.area(), fill.oldCount(), fill.genCount(),
				fill.newCount(), fill.nanos() / 1_000_000);
	}

	private static void exclude(TrailGrid grid, int edgeCells) {
		if (edgeCells > 0) {
			long before = grid.count();
			long removed = grid.excludeNearNew(edgeCells);
			TeoeMapClient.LOGGER.info("Trail del Nether: esclusione del bordo ({} passi), {} celle bersaglio su {} tolte",
					edgeCells, removed, before);
		}
	}

	private void progress() {
		progress("teoe_map.nav.trails.progress", reader.read(), reader.tiles());
	}

	private void progress(String key, int read, int tiles) {
		long now = System.nanoTime();
		if (now - lastProgress < PROGRESS_INTERVAL_NANOS) {
			return;
		}
		lastProgress = now;
		int percent = (int) (100L * read / Math.max(1, tiles));
		Component size = sizeMessage();
		onMain(() -> {
			if (RUNNING.get()) {
				listener.progress(Component.translatable(key, percent), size);
			}
		});
	}

	/**
	 * Sul main thread: accoda il percorso nella coda Overworld, oppure spiega perché no; con il riempimento dei buchi
	 * registra le celle presunte per il layer, legate al task accodato.
	 */
	private void done(Scan scan) {
		RUNNING.set(false);
		TrailLinePlanner.Plan plan = scan.plan();
		TeoeMapClient.LOGGER.info("Trail del Nether: {}", summary(plan));
		Refusal refusal = result(scan, queues.get(), reader.rect(), at, q -> {
			register(Navigation.trailFills(), q.task(), reader.rect(), scan.fill());
			listener.queued(q);
		});
		if (refusal != null) {
			listener.refused(refusal);
		}
	}

	/** Registra le celle presunte di {@code fill} per il task {@code task} (niente senza riempimento o celle presunte). */
	static void register(TrailFillOverlays fills, NavTask task, ChunkRect netherRect,
			TrailGapFiller.@Nullable Result fill) {
		if (fill != null && !fill.isEmpty()) {
			fills.put(task.id(), new TrailFillOverlays.Fill(netherRect, fill));
		}
	}

	/** L'altro {@code result} con il percorso in fondo alla coda. */
	static @Nullable Refusal result(Scan scan, @Nullable NavQueues queues, ChunkRect netherRect,
			Consumer<NavActions.Queued> queued) {
		return result(scan, queues, netherRect, InsertPoint.END, queued);
	}

	/**
	 * L'esito di una scansione, senza Minecraft (per i test): con tutti i tratti tagliati dal filtro delle zone già
	 * caricate (WP-66) il messaggio {@code all_loaded} e niente in coda; altrimenti quello del piano.
	 */
	static @Nullable Refusal result(Scan scan, @Nullable NavQueues queues, ChunkRect netherRect, InsertPoint at,
			Consumer<NavActions.Queued> queued) {
		if (scan.cut() != null && scan.cut().allLoaded()) {
			return new Refusal(Reason.NO_TRAIL, Component.translatable("teoe_map.nav.trails.all_loaded"));
		}
		return result(scan.plan(), queues, netherRect, at, queued);
	}

	/** L'altro {@code result} con il percorso in fondo alla coda. */
	static @Nullable Refusal result(TrailLinePlanner.Plan plan, @Nullable NavQueues queues, ChunkRect netherRect,
			Consumer<NavActions.Queued> queued) {
		return result(plan, queues, netherRect, InsertPoint.END, queued);
	}

	/**
	 * L'esito di un piano, senza Minecraft (per i test): nessuna trail, percorso oltre {@link #MAX_WAYPOINTS} goal o
	 * nessuna sessione → il messaggio d'errore e niente in coda; altrimenti accoda nella coda Overworld di
	 * {@code queues}, nel punto {@code at} (WP-144), passa l'azione a {@code queued} e restituisce {@code null}.
	 */
	static @Nullable Refusal result(TrailLinePlanner.Plan plan, @Nullable NavQueues queues, ChunkRect netherRect,
			InsertPoint at, Consumer<NavActions.Queued> queued) {
		if (plan.isEmpty()) {
			return new Refusal(Reason.NO_TRAIL, Component.translatable("teoe_map.nav.trails.none"));
		}
		if (plan.goals() > MAX_WAYPOINTS || plan.waypoints().size() > MAX_WAYPOINTS) {
			return new Refusal(Reason.TOO_MANY,
					Component.translatable("teoe_map.nav.trails.too_many", plan.goals(), MAX_WAYPOINTS));
		}
		if (queues == null) {
			return new Refusal(Reason.NO_SESSION, Component.translatable("teoe_map.nav.no_session"));
		}
		queued.accept(TrailScanAction.enqueue(queues, netherRect, plan, at));
		return null;
	}

	private void fail(Throwable e) {
		RUNNING.set(false);
		TeoeMapClient.LOGGER.error("Trail del Nether: scansione non riuscita", e);
		listener.failed(e instanceof CompletionException && e.getCause() != null ? e.getCause() : e);
	}

	private static void onMain(Runnable r) {
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) {
			mc.execute(r);
		}
	}
}
