package com.teoe.map.nav;

import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;

/**
 * Si accorge che il pilota elytra è fermo in volo (WP-156), in Java puro: {@value #STALL_TICKS} tick senza spostarsi di
 * {@value #STALL_BLOCKS} blocchi. Dice anche quando il pilota è ripartito davvero dopo un tentativo, a più di
 * {@value #RESTART_BLOCKS} blocchi da dove è stato fatto. Lo usa {@link ElytraDriver}, sul main thread.
 */
final class PilotStall {
	/** Dopo tanti tick quasi sul posto il pilota vale fermo (15 s). */
	static final int STALL_TICKS = 300;
	/**
	 * Con la ricerca del segmento successivo in corso si aspetta fino a qui: ripartire butterebbe via i tentativi ancora
	 * da fare (due possono durare 10 s l'uno), ma ricerche una dopo l'altra non devono nascondere un pilota fermo.
	 */
	static final int SEARCHING_STALL_TICKS = 600;
	/** Uno spostamento di tanti blocchi fa ripartire il conto. */
	static final double STALL_BLOCKS = 8;
	/** Oltre questa distanza dall'ultimo tentativo il pilota è ripartito. */
	static final double RESTART_BLOCKS = 32;

	private @Nullable Vec3 anchor;
	private int ticks;
	private boolean retried;
	private @Nullable Vec3 retriedAt;

	/** Goal nuovo: niente conto e nessun tentativo. */
	void reset() {
		this.anchor = null;
		this.ticks = 0;
		this.retried = false;
		this.retriedAt = null;
	}

	/**
	 * Un tick con il pilota che lavora; {@code true} se è fermo da troppo (il conto riparte).
	 *
	 * @param pos       dove si trova il giocatore; {@code null} quando star fermi è normale (a terra, decollo,
	 *                  atterraggio, recupero dai setback): azzera il conto
	 * @param searching il pilota sta cercando il segmento successivo: il limite diventa {@value #SEARCHING_STALL_TICKS}
	 */
	boolean tick(@Nullable Vec3 pos, boolean searching) {
		if (pos == null) {
			this.anchor = null;
			this.ticks = 0;
			return false;
		}
		if (this.retried && this.retriedAt == null) {
			this.retriedAt = pos; // tentativo fatto da terra: conta da dove torna in volo
		}
		if (this.anchor == null || farther(pos, this.anchor, STALL_BLOCKS)) {
			this.anchor = pos;
			this.ticks = 0;
			return false;
		}
		if (++this.ticks < (searching ? SEARCHING_STALL_TICKS : STALL_TICKS)) {
			return false;
		}
		this.anchor = null;
		this.ticks = 0;
		return true;
	}

	/**
	 * Il driver ha appena rifatto {@code pathTo}.
	 *
	 * @param pos       dove si trovava il giocatore; {@code null} se non in volo
	 * @param renewable allontanandosi il pilota vale ripartito ({@link #restarted})
	 */
	void onRetry(@Nullable Vec3 pos, boolean renewable) {
		this.anchor = null;
		this.ticks = 0;
		this.retried = renewable;
		this.retriedAt = pos;
	}

	/** {@code true} una volta sola, quando il giocatore si è allontanato abbastanza dall'ultimo tentativo. */
	boolean restarted(@Nullable Vec3 pos) {
		if (!this.retried || pos == null || this.retriedAt == null || !farther(pos, this.retriedAt, RESTART_BLOCKS)) {
			return false;
		}
		this.retried = false;
		this.retriedAt = null;
		return true;
	}

	private static boolean farther(Vec3 a, Vec3 b, double blocks) {
		return a.distanceToSqr(b) > blocks * blocks;
	}
}
