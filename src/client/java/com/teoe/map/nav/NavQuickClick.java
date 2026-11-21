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
import com.teoe.map.pin.PinActions;
import com.teoe.map.pin.PinStore;
import com.teoe.map.pin.Pins;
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
 * azione</i> ({@link NavGoalActions.CancelTask});</li>
 * <li>pin (WP-79), con o senza {@code Shift}: lo toglie ({@link PinActions#remove});</li>
 * <li>con {@code Ctrl} (anche con {@code Shift}): aggiunge un pin sul blocco sotto il cursore
 * ({@link PinActions#add}), anche sopra un goal o un checkpoint; sopra un pin nulla.</li>
 * </ul>
 * Il marker sotto il cursore è quello del layer più in alto ({@link PointContext}: goal, checkpoint, poi pin), quindi su
 * un goal sopra un pin la rotellina agisce sul goal. Alt e gli altri modificatori si ignorano. Gli errori di
 * destinazione (vista custom, spirale nell'End, overlay fuori da Overworld e Nether) arrivano in chat anche dove la voce
 * del menu non comparirebbe. Registrato da {@link #init()} come gestore della rotellina di
 * {@link com.teoe.map.view.MapInputController}. Solo render thread (= main thread).
 */
public final class NavQuickClick {
	/** L'operazione scelta dal click. */
	enum Choice {
		GOTO, SPIRAL, SKIP_GOAL, CANCEL_TASK,
		/** Ctrl: un pin nuovo sul blocco sotto il cursore (WP-79). */
		ADD_PIN,
		/** Rotellina su un pin: lo toglie (WP-79). */
		REMOVE_PIN,
		/** Ctrl su un pin: nessun effetto, nessun messaggio (WP-79). */
		NONE
	}

	/** Gli esiti di {@link #run}, per i messaggi (nei test si raccolgono). */
	interface Feedback {
		/** Un'azione accodata (<i>Vai qui</i> o spirale). */
		void queued(Queued q);

		/** La destinazione non va bene: niente accodato. */
		void rejected(Destination d);

		/** Una scelta della navigazione senza code (nessuna sessione). */
		void noNavigation();

		/** L'esito di un'aggiunta o di una rimozione di un pin (WP-79). */
		void pin(PinActions.Result result);
	}

	private NavQuickClick() {
	}

	/** Chiamato una volta da {@code onInitializeClient}, dopo {@code MapActions.init()}. */
	public static void init() {
		MapController.get().input().setMiddleClickHandler(NavQuickClick::onMiddleClick);
	}

	/**
	 * L'operazione per un click sopra un goal in coda ({@code onGoal}), un pin ({@code onPin}, solo se nessun goal o
	 * checkpoint sta sopra) o un punto, con i modificatori GLFW. Java puro.
	 */
	static Choice choose(boolean onGoal, boolean onPin, int modifiers) {
		boolean shift = (modifiers & GLFW.GLFW_MOD_SHIFT) != 0;
		boolean ctrl = (modifiers & GLFW.GLFW_MOD_CONTROL) != 0;
		if (ctrl) {
			return onPin ? Choice.NONE : Choice.ADD_PIN;
		}
		if (onGoal) {
			return shift ? Choice.CANCEL_TASK : Choice.SKIP_GOAL;
		}
		if (onPin) {
			return Choice.REMOVE_PIN;
		}
		return shift ? Choice.SPIRAL : Choice.GOTO;
	}

	private static void onMiddleClick(double x, double y, int modifiers) {
		PointContext ctx = MapActions.pointContextAt(x, y);
		if (ctx == null) {
			return;
		}
		try {
			DimKey playerDim = NavActions.playerDim();
			TeoeMapConfig c = TeoeMapConfig.get();
			run(ctx, modifiers, Navigation.queues(), Pins.current(), playerDim, c.navSpiralTurns, c.navSpiralGap,
					System.currentTimeMillis(), new Feedback() {
						@Override
						public void queued(Queued q) {
							NavActions.confirm(q);
						}

						@Override
						public void rejected(Destination d) {
							NavActions.reject(d, playerDim);
						}

						@Override
						public void noNavigation() {
							MapMessages.error(Component.translatable("teoe_map.nav.no_session"));
						}

						@Override
						public void pin(PinActions.Result result) {
							PinActions.report(result);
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
	 * corrispondente sulle code {@code queues} o sui pin {@code pins}.
	 *
	 * @param queues    le code della sessione; {@code null} senza sessione ({@link Feedback#noNavigation()} per le scelte
	 *                  della navigazione)
	 * @param pins      i pin della sessione; {@code null} senza sessione
	 * @param turns     giri della spirale ({@code navSpiralTurns})
	 * @param gapChunks distanza tra i giri in chunk della dimensione della coda ({@code navSpiralGap})
	 * @param nowMillis l'istante di creazione di un pin nuovo
	 * @return l'operazione eseguita (o tentata, se rifiutata)
	 */
	static Choice run(PointContext ctx, int modifiers, @Nullable NavQueues queues, @Nullable PinStore pins,
			@Nullable DimKey playerDim, int turns, int gapChunks, long nowMillis, Feedback feedback) {
		Choice choice = choose(NavGoalActions.goalOf(ctx, queues) != null, ctx.pin() != null, modifiers);
		switch (choice) {
			case ADD_PIN -> feedback.pin(PinActions.add(ctx, playerDim, pins, nowMillis));
			case REMOVE_PIN -> feedback.pin(PinActions.remove(Objects.requireNonNull(ctx.pin()), pins));
			case NONE -> {
			}
			default -> {
				if (queues == null) {
					feedback.noNavigation();
				} else {
					runNav(choice, ctx, queues, playerDim, turns, gapChunks, feedback);
				}
			}
		}
		return choice;
	}

	private static void runNav(Choice choice, PointContext ctx, NavQueues queues, @Nullable DimKey playerDim,
			int turns, int gapChunks, Feedback feedback) {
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
			default -> throw new IllegalArgumentException(choice.name());
		}
	}

	/** Un {@link Feedback} che passa le azioni accodate a {@code queued} e ignora il resto (per i test). */
	static Feedback onQueued(Consumer<Queued> queued) {
		return new Feedback() {
			@Override
			public void queued(Queued q) {
				queued.accept(q);
			}

			@Override
			public void rejected(Destination d) {
			}

			@Override
			public void noNavigation() {
			}

			@Override
			public void pin(PinActions.Result result) {
			}
		};
	}
}
