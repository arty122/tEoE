package com.teoe.map.nav;

import com.teoe.map.action.AreaContext;
import com.teoe.map.action.MapMessages;
import com.teoe.map.action.PointContext;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.link.GoalMessage;
import com.teoe.map.link.GoalMessage.Outcome;
import com.teoe.map.link.GoalMessage.Space;
import com.teoe.map.link.LinkClient;
import com.teoe.map.nav.NavActions.AreaScanAction;
import com.teoe.map.nav.NavActions.Destination;
import com.teoe.map.nav.NavActions.Queued;
import com.teoe.map.nav.NavActions.SpiralAction;
import com.teoe.map.nav.NavActions.TrailScanAction;
import com.teoe.map.view.GoalMode.Tool;

import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Le code su cui agisce un gesto sulla mappa o nel Goal Manager (WP-147, guida §16.5): le proprie ({@link Own}) o quelle
 * dell'altro giocatore scelto ({@link Other}). È <b>l'unico punto di scelta</b>: menu, rotellina, elenco, strumenti,
 * {@link SpiralScreen} e bottone <i>Pausa / Riprendi</i> passano da qui e non toccano mai {@link Navigation#queues()},
 * così con un altro scelto le proprie code non possono cambiare. Conferme e rifiuti li mostra il bersaglio.
 * <p>
 * Chi tiene un bersaglio lo tiene fisso: quello di un'istanza uscita manda ancora a lei, e quindi dà un errore. Solo
 * render thread (= main thread).
 */
interface GoalTarget {
	/** Dove entra un'azione in fondo a ogni coda: menu e rotellina. */
	Function<DimKey, InsertPoint> AT_END = dim -> InsertPoint.END;

	/** Le code da mostrare e in cui cercare i goal, <b>da non modificare</b>; {@code null} se non ci sono (ancora). */
	@Nullable NavQueues queues();

	/** Il nome dell'altro giocatore; {@code null} per le proprie code. */
	@Nullable String name();

	/** La dimensione del giocatore di queste code. */
	@Nullable DimKey playerDim();

	/** {@code true} se le azioni che accodano hanno senso adesso: decide se compaiono nel menu. */
	boolean available();

	/**
	 * Mette in coda l'azione di uno strumento a punto.
	 *
	 * @param at il punto d'inserimento di ogni coda; <i>Segui la trail</i> va sempre in fondo
	 */
	void point(Tool tool, PointContext ctx, int turns, int gapChunks, Function<DimKey, InsertPoint> at);

	/** Mette in fondo alla coda di {@code dim} una spirale centrata in {@code center} (blocchi di {@code dim}). */
	void spiral(DimKey dim, BlockXZ center, int turns, int gapChunks);

	/** Uno strumento d'area: le due scansioni, o la cancellazione dei goal. */
	void area(Tool tool, AreaContext ctx, Function<DimKey, InsertPoint> at);

	void removeGoal(NavQueue.GoalRef ref);

	void cancel(NavTask task);

	/** Sposta {@code task} nel punto {@code at} della sua coda, com'è adesso in {@link #queues()}. */
	void move(NavTask task, InsertPoint at);

	void clear(DimKey dim);

	/** Mette in pausa o riprende la navigazione; niente se è già così. */
	void setRunning(boolean running);

	/** {@code true} se c'è già un comando in corso su {@code task}: la sua riga è attenuata e non ne accetta un altro. */
	default boolean busy(NavTask task) {
		return false;
	}

	/** Come {@link #busy}, per il bottone <i>Pausa / Riprendi</i>. */
	default boolean pauseBusy() {
		return false;
	}

	/** Gli esiti sulle proprie code; nei test si raccolgono. */
	interface Feedback {
		/** @param at il punto in cui è entrata */
		void queued(Queued q, InsertPoint at);

		void rejected(Destination d, @Nullable DimKey playerDim);

		/** Nessuna sessione, o code non ancora caricate. */
		void noNavigation();

		/** Una modifica fatta. */
		void done(Component text);
	}

	/** Le code di questo giocatore. */
	final class Own implements GoalTarget {
		private final Supplier<@Nullable NavQueues> queues;
		private final Supplier<@Nullable DimKey> playerDim;
		private final Runnable togglePause;
		private final Feedback feedback;

		Own(Supplier<@Nullable NavQueues> queues, Supplier<@Nullable DimKey> playerDim, Runnable togglePause,
				Feedback feedback) {
			this.queues = queues;
			this.playerDim = playerDim;
			this.togglePause = togglePause;
			this.feedback = feedback;
		}

		@Override
		public @Nullable NavQueues queues() {
			return queues.get();
		}

		@Override
		public @Nullable String name() {
			return null;
		}

		@Override
		public @Nullable DimKey playerDim() {
			return playerDim.get();
		}

		@Override
		public boolean available() {
			return Navigation.current() != null;
		}

		@Override
		public void point(Tool tool, PointContext ctx, int turns, int gapChunks, Function<DimKey, InsertPoint> at) {
			if (tool == Tool.FOLLOW) {
				Navigation.startFollow(ctx);
				return;
			}
			with(q -> {
				DimKey player = playerDim();
				Destination d = GoalTools.place(tool, ctx, q, player, at, turns, gapChunks,
						added -> feedback.queued(added, at.apply(added.queue().dim())));
				if (!d.ok()) {
					feedback.rejected(d, player);
				}
			});
		}

		@Override
		public void spiral(DimKey dim, BlockXZ center, int turns, int gapChunks) {
			with(q -> feedback.queued(SpiralAction.enqueue(q, dim, center, turns, gapChunks), InsertPoint.END));
		}

		@Override
		public void area(Tool tool, AreaContext ctx, Function<DimKey, InsertPoint> at) {
			with(q -> {
				switch (tool) {
					case SCAN_AREA -> {
						DimKey dim = Objects.requireNonNull(AreaScanAction.queueDim(ctx.view()));
						InsertPoint p = at.apply(dim);
						feedback.queued(AreaScanAction.run(ctx, q, dim, p), p);
					}
					case SCAN_TRAILS -> {
						InsertPoint p = at.apply(DimKey.OVERWORLD); // letto adesso, usato quando il percorso è pronto
						TrailScanAction.run(ctx, p, added -> feedback.queued(added, p));
					}
					case DELETE -> {
						NavQueue.Removed r = GoalTools.delete(q, ctx.view(), ctx.shape());
						feedback.done(deleted(r.goals(), r.tasks()));
					}
					default -> throw new IllegalArgumentException(tool.name());
				}
			});
		}

		@Override
		public void removeGoal(NavQueue.GoalRef ref) {
			with(q -> {
				NavGoalActions.remove(q.queueOf(ref), ref);
				feedback.done(removed(ref));
			});
		}

		@Override
		public void cancel(NavTask task) {
			with(q -> {
				q.get(task.dim()).cancelTask(task.id());
				feedback.done(cancelled(task));
			});
		}

		@Override
		public void move(NavTask task, InsertPoint at) {
			with(q -> q.get(task.dim()).move(task.id(), at.after()));
		}

		@Override
		public void clear(DimKey dim) {
			with(q -> {
				q.get(dim).clear();
				feedback.done(cleared(dim));
			});
		}

		@Override
		public void setRunning(boolean running) {
			with(q -> {
				if (q.isRunning() != running) {
					togglePause.run();
				}
			});
		}

		private void with(Consumer<NavQueues> action) {
			NavQueues q = queues.get();
			if (q == null) {
				feedback.noNavigation();
			} else {
				action.accept(q);
			}
		}
	}

	/**
	 * Le code di un'altra istanza della stanza: ogni gesto le manda un comando ({@link GoalMessage.Order}). Nessuno stato
	 * locale finto: quello che si vede cambia quando arriva la coda aggiornata, e fino ad allora quello che ha un comando in
	 * corso non ne accetta un altro.
	 */
	final class Other implements GoalTarget {
		/** Dopo questo tempo un comando non blocca più, qualunque cosa sia successa. */
		static final long BUSY_NANOS = 5_000_000_000L;
		private static final String PAUSE = "pause";

		/** {@link com.teoe.map.session.LinkBinding#sendCommand}. */
		interface Sender {
			void send(long player, GoalMessage.Order order, Consumer<LinkClient.Answer> outcome);
		}

		/** Un'azione è entrata nella coda di {@code dim}, nel punto {@code at}. */
		interface Added {
			void added(Other target, DimKey dim, InsertPoint at, UUID task);
		}

		/** Un comando mandato, finché blocca quello su cui agisce. */
		private static final class Pending {
			final long until;
			/** Quello che cambia quando arriva la coda aggiornata; si confronta per identità. */
			final Supplier<Object> state;
			/** {@link #state} all'arrivo della conferma; {@code null} finché non arriva. */
			@Nullable Object confirmed;

			Pending(long until, Supplier<Object> state) {
				this.until = until;
				this.state = state;
			}
		}

		private final Sender sender;
		private final Added added;
		private final IntSupplier rowGap;
		private final LongSupplier clock;
		private GoalPlayers.Other player;
		/** Per id di goal o di azione, per dimensione (tutta la coda) o {@link #PAUSE}. */
		private final Map<Object, Pending> pending = new HashMap<>();

		/** @param rowGap la distanza tra le righe delle scansioni, in chunk: è di chi comanda */
		Other(GoalPlayers.Other player, Sender sender, Added added, IntSupplier rowGap, LongSupplier clock) {
			this.player = player;
			this.sender = sender;
			this.added = added;
			this.rowGap = rowGap;
			this.clock = clock;
		}

		/** Le ultime notizie dello stesso giocatore. */
		void update(GoalPlayers.Other now) {
			player = now;
		}

		long id() {
			return player.id();
		}

		@Override
		public @Nullable NavQueues queues() {
			return player.queues();
		}

		@Override
		public String name() {
			return player.name();
		}

		@Override
		public @Nullable DimKey playerDim() {
			return player.dim();
		}

		/** Senza le sue code non si sa dove finirebbe l'azione. */
		@Override
		public boolean available() {
			return player.queues() != null;
		}

		@Override
		public void point(Tool tool, PointContext ctx, int turns, int gapChunks, Function<DimKey, InsertPoint> at) {
			DimKey dim = tool == Tool.FOLLOW ? null : NavActions.destination(ctx, playerDim()).dim();
			add(NavActions.isOverlay(ctx) ? Space.OVERLAY : Space.of(ctx.viewDim()), dim, at,
					GoalTools.pointAction(tool, ctx, turns, gapChunks));
		}

		/** Coda e centro sono quelli scelti, anche se intanto il giocatore ha cambiato dimensione. */
		@Override
		public void spiral(DimKey dim, BlockXZ center, int turns, int gapChunks) {
			send(new GoalMessage.Add(Objects.requireNonNull(Space.of(dim)), GoalMessage.Place.END,
					new GoalMessage.Spiral(center.x(), center.z(), turns, gapChunks)), InsertPoint.END);
		}

		@Override
		public void area(Tool tool, AreaContext ctx, Function<DimKey, InsertPoint> at) {
			Space view = GoalTools.spaceOf(ctx.view());
			switch (tool) {
				case SCAN_AREA -> add(view, AreaScanAction.queueDim(ctx.view()), at,
						new GoalMessage.ScanArea(ctx.shape(), rowGap.getAsInt()));
				case SCAN_TRAILS -> add(view, DimKey.OVERWORLD, at,
						new GoalMessage.ScanTrails(ctx.shape(), rowGap.getAsInt()));
				case DELETE -> {
					if (known(view)) {
						edit(new GoalMessage.DeleteArea(view, ctx.shape()), o -> deleted(o.goals(), o.tasks()), ok -> {
						});
					}
				}
				default -> throw new IllegalArgumentException(tool.name());
			}
		}

		@Override
		public void removeGoal(NavQueue.GoalRef ref) {
			NavTask t = ref.task();
			if (!busy(t) && !blocked(ref.id())) {
				edit(new GoalMessage.RemoveGoal(t.id(), ref.index(), ref.pos().x(), ref.pos().z()), ref.id(),
						() -> tasks(t.dim()), o -> removed(ref));
			}
		}

		@Override
		public void cancel(NavTask task) {
			if (!busy(task)) {
				edit(new GoalMessage.CancelTask(task.id()), task.id(), () -> tasks(task.dim()), o -> cancelled(task));
			}
		}

		@Override
		public void move(NavTask task, InsertPoint at) {
			List<NavTask> tasks = tasks(task.dim());
			UUID id = task.id();
			UUID before = null; // quella che oggi la precede
			UUID prev = null;
			UUID next = null;
			boolean found = at.kind() == InsertPoint.Kind.START; // il punto è già passato
			for (int i = 0; i < tasks.size(); i++) {
				UUID t = tasks.get(i).id();
				if (t.equals(id)) {
					before = i == 0 ? null : tasks.get(i - 1).id();
					continue;
				}
				if (found && next == null) {
					next = t;
				}
				if (at.isAfter(t)) {
					found = true;
					prev = t;
				}
			}
			if (busy(task) || prev == null && next == null || Objects.equals(before, prev)) {
				return; // da sola nella coda, o già lì
			}
			edit(new GoalMessage.MoveTask(id, prev, next), id, () -> tasks(task.dim()),
					o -> Component.translatable("teoe_map.goals.moved", Navigation.shownLabel(task)));
		}

		@Override
		public void clear(DimKey dim) {
			if (!blocked(dim)) {
				edit(new GoalMessage.ClearQueue(dim), dim, () -> tasks(dim), o -> cleared(dim));
			}
		}

		@Override
		public void setRunning(boolean running) {
			if (!pauseBusy()) {
				edit(running ? new GoalMessage.Resume() : new GoalMessage.Pause(), PAUSE, this::isRunning,
						o -> running ? Component.translatable("teoe_map.nav.resumed",
								o.queue() == null ? "?" : Navigation.queueName(o.queue()))
								: Component.translatable("teoe_map.nav.paused"));
			}
		}

		@Override
		public boolean busy(NavTask task) {
			return blocked(task.id()) || blocked(task.dim());
		}

		@Override
		public boolean pauseBusy() {
			return blocked(PAUSE);
		}

		private List<NavTask> tasks(DimKey dim) {
			NavQueues q = player.queues();
			return q == null ? List.of() : q.get(dim).tasks();
		}

		private Object isRunning() {
			NavQueues q = player.queues();
			return q != null && q.isRunning() ? Boolean.TRUE : Boolean.FALSE;
		}

		private boolean blocked(Object what) {
			Pending p = pending.get(what);
			if (p == null) {
				return false;
			}
			// le liste sono immutabili e si sostituiscono: basta l'identità, senza guardare i goal
			if (clock.getAsLong() - p.until >= 0 || p.confirmed != null && p.confirmed != p.state.get()) {
				pending.remove(what);
				return false;
			}
			return true;
		}

		/** @param dim la coda in cui dovrebbe finire; {@code null} = in fondo (<i>Segui la trail</i>, o non si sa) */
		private void add(@Nullable Space view, @Nullable DimKey dim, Function<DimKey, InsertPoint> at,
				GoalMessage.Action action) {
			if (known(view)) {
				InsertPoint p = dim == null ? InsertPoint.END : at.apply(dim);
				send(new GoalMessage.Add(view, GoalTools.placeOf(p), action), p);
			}
		}

		/** Una vista custom, o le sue code non arrivate: niente comando, un errore. */
		private boolean known(@Nullable Space view) {
			String error = player.queues() == null ? GoalTools.OTHER_QUEUES : view == null ? GoalTools.WRONG_VIEW : null;
			if (error != null) {
				MapMessages.error(Component.translatable(error));
			}
			return error == null;
		}

		/** L'esito può arrivare minuti dopo, con un altro giocatore scelto o la mappa chiusa. */
		private void send(GoalMessage.Add order, InsertPoint at) {
			sender.send(player.id(), order, a -> {
				Outcome o = a.outcome();
				report(GoalTools.outcomeText(name(), o), GoalTools.isRefusal(o.result()));
				if (o.result() == GoalMessage.Result.ADDED && o.queue() != null && a.task() != null) {
					added.added(this, o.queue(), at, a.task());
				}
			});
		}

		/**
		 * @param what  quello che il comando blocca
		 * @param state quello che cambia quando arriva la coda aggiornata
		 * @param done  la conferma, senza il nome
		 */
		private void edit(GoalMessage.Edit order, Object what, Supplier<Object> state,
				Function<Outcome, Component> done) {
			Pending p = new Pending(clock.getAsLong() + BUSY_NANOS, state);
			pending.put(what, p);
			edit(order, done, ok -> {
				if (ok) {
					p.confirmed = state.get();
				} else {
					pending.remove(what, p);
				}
			});
		}

		private void edit(GoalMessage.Edit order, Function<Outcome, Component> done, Consumer<Boolean> finished) {
			sender.send(player.id(), order, a -> {
				Outcome o = a.outcome();
				boolean refused = o.result() != GoalMessage.Result.DONE;
				report(refused ? GoalTools.outcomeText(name(), o) : GoalTools.doneText(name(), done.apply(o), o), refused);
				finished.accept(!refused);
			});
		}

		private static void report(Component text, boolean refused) {
			if (refused) {
				MapMessages.error(text);
			} else {
				MapMessages.info(text);
			}
		}
	}

	// ------------------------------------------------------------------ conferme, uguali per le proprie code e le altre

	private static Component removed(NavQueue.GoalRef ref) {
		return Navigation.skipped(ref.pos(), MapMessages.coordsHidden());
	}

	private static Component cancelled(NavTask task) {
		return Component.translatable("teoe_map.nav.cancelled", Navigation.shownLabel(task));
	}

	private static Component cleared(DimKey dim) {
		return Component.translatable("teoe_map.nav.cleared", Navigation.queueName(dim));
	}

	private static Component deleted(int goals, int tasks) {
		return goals == 0 ? Component.translatable("teoe_map.goals.deleted.none")
				: Component.translatable("teoe_map.goals.deleted", goals, tasks);
	}
}
