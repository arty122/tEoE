package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.elytra.SetbackRecovery.Item;
import com.teoe.map.elytra.SetbackRecovery.Outcome;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class SetbackRecoveryTest {
	/** Un inventario finto: i click {@code PICKUP} scambiano cursore e slot, come nel gioco. */
	private static final class FakePlayer implements SetbackRecovery.PlayerState, SetbackRecovery.Actions {
		final Item[] inventory = new Item[SetbackRecovery.INVENTORY_SIZE];
		Item chest = Item.GOOD_ELYTRA;
		Item cursor = Item.EMPTY;
		boolean screenOpen;
		double y = 100;
		int tick;
		/** "tick:slot del menu" per ogni click. */
		final List<String> clicks = new ArrayList<>();
		final List<Integer> clickTicks = new ArrayList<>();

		FakePlayer() {
			Arrays.fill(this.inventory, Item.OTHER);
		}

		@Override
		public Item chest() {
			return this.chest;
		}

		@Override
		public Item inventory(int index) {
			return this.inventory[index];
		}

		@Override
		public boolean canClick() {
			return !this.screenOpen && this.cursor == Item.EMPTY;
		}

		@Override
		public double y() {
			return this.y;
		}

		@Override
		public void click(int menuSlot) {
			this.clicks.add(String.valueOf(menuSlot));
			this.clickTicks.add(this.tick);
			Item held = this.cursor;
			if (menuSlot == SetbackRecovery.CHEST_SLOT) {
				this.cursor = this.chest;
				this.chest = held;
			} else {
				int index = menuSlot >= 36 ? menuSlot - 36 : menuSlot;
				this.cursor = this.inventory[index];
				this.inventory[index] = held;
			}
		}

		@Override
		public void trace(String message) {
		}
	}

	/** Tick fino a un esito diverso da RUNNING (al massimo 200). */
	private static Outcome runToEnd(SetbackRecovery r, FakePlayer p) {
		for (int i = 0; i < 200; i++) {
			Outcome o = r.tick(p);
			p.tick++;
			if (o != Outcome.RUNNING) {
				return o;
			}
		}
		throw new AssertionError("il protocollo non finisce");
	}

	@Test
	void normalCaseInTheAirRemovesWaitsOneSecondAndPutsBack() {
		FakePlayer p = new FakePlayer();
		p.inventory[20] = Item.EMPTY;
		SetbackRecovery r = new SetbackRecovery(p);
		assertEquals(Outcome.RESTORED, runToEnd(r, p));
		assertEquals(List.of("6", "20", "20", "6"), p.clicks);
		// un click per tick, poi 20 tick dal secondo click al terzo
		assertEquals(List.of(0, 1, 1 + SetbackRecovery.UNEQUIPPED_TICKS, 2 + SetbackRecovery.UNEQUIPPED_TICKS),
				p.clickTicks);
		assertEquals(Item.GOOD_ELYTRA, p.chest);
		assertEquals(Item.EMPTY, p.inventory[20]);
		assertEquals(Item.EMPTY, p.cursor);
		assertTrue(r.finished());
	}

	@Test
	void freeSlotPrefersTheMainInventoryThenTheHotbar() {
		FakePlayer p = new FakePlayer();
		p.inventory[3] = Item.EMPTY;
		p.inventory[30] = Item.EMPTY;
		assertEquals(30, SetbackRecovery.freeSlot(p));
		p.inventory[30] = Item.OTHER;
		assertEquals(3, SetbackRecovery.freeSlot(p));

		SetbackRecovery r = new SetbackRecovery(p);
		assertEquals(Outcome.RESTORED, runToEnd(r, p));
		// la hotbar sta in 36..44 nella finestra dell'inventario
		assertEquals(List.of("6", "39", "39", "6"), p.clicks);
	}

	@Test
	void waitIsAlwaysOneSecondEvenWhileFalling() {
		FakePlayer p = new FakePlayer();
		p.inventory[9] = Item.EMPTY;
		SetbackRecovery r = new SetbackRecovery(p);
		r.tick(p);
		p.tick++;
		r.tick(p);
		p.tick++;
		for (int i = 1; i < SetbackRecovery.UNEQUIPPED_TICKS; i++) {
			// cade di molti blocchi: si aspetta comunque
			p.y -= 3;
			assertEquals(Outcome.RUNNING, r.tick(p));
			p.tick++;
			assertEquals(2, p.clicks.size(), "tick di attesa " + i);
		}
		r.tick(p);
		assertEquals(3, p.clicks.size());
	}

	@Test
	void fullInventoryTouchesNothing() {
		FakePlayer p = new FakePlayer();
		SetbackRecovery r = new SetbackRecovery(p);
		assertEquals(Outcome.NO_SPACE, r.tick(p));
		assertEquals(List.of(), p.clicks);
		assertEquals(Item.GOOD_ELYTRA, p.chest);
	}

	@Test
	void busyInventoryForMoreThanTwentyTicksIsSkipped() {
		FakePlayer p = new FakePlayer();
		p.inventory[10] = Item.EMPTY;
		p.screenOpen = true;
		SetbackRecovery r = new SetbackRecovery(p);
		for (int i = 0; i < SetbackRecovery.BUSY_TICKS; i++) {
			assertEquals(Outcome.RUNNING, r.tick(p));
		}
		assertEquals(Outcome.SKIPPED, r.tick(p));
		assertEquals(List.of(), p.clicks);

		// cursore pieno come una schermata aperta
		FakePlayer q = new FakePlayer();
		q.inventory[10] = Item.EMPTY;
		q.cursor = Item.OTHER;
		SetbackRecovery s = new SetbackRecovery(q);
		assertEquals(Outcome.SKIPPED, runToEnd(s, q));
		assertEquals(List.of(), q.clicks);

		// la schermata si chiude in tempo: si procede
		FakePlayer w = new FakePlayer();
		w.inventory[10] = Item.EMPTY;
		w.screenOpen = true;
		SetbackRecovery t = new SetbackRecovery(w);
		for (int i = 0; i < 5; i++) {
			t.tick(w);
		}
		w.screenOpen = false;
		assertEquals(Outcome.RESTORED, runToEnd(t, w));
	}

	@Test
	void noElytraInTheChestIsSkipped() {
		FakePlayer p = new FakePlayer();
		p.inventory[10] = Item.EMPTY;
		p.chest = Item.EMPTY;
		assertEquals(Outcome.SKIPPED, new SetbackRecovery(p).tick(p));
		assertEquals(List.of(), p.clicks);
	}

	@Test
	void movedElytraIsReplacedByAGoodOneFirst() {
		FakePlayer p = new FakePlayer();
		p.inventory[12] = Item.EMPTY;
		SetbackRecovery r = new SetbackRecovery(p);
		r.tick(p);
		r.tick(p);
		// durante l'attesa il giocatore sposta l'elytra; nell'inventario una consumata e una buona
		p.inventory[12] = Item.EMPTY;
		p.inventory[5] = Item.WORN_ELYTRA;
		p.inventory[25] = Item.GOOD_ELYTRA;
		assertEquals(Outcome.RESTORED, runToEnd(r, p));
		assertEquals(List.of("6", "12", "25", "6"), p.clicks);
		assertEquals(Item.GOOD_ELYTRA, p.chest);

		// solo una consumata: si prende quella
		FakePlayer q = new FakePlayer();
		q.inventory[12] = Item.EMPTY;
		SetbackRecovery s = new SetbackRecovery(q);
		s.tick(q);
		s.tick(q);
		q.inventory[12] = Item.EMPTY;
		q.inventory[5] = Item.WORN_ELYTRA;
		assertEquals(Outcome.RESTORED, runToEnd(s, q));
		assertEquals("41", q.clicks.get(2));
	}

	@Test
	void noElytraToPutBackFails() {
		FakePlayer p = new FakePlayer();
		p.inventory[12] = Item.EMPTY;
		SetbackRecovery r = new SetbackRecovery(p);
		r.tick(p);
		r.tick(p);
		p.inventory[12] = Item.EMPTY;
		assertEquals(Outcome.NO_ELYTRA, runToEnd(r, p));
		assertEquals(2, p.clicks.size());
	}

	@Test
	void occupiedChestItemGoesBackToTheElytraSlot() {
		FakePlayer p = new FakePlayer();
		p.inventory[15] = Item.EMPTY;
		SetbackRecovery r = new SetbackRecovery(p);
		r.tick(p);
		r.tick(p);
		// il giocatore ha indossato altro nel frattempo
		p.chest = Item.OTHER;
		assertEquals(Outcome.RESTORED, runToEnd(r, p));
		assertEquals(List.of("6", "15", "15", "6", "15"), p.clicks);
		assertEquals(Item.GOOD_ELYTRA, p.chest);
		assertEquals(Item.OTHER, p.inventory[15]);
		assertEquals(Item.EMPTY, p.cursor);
	}

	@Test
	void stopDuringTheWaitPutsTheElytraBackAtOnceWithoutRestart() {
		FakePlayer p = new FakePlayer();
		p.inventory[15] = Item.EMPTY;
		SetbackRecovery r = new SetbackRecovery(p);
		r.tick(p);
		r.tick(p);
		r.tick(p);
		r.cancel();
		assertEquals(Outcome.RUNNING, r.tick(p));
		assertEquals(3, p.clicks.size());
		assertEquals(Outcome.CANCELLED, r.tick(p));
		assertEquals(List.of("6", "15", "15", "6"), p.clicks);
		assertEquals(Item.GOOD_ELYTRA, p.chest);
	}

	@Test
	void stopBetweenTheRemovalClicksPutsTheElytraBackInTheChest() {
		FakePlayer p = new FakePlayer();
		p.inventory[15] = Item.EMPTY;
		SetbackRecovery r = new SetbackRecovery(p);
		r.tick(p);
		assertEquals(Item.GOOD_ELYTRA, p.cursor);
		r.cancel();
		assertEquals(Outcome.CANCELLED, r.tick(p));
		assertEquals(List.of("6", "6"), p.clicks);
		assertEquals(Item.GOOD_ELYTRA, p.chest);
		assertEquals(Item.EMPTY, p.cursor);
	}

	@Test
	void stopBeforeStartingTouchesNothing() {
		FakePlayer p = new FakePlayer();
		p.inventory[15] = Item.EMPTY;
		SetbackRecovery r = new SetbackRecovery(p);
		r.cancel();
		assertEquals(Outcome.CANCELLED, r.tick(p));
		assertEquals(List.of(), p.clicks);
	}

	@Test
	void abandonedRecoveryClicksNoMore() {
		// abbandono (cambio di level): il pilota smette di chiamare tick; dopo la fine nessun click
		FakePlayer p = new FakePlayer();
		p.inventory[15] = Item.EMPTY;
		SetbackRecovery r = new SetbackRecovery(p);
		runToEnd(r, p);
		int clicks = p.clicks.size();
		for (int i = 0; i < 50; i++) {
			assertEquals(Outcome.RUNNING, r.tick(p));
		}
		assertEquals(clicks, p.clicks.size());
	}
}
