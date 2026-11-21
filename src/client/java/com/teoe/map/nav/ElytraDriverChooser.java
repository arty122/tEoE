package com.teoe.map.nav;

import com.teoe.map.TeoeMapClient;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Il driver di un'azione {@link NavTask.Mode#ELYTRA} secondo il motore scelto ({@link ElytraEngine}, WP-83), in Java
 * puro: {@link ElytraEngine#BARITONE} con Baritone disponibile → il driver di Baritone, altrimenti il pilota della mod.
 * Il runner lo chiede ogni volta che un driver elytra parte ({@link NavRunner}): il cambio del motore vale dalla
 * prossima partenza (avvio o ripresa della navigazione, cambio di dimensione, errore), non a navigazione attiva.
 * <ul>
 * <li>{@code BARITONE} senza Baritone (tolto dopo averlo scelto) → pilota della mod e un warning nel log una volta per
 * sessione ({@link #resetSession()});</li>
 * <li>Baritone che non si inizializza ({@code createDriver} {@code null}, errore già nel log) → pilota della mod;</li>
 * <li>prima di dare un driver di Baritone {@code beforeBaritone} ferma il pilota della mod e rilascia il contesto del
 * suo pathfinder: i due motori non volano insieme e il pathfinder della mod non lavora per niente.</li>
 * </ul>
 * Solo main thread.
 */
final class ElytraDriverChooser {
	/** Baritone visto dalla scelta (in gioco {@code BaritoneSupport}, nei test uno finto). */
	interface Baritone {
		boolean isAvailable();

		/** Un driver nuovo; {@code null} se Baritone non si inizializza. */
		@Nullable NavDriver createDriver();
	}

	private final Supplier<ElytraEngine> engine;
	private final Baritone baritone;
	private final Supplier<NavDriver> teoe;
	private final Runnable beforeBaritone;
	private boolean warned;

	/**
	 * @param engine         il motore della config, letto a ogni scelta
	 * @param baritone       Baritone
	 * @param teoe           un driver nuovo del pilota della mod
	 * @param beforeBaritone chiamato prima di restituire un driver di Baritone
	 */
	ElytraDriverChooser(Supplier<ElytraEngine> engine, Baritone baritone, Supplier<NavDriver> teoe,
			Runnable beforeBaritone) {
		this.engine = Objects.requireNonNull(engine, "engine");
		this.baritone = Objects.requireNonNull(baritone, "baritone");
		this.teoe = Objects.requireNonNull(teoe, "teoe");
		this.beforeBaritone = Objects.requireNonNull(beforeBaritone, "beforeBaritone");
	}

	/** Il driver per il motore scelto adesso. */
	NavDriver create() {
		if (engine.get() == ElytraEngine.BARITONE) {
			if (baritone.isAvailable()) {
				NavDriver d = baritone.createDriver();
				if (d != null) {
					beforeBaritone.run();
					return d;
				}
			} else if (!warned) {
				warned = true;
				TeoeMapClient.LOGGER.warn("Motore dell'elytra BARITONE, ma Baritone non è installato: vola il pilota "
						+ "della mod");
			}
		}
		return teoe.get();
	}

	/** Fine sessione: il prossimo {@code BARITONE} senza Baritone scrive di nuovo il warning. */
	void resetSession() {
		warned = false;
	}

	/** {@code true} se in questa sessione il warning di Baritone mancante è già nel log (per i test). */
	boolean warnedThisSession() {
		return warned;
	}
}
