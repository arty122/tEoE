package com.teoe.map.nav;

import com.teoe.map.action.MapMessages;
import com.teoe.map.action.MarkerHitTester;
import com.teoe.map.checkpoint.Checkpoint;
import com.teoe.map.compat.GuiCanvas;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CoordText;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.follow.TrailFollower;
import com.teoe.map.render.LayerRenderContext;
import com.teoe.map.render.MapLayer;
import com.teoe.map.render.MapTheme;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapController;
import com.teoe.map.view.MapView;
import com.teoe.map.view.ViewManager;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3x2fStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * I goal delle code di navigazione sulla mappa (WP-16, SPEC §15.3), sopra i checkpoint e sotto il giocatore, in tutte
 * le viste e nella minimappa ({@link #renderMarkers}, senza tooltip). Legge {@link Navigation#queues()} a ogni frame:
 * un goal raggiunto sparisce al frame successivo.
 * <p>
 * <b>Cosa si disegna:</b> le code delle dimensioni {@link #dims()} (WP-20: overlay = code di Overworld e Nether, il
 * Nether ×8 come i checkpoint), ognuna con la sua numerazione. Ogni goal non ancora raggiunto è un quadratino del
 * colore dell'azione ({@link #PALETTE}, i 16 coloranti di Minecraft: il colore si assegna all'accodamento e resta
 * finché l'azione è in coda, {@link NavTask#color()}, WP-74); il goal corrente della testa di ogni coda è più grande,
 * con il bordo bianco. Il bordo nero dei goal dell'azione nera è grigio ({@link #borderOf}). Il goal di un <i>Finisci qui</i> (WP-22) è un quadrato più
 * grande con una "X" nera ({@link Marker#isFinish()}). Il goal del trail follower (WP-47) è una freccia del colore
 * dell'azione ({@link Marker#isFollow()}): per un goal calcolato dal navigatore punta nella direzione stimata della
 * trail a quel calcolo (WP-58, {@link #directionAngle}), altrimenti dove va il bot ({@link #arrowAngle}). Accanto al
 * primo goal visibile di ogni azione c'è il suo numero
 * nella coda. Una linea semitrasparente unisce il goal corrente della testa e poi tutti i goal della coda in ordine
 * (continua tra azioni consecutive); parte dal giocatore solo per la coda della sua dimensione. Lo stato delle code
 * della vista va nella riga di stato della mappa aperta ({@link #statusLine()}). WP-70: riflesso su tutti i goal e ombra di 1
 * px sotto quadrati e <i>Finisci qui</i>, numeri su un fondo scuro, tooltip del tema ({@link MapTheme}).
 * <p>
 * <b>Molti goal</b> (scansioni dei WP-18/19, WP-77): cosa disegnare lo calcola {@link NavDrawPlan} (Java puro) dalla
 * geometria in cache ({@link NavGeometryCache}: posizioni dei goal nello spazio della vista calcolate una volta per
 * azione, livelli di dettaglio a potenze di 2 dello zoom). A L0 della piramide si disegnano tutti i goal; più lontano,
 * dentro un'azione un goal a meno di {@link #MIN_SPACING} px dall'ultimo tenuto si salta (né marker né vertice della
 * linea; il goal corrente, il primo e l'ultimo si tengono sempre); azioni e blocchi di goal fuori dallo schermo non si
 * guardano; dei tratti si disegna solo la parte dentro lo schermo, un quad per tratto. Questo layer disegna e basta.
 * <p>
 * <b>Hit-test</b> ({@link MarkerHitTester}): il goal tenuto più vicino al cursore entro {@link #HIT_RADIUS} px (a
 * pari distanza quello disegnato più in alto), restituito come
 * {@link Checkpoint} <i>sintetico</i>
 * ({@link #checkpointOf}): id del goal ({@link NavQueue#goalId}), nome "Spirale 3/12" ({@link #actionLine}), colore
 * dell'azione.
 * Non è in {@code checkpoints.json}: le azioni dei checkpoint non compaiono, quelle di {@link NavGoalActions} sì.
 * <p>
 * <b>Tooltip</b> (WP-61, {@link #tooltipLines}): azione con {@code x/y} se ha più goal, dimensione e coordinate del
 * goal, solo quelle della sua dimensione anche in una vista di un'altra; per spirale, <i>Carica l'area</i> e <i>Trail
 * del Nether</i> i km che mancano a finire l'azione (WP-67, {@link NavDistance}).
 * <p>
 * <b>Distanza rimanente</b> (WP-67): la riga di stato della coda in esecuzione e il tooltip hanno i km in linea retta
 * ({@link NavDistance}). Il resto dei goal è in cache ({@link NavDistance.QueueMemo} per coda,
 * {@link NavDistance.TaskMemo} per l'azione del tooltip), per identità della lista delle azioni: a ogni frame si
 * calcola solo il tratto dal giocatore. Solo render thread.
 */
public final class NavLayer implements MapLayer, MarkerHitTester {
	public static final String ID = "teoe_map:nav";
	/** Raggio dell'hit-test e del tooltip, in pixel della GUI (come i checkpoint). */
	public static final double HIT_RADIUS = 6;
	/**
	 * Distanza minima sullo schermo, in pixel della GUI, tra due goal disegnati della stessa azione, solo oltre L0 della
	 * piramide (a L0 si disegnano tutti i goal); 4 px a ogni zoom fino al WP-77, poi 8 e 16 dopo le prove dell'operatore
	 * (da lontano i goal di righe vicine si sovrapponevano).
	 */
	public static final double MIN_SPACING = 16;
	/**
	 * I modelli di {@code teoe_map.nav.goto.label} nelle lingue della mod. L'etichetta di un {@code GOTO} si salva
	 * già tradotta in {@code nav-queue.json} e può venire da un'altra lingua o da una sessione precedente: non basta
	 * confrontarla con la lingua corrente per dire che è generata ({@link #hasOwnLabel}). Se cambiano le traduzioni,
	 * i vecchi modelli restano qui.
	 */
	static final List<String> GOTO_LABEL_TEMPLATES = List.of("Vai a %s %s", "Go to %s %s");
	/**
	 * I colori delle azioni (WP-74), per {@link NavTask#color()}: le tinte dei coloranti di Minecraft, sature (quelle di
	 * {@code DyeColor.getTextureDiffuseColor()} sono spente sulla mappa; i neutri restano quelli), prima l'arcobaleno,
	 * poi marrone e neutri. L'indice si salva in {@code nav-queue.json}: l'ordine non si cambia.
	 */
	public static final int[] PALETTE = {
			0xFFFF1A1A, // rosso
			0xFFFF8000, // arancione
			0xFFFFE000, // giallo
			0xFF99FF00, // lime
			0xFF00B000, // verde
			0xFF00E5E5, // ciano
			0xFF40B0FF, // azzurro
			0xFF2040FF, // blu
			0xFF9020FF, // viola
			0xFFFF00E0, // magenta
			0xFFFF70B0, // rosa
			0xFFA0501A, // marrone
			0xFFF9FFFE, // bianco
			0xFF9D9D97, // grigio chiaro
			0xFF474F52, // grigio
			0xFF1D1D21}; // nero
	/** L'indice del nero in {@link #PALETTE}: i suoi goal hanno il bordo grigio ({@link #borderOf}). */
	static final int BLACK = 15;
	/** Mezzo lato del quadratino di un goal: 5 px. */
	private static final int RADIUS = 2;
	/** Mezzo lato del goal corrente: 9 px. */
	private static final int CURRENT_RADIUS = 4;
	/** Mezzo lato del goal di un <i>Finisci qui</i> (WP-22): 7 px con la "X", 9 px col bordo nero. */
	private static final int FINISH_RADIUS = 3;
	/** Mezzo lato del goal corrente di un <i>Finisci qui</i>: 9 px col bordo bianco, 11 px col bordo nero. */
	private static final int FINISH_CURRENT_RADIUS = 4;
	private static final int BORDER = 0xFF000000;
	/** Il bordo dei goal dell'azione nera (WP-74), che col bordo nero non si vedrebbe. */
	private static final int BLACK_BORDER = MapTheme.TEXT_DIM;
	/** Il quadrato dietro un goal evidenziato (WP-144). */
	private static final int HIGHLIGHT = 0xD0FFFFFF;
	private static final int CURRENT_BORDER = 0xFFFFFFFF;
	private static final int TEXT = MapTheme.TEXT;
	private static final int TEXT_SECONDARY = MapTheme.TEXT_DIM;
	/** La traduzione di {@link NavEta#format} sotto il minuto ("< 1 min"). */
	private static final String UNDER_MINUTE = "teoe_map.nav.eta.under_minute";
	/** I secondi del tempo mostrato col trail follower sotto il minuto ("≥ 1 min", WP-122). */
	private static final double ONE_MINUTE_SECONDS = 60;
	/** Righe della freccia del trail follower (punta in su, coordinate locali): {y, mezza larghezza}. */
	private static final int[][] ARROW_ROWS = {{-4, 0}, {-3, 1}, {-2, 1}, {-1, 2}, {0, 2}, {1, 3}, {2, 3}, {3, 4}};
	/** La freccia di un goal del trail follower che non è il goal corrente della testa. */
	private static final int[][] SMALL_ARROW_ROWS = {{-3, 0}, {-2, 1}, {-1, 1}, {0, 2}, {1, 2}, {2, 3}};
	/** Sotto questa distanza sullo schermo, in pixel della GUI, la direzione della freccia non cambia. */
	static final double ARROW_MIN_DISTANCE = 3;
	/** Il secondo punto della direzione della trail, in blocchi dal goal ({@link #directionAngle}). */
	private static final double DIRECTION_STEP = 256;
	/** La chiave dello stato "in esecuzione" ({@link #stateKey}): solo con questo stato la riga ha i km (WP-67). */
	static final String STATE_RUNNING = "teoe_map.nav.state.running";

	private final Set<DimKey> dims;
	/**
	 * L'ultima direzione della freccia del trail follower, in radianti sullo schermo: resta quando il giocatore è sopra
	 * il goal. Solo render thread; c'è al massimo un'azione del follower per volta.
	 */
	private double followAngle = -Math.PI / 2;
	/** Il resto dei goal di ogni coda di {@link #dims} per la riga di stato (WP-67). Solo render thread. */
	private final Map<DimKey, NavDistance.QueueMemo> queueMemos;
	/** Il resto dei goal dell'azione del tooltip (WP-67). Solo render thread. */
	private final NavDistance.TaskMemo tooltipMemo = new NavDistance.TaskMemo();
	/** La geometria dei goal nello spazio della vista (WP-77), condivisa da mappa, minimappa e hit-test. */
	private final NavGeometryCache geometry = new NavGeometryCache();
	/** Cosa disegnare nel frame (WP-77), riusato a ogni frame. Solo render thread. */
	private final NavDrawPlan plan = new NavDrawPlan();

	/** @param dims le dimensioni delle azioni da mostrare (overlay: Overworld e Nether) */
	public NavLayer(Set<DimKey> dims) {
		this.dims = Set.copyOf(dims);
		Map<DimKey, NavDistance.QueueMemo> memos = new HashMap<>();
		for (DimKey d : this.dims) {
			memos.put(d, new NavDistance.QueueMemo());
		}
		this.queueMemos = Map.copyOf(memos);
	}

	@Override
	public String id() {
		return ID;
	}

	/** Le dimensioni delle azioni mostrate. */
	public Set<DimKey> dims() {
		return dims;
	}

	/** Il colore dell'azione {@code t} (WP-74); un'azione senza colore, che in coda non c'è, ha il primo. */
	public static int colorOf(NavTask t) {
		return PALETTE[Math.max(t.color(), 0)];
	}

	/** Il bordo esterno dei goal dell'azione {@code t}: nero, grigio per l'azione nera (WP-74). */
	static int borderOf(NavTask t) {
		return borderOf(t.color());
	}

	/** Il bordo dei goal del colore {@code color} di {@link #PALETTE}. */
	static int borderOf(int color) {
		return color == BLACK ? BLACK_BORDER : BORDER;
	}

	@Override
	public void render(GuiCanvas g, LayerRenderContext ctx) {
		GoalPlayers.Other other = GoalTools.get().other(); // WP-146: le sue code al posto delle proprie
		NavQueues queues = shownQueues(other);
		DimKey playerDim = other == null ? ctx.session().activeDim() : other.dim();
		if (queues == null || !draw(g, ctx, queues, playerDim,
				other == null ? playerScreenPos(ctx, playerDim) : screenPos(ctx, other.position()),
				GoalTools.get().highlight(ctx.view()))) {
			return;
		}
		MapController controller = MapController.get();
		if (controller.hoversMap()) {
			double mx = controller.input().mouseX();
			double my = controller.input().mouseY();
			// WP-77: anche i goal tenuti non disegnati di un'azione compatta, solo i blocchi vicini al cursore
			Marker hovered = NavDrawPlan.hitTest(queues, dims, ctx.view(), ctx.camera(), mx, my, geometry);
			if (hovered != null) {
				GoalTools.get().hoverGoal(hovered.ref().task()); // WP-144: evidenzia la sua riga nell'elenco
				double remaining = tooltipRemaining(hovered, queues, playerDim,
						other == null ? playerPos() : pos(other));
				drawTooltip(g, Minecraft.getInstance().font, tooltipLines(hovered, MapMessages.coordsHidden(), remaining),
						mx, my, ctx.width(), ctx.height());
			}
		}
	}

	/** Le code che la mappa disegna, e quindi quelle in cui si cerca il goal sotto il cursore (WP-147). */
	private static @Nullable NavQueues shownQueues(GoalPlayers.@Nullable Other other) {
		return other == null ? Navigation.queues() : other.queues();
	}

	/** Linea, marker e numeri senza il tooltip: per la minimappa (WP-14), dove il mouse non c'entra. */
	public void renderMarkers(GuiCanvas g, LayerRenderContext ctx) {
		NavQueues queues = Navigation.queues();
		if (queues != null) {
			DimKey playerDim = ctx.session().activeDim();
			draw(g, ctx, queues, playerDim, playerScreenPos(ctx, playerDim), null);
		}
	}

	@Override
	public @Nullable Checkpoint hitTest(MapView view, Camera camera, double guiX, double guiY) {
		NavQueues queues = shownQueues(GoalTools.get().other());
		if (queues == null) {
			return null;
		}
		Marker m = NavDrawPlan.hitTest(queues, dims, view, camera, guiX, guiY, geometry);
		return m == null ? null : checkpointOf(m.ref());
	}

	/**
	 * Hit-test sulle code (Java puro, per i test): il goal tenuto più vicino a {@code (guiX, guiY)} entro
	 * {@link #HIT_RADIUS}, come {@link Checkpoint} sintetico.
	 */
	static @Nullable Checkpoint hitTest(NavQueues queues, Set<DimKey> dims, MapView view, Camera camera, double guiX,
			double guiY) {
		Marker m = NavDrawPlan.hitTest(queues, dims, view, camera, guiX, guiY, new NavGeometryCache());
		return m == null ? null : checkpointOf(m.ref());
	}

	/**
	 * La riga di stato delle code di questo layer per la mappa aperta (WP-20, WP-28), per esempio
	 * "Coda Nether: 3 azioni · 12,3 km · ~1 h 05 min · in esecuzione"; solo le code con delle azioni, {@code null} se
	 * sono tutte vuote o senza sessione. Render thread, a ogni frame: i km si aggiornano a ogni tick (posizione del tick
	 * del giocatore), il tempo stimato (WP-82) con la velocità misurata nel tick ({@link Navigation#eta()}). Con un altro
	 * giocatore scelto nel Goal Manager (WP-146) sono le sue code, col suo nome davanti e senza tempo.
	 */
	public @Nullable String statusLine() {
		GoalPlayers.Other other = GoalTools.get().other();
		if (other != null) {
			String line = other.queues() == null ? null : statusLine(other.queues(), other.dim(), pos(other));
			return line == null ? null
					: Component.translatable("teoe_map.goals.other.status", other.name(), line).getString();
		}
		NavQueues queues = Navigation.queues();
		return queues == null ? null
				: statusLine(queues, NavActions.playerDim(), playerPos(), Navigation.eta().speed());
	}

	/** {@link #statusLine(NavQueues, DimKey, NavDistance.Pos, double)} senza velocità misurata (nessun tempo). */
	@Nullable String statusLine(NavQueues queues, @Nullable DimKey playerDim, NavDistance.@Nullable Pos player) {
		return statusLine(queues, playerDim, player, Double.NaN);
	}

	/**
	 * {@link #statusLine()} su code date: le righe di {@link #statusParts}, separate da tre spazi.
	 *
	 * @param player la posizione del giocatore, {@code null} se non c'è
	 * @param speed  la velocità misurata verso il goal in blocchi/s ({@link NavEta#speed()}), {@code NaN} senza stima
	 */
	@Nullable String statusLine(NavQueues queues, @Nullable DimKey playerDim, NavDistance.@Nullable Pos player,
			double speed) {
		StringBuilder sb = new StringBuilder();
		for (Component part : statusParts(queues, playerDim, player, speed)) {
			if (!sb.isEmpty()) {
				sb.append("   ");
			}
			sb.append(part.getString());
		}
		return sb.isEmpty() ? null : sb.toString();
	}

	/**
	 * Una parte della riga di stato per ogni coda di {@link #dims} con delle azioni. Lo stato di una coda viene da
	 * quello globale (WP-28): "in esecuzione" solo per la coda della dimensione del giocatore con la navigazione attiva,
	 * "in attesa" per le altre con la navigazione attiva (partono quando il giocatore entra nella loro dimensione),
	 * altrimenti "in pausa". Solo la coda in esecuzione ha i km che mancano (WP-67, {@code teoe_map.nav.status.distance}):
	 * resto dei goal della coda più il tratto dal giocatore; in pausa e in attesa la riga resta senza km
	 * ({@code teoe_map.nav.status}). Con una velocità misurata (WP-82, {@link NavEta}) la coda in esecuzione ha anche il
	 * tempo stimato dopo i km ({@code teoe_map.nav.status.distance_eta}, {@link #etaText}); senza, la riga del WP-67.
	 *
	 * @param speed la velocità misurata verso il goal in blocchi/s ({@link NavEta#speed()}), {@code NaN} senza stima
	 */
	List<Component> statusParts(NavQueues queues, @Nullable DimKey playerDim, NavDistance.@Nullable Pos player,
			double speed) {
		List<Component> parts = new ArrayList<>(2);
		for (NavQueue q : queues.all()) {
			List<NavTask> tasks = q.tasks();
			if (!dims.contains(q.dim()) || tasks.isEmpty()) {
				continue;
			}
			String state = stateKey(queues, q.dim(), playerDim);
			Component name = Navigation.queueName(q.dim());
			Component stateText = Component.translatable(state);
			if (state.equals(STATE_RUNNING)) {
				NavDistance.Remaining rest = queueMemos.get(q.dim()).get(tasks);
				double blocks = rest.blocks() + playerLeg(tasks.getFirst(), player);
				Component eta = etaText(NavEta.seconds(blocks, speed), rest.minimum());
				parts.add(eta == null
						? Component.translatable("teoe_map.nav.status.distance", name, tasks.size(),
								distanceText(blocks, rest.minimum()), stateText)
						: Component.translatable("teoe_map.nav.status.distance_eta", name, tasks.size(),
								distanceText(blocks, rest.minimum()), eta, stateText));
			} else {
				parts.add(Component.translatable("teoe_map.nav.status", name, tasks.size(), stateText));
			}
		}
		return parts;
	}

	/** {@link #statusParts(NavQueues, DimKey, NavDistance.Pos, double)} senza velocità misurata (nessun tempo). */
	List<Component> statusParts(NavQueues queues, @Nullable DimKey playerDim, NavDistance.@Nullable Pos player) {
		return statusParts(queues, playerDim, player, Double.NaN);
	}

	/**
	 * Il tempo stimato nella riga di stato (WP-82): il testo di {@link NavEta#format} così com'è ("1 h 05 min",
	 * "< 1 min", senza "~" dal WP-122) o, se la distanza è un minimo (trail follower), dentro
	 * {@code teoe_map.nav.distance.min} ("≥ 1 h 05 min"); col minimo sotto il minuto il testo di un minuto
	 * ({@code NavEta.format(60)}, "≥ 1 min") e mai "≥ < 1 min" (WP-122). {@code null} senza stima ({@code seconds}
	 * {@code NaN}).
	 */
	static @Nullable Component etaText(double seconds, boolean minimum) {
		NavEta.Text t = NavEta.format(seconds);
		if (t == null) {
			return null;
		}
		if (!minimum) {
			return translatable(t);
		}
		if (t.key().equals(UNDER_MINUTE)) {
			t = NavEta.format(ONE_MINUTE_SECONDS);
		}
		return Component.translatable("teoe_map.nav.distance.min", translatable(t));
	}

	/** Il testo di un tempo di {@link NavEta#format}. */
	private static Component translatable(NavEta.Text t) {
		return Component.translatable(t.key(), t.args().toArray());
	}

	/** La traduzione dello stato della coda di {@code dim} nella riga di stato ({@link #statusLine()}). */
	static String stateKey(NavQueues queues, DimKey dim, @Nullable DimKey playerDim) {
		if (!queues.isRunning()) {
			return "teoe_map.nav.state.paused";
		}
		return dim.equals(playerDim) ? STATE_RUNNING : "teoe_map.nav.state.waiting";
	}

	/**
	 * La posizione del giocatore nel tick (non interpolata: i km cambiano a ogni tick), {@code null} senza giocatore.
	 */
	private static NavDistance.@Nullable Pos playerPos() {
		LocalPlayer p = Minecraft.getInstance().player;
		return p == null ? null : new NavDistance.Pos(p.getX(), p.getZ());
	}

	private static NavDistance.@Nullable Pos pos(GoalPlayers.Other other) {
		GoalPlayers.Position p = other.position();
		return p == null ? null : new NavDistance.Pos(p.x(), p.z());
	}

	/** Il tratto dal giocatore al goal corrente di {@code head}, 0 senza giocatore. */
	private static double playerLeg(NavTask head, NavDistance.@Nullable Pos player) {
		BlockXZ goal = head.currentGoal();
		return player == null || goal == null ? 0 : NavDistance.fromPlayer(player, goal);
	}

	/**
	 * Il testo della distanza (WP-67): {@code teoe_map.nav.distance.km} con i km interi e il decimo
	 * ({@link NavDistance#tenths}, "12,3 km" in italiano, "12.3 km" in inglese), dentro {@code teoe_map.nav.distance.min}
	 * ("≥ 12,3 km") se è un minimo.
	 */
	static Component distanceText(double blocks, boolean minimum) {
		long tenths = NavDistance.tenths(blocks);
		Component km = Component.translatable("teoe_map.nav.distance.km", tenths / 10, tenths % 10);
		return minimum ? Component.translatable("teoe_map.nav.distance.min", km) : km;
	}

	/**
	 * Il resto dell'azione del goal {@code m} per il tooltip (WP-67), in blocchi: lo stesso su tutti i goal dell'azione.
	 * Il resto dei suoi goal ({@link NavDistance#taskRemaining}, in cache) e, se l'azione è la testa di una coda in
	 * esecuzione, il tratto dal giocatore; senza il tratto dall'azione precedente. {@code NaN} per i tipi senza la riga
	 * ({@link NavDistance#hasTooltipLine}).
	 *
	 * @param player la posizione del giocatore, {@code null} se non c'è
	 */
	double tooltipRemaining(Marker m, NavQueues queues, @Nullable DimKey playerDim, NavDistance.@Nullable Pos player) {
		NavTask t = m.ref().task();
		if (!NavDistance.hasTooltipLine(t.kind())) {
			return Double.NaN;
		}
		double blocks = tooltipMemo.get(t);
		if (m.number() == 1 && STATE_RUNNING.equals(stateKey(queues, m.queue(), playerDim))) {
			blocks += playerLeg(t, player);
		}
		return blocks;
	}

	/**
	 * Il {@link Checkpoint} sintetico di un goal: id {@link NavQueue.GoalRef#id()} (riconosciuto da
	 * {@link NavQueue#goalFor}), nome uguale alla prima riga del tooltip ({@link #actionLine}), colore dell'azione
	 * ({@link #colorOf(NavTask)}), dimensione e coordinate del goal, {@code createdAt} 0.
	 */
	public static Checkpoint checkpointOf(NavQueue.GoalRef ref) {
		NavTask t = ref.task();
		String name = actionLine(t, ref.index(), MapMessages.coordsHidden());
		BlockXZ pos = ref.pos();
		return new Checkpoint(ref.id(), name, colorOf(t), t.dim(), pos.x(), pos.z(), 0);
	}

	// ------------------------------------------------------------------ geometria (Java puro)

	/**
	 * Un goal tenuto per il disegno.
	 *
	 * @param ref    il goal
	 * @param queue  la dimensione della sua coda
	 * @param number la posizione della sua azione nella coda, da 1
	 * @param x      posizione sullo schermo, pixel della GUI
	 * @param y      posizione sullo schermo, pixel della GUI
	 */
	record Marker(NavQueue.GoalRef ref, DimKey queue, int number, double x, double y) {
		/** {@code true} per il goal corrente della testa della sua coda. */
		boolean isHeadGoal() {
			return number == 1 && ref.isCurrent();
		}

		/** {@code true} per il goal di un <i>Finisci qui</i> (WP-22), che ha il segno della "X". */
		boolean isFinish() {
			return ref.task().kind() == NavTask.Kind.FINISH;
		}

		/** {@code true} per il goal del trail follower (WP-47), che è una freccia. */
		boolean isFollow() {
			return ref.task().kind() == NavTask.Kind.TRAIL_FOLLOW;
		}

		/** Il mezzo lato del marker sullo schermo senza il bordo nero (quadrato di {@code 2r + 1} px). */
		int radius() {
			if (isFinish()) {
				return isHeadGoal() ? FINISH_CURRENT_RADIUS : FINISH_RADIUS;
			}
			return isHeadGoal() ? CURRENT_RADIUS : RADIUS;
		}

		/** {@code true} se è della stessa azione di {@code o} (stessa coda e stessa posizione). */
		boolean sameTask(Marker o) {
			return number == o.number && queue.equals(o.queue);
		}
	}

	/**
	 * La posizione del goal nello spazio della vista, in chunk (blocco {@code b} → {@code b / 16}, come i
	 * checkpoint); il Nether visto dall'Overworld ×8.
	 *
	 * @return {@code {x, z}}, o {@code null} se {@code dim} non si mostra nella vista
	 */
	static double @Nullable [] viewPos(MapView view, DimKey dim, BlockXZ pos) {
		return view.toViewSpace(dim, pos.x() / 16.0, pos.z() / 16.0);
	}

	/**
	 * I goal tenuti, coda per coda (nell'ordine di {@link NavQueues#DIMS}) e in ordine di coda, anche quelli fuori
	 * schermo: per ogni azione delle code di {@code dims} il goal corrente e i goal tenuti dopo di lui al livello di
	 * dettaglio dello zoom ({@link NavGeometryCache}: tutti a L0 della piramide, se no almeno {@link #MIN_SPACING} px
	 * dall'ultimo tenuto, l'ultimo goal sempre). Sono i goal che l'hit-test può trovare. Per i test.
	 */
	static List<Marker> place(NavQueues queues, Set<DimKey> dims, MapView view, Camera cam) {
		return NavDrawPlan.kept(queues, dims, view, cam, new NavGeometryCache());
	}

	/**
	 * Ritaglia il segmento {@code (x0, y0) → (x1, y1)} al rettangolo {@code [minX, maxX] × [minY, maxY]}
	 * (Liang–Barsky). Usato anche dalle highway (WP-94).
	 *
	 * @return {@code {x0, y0, x1, y1}} ritagliato, o {@code null} se il segmento è tutto fuori
	 */
	public static double @Nullable [] clip(double x0, double y0, double x1, double y1, double minX, double minY,
			double maxX, double maxY) {
		double[] out = new double[4];
		return NavDrawPlan.clipInto(x0, y0, x1, y1, minX, minY, maxX, maxY, out, 0) ? out : null;
	}

	// ------------------------------------------------------------------ disegno

	/**
	 * Disegna linea, marker e numeri dal piano del frame ({@link NavDrawPlan}).
	 *
	 * @param highlight i goal da evidenziare (WP-144), provato solo su quelli disegnati; {@code null} = nessuno
	 * @return {@code false} se le code della vista sono vuote (niente tooltip da cercare)
	 */
	private boolean draw(GuiCanvas g, LayerRenderContext ctx, NavQueues queues, @Nullable DimKey playerDim,
			double @Nullable [] player, @Nullable Predicate<Marker> highlight) {
		boolean any = false;
		for (NavQueue q : queues.all()) {
			any |= dims.contains(q.dim()) && !q.isEmpty();
		}
		if (!any) {
			return false;
		}
		plan.compute(queues, dims, ctx.view(), ctx.camera(), playerDim, player == null ? Double.NaN : player[0],
				player == null ? Double.NaN : player[1], geometry);

		// Linea di ogni coda: (giocatore →) goal corrente della testa → goal successivi, continua tra azioni consecutive.
		double[] seg = plan.segments();
		for (int i = 0; i < plan.segmentCount(); i++) {
			MapTheme.line(g, seg[4 * i], seg[4 * i + 1], seg[4 * i + 2], seg[4 * i + 3], plan.segmentColor(i));
		}

		// Marker dall'ultimo al primo: il goal corrente della testa resta sopra.
		List<Marker> markers = plan.markers();
		TrailFollower.GoalDirection direction = Navigation.follower().goalDirection();
		for (int i = markers.size() - 1; i >= 0; i--) {
			Marker m = markers.get(i);
			int sx = (int) Math.round(m.x);
			int sy = (int) Math.round(m.y);
			int color = colorOf(m.ref.task());
			int border = borderOf(m.ref.task());
			if (highlight != null && highlight.test(m)) {
				square(g, sx, sy, m.radius() + 4, HIGHLIGHT);
			}
			if (!m.isFollow()) {
				// WP-70: ombra di 1 px in basso a destra sotto quadrati e "Finisci qui" (la freccia ha già il bordo)
				square(g, sx + 1, sy + 1, m.radius() + 1, MapTheme.SHADOW);
			}
			if (m.isFinish()) {
				finishMarker(g, sx, sy, m.radius(), m.isHeadGoal(), color, border);
			} else if (m.isFollow()) {
				// WP-58: la direzione della trail al calcolo del goal, fissa fino al goal successivo. Senza (punto
				// cliccato, azione adottata, nessuna stima, azione non in testa) da dove arriva il bot, come la linea: il
				// giocatore per il goal corrente della testa, altrimenti il goal tenuto prima nella coda.
				if (m.isHeadGoal() && direction != null && direction.task().equals(m.ref.task().id())) {
					followAngle = directionAngle(ctx.view(), ctx.camera(), m.ref.task().dim(), m.ref.pos(),
							direction.dx(), direction.dz(), followAngle);
				} else if (m.isHeadGoal()) {
					if (player != null && m.queue.equals(playerDim)) {
						followAngle = arrowAngle(player[0], player[1], m.x, m.y, followAngle);
					}
				} else if (!Double.isNaN(plan.prevX(i))) {
					followAngle = arrowAngle(plan.prevX(i), plan.prevY(i), m.x, m.y, followAngle);
				}
				arrow(g, sx, sy, followAngle, m.isHeadGoal(), color, border);
			} else if (m.isHeadGoal()) {
				square(g, sx, sy, CURRENT_RADIUS + 1, border);
				square(g, sx, sy, CURRENT_RADIUS, CURRENT_BORDER);
				square(g, sx, sy, CURRENT_RADIUS - 1, color);
				squareShine(g, sx, sy, CURRENT_RADIUS - 1, color);
			} else {
				square(g, sx, sy, RADIUS + 1, border);
				square(g, sx, sy, RADIUS, color);
				squareShine(g, sx, sy, RADIUS, color);
			}
		}
		drawNumbers(g, Minecraft.getInstance().font, markers);
		return true;
	}

	/** Il giocatore sullo schermo, se c'è e la sua dimensione {@code dim} si mostra nella vista; altrimenti {@code null}. */
	private static double @Nullable [] playerScreenPos(LayerRenderContext ctx, @Nullable DimKey dim) {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null || dim == null) {
			return null;
		}
		// Posizione interpolata come la freccia di PlayerLayer, così la linea parte dalla freccia.
		Vec3 p = player.getPosition(Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(true));
		return screenPos(ctx, new GoalPlayers.Position(dim, p.x, p.z));
	}

	private static double @Nullable [] screenPos(LayerRenderContext ctx, GoalPlayers.@Nullable Position p) {
		double[] pos = p == null ? null : ctx.view().toViewSpace(p.dim(), p.x() / 16.0, p.z() / 16.0);
		return pos == null ? null
				: new double[] {ctx.camera().chunkToScreenX(pos[0]), ctx.camera().chunkToScreenZ(pos[1])};
	}

	/** Un quadrato pieno con centro {@code (cx, cy)} e mezzo lato {@code r}: lato {@code 2r + 1} px. */
	private static void square(GuiCanvas g, int cx, int cy, int r, int argb) {
		g.fill(cx - r, cy - r, cx + r + 1, cy + r + 1, argb);
	}

	/** Il colore del riflesso sui marker del colore {@code argb} (WP-70, come i checkpoint). */
	private static int shine(int argb) {
		return MapTheme.mix(argb, 0xFFFFFFFF, 0.55f);
	}

	/**
	 * Il riflesso di un quadrato colorato di mezzo lato {@code r} (WP-70): una "L" di 3 px nell'angolo in alto a
	 * sinistra, staccata di 1 px dal bordo.
	 */
	private static void squareShine(GuiCanvas g, int cx, int cy, int r, int color) {
		int c = shine(color);
		int x = cx - r + 1;
		int y = cy - r + 1;
		g.fill(x, y, x + 2, y + 1, c);
		g.fill(x, y + 1, x + 1, y + 2, c);
	}

	/**
	 * La direzione da {@code (fromX, fromY)} a {@code (toX, toY)} sullo schermo, in radianti ({@code atan2}: 0 = est,
	 * π/2 = giù); {@code fallback} se i due punti distano meno di {@link #ARROW_MIN_DISTANCE} px, così la freccia non
	 * gira a caso quando il giocatore è sopra il goal.
	 */
	static double arrowAngle(double fromX, double fromY, double toX, double toY, double fallback) {
		double dx = toX - fromX;
		double dy = toY - fromY;
		if (dx * dx + dy * dy < ARROW_MIN_DISTANCE * ARROW_MIN_DISTANCE) {
			return fallback;
		}
		return Math.atan2(dy, dx);
	}

	/**
	 * L'angolo sullo schermo, come {@link #arrowAngle}, della direzione della trail {@code (dx, dz)} (versore in blocchi
	 * di {@code dim}) nel goal {@code goal} (WP-58): il goal e il punto a {@link #DIRECTION_STEP} blocchi lungo la
	 * direzione portati nella vista con {@code toViewSpace} (overlay: il Nether ×8) e sullo schermo, così vale in ogni
	 * vista e nella minimappa. Non dipende dal giocatore; {@code fallback} se {@code dim} non si mostra nella vista.
	 */
	static double directionAngle(MapView view, Camera cam, DimKey dim, BlockXZ goal, double dx, double dz,
			double fallback) {
		double gx = goal.x() + 0.5;
		double gz = goal.z() + 0.5;
		double[] a = view.toViewSpace(dim, gx / 16.0, gz / 16.0);
		double[] b = view.toViewSpace(dim, (gx + dx * DIRECTION_STEP) / 16.0, (gz + dz * DIRECTION_STEP) / 16.0);
		if (a == null || b == null) {
			return fallback;
		}
		double sx = cam.chunkToScreenX(b[0]) - cam.chunkToScreenX(a[0]);
		double sy = cam.chunkToScreenZ(b[1]) - cam.chunkToScreenZ(a[1]);
		if (sx == 0 && sy == 0) {
			return fallback;
		}
		return Math.atan2(sy, sx);
	}

	/**
	 * Il goal del trail follower (WP-47): una freccia del colore dell'azione centrata sul goal e ruotata di
	 * {@code angle}, col bordo {@code outline} (nero, {@link #borderOf}; bianco e nero, e più grande, se è il goal corrente
	 * della testa).
	 */
	static void arrow(GuiCanvas g, double cx, double cy, double angle, boolean current, int color,
			int outline) {
		int[][] rows = current ? ARROW_ROWS : SMALL_ARROW_ROWS;
		Matrix3x2fStack pose = g.pose();
		pose.pushMatrix();
		pose.translate((float) cx, (float) cy);
		// Le righe puntano in su (−y, angolo −π/2): si ruota della differenza.
		pose.rotate((float) (angle + Math.PI / 2));
		int border = current ? 2 : 1;
		arrowRows(g, rows, border, outline);
		if (current) {
			arrowRows(g, rows, 1, CURRENT_BORDER);
		}
		arrowRows(g, rows, 0, color);
		// WP-70: riflesso come cresta dalla punta verso il centro
		g.fill(0, rows[1][0], 1, 1, shine(color));
		pose.popMatrix();
	}

	/** Le righe {@code rows} della freccia allargate di {@code grow} px per lato. */
	private static void arrowRows(GuiCanvas g, int[][] rows, int grow, int argb) {
		for (int[] row : rows) {
			g.fill(-row[1] - grow, row[0] - grow, row[1] + 1 + grow, row[0] + 1 + grow, argb);
		}
	}

	/**
	 * Il goal di un <i>Finisci qui</i> (WP-22): quadrato del colore dell'azione con una "X" nera da angolo ad angolo e
	 * il bordo nero (bianco e nero se è il goal corrente della testa), un pixel più grande dei goal normali.
	 */
	private static void finishMarker(GuiCanvas g, int cx, int cy, int r, boolean current, int color, int border) {
		int inner = r;
		square(g, cx, cy, r + 1, border);
		if (current) {
			square(g, cx, cy, r, CURRENT_BORDER);
			inner = r - 1;
		}
		square(g, cx, cy, inner, color);
		// WP-70: riflesso nel triangolo in alto, tra i due bracci della "X"
		g.fill(cx - 1, cy - inner + 1, cx + 1, cy - inner + 2, shine(color));
		for (int i = -inner; i <= inner; i++) {
			g.fill(cx + i, cy + i, cx + i + 1, cy + i + 1, BORDER);
			g.fill(cx + i, cy - i, cx + i + 1, cy - i + 1, BORDER);
		}
	}

	/**
	 * Il numero dell'azione accanto al primo goal disegnato di ogni azione (in alto a destra del marker; in modalità
	 * compatta il goal corrente, o l'ultimo goal se il corrente è fuori dallo schermo); un numero che si sovrappone a uno
	 * già messo salta. {@code markers} è nell'ordine delle code (dall'alto: prima la testa).
	 */
	private static void drawNumbers(GuiCanvas g, Font font, List<Marker> markers) {
		List<int[]> taken = new ArrayList<>();
		Marker last = null;
		for (Marker m : markers) {
			if (last != null && m.sameTask(last)) {
				continue;
			}
			last = m;
			String text = Integer.toString(m.number);
			int r = m.radius();
			int x = (int) Math.round(m.x) + r + 2;
			int y = (int) Math.round(m.y) - r - font.lineHeight + 2;
			int[] rect = {x - 1, y - 1, x + font.width(text) + 1, y + font.lineHeight};
			if (overlapsAny(rect, taken)) {
				continue;
			}
			taken.add(rect);
			g.fill(x - 2, y - 1, x + font.width(text) + 1, y + font.lineHeight, MapTheme.LABEL); // WP-70
			g.drawString(font, text, x, y, TEXT, true);
		}
	}

	private static boolean overlapsAny(int[] r, List<int[]> others) {
		for (int[] o : others) {
			if (r[0] < o[2] && o[0] < r[2] && r[1] < o[3] && o[1] < r[3]) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Le righe del tooltip del goal {@code m}: l'azione (WP-61, {@link #actionLine}), le coordinate del goal nella sua
	 * dimensione in ogni vista e, se {@code remaining} non è {@code NaN} ({@link #tooltipRemaining}: spirale,
	 * <i>Carica l'area</i>, <i>Trail del Nether</i>), i km che mancano a finire l'azione (WP-67,
	 * {@code teoe_map.nav.tooltip.remaining}). Con {@code hidden} (<i>Nascondi coordinate</i>, WP-50) le coordinate
	 * mostrano {@code ???}, come quelle di un'etichetta propria nella prima riga; la distanza resta, perché è relativa
	 * e non rivela una posizione.
	 *
	 * @param remaining la distanza in blocchi, {@code NaN} per nessuna terza riga
	 */
	static List<String> tooltipLines(Marker m, boolean hidden, double remaining) {
		NavTask t = m.ref().task();
		BlockXZ pos = m.ref().pos();
		String action = actionLine(t, m.ref().index(), hidden);
		String coords = ViewManager.dimName(t.dim()).getString() + ": X " + CoordText.of(pos.x(), hidden) + "  Z "
				+ CoordText.of(pos.z(), hidden);
		if (Double.isNaN(remaining)) {
			return List.of(action, coords);
		}
		return List.of(action, coords, remainingLine(remaining).getString());
	}

	/** La terza riga del tooltip: "Mancano 12,3 km" ({@code teoe_map.nav.tooltip.remaining}, WP-67). */
	static Component remainingLine(double blocks) {
		return Component.translatable("teoe_map.nav.tooltip.remaining", distanceText(blocks, false));
	}

	/**
	 * La prima riga del tooltip di un goal e il nome del suo checkpoint sintetico, con le traduzioni della lingua
	 * corrente: vedi {@link #actionLine(NavTask, int, boolean, String, String)}.
	 *
	 * @param goalIndex l'indice del goal nell'azione, da 0
	 */
	static String actionLine(NavTask t, int goalIndex, boolean hidden) {
		BlockXZ first = t.waypoints().getFirst();
		return actionLine(t, goalIndex, hidden,
				Component.translatable("teoe_map.nav.kind." + t.kind().name().toLowerCase(Locale.ROOT)).getString(),
				Component.translatable("teoe_map.nav.goto.label", first.x(), first.z()).getString());
	}

	/**
	 * Il testo dell'azione: il nome e, se l'azione ha più di un goal, {@code x/y} ("Spirale 3/17", "Vai a"). Il nome è
	 * {@code kindName}, tranne l'etichetta di {@code TRAIL_FOLLOW} ("Trail follower (Predictive, Vecchi)") e l'etichetta propria
	 * di un {@code GOTO} ({@link #hasOwnLabel}), mostrate con {@link Navigation#shownLabel} (punto delle migliaia,
	 * {@code ???} con <i>Nascondi coordinate</i>). Java puro.
	 *
	 * @param goalIndex l'indice del goal nell'azione, da 0
	 * @param kindName  il nome tradotto del tipo di azione; non si usa per {@code TRAIL_FOLLOW}
	 * @param gotoLabel l'etichetta che la mod genererebbe ora per il primo goal
	 */
	static String actionLine(NavTask t, int goalIndex, boolean hidden, String kindName, String gotoLabel) {
		String name = switch (t.kind()) {
			case TRAIL_FOLLOW -> Navigation.shownLabel(t, hidden);
			case GOTO -> hasOwnLabel(t, gotoLabel) ? Navigation.shownLabel(t, hidden) : kindName;
			case FINISH, SPIRAL, AREA_SCAN, TRAIL_SCAN -> kindName;
		};
		int goals = t.waypoints().size();
		return goals > 1 ? name + " " + (goalIndex + 1) + "/" + goals : name;
	}

	/**
	 * {@code true} se l'etichetta di {@code t} non è quella che la mod genera per il suo primo goal, quindi l'ha scelta
	 * una mod con {@code NavigationApi.addGoal(dim, x, z, label)}: l'API e {@code nav-queue.json} non lo dicono, si
	 * riconosce dal testo. Generata vuol dire uguale a {@code gotoLabel} (la lingua corrente, anche con un pacchetto di
	 * risorse) o a uno dei {@link #GOTO_LABEL_TEMPLATES}, con le coordinate del goal: una mod che passa lo stesso testo
	 * vale come generata, un'etichetta con altre coordinate no. Un'etichetta vuota non è propria.
	 */
	static boolean hasOwnLabel(NavTask t, String gotoLabel) {
		String label = t.label();
		if (label.isEmpty() || label.equals(gotoLabel)) {
			return false;
		}
		BlockXZ first = t.waypoints().getFirst();
		for (String template : GOTO_LABEL_TEMPLATES) {
			if (label.equals(template.formatted(first.x(), first.z()))) {
				return false;
			}
		}
		return true;
	}

	static void drawTooltip(GuiCanvas g, Font font, List<String> lines, double mx, double my, int screenW,
			int screenH) {
		int tw = 0;
		for (String l : lines) {
			tw = Math.max(tw, font.width(l));
		}
		int bw = tw + 8;
		int bh = lines.size() * (font.lineHeight + 1) + 6;
		int x = (int) mx + 10;
		int y = (int) my + 10;
		if (x + bw > screenW) {
			x = Math.max(0, (int) mx - 10 - bw);
		}
		if (y + bh > screenH) {
			y = Math.max(0, (int) my - 10 - bh);
		}
		MapTheme.tooltip(g, x, y, bw, bh);
		for (int i = 0; i < lines.size(); i++) {
			g.drawString(font, lines.get(i), x + 4, y + 4 + i * (font.lineHeight + 1), i == 0 ? TEXT : TEXT_SECONDARY,
					false);
		}
	}
}
