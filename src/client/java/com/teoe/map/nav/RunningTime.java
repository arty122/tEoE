package com.teoe.map.nav;

import com.teoe.map.core.WorldId;

import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Da quanto tempo la navigazione è attiva, un conteggio per mondo (WP-124): a fine coda {@link NavRunner} lo confronta
 * con la soglia della config per decidere se disconnettere. Java puro, con l'orologio iniettabile; solo in RAM:
 * chiudendo il gioco si riparte da zero.
 * <ul>
 * <li><b>Conta</b> il tempo tra due {@link #tick} di fila dello stesso mondo con la navigazione attiva: anche durante
 * l'attesa a mondo pronto e attraverso un cambio di dimensione o una morte.</li>
 * <li><b>Si ferma</b> senza azzerarsi con {@link #stop()}: giocatore fuori dal mondo (kick, disconnessione) o code non
 * ancora caricate. Al rientro nello stesso mondo riprende da lì, senza il tempo passato fuori.</li>
 * <li><b>Si azzera</b> con la navigazione in pausa, del giocatore o automatica: subito con il listener di
 * {@link #resetOnPause}, così conta anche una pausa seguita dalla ripresa nello stesso tick.</li>
 * </ul>
 * Solo main thread.
 */
public final class RunningTime {
	private static final long NANOS_PER_MILLI = 1_000_000;

	private final LongSupplier nanoClock;
	/** I nanosecondi contati finora, per mondo. */
	private final Map<WorldId, Long> nanos = new HashMap<>();
	/** Il mondo dell'ultimo {@link #tick} con la navigazione attiva; {@code null} con il conteggio fermo. */
	private @Nullable WorldId counting;
	/** L'orologio all'ultimo {@link #tick} di {@link #counting}. */
	private long last;

	public RunningTime() {
		this(System::nanoTime);
	}

	/** @param nanoClock un orologio monotono in nanosecondi ({@link System#nanoTime()}) */
	RunningTime(LongSupplier nanoClock) {
		this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
	}

	/** Un tick con il giocatore nel mondo {@code world} e le code caricate, prima del runner. */
	public void tick(WorldId world, boolean running) {
		if (!running) {
			reset(world);
			return;
		}
		long now = nanoClock.getAsLong();
		if (world.equals(counting)) {
			nanos.merge(world, now - last, Long::sum);
		}
		counting = world;
		last = now;
	}

	/** Giocatore fuori dal mondo o code non caricate: il conteggio si ferma e resta com'è. */
	public void stop() {
		counting = null;
	}

	/** Navigazione in pausa: il conteggio di {@code world} riparte da zero. */
	public void reset(WorldId world) {
		nanos.remove(world);
		if (world.equals(counting)) {
			counting = null;
		}
	}

	/**
	 * Azzera il conteggio di {@code world} a ogni pausa di {@code queues}. Prima del caricamento la navigazione risulta
	 * in pausa anche se nel file è attiva: quelle notifiche non contano.
	 *
	 * @param loaded {@code true} quando le code sono caricate
	 */
	public void resetOnPause(WorldId world, NavQueues queues, BooleanSupplier loaded) {
		queues.addListener(() -> {
			if (loaded.getAsBoolean() && !queues.isRunning()) {
				reset(world);
			}
		});
	}

	/** I millisecondi di navigazione attiva in {@code world}, fino all'ultimo {@link #tick}. */
	public long millis(WorldId world) {
		return nanos.getOrDefault(world, 0L) / NANOS_PER_MILLI;
	}
}
