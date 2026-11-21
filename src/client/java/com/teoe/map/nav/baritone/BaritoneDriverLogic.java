package com.teoe.map.nav.baritone;

import com.teoe.map.TeoeMapClient;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.nav.NavDriver;

import org.jetbrains.annotations.Nullable;

/**
 * La logica del driver elytra di Baritone (WP-83, come nel WP-34), in Java puro: {@link BaritoneDriver} mette sotto il
 * processo elytra vero, i test uno finto. Nessun import di Baritone.
 * <ul>
 * <li>{@link #start}: impostazioni della mod passate a Baritone ({@link #applySettings()}, a ogni goal: le opzioni
 * possono cambiare nel frattempo), poi {@code pathTo} verso il goal. Processo non caricato
 * ({@link #isLoaded()} falso, la libreria del pathfinder di Baritone manca) → {@link #notLoaded()} (errore in chat) e
 * {@link Status#FAILED} al tick.</li>
 * <li>{@link #tick}: processo attivo → {@link Status#OK}; inattivo per {@value #INACTIVE_TICKS} tick (e il goal non è
 * raggiunto: lo controlla il runner prima del tick) → nuovo {@code pathTo}, al massimo {@value #MAX_RETRIES} volte,
 * poi {@link Status#FAILED} e il runner mette la navigazione in pausa con un messaggio.</li>
 * <li>{@link #cancel()} (pausa, annullamento, svuotamento) ferma Baritone ({@code cancelEverything});
 * {@link #finish()} (ultimo goal della coda) no: il processo resta attivo e atterra, come il pilota della mod.</li>
 * </ul>
 * Solo main thread.
 */
abstract class BaritoneDriverLogic implements NavDriver {
	static final int INACTIVE_TICKS = 40;
	static final int MAX_RETRIES = 3;

	private @Nullable BlockXZ goal;
	private int inactiveTicks;
	private int retries;
	private boolean failed;

	/** Passa a Baritone le impostazioni della mod che conosce ({@link BaritoneSettings}). */
	abstract void applySettings();

	/** Il processo elytra di Baritone è pronto (libreria del pathfinder caricata). */
	abstract boolean isLoaded();

	/** Il processo elytra di Baritone sta lavorando (vola, decolla o atterra). */
	abstract boolean isActive();

	/** Il processo elytra di Baritone vola verso {@code (x, z)}. */
	abstract void pathTo(int x, int z);

	/** Ferma tutto Baritone. */
	abstract void cancelEverything();

	/** Il processo non è caricato: errore in chat e nel log. */
	abstract void notLoaded();

	@Override
	public void start(BlockXZ goal) {
		this.goal = goal;
		inactiveTicks = 0;
		retries = 0;
		failed = false;
		applySettings();
		if (!isLoaded()) {
			failed = true;
			notLoaded();
			return;
		}
		pathTo(goal.x(), goal.z());
	}

	@Override
	public Status tick() {
		if (failed) {
			failed = false;
			goal = null;
			return Status.FAILED;
		}
		BlockXZ g = goal;
		if (g == null) {
			return Status.OK;
		}
		if (isActive()) {
			inactiveTicks = 0;
			return Status.OK;
		}
		if (++inactiveTicks < INACTIVE_TICKS) {
			return Status.OK;
		}
		inactiveTicks = 0;
		if (retries >= MAX_RETRIES) {
			TeoeMapClient.LOGGER.warn("Baritone elytra non riparte verso {} {} dopo {} tentativi", g.x(), g.z(),
					MAX_RETRIES);
			goal = null;
			return Status.FAILED;
		}
		retries++;
		TeoeMapClient.LOGGER.info("Baritone elytra fermo da {} tick: nuovo tentativo {}/{} verso {} {}",
				INACTIVE_TICKS, retries, MAX_RETRIES, g.x(), g.z());
		pathTo(g.x(), g.z());
		return Status.OK;
	}

	@Override
	public void cancel() {
		goal = null;
		failed = false;
		cancelEverything();
	}

	@Override
	public void finish() {
		goal = null; // il processo resta attivo e completa l'atterraggio
		failed = false;
	}
}
