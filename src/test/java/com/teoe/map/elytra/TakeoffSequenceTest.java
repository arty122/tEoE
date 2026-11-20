package com.teoe.map.elytra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import com.teoe.map.elytra.TakeoffSequence.Result;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** La sequenza del decollo automatico (WP-34) con un giocatore finto. */
class TakeoffSequenceTest {
	/** Giocatore finto: lo stato si cambia a mano tra un tick e l'altro. */
	private static final class FakePlayer implements TakeoffSequence.PlayerState {
		boolean onGround = true;
		boolean fallFlying;
		boolean inLava;
		double vy;

		@Override
		public boolean onGround() {
			return this.onGround;
		}

		@Override
		public boolean fallFlying() {
			return this.fallFlying;
		}

		@Override
		public double verticalSpeed() {
			return this.vy;
		}

		@Override
		public boolean inLava() {
			return this.inLava;
		}
	}

	/** Registra le azioni di ogni tick. */
	private static final class FakeActions implements TakeoffSequence.Actions {
		final List<String> log = new ArrayList<>();
		@Nullable String check;
		TakeoffPlanner.Plan plan = new TakeoffPlanner.Plan(TakeoffPlanner.Outcome.OK, 90, -30);
		boolean fireworks = true;
		int plans;
		final List<Double> startHeights = new ArrayList<>();

		@Override
		public @Nullable String checkBeforeJump() {
			return this.check;
		}

		@Override
		public TakeoffPlanner.Plan plan(double startHeight) {
			this.plans++;
			this.startHeights.add(startHeight);
			return this.plan;
		}

		@Override
		public void aim(float yaw, float pitch) {
			this.log.add("aim " + (int) yaw + " " + (int) pitch);
		}

		@Override
		public void jump(boolean pressed) {
			this.log.add(pressed ? "jump" : "release-jump");
		}

		@Override
		public boolean useFirework(float yaw, float pitch) {
			this.log.add("firework " + (int) yaw + " " + (int) pitch);
			return this.fireworks;
		}

		@Override
		public void release() {
			this.log.add("release");
		}

		/** Le azioni registrate dall'ultima chiamata, poi svuota. */
		List<String> take() {
			List<String> out = List.copyOf(this.log);
			this.log.clear();
			return out;
		}
	}

	private final FakePlayer player = new FakePlayer();
	private final FakeActions actions = new FakeActions();
	private final TakeoffSequence seq = new TakeoffSequence(this.actions);

	/** Porta la sequenza fino all'apertura dell'elytra (salto premuto in aria). */
	private void jumpToApex() {
		assertEquals(Result.RUNNING, this.seq.tick(this.player)); // mira
		assertEquals(Result.RUNNING, this.seq.tick(this.player)); // salto
		this.player.onGround = false;
		this.player.vy = 0.42;
		assertEquals(Result.RUNNING, this.seq.tick(this.player)); // rilascio
		this.player.vy = 0.1;
		assertEquals(Result.RUNNING, this.seq.tick(this.player)); // in salita
		this.player.vy = -0.01;
		assertEquals(Result.RUNNING, this.seq.tick(this.player)); // apice: apertura
	}

	@Test
	void theGoodCaseAimsJumpsReleasesOpensAtTheApexFiresAndHolds() {
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30"), this.actions.take());
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30", "jump"), this.actions.take());
		assertTrue(this.seq.inProgress());

		this.player.onGround = false;
		this.player.vy = 0.42;
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30", "release-jump"), this.actions.take());

		this.player.vy = 0.25;
		this.seq.tick(this.player);
		assertEquals(List.of("aim 90 -30", "release-jump"), this.actions.take(), "in salita non si apre");

		this.player.vy = 0;
		this.seq.tick(this.player);
		assertEquals(List.of("aim 90 -30", "jump"), this.actions.take(), "all'apice: nuova pressione del salto");

		this.player.fallFlying = true;
		this.player.vy = -0.05;
		this.seq.tick(this.player);
		assertEquals(List.of("aim 90 -30", "release-jump", "firework 90 -30"), this.actions.take());

		for (int i = 0; i < ElytraSettings.TAKEOFF_HOLD_TICKS; i++) {
			assertEquals(Result.RUNNING, this.seq.tick(this.player));
			assertEquals(List.of("aim 90 -30"), this.actions.take(), "mantenimento, tick " + i);
		}
		assertEquals(Result.DONE, this.seq.tick(this.player));
		assertTrue(this.actions.take().isEmpty());
		assertFalse(this.seq.inProgress());
		assertNull(this.seq.failureKey());
		assertEquals(1, this.actions.plans);
	}

	@Test
	void notInTheAirAfterTheJumpRetriesWithANewDirection() {
		this.seq.tick(this.player);
		this.seq.tick(this.player);
		for (int i = 0; i < TakeoffSequence.AIRBORNE_TICKS - 1; i++) {
			assertEquals(Result.RUNNING, this.seq.tick(this.player));
		}
		this.actions.take();
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30", "release-jump", "release"), this.actions.take());
		assertFalse(this.seq.inProgress());
		assertEquals(2, this.seq.attempt());

		for (int i = 0; i < ElytraSettings.TAKEOFF_RETRY_DELAY_TICKS - 1; i++) {
			this.seq.tick(this.player);
		}
		assertTrue(this.actions.take().isEmpty(), "attesa tra i tentativi");
		assertEquals(1, this.actions.plans);
		this.actions.plan = new TakeoffPlanner.Plan(TakeoffPlanner.Outcome.OK, 180, -15);
		this.seq.tick(this.player);
		assertEquals(List.of("aim 180 -15"), this.actions.take(), "direzione ricalcolata");
		assertEquals(2, this.actions.plans);
	}

	@Test
	void backOnTheGroundBeforeGlidingRetries() {
		this.seq.tick(this.player);
		this.seq.tick(this.player);
		this.player.onGround = false;
		this.player.vy = 0.42;
		this.seq.tick(this.player);
		this.player.onGround = true;
		this.player.vy = 0;
		this.actions.take();
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30", "release"), this.actions.take());
		assertEquals(2, this.seq.attempt());
	}

	@Test
	void anOpeningRefusedByTheServerRetries() {
		this.jumpToApex();
		this.player.vy = -0.08;
		for (int i = 0; i < TakeoffSequence.OPEN_TICKS - 1; i++) {
			assertEquals(Result.RUNNING, this.seq.tick(this.player));
			assertTrue(this.seq.inProgress());
		}
		this.actions.take();
		this.seq.tick(this.player);
		assertEquals(List.of("aim 90 -30", "release-jump", "release"), this.actions.take());
		assertFalse(this.seq.inProgress());
		assertEquals(2, this.seq.attempt());
	}

	@Test
	void threeFailuresGiveUp() {
		Result r = Result.RUNNING;
		int ticks = 0;
		// a terra per sempre: ogni tentativo fallisce perché il giocatore non si stacca da terra
		while (r == Result.RUNNING && ticks++ < 1000) {
			r = this.seq.tick(this.player);
		}
		assertEquals(Result.FAILED, r);
		assertEquals(TakeoffSequence.KEY_FAILED, this.seq.failureKey());
		assertEquals(ElytraSettings.TAKEOFF_ATTEMPTS, this.actions.plans);
		assertEquals(ElytraSettings.TAKEOFF_ATTEMPTS, this.actions.log.stream().filter("release"::equals).count());
		assertEquals(Result.FAILED, this.seq.tick(this.player), "resta fallita");
	}

	@Test
	void failedChecksOrNoDirectionStopWithoutJumping() {
		this.actions.check = "teoe_map.elytra.takeoff.vehicle";
		assertEquals(Result.FAILED, this.seq.tick(this.player));
		assertEquals("teoe_map.elytra.takeoff.vehicle", this.seq.failureKey());
		assertFalse(this.actions.log.contains("jump"));

		FakeActions a = new FakeActions();
		a.plan = new TakeoffPlanner.Plan(TakeoffPlanner.Outcome.NO_JUMP_SPACE, 0, 0);
		TakeoffSequence s = new TakeoffSequence(a);
		assertEquals(Result.FAILED, s.tick(this.player));
		assertEquals("teoe_map.elytra.takeoff.no_jump_space", s.failureKey());

		a = new FakeActions();
		a.plan = new TakeoffPlanner.Plan(TakeoffPlanner.Outcome.NO_DIRECTION, 0, 0);
		s = new TakeoffSequence(a);
		assertEquals(Result.FAILED, s.tick(this.player));
		assertEquals("teoe_map.elytra.takeoff.no_direction", s.failureKey());
		assertEquals(List.of("release"), a.log);
	}

	/** WP-37: senza razzo (volo con la velocità impostata) la sequenza finisce appena l'elytra è aperta. */
	@Test
	void withoutFireworkItIsDoneAsSoonAsTheElytraOpens() {
		FakeActions a = new FakeActions();
		a.fireworks = false;
		TakeoffSequence s = new TakeoffSequence(a, false);
		FakePlayer p = new FakePlayer();
		assertEquals(Result.RUNNING, s.tick(p)); // mira
		assertEquals(Result.RUNNING, s.tick(p)); // salto
		p.onGround = false;
		p.vy = 0.42;
		assertEquals(Result.RUNNING, s.tick(p)); // rilascio
		p.vy = 0;
		assertEquals(Result.RUNNING, s.tick(p)); // apice: apertura
		a.take();
		p.fallFlying = true;
		assertEquals(Result.DONE, s.tick(p));
		assertEquals(List.of("aim 90 -30", "release-jump"), a.take(), "nessun fuoco");
		assertFalse(s.inProgress());
		assertNull(s.failureKey());
		assertEquals(Result.DONE, s.tick(p));
	}

	@Test
	void noFireworkWhenTheElytraOpensStops() {
		this.actions.fireworks = false;
		this.jumpToApex();
		this.player.fallFlying = true;
		assertEquals(Result.FAILED, this.seq.tick(this.player));
		assertEquals("teoe_map.elytra.no_fireworks", this.seq.failureKey());
	}

	@Test
	void inTheAirItWaitsWithoutJumping() {
		this.player.onGround = false;
		this.player.inLava = false;
		for (int i = 0; i < 3; i++) {
			assertEquals(Result.RUNNING, this.seq.tick(this.player));
		}
		assertTrue(this.actions.log.isEmpty());
		assertEquals(0, this.actions.plans);
		assertEquals(TakeoffSequence.Step.PLAN, this.seq.step());
	}

	@Test
	void fromTheGroundTheFlightStartsAtTheApexOfTheJump() {
		this.seq.tick(this.player);
		assertEquals(List.of(ElytraSettings.TAKEOFF_JUMP_HEIGHT), this.actions.startHeights);
	}

	// ------------------------------------------------------------------ WP-39: decollo dalla lava

	/** Nella lava e non a terra: salto rilasciato, poi premuto, apertura, razzo; niente salto né attesa dell'apice. */
	@Test
	void inLavaNotOnTheGroundItOpensRightAwayAndFires() {
		this.player.onGround = false;
		this.player.inLava = true;
		this.player.vy = -0.02;
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30", "release-jump"), this.actions.take(), "controlli, mira, salto rilasciato");
		assertEquals(List.of(0.0), this.actions.startHeights, "nella lava il volo parte dai piedi");
		assertEquals(TakeoffSequence.Step.LAVA_OPEN, this.seq.step());
		assertTrue(this.seq.inProgress());

		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30", "jump"), this.actions.take(), "nuova pressione del salto");
		assertEquals(TakeoffSequence.Step.OPENING, this.seq.step());

		this.player.fallFlying = true;
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30", "release-jump", "firework 90 -30"), this.actions.take());
		assertEquals(TakeoffSequence.Step.HOLD, this.seq.step());
		for (int i = 0; i < ElytraSettings.TAKEOFF_HOLD_TICKS; i++) {
			assertEquals(Result.RUNNING, this.seq.tick(this.player));
		}
		assertEquals(Result.DONE, this.seq.tick(this.player));
		assertNull(this.seq.failureKey());
		assertEquals(1, this.actions.plans);
	}

	/** Come sopra senza razzo (volo con la velocità impostata): finita all'apertura. */
	@Test
	void inLavaWithoutFireworkItIsDoneAsSoonAsTheElytraOpens() {
		FakeActions a = new FakeActions();
		TakeoffSequence s = new TakeoffSequence(a, false);
		FakePlayer p = new FakePlayer();
		p.onGround = false;
		p.inLava = true;
		List<TakeoffSequence.Step> steps = new ArrayList<>();
		assertEquals(Result.RUNNING, s.tick(p));
		steps.add(s.step());
		assertEquals(Result.RUNNING, s.tick(p));
		steps.add(s.step());
		assertEquals(List.of("aim 90 -30", "release-jump", "aim 90 -30", "jump"), a.take());
		p.fallFlying = true;
		assertEquals(Result.DONE, s.tick(p));
		assertEquals(List.of("aim 90 -30", "release-jump"), a.take(), "nessun fuoco");
		assertEquals(List.of(TakeoffSequence.Step.LAVA_OPEN, TakeoffSequence.Step.OPENING), steps,
				"niente JUMP né WAIT_APEX");
	}

	/** Nella lava e a terra (fondo di una pozza): salto, poi apertura appena staccato, senza aspettare l'apice. */
	@Test
	void inLavaOnTheGroundItJumpsAndOpensAsSoonAsItLeavesTheGround() {
		this.player.inLava = true;
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30"), this.actions.take());
		assertEquals(List.of(0.0), this.actions.startHeights);
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30", "jump"), this.actions.take());

		this.player.onGround = false;
		this.player.vy = 0.42;
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30", "release-jump"), this.actions.take());
		assertEquals(TakeoffSequence.Step.WAIT_APEX, this.seq.step());

		this.player.vy = 0.3; // ancora in salita: da terra si aspetterebbe l'apice
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30", "jump"), this.actions.take(), "nella lava si apre subito");
		assertEquals(TakeoffSequence.Step.OPENING, this.seq.step());

		this.player.fallFlying = true;
		this.seq.tick(this.player);
		assertEquals(List.of("aim 90 -30", "release-jump", "firework 90 -30"), this.actions.take());
	}

	/** Elytra che non si apre nella lava: tentativo fallito e riprova; al terzo il decollo fallisce. */
	@Test
	void inLavaAnElytraThatDoesNotOpenRetriesThenGivesUp() {
		this.player.onGround = false;
		this.player.inLava = true;
		this.seq.tick(this.player); // controlli, salto rilasciato
		this.seq.tick(this.player); // salto premuto
		for (int i = 0; i < TakeoffSequence.OPEN_TICKS - 1; i++) {
			assertEquals(Result.RUNNING, this.seq.tick(this.player));
			assertTrue(this.seq.inProgress());
		}
		this.actions.take();
		assertEquals(Result.RUNNING, this.seq.tick(this.player));
		assertEquals(List.of("aim 90 -30", "release-jump", "release"), this.actions.take());
		assertTrue(this.seq.waitingToRetry());
		assertEquals(2, this.seq.attempt());

		Result r = Result.RUNNING;
		int ticks = 0;
		while (r == Result.RUNNING && ticks++ < 1000) {
			r = this.seq.tick(this.player);
		}
		assertEquals(Result.FAILED, r);
		assertEquals(TakeoffSequence.KEY_FAILED, this.seq.failureKey());
		assertEquals(ElytraSettings.TAKEOFF_ATTEMPTS, this.actions.plans);
	}

	/** In acqua i controlli rifiutano il decollo (nel gioco {@code checkBeforeJump}). */
	@Test
	void inWaterItFailsWithTheWaterKey() {
		this.actions.check = "teoe_map.elytra.takeoff.in_water";
		assertEquals(Result.FAILED, this.seq.tick(this.player));
		assertEquals("teoe_map.elytra.takeoff.in_water", this.seq.failureKey());
		assertEquals(List.of("release"), this.actions.take());
		assertEquals(0, this.actions.plans);
	}

	@Test
	void cancelReleasesKeysAndTarget() {
		this.jumpToApex();
		this.actions.take();
		this.seq.cancel();
		assertEquals(List.of("release"), this.actions.take());
		assertFalse(this.seq.inProgress());
		assertEquals(Result.FAILED, this.seq.tick(this.player));
	}
}
