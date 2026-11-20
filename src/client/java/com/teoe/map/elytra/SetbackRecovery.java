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
 * WP-59, in Java puro: toglie l'elytra dal petto, aspetta {@value #UNEQUIPPED_TICKS} tick e la rimette, così il server
 * chiude la planata e il pilota riparte da uno stato pulito. Click {@code PICKUP} sulla finestra dell'inventario come
 * lo scambio dell'elytra di {@link ElytraBehavior}, uno per tick:
 * <ol>
 * <li>controlli: elytra nel petto, cursore vuoto e nessun altro contenitore aperto (al più {@value #BUSY_TICKS} tick
 * di attesa), uno slot libero (prima 9..35, poi la hotbar);</li>
 * <li>petto, poi lo slot libero;</li>
 * <li>attesa di {@value #UNEQUIPPED_TICKS} tick, sempre (anche se il giocatore cade);</li>
 * <li>lo slot, poi il petto; se nel frattempo il petto si è riempito, un terzo click rimette l'oggetto del petto nello
 * slot dell'elytra (come {@code trySwapElytra}).</li>
 * </ol>
 * {@link #cancel} (pilota fermato): prima di togliere niente; tra i due click di rimozione l'elytra del cursore torna nel
 * petto; durante l'attesa si rimette subito. Dopo la cancellazione il pilota non riparte ({@link Outcome#CANCELLED}).
 * <p>
 * Un {@link #tick} per tick del client, all'inizio del tick. Main thread.
 */
public final class SetbackRecovery {
	/** Tick senza elytra, sempre (decisione dell'operatore: 1 s costante). */
	public static final int UNEQUIPPED_TICKS = 20;
	/** Attesa massima di un cursore vuoto e dell'inventario chiuso prima di togliere l'elytra. */
	public static final int BUSY_TICKS = 20;
	/** Lo slot del petto nella finestra dell'inventario. */
	public static final int CHEST_SLOT = 6;
	/** Slot dell'inventario del giocatore senza l'equipaggiamento (0..8 la hotbar). */
	public static final int INVENTORY_SIZE = 36;
	static final int HOTBAR = 9;

	/** Il contenuto di uno slot come lo vede il protocollo. */
	public enum Item {
		EMPTY,
		/** Elytra con durabilità sopra {@code elytraMinimumDurability}. */
		GOOD_ELYTRA,
		/** Elytra quasi rotta. */
		WORN_ELYTRA,
		OTHER;

		boolean isElytra() {
			return this == GOOD_ELYTRA || this == WORN_ELYTRA;
		}
	}

	/** Lo stato del giocatore all'inizio del tick. */
	public interface PlayerState {
		Item chest();

		/** Lo slot {@code index} dell'inventario, 0..{@value #INVENTORY_SIZE} escluso (0..8 la hotbar). */
		Item inventory(int index);

		/** Cursore vuoto e nessun contenitore aperto oltre all'inventario: si può cliccare. */
		boolean canClick();

		/** Quota dei piedi, per la diagnostica. */
		double y();
	}

	/** Quello che il protocollo fa fare al pilota. */
	public interface Actions {
		/** Un click {@code PICKUP} sullo slot {@code menuSlot} della finestra dell'inventario. */
		void click(int menuSlot);

		/** Un passo nella diagnostica. */
		void trace(String message);
	}

	/** Come è andato un tick. */
	public enum Outcome {
		RUNNING,
		/** Elytra tolta e rimessa: il pilota riparte. */
		RESTORED,
		/** Inventario pieno, nulla toccato: il pilota riparte come nel WP-39 (messaggio). */
		NO_SPACE,
		/** Non si è potuto cominciare (inventario occupato, niente elytra nel petto), nulla toccato: il pilota riparte. */
		SKIPPED,
		/** L'elytra tolta non si trova più: il pilota si ferma. */
		NO_ELYTRA,
		/** Fermato dal pilota, elytra di nuovo nel petto (o mai tolta): il pilota non riparte. */
		CANCELLED
	}

	private enum Step {
		CHECK,
		REMOVE_PLACE,
		WAIT,
		EQUIP_PICK,
		EQUIP_PLACE,
		EQUIP_RETURN,
		FINISHED
	}

	private final Actions actions;
	private Step step = Step.CHECK;
	private boolean cancelled;
	private int busyTicks;
	private int waitTicks;
	/** Lo slot dell'inventario dove è andata l'elytra tolta. */
	private int slot = -1;
	/** Lo slot da cui si riprende l'elytra. */
	private int source = -1;
	private boolean chestOccupied;
	private String skipReason = "";

	public SetbackRecovery(Actions actions) {
		this.actions = actions;
	}

	/** Il pilota si ferma: vedi la descrizione della classe. */
	public void cancel() {
		this.cancelled = true;
	}

	public boolean cancelled() {
		return this.cancelled;
	}

	/** Finito (un esito diverso da {@link Outcome#RUNNING} è già stato restituito). */
	public boolean finished() {
		return this.step == Step.FINISHED;
	}

	/** Il motivo di {@link Outcome#SKIPPED}, per il log. */
	public String skipReason() {
		return this.skipReason;
	}

	public Outcome tick(PlayerState player) {
		switch (this.step) {
			case CHECK -> {
				if (this.cancelled) {
					return this.finish(Outcome.CANCELLED);
				}
				if (!player.chest().isElytra()) {
					return this.skip("niente elytra nel petto");
				}
				if (!player.canClick()) {
					if (++this.busyTicks > BUSY_TICKS) {
						return this.skip("cursore pieno o contenitore aperto");
					}
					return Outcome.RUNNING;
				}
				int free = freeSlot(player);
				if (free < 0) {
					this.actions.trace("protocollo dei setback: inventario pieno");
					return this.finish(Outcome.NO_SPACE);
				}
				this.slot = free;
				this.actions.click(CHEST_SLOT);
				this.step = Step.REMOVE_PLACE;
				return Outcome.RUNNING;
			}
			case REMOVE_PLACE -> {
				if (this.cancelled) {
					// l'elytra è sul cursore: torna nel petto
					this.actions.click(CHEST_SLOT);
					this.actions.trace("protocollo dei setback annullato, elytra rimessa nel petto");
					return this.finish(Outcome.CANCELLED);
				}
				this.actions.click(menuSlot(this.slot));
				this.actions.trace("elytra tolta nello slot " + this.slot + " a y " + Math.round(player.y()));
				this.waitTicks = 0;
				this.step = Step.WAIT;
				return Outcome.RUNNING;
			}
			case WAIT -> {
				if (++this.waitTicks < UNEQUIPPED_TICKS && !this.cancelled) {
					return Outcome.RUNNING;
				}
				this.step = Step.EQUIP_PICK;
				return this.equipPick(player);
			}
			case EQUIP_PICK -> {
				return this.equipPick(player);
			}
			case EQUIP_PLACE -> {
				this.actions.click(CHEST_SLOT);
				if (this.chestOccupied) {
					this.step = Step.EQUIP_RETURN;
					return Outcome.RUNNING;
				}
				return this.restored(player);
			}
			case EQUIP_RETURN -> {
				// sul cursore c'è quello che era nel petto: va nello slot da cui è uscita l'elytra
				this.actions.click(menuSlot(this.source));
				return this.restored(player);
			}
			default -> {
				return Outcome.RUNNING;
			}
		}
	}

	private Outcome equipPick(PlayerState player) {
		if (!player.canClick()) {
			// il giocatore ha aperto un contenitore o tiene qualcosa: si rimette appena possibile
			return Outcome.RUNNING;
		}
		int from = this.slot >= 0 && player.inventory(this.slot).isElytra() ? this.slot : elytraSlot(player);
		if (from < 0) {
			this.actions.trace("protocollo dei setback: elytra da rimettere non trovata");
			return this.finish(Outcome.NO_ELYTRA);
		}
		this.source = from;
		this.chestOccupied = player.chest() != Item.EMPTY;
		this.actions.click(menuSlot(from));
		this.step = Step.EQUIP_PLACE;
		return Outcome.RUNNING;
	}

	private Outcome restored(PlayerState player) {
		this.actions.trace("elytra rimessa dallo slot " + this.source + " a y " + Math.round(player.y()));
		return this.finish(this.cancelled ? Outcome.CANCELLED : Outcome.RESTORED);
	}

	private Outcome skip(String reason) {
		this.skipReason = reason;
		this.actions.trace("protocollo dei setback saltato: " + reason);
		return this.finish(Outcome.SKIPPED);
	}

	private Outcome finish(Outcome outcome) {
		this.step = Step.FINISHED;
		return outcome;
	}

	/** Il primo slot libero, prima 9..35 e poi la hotbar; -1 se non c'è. */
	static int freeSlot(PlayerState player) {
		for (int i = HOTBAR; i < INVENTORY_SIZE; i++) {
			if (player.inventory(i) == Item.EMPTY) {
				return i;
			}
		}
		for (int i = 0; i < HOTBAR; i++) {
			if (player.inventory(i) == Item.EMPTY) {
				return i;
			}
		}
		return -1;
	}

	/** La prima elytra con durabilità sopra il minimo, altrimenti la prima elytra; -1 se non ce ne sono. */
	static int elytraSlot(PlayerState player) {
		int worn = -1;
		for (int i = 0; i < INVENTORY_SIZE; i++) {
			Item item = player.inventory(i);
			if (item == Item.GOOD_ELYTRA) {
				return i;
			}
			if (item == Item.WORN_ELYTRA && worn < 0) {
				worn = i;
			}
		}
		return worn;
	}

	/** Lo slot della finestra dell'inventario per uno slot dell'inventario (la hotbar sta in 36..44). */
	static int menuSlot(int index) {
		return index < HOTBAR ? index + 36 : index;
	}
}
