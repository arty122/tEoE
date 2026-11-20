/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra: codice derivato da Baritone
 * (https://github.com/cabaletta/baritone, branch 1.21.4, commit 62297706).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.teoe.map.elytra;

/**
 * WP-59, in Java puro: si accorge che il server blocca il volo con i setback. Una <b>serie</b> sono setback con al più
 * {@value #SETBACK_GAP_TICKS} tick tra uno e l'altro; scatta quando la serie dura {@value #STUCK_TICKS} tick e in quel
 * tempo il giocatore si è spostato di meno di {@value #MIN_PROGRESS_BLOCKS} blocchi in orizzontale. Se si è spostato
 * di più (il server accetta parte del volo) la finestra riparte da lì, senza chiudere la serie.
 * <p>
 * La finestra parte dal primo {@link #onTick} dopo il setback che apre la serie: lì la posizione è già quella in cui il
 * server ha rimesso il giocatore (il setback arriva prima che il pacchetto la applichi). Main thread.
 */
public final class SetbackWatch {
	/** Oltre questo intervallo tra due setback la serie si chiude (1 s). */
	public static final int SETBACK_GAP_TICKS = 20;
	/** Durata della serie che fa scattare il protocollo (5 s). */
	public static final int STUCK_TICKS = 100;
	/** Sotto questo spostamento orizzontale nella finestra il volo vale bloccato. */
	public static final double MIN_PROGRESS_BLOCKS = 16;

	private boolean series;
	private boolean windowPending;
	private long lastSetback;
	private long windowStart;
	private double startX;
	private double startZ;

	/** Un setback del server al tick {@code tick} del pilota. */
	public void onSetback(long tick) {
		if (!this.series || tick - this.lastSetback > SETBACK_GAP_TICKS) {
			this.series = true;
			this.windowPending = true;
		}
		this.lastSetback = tick;
	}

	/**
	 * Un tick del pilota con la posizione orizzontale del giocatore; {@code true} se il protocollo deve partire (la
	 * serie si azzera).
	 *
	 * @param counting se i setback contano adesso (opzione accesa, pilota attivo, giocatore in aria, nessun decollo né
	 *                 protocollo in corso); {@code false} azzera la serie
	 */
	public boolean onTick(long tick, double x, double z, boolean counting) {
		if (!counting) {
			this.reset();
			return false;
		}
		if (!this.series) {
			return false;
		}
		if (tick - this.lastSetback > SETBACK_GAP_TICKS) {
			this.reset();
			return false;
		}
		if (this.windowPending) {
			this.windowPending = false;
			this.startWindow(tick, x, z);
			return false;
		}
		if (tick - this.windowStart < STUCK_TICKS) {
			return false;
		}
		double dx = x - this.startX;
		double dz = z - this.startZ;
		if (dx * dx + dz * dz < MIN_PROGRESS_BLOCKS * MIN_PROGRESS_BLOCKS) {
			this.reset();
			return true;
		}
		this.startWindow(tick, x, z);
		return false;
	}

	/** Nessuna serie: per scattare ne serve una nuova lunga {@value #STUCK_TICKS} tick. */
	public void reset() {
		this.series = false;
		this.windowPending = false;
	}

	private void startWindow(long tick, double x, double z) {
		this.windowStart = tick;
		this.startX = x;
		this.startZ = z;
	}
}
