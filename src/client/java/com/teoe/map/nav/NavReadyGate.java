package com.teoe.map.nav;

import com.teoe.map.core.DimKey;

import org.jetbrains.annotations.Nullable;

/**
 * L'attesa a mondo pronto prima di avviare il driver (WP-21, dal WP-28 un cancello di {@link NavRunner}): dopo il JOIN
 * e dopo ogni cambio di dimensione o di {@code ClientLevel} il driver parte solo dopo {@link #WAIT_TICKS} tick
 * consecutivi a mondo pronto (store caricato, level e giocatore presenti, nessuna schermata di caricamento del mondo)
 * nella stessa dimensione: così arrivano i chunk e il pilota non parte nel vuoto. Un tick non pronto,
 * un cambio di dimensione o {@link #reset()} azzerano l'attesa. Non decide nulla sullo stato della navigazione.
 * <p>
 * Java puro, solo main thread.
 */
public final class NavReadyGate {
	/** I tick di attesa a mondo pronto (2 s). */
	public static final int WAIT_TICKS = 40;

	private final int waitTicks;
	private int readyTicks;
	private @Nullable DimKey readyDim;

	/** Un cancello con l'attesa di {@link #WAIT_TICKS}. */
	public NavReadyGate() {
		this(WAIT_TICKS);
	}

	/** @param waitTicks i tick consecutivi a mondo pronto necessari ({@code 0}: sempre aperto a mondo pronto) */
	public NavReadyGate(int waitTicks) {
		if (waitTicks < 0) {
			throw new IllegalArgumentException("waitTicks < 0: " + waitTicks);
		}
		this.waitTicks = waitTicks;
	}

	/**
	 * Un tick.
	 *
	 * @param worldReady store caricato, level e giocatore presenti e nessuna schermata di caricamento del mondo
	 * @param playerDim  la dimensione del giocatore; {@code null} come un mondo non pronto
	 * @return {@code true} se il driver può lavorare in questo tick
	 */
	public boolean tick(boolean worldReady, @Nullable DimKey playerDim) {
		if (!worldReady || playerDim == null) {
			reset();
			return false;
		}
		if (!playerDim.equals(readyDim)) {
			readyDim = playerDim;
			readyTicks = 0;
		}
		if (readyTicks < waitTicks) {
			readyTicks++;
		}
		return readyTicks >= waitTicks;
	}

	/**
	 * {@code true} se il {@link #tick} di questo tick, con questi valori, aprirebbe il cancello; non cambia lo stato
	 * (WP-47: il trail follower lavora prima del runner, con lo stesso cancello).
	 *
	 * @param reset il runner azzererà l'attesa prima del tick (nuovo {@code ClientLevel})
	 */
	public boolean wouldOpen(boolean worldReady, @Nullable DimKey playerDim, boolean reset) {
		if (!worldReady || playerDim == null) {
			return false;
		}
		int ticks = !reset && playerDim.equals(readyDim) ? readyTicks : 0;
		if (ticks < waitTicks) {
			ticks++;
		}
		return ticks >= waitTicks;
	}

	/** Azzera l'attesa (nuovo {@code ClientLevel}, mondo non pronto). */
	public void reset() {
		readyTicks = 0;
		readyDim = null;
	}
}
