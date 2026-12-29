package com.teoe.map.nav;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.action.MapActions;
import com.teoe.map.action.MapMessages;
import com.teoe.map.action.PointContext;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavActions.GotoAction;
import com.teoe.map.pin.PinActions;
import com.teoe.map.pin.PinStore;
import com.teoe.map.pin.Pins;
import com.teoe.map.view.GoalMode.Tool;
import com.teoe.map.view.MapController;

import net.minecraft.network.chat.Component;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Il click della rotellina sulla mappa grande (WP-31): le operazioni più frequenti del menu contestuale in un colpo
 * solo, con le stesse azioni, la stessa coda e gli stessi messaggi. Le code sono quelle di {@link GoalTools#target()}
 * (WP-147), i pin sempre di questa istanza.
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
			run(ctx, modifiers, GoalTools.get().target(), Pins.current(), playerDim, c.navSpiralTurns, c.navSpiralGap,
					System.currentTimeMillis(), PinActions::report);
		} catch (RuntimeException | LinkageError e) { // come MapActions.execute: niente crash
			TeoeMapClient.LOGGER.error("Errore nel click della rotellina sulla mappa", e);
			MapMessages.error(MapMessages.withDetail(Component.translatable("teoe_map.action.error"),
					Component.literal("middle_click")));
		}
	}

	/**
	 * Il click della rotellina senza Minecraft (per i test): sceglie con {@link #choose} ed esegue l'azione del menu
	 * corrispondente sulle code di {@code target}, in fondo, o sui pin {@code pins}, che sono sempre di questa istanza.
	 *
	 * @param pins      i pin della sessione; {@code null} senza sessione
	 * @param playerDim la dimensione di questo giocatore, per i pin
	 * @param turns     giri della spirale ({@code navSpiralTurns})
	 * @param gapChunks distanza tra i giri in chunk della dimensione della coda ({@code navSpiralGap})
	 * @param nowMillis l'istante di creazione di un pin nuovo
	 * @param pinResult riceve l'esito di un'aggiunta o di una rimozione di un pin (WP-79)
	 * @return l'operazione eseguita (o tentata, se rifiutata)
	 */
	static Choice run(PointContext ctx, int modifiers, GoalTarget target, @Nullable PinStore pins,
			@Nullable DimKey playerDim, int turns, int gapChunks, long nowMillis, Consumer<PinActions.Result> pinResult) {
		NavQueue.GoalRef goal = NavGoalActions.goalOf(ctx, target.queues());
		Choice choice = choose(goal != null, ctx.pin() != null, modifiers);
		switch (choice) {
			case ADD_PIN -> pinResult.accept(PinActions.add(ctx, playerDim, pins, nowMillis));
			case REMOVE_PIN -> pinResult.accept(PinActions.remove(Objects.requireNonNull(ctx.pin()), pins));
			case NONE -> {
			}
			case GOTO -> target.point(Tool.GOTO, ctx, turns, gapChunks, GoalTarget.AT_END);
			case SPIRAL -> target.point(Tool.SPIRAL, ctx, turns, gapChunks, GoalTarget.AT_END);
			case SKIP_GOAL -> target.removeGoal(Objects.requireNonNull(goal));
			case CANCEL_TASK -> target.cancel(Objects.requireNonNull(goal).task());
		}
		return choice;
	}
}
