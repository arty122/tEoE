package com.teoe.map.nav;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapActions;
import com.teoe.map.action.MapMessages;
import com.teoe.map.action.PointContext;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavActions.Destination;
import com.teoe.map.nav.NavActions.GotoAction;
import com.teoe.map.nav.NavActions.Queued;
import com.teoe.map.nav.NavActions.SpiralAction;
import com.teoe.map.view.MapController;

import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Il click della rotellina sulla mappa grande (WP-31): le operazioni più frequenti del menu contestuale in un colpo
 * solo, con le stesse azioni, la stessa coda e gli stessi messaggi.
 * <ul>
 * <li>punto vuoto (o checkpoint): <i>Vai qui</i> ({@link GotoAction}); con {@code Shift} <i>Spirale da qui</i> con
 * giri e gap della config ({@code navSpiralTurns}, {@code navSpiralGap}), senza {@link SpiralScreen};</li>
 * <li>goal in coda: <i>Salta questo goal</i> ({@link NavGoalActions.Skip}); con {@code Shift} <i>Annulla questa
 * azione</i> ({@link NavGoalActions.CancelTask}).</li>
 * </ul>
 * Conta solo {@code Shift}: Ctrl, Alt e gli altri modificatori si ignorano. Gli errori di destinazione (vista custom,
 * spirale nell'End, overlay fuori da Overworld e Nether) arrivano in chat anche dove la voce del menu non
 * comparirebbe. Registrato da {@link #init()} come gestore della rotellina di
 * {@link com.teoe.map.view.MapInputController}. Solo render thread (= main thread).
 */
public final class NavQuickClick {
	/** L'operazione scelta dal click. */
	enum Choice {
		GOTO, SPIRAL, SKIP_GOAL, CANCEL_TASK
	}

	/** Gli esiti di {@link #run}, per i messaggi (nei test si raccolgono). */
	interface Feedback {
		/** Un'azione accodata (<i>Vai qui</i> o spirale). */
		void queued(Queued q);

		/** La destinazione non va bene: niente accodato. */
		void rejected(Destination d);
	}

	private NavQuickClick() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@code MapActions.init()}. */
	public static void init() {
		MapController.get().input().setMiddleClickHandler(NavQuickClick::onMiddleClick);
	}

	/** L'operazione per un click sopra un goal in coda ({@code onGoal}) o no, con i modificatori GLFW. Java puro. */
	static Choice choose(boolean onGoal, int modifiers) {
		boolean shift = (modifiers & GLFW.GLFW_MOD_SHIFT) != 0;
		if (onGoal) {
			return shift ? Choice.CANCEL_TASK : Choice.SKIP_GOAL;
		}
		return shift ? Choice.SPIRAL : Choice.GOTO;
	}

	private static void onMiddleClick(double x, double y, int modifiers) {
		PointContext ctx = MapActions.pointContextAt(x, y);
		if (ctx == null) {
			return;
		}
		try {
			NavQueues queues = Navigation.queues();
			if (queues == null) {
				MapMessages.error(Component.translatable("teoe_map.nav.no_session"));
				return;
			}
			DimKey playerDim = NavActions.playerDim();
			TeoeMapConfig c = TeoeMapConfig.get();
			run(ctx, modifiers, queues, playerDim, c.navSpiralTurns, c.navSpiralGap,
					new Feedback() {
						@Override
						public void queued(Queued q) {
							NavActions.confirm(q);
						}

						@Override
						public void rejected(Destination d) {
							NavActions.reject(d, playerDim);
						}
					});
		} catch (RuntimeException | LinkageError e) { // come MapActions.execute: niente crash
			TeoeMapClient.LOGGER.error("Errore nel click della rotellina sulla mappa", e);
			MapMessages.error(MapMessages.withDetail(Component.translatable("teoe_map.action.error"),
					Component.literal("middle_click")));
		}
	}

	/**
	 * Il click della rotellina senza Minecraft (per i test): sceglie con {@link #choose} ed esegue l'azione del menu
	 * corrispondente sulle code {@code queues}.
	 *
	 * @param turns     giri della spirale ({@code navSpiralTurns})
	 * @param gapChunks distanza tra i giri in chunk della dimensione della coda ({@code navSpiralGap})
	 * @return l'operazione eseguita (o tentata, se la destinazione è stata rifiutata)
	 */
	static Choice run(PointContext ctx, int modifiers, NavQueues queues, @Nullable DimKey playerDim, int turns,
			int gapChunks, Feedback feedback) {
		Choice choice = choose(NavGoalActions.goalOf(ctx, queues) != null, modifiers);
		switch (choice) {
			case GOTO -> {
				Destination d = GotoAction.run(ctx, queues, playerDim, feedback::queued);
				if (!d.ok()) {
					feedback.rejected(d);
				}
			}
			case SPIRAL -> {
				Destination d = NavActions.destination(ctx, playerDim);
				if (d.ok()) {
					DimKey dim = Objects.requireNonNull(d.dim());
					feedback.queued(SpiralAction.enqueue(queues, dim, SpiralAction.center(ctx, dim), turns, gapChunks));
				} else {
					feedback.rejected(d);
				}
			}
			case SKIP_GOAL -> new NavGoalActions.Skip(() -> queues).execute(ctx);
			case CANCEL_TASK -> new NavGoalActions.CancelTask(() -> queues).execute(ctx);
		}
		return choice;
	}

	/** Un {@link Feedback} che passa le azioni accodate a {@code queued} e ignora i rifiuti (per i test). */
	static Feedback onQueued(Consumer<Queued> queued) {
		return new Feedback() {
			@Override
			public void queued(Queued q) {
				queued.accept(q);
			}

			@Override
			public void rejected(Destination d) {
			}
		};
	}
}
