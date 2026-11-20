package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.junit.jupiter.api.Test;

class PacketGlideTest {
	/** I pacchetti di un tick del client nell'ordine in cui partono. */
	private static List<String> clientTick(PacketGlide glide, boolean flying, boolean serverFlying) {
		List<String> out = new ArrayList<>();
		if (glide.tick(flying, serverFlying)) {
			out.add("fix");
		}
		if (glide.beforePosition()) {
			out.add("open");
		}
		out.add("pos");
		if (glide.afterPosition()) {
			out.add("close");
		}
		return out;
	}

	@Test
	void afterTakeoffTheFirstTickOnlyClosesThenOpenAndCloseAroundThePosition() {
		PacketGlide glide = new PacketGlide();
		// avvio: l'elytra è aperta dal decollo
		assertEquals(List.of("pos", "close"), clientTick(glide, true, true));
		assertTrue(glide.active());
		assertFalse(glide.expectedOpen());
		for (int i = 0; i < 50; i++) {
			assertEquals(List.of("open", "pos", "close"), clientTick(glide, true, false));
		}
	}

	@Test
	void hoveringWithoutAPositionPacketStillSendsThePair() {
		PacketGlide glide = new PacketGlide();
		glide.tick(true, true);
		glide.afterPosition();
		// fermo in aria: sendPosition gira lo stesso, anche se non manda nulla
		glide.tick(true, false);
		assertTrue(glide.beforePosition());
		assertTrue(glide.afterPosition());
	}

	@Test
	void noPacketsWhenTheFlightIsNotActive() {
		PacketGlide glide = new PacketGlide();
		assertEquals(List.of("pos"), clientTick(glide, false, false));
		assertEquals(List.of("pos"), clientTick(glide, false, true));
		assertFalse(glide.active());

		glide.tick(true, true);
		glide.afterPosition();
		assertTrue(glide.stop(), "attivo con l'elytra chiusa sul server: si può riaprire");
		assertFalse(glide.active());
		assertEquals(List.of("pos"), clientTick(glide, false, false));
		assertFalse(glide.stop(), "già fermo");

		// a terra, decollo in corso, elytra assente o al limite, altra modalità: il pilota passa flying = false
		glide.tick(true, true);
		assertEquals(List.of("pos"), clientTick(glide, false, true));
	}

	@Test
	void stopRightAfterTheStartDoesNotAskToReopen() {
		PacketGlide glide = new PacketGlide();
		glide.tick(true, true);
		assertFalse(glide.stop(), "l'elytra sul server è ancora aperta");
	}

	@Test
	void theServerFlagStuckOnFixesOnceThenWaitsForTheCooldown() {
		PacketGlide glide = new PacketGlide();
		clientTick(glide, true, true);
		clientTick(glide, true, false);
		for (int i = 1; i < PacketGlide.DESYNC_TICKS; i++) {
			assertFalse(clientTick(glide, true, true).contains("fix"));
		}
		assertEquals(List.of("fix", "open", "pos", "close"), clientTick(glide, true, true));
		for (int i = 0; i < PacketGlide.DESYNC_COOLDOWN_TICKS + PacketGlide.DESYNC_TICKS - 1; i++) {
			assertFalse(clientTick(glide, true, true).contains("fix"), "tick " + i);
		}
		assertTrue(clientTick(glide, true, true).contains("fix"), "ancora vero dopo il cooldown");
	}

	@Test
	void aShortRunOfTrueFlagsIsNetworkDelayNotADesync() {
		PacketGlide glide = new PacketGlide();
		clientTick(glide, true, true);
		clientTick(glide, true, false);
		for (int i = 0; i < 20; i++) {
			for (int j = 1; j < PacketGlide.DESYNC_TICKS; j++) {
				assertFalse(clientTick(glide, true, true).contains("fix"));
			}
			assertFalse(clientTick(glide, true, false).contains("fix"));
		}
	}

	@Test
	void theStartCooldownIgnoresTheFlagStillComingBackFromTheTakeoff() {
		PacketGlide glide = new PacketGlide();
		clientTick(glide, true, true);
		for (int i = 0; i < PacketGlide.DESYNC_COOLDOWN_TICKS + PacketGlide.DESYNC_TICKS - 1; i++) {
			assertFalse(clientTick(glide, true, true).contains("fix"), "tick " + i);
		}
		// il flag non è mai tornato falso: dopo il cooldown l'ordine si considera invertito
		assertTrue(clientTick(glide, true, true).contains("fix"));
	}

	// ------------------------------------------------------------------ server finto

	/**
	 * Il server vanilla 1.21.11 visto dal volo {@code PACKET}: {@code START_FALL_FLYING} apre se chiusa e
	 * {@code canGlide}, altrimenti chiude; un pacchetto di posizione con l'elytra chiusa "fluttua"; al tick del giocatore
	 * {@code fallFlyTicks} cresce se plana (1 di durabilità ogni 20) e torna a 0 se non plana, il conteggio del volo
	 * cresce se l'ultimo pacchetto di posizione fluttuava; a fine tick il flag dell'elytra parte verso il client. I
	 * pacchetti del client e il flag del server arrivano dopo {@code latency} tick.
	 */
	private static final class FakeServer {
		final int latency;
		boolean open = true;
		boolean canGlide = true;
		int fallFlyTicks;
		int durability;
		int maxFallFlyTicks;
		boolean floating;
		int aboveGroundTicks;
		int maxAboveGroundTicks;
		final Deque<List<String>> toServer = new ArrayDeque<>();
		final Deque<Boolean> toClient = new ArrayDeque<>();
		boolean clientFlag = true;

		FakeServer(int latency) {
			this.latency = latency;
			for (int i = 0; i < latency; i++) {
				this.toServer.add(List.of());
				this.toClient.add(true);
			}
		}

		/** Un tick: i pacchetti del client partono, quelli arrivati si elaborano, poi il tick del giocatore. */
		void tick(List<String> fromClient) {
			this.toServer.add(fromClient);
			for (String p : this.toServer.poll()) {
				switch (p) {
					case "pos" -> this.floating = !this.open;
					default -> this.open = !this.open && this.canGlide;
				}
			}
			if (this.open) {
				this.fallFlyTicks++;
				if (this.fallFlyTicks % 20 == 0) {
					this.durability++;
				}
			} else {
				this.fallFlyTicks = 0;
			}
			this.maxFallFlyTicks = Math.max(this.maxFallFlyTicks, this.fallFlyTicks);
			this.aboveGroundTicks = this.floating ? this.aboveGroundTicks + 1 : 0;
			this.maxAboveGroundTicks = Math.max(this.maxAboveGroundTicks, this.aboveGroundTicks);
			this.toClient.add(this.open);
			this.clientFlag = this.toClient.poll();
		}
	}

	private static void fly(PacketGlide glide, FakeServer server, int ticks) {
		for (int i = 0; i < ticks; i++) {
			server.tick(clientTick(glide, true, server.clientFlag));
		}
	}

	@Test
	void onTheFakeServerTheElytraIsNeverUsedAndThePlayerNeverFloats() {
		for (int latency : new int[] {0, 1, 2, 5, 10}) {
			PacketGlide glide = new PacketGlide();
			FakeServer server = new FakeServer(latency);
			fly(glide, server, 1000);
			assertEquals(0, server.durability, "latenza " + latency);
			assertTrue(server.maxFallFlyTicks <= latency + 1, "latenza " + latency + ": " + server.maxFallFlyTicks);
			assertTrue(server.maxAboveGroundTicks == 0, "latenza " + latency);
		}
	}

	@Test
	void aFailedOpenIsCorrectedBeforeTheElytraWearsOrTheServerKicks() {
		for (int latency : new int[] {0, 1, 2, 5}) {
			PacketGlide glide = new PacketGlide();
			FakeServer server = new FakeServer(latency);
			fly(glide, server, 200);
			assertEquals(0, server.maxAboveGroundTicks);

			// per un tick il server non lascia aprire (per lui a terra): l'apertura diventa una chiusura e l'ordine si inverte
			server.canGlide = false;
			fly(glide, server, 1);
			server.canGlide = true;
			fly(glide, server, 400);

			assertEquals(0, server.durability, "latenza " + latency);
			assertTrue(server.maxFallFlyTicks < 20, "latenza " + latency + ": " + server.maxFallFlyTicks);
			assertTrue(server.maxAboveGroundTicks < 80, "latenza " + latency + ": " + server.maxAboveGroundTicks);
			// di nuovo in ordine: posizione in planata, tick con l'elytra chiusa
			assertFalse(server.open, "latenza " + latency);
			assertEquals(0, server.aboveGroundTicks, "latenza " + latency);
		}
	}

	@Test
	void aTakeoffThatTheServerDidNotOpenIsCorrectedAfterTheStartCooldown() {
		PacketGlide glide = new PacketGlide();
		FakeServer server = new FakeServer(2);
		server.open = false;
		fly(glide, server, 300);
		assertFalse(server.open);
		assertEquals(0, server.aboveGroundTicks);
		assertTrue(server.maxAboveGroundTicks < 80);
	}
}
