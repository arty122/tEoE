package com.teoe.map.nav;

import com.teoe.map.action.MapAction;
import com.teoe.map.action.MapMessages;
import com.teoe.map.action.PointContext;
import com.teoe.map.checkpoint.Checkpoint;

import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Supplier;

/**
 * Le azioni di punto sui goal della coda (WP-16, SPEC §15.2): disponibili solo se il marker sotto il cursore è il
 * {@link Checkpoint} sintetico di un goal ancora in coda ({@link NavQueue#goalFor}), registrate da
 * {@link NavActions} con {@code order} 21..23:
 * <ul>
 * <li><i>Salta questo goal</i> ({@value #SKIP_ID}): toglie solo quel goal; se è il goal corrente della testa passa da
 * {@link NavQueue#skipGoal()};</li>
 * <li><i>Annulla questa azione</i> ({@value #CANCEL_TASK_ID}): toglie l'azione del goal, anche se non è in testa;</li>
 * <li><i>Svuota la coda</i> ({@value #CLEAR_ID}): la coda del goal.</li>
 * </ul>
 * Agiscono sulla coda del goal (WP-20: quella della dimensione della sua azione), qualunque sia la dimensione del
 * giocatore. Il runner si accorge delle modifiche al tick successivo. La conferma va nell'action bar, un goal non più
 * in coda è un errore in chat (WP-50); coordinate ed etichette rispettano <i>Nascondi coordinate</i>.
 */
public final class NavGoalActions {
	public static final String SKIP_ID = "teoe_map:nav_skip";
	public static final String CANCEL_TASK_ID = "teoe_map:nav_cancel_task";
	public static final String CLEAR_ID = "teoe_map:nav_clear";

	private NavGoalActions() {
	}

	/** Le tre azioni, nell'ordine del menu, sulle code della sessione ({@link Navigation#queues()}). */
	public static List<MapAction<PointContext>> all() {
		return all(Navigation::queues);
	}

	/** Le tre azioni su code date (per i test). */
	public static List<MapAction<PointContext>> all(Supplier<@Nullable NavQueues> queues) {
		return List.of(new Skip(queues), new CancelTask(queues), new Clear(queues));
	}

	/** Il goal del marker sotto il cursore, se è un goal ancora in una coda. */
	static NavQueue.@Nullable GoalRef goalOf(PointContext ctx, @Nullable NavQueues queues) {
		Checkpoint c = ctx.checkpoint();
		return c == null || queues == null ? null : queues.goalFor(c.id());
	}

	/** <i>Annulla questa azione</i>, anche dall'elenco del Goal Manager (WP-144): toglie {@code task} e lo conferma. */
	static void cancel(NavQueue q, NavTask task) {
		q.cancelTask(task.id());
		MapMessages.info(Component.translatable("teoe_map.nav.cancelled", Navigation.shownLabel(task)));
	}

	/** Base comune: disponibile solo su un goal in coda. */
	private abstract static class GoalAction implements MapAction<PointContext> {
		final Supplier<@Nullable NavQueues> queues;

		GoalAction(Supplier<@Nullable NavQueues> queues) {
			this.queues = queues;
		}

		@Override
		public boolean isAvailable(PointContext ctx) {
			return goalOf(ctx, queues.get()) != null;
		}

		@Override
		public void execute(PointContext ctx) {
			NavQueues all = queues.get();
			NavQueue.GoalRef ref = goalOf(ctx, all);
			if (all == null || ref == null) { // raggiunto o tolto mentre il menu era aperto
				MapMessages.error(Component.translatable("teoe_map.nav.goal.gone"));
				return;
			}
			run(all.queueOf(ref), ref);
		}

		/** @param q la coda del goal */
		abstract void run(NavQueue q, NavQueue.GoalRef ref);
	}

	static final class Skip extends GoalAction {
		Skip(Supplier<@Nullable NavQueues> queue) {
			super(queue);
		}

		@Override
		public String id() {
			return SKIP_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.nav_skip");
		}

		@Override
		public int order() {
			return 21;
		}

		@Override
		void run(NavQueue q, NavQueue.GoalRef ref) {
			NavTask head = q.head();
			if (head != null && head.id().equals(ref.task().id()) && ref.isCurrent()) {
				q.skipGoal();
			} else {
				q.removeGoal(ref.task().id(), ref.index());
			}
			MapMessages.info(Navigation.skipped(ref.pos(), MapMessages.coordsHidden()));
		}
	}

	static final class CancelTask extends GoalAction {
		CancelTask(Supplier<@Nullable NavQueues> queue) {
			super(queue);
		}

		@Override
		public String id() {
			return CANCEL_TASK_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.nav_cancel_task");
		}

		@Override
		public int order() {
			return 22;
		}

		@Override
		void run(NavQueue q, NavQueue.GoalRef ref) {
			cancel(q, ref.task());
		}
	}

	static final class Clear extends GoalAction {
		Clear(Supplier<@Nullable NavQueues> queue) {
			super(queue);
		}

		@Override
		public String id() {
			return CLEAR_ID;
		}

		@Override
		public Component label(PointContext ctx) {
			return Component.translatable("teoe_map.action.nav_clear");
		}

		@Override
		public int order() {
			return 23;
		}

		@Override
		void run(NavQueue q, NavQueue.GoalRef ref) {
			q.clear();
			MapMessages.info(Component.translatable("teoe_map.nav.cleared", Navigation.queueName(q.dim())));
		}
	}
}
