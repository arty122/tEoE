/*
 * Questo file fa parte di tEoE Map, package com.teoe.map.elytra (WP-156).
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
 * Quando rifare la ricerca del punto d'atterraggio (WP-156), in Java puro. Una {@link LandingSearch} esaurita ripartiva
 * a ogni tick, con una riga di log ogni volta: ora aspetta {@value #RETRY_TICKS} tick, e la riga si scrive una volta
 * per atterraggio. Main thread.
 */
final class LandingRetry {
	/** Tick tra una ricerca esaurita e la successiva. */
	static final int RETRY_TICKS = 20;

	private long notBefore = Long.MIN_VALUE;
	private boolean announced;

	/** Si può cercare in questo tick. */
	boolean ready(long tick) {
		return tick >= this.notBefore;
	}

	/** La ricerca si è esaurita senza un punto. */
	void onExhausted(long tick) {
		this.notBefore = tick + RETRY_TICKS;
	}

	/** {@code true} solo la prima volta: la riga di log dell'atterraggio. */
	boolean announce() {
		boolean first = !this.announced;
		this.announced = true;
		return first;
	}

	/** Un altro atterraggio (percorso nuovo, punto scartato, pilota fermo). */
	void reset() {
		this.notBefore = Long.MIN_VALUE;
		this.announced = false;
	}
}
