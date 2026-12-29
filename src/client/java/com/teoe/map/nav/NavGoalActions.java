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
 * giocatore, nel {@link GoalTarget} di adesso: le proprie code o quelle dell'altro giocatore scelto nel Goal Manager
 * (WP-147). Il runner si accorge delle modifiche al tick successivo. Un goal non più in coda è un errore in chat (WP-50).
 */
public final class NavGoalActions {
	public static final String SKIP_ID = "teoe_map:nav_skip";
	public static final String CANCEL_TASK_ID = "teoe_map:nav_cancel_task";
	public static final String CLEAR_ID = "teoe_map:nav_clear";

	private NavGoalActions() {
	}

	/** Le tre azioni, nell'ordine del menu, sulle code che il Goal Manager mostra ({@link GoalTools#target()}). */
	public static List<MapAction<PointContext>> all() {
		return all(() -> GoalTools.get().target());
	}

	/** Le tre azioni su un bersaglio dato (per i test). */
	static List<MapAction<PointContext>> all(Supplier<GoalTarget> target) {
		return List.of(new Skip(target), new CancelTask(target), new Clear(target));
	}

	/** Il goal del marker sotto il cursore, se è un goal ancora in una coda. */
	static NavQueue.@Nullable GoalRef goalOf(PointContext ctx, @Nullable NavQueues queues) {
		Checkpoint c = ctx.checkpoint();
		return c == null || queues == null ? null : queues.goalFor(c.id());
	}

	/** Toglie il goal {@code ref} da {@code q}, la sua coda; quello corrente della testa si salta. */
	static void remove(NavQueue q, NavQueue.GoalRef ref) {
		NavTask head = q.head();
		if (head != null && head.id().equals(ref.task().id()) && ref.isCurrent()) {
			q.skipGoal();
		} else {
			q.removeGoal(ref.task().id(), ref.index());
		}
	}

	/** Base comune: disponibile solo su un goal in coda. */
	private abstract static class GoalAction implements MapAction<PointContext> {
		private final Supplier<GoalTarget> target;

		GoalAction(Supplier<GoalTarget> target) {
			this.target = target;
		}

		@Override
		public boolean isAvailable(PointContext ctx) {
			return goalOf(ctx, target.get().queues()) != null;
		}

		@Override
		public boolean navigation() {
			return true;
		}

		@Override
		public void execute(PointContext ctx) {
			GoalTarget t = target.get();
			NavQueue.GoalRef ref = goalOf(ctx, t.queues());
			if (ref == null) { // raggiunto o tolto mentre il menu era aperto
				MapMessages.error(Component.translatable("teoe_map.nav.goal.gone"));
				return;
			}
			run(t, ref);
		}

		abstract void run(GoalTarget target, NavQueue.GoalRef ref);
	}

	static final class Skip extends GoalAction {
		Skip(Supplier<GoalTarget> target) {
			super(target);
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
		void run(GoalTarget target, NavQueue.GoalRef ref) {
			target.removeGoal(ref);
		}
	}

	static final class CancelTask extends GoalAction {
		CancelTask(Supplier<GoalTarget> target) {
			super(target);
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
		void run(GoalTarget target, NavQueue.GoalRef ref) {
			target.cancel(ref.task());
		}
	}

	static final class Clear extends GoalAction {
		Clear(Supplier<GoalTarget> target) {
			super(target);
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
		void run(GoalTarget target, NavQueue.GoalRef ref) {
			target.clear(ref.task().dim());
		}
	}
}
