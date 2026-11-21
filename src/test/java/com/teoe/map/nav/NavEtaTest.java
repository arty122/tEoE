package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;

import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * {@link NavEta} (WP-82): velocità misurata verso il goal corrente, finestra, salti, svuotamento, stima e formato.
 * Il giocatore sta sulla riga {@code z = 0.5} (centro dei blocchi dei goal sull'asse X), così i progressi sono esatti.
 */
class NavEtaTest {
	private static final double Z = 0.5;

	private static NavTask go(DimKey dim, BlockXZ... goals) {
		return NavTask.create(NavTask.Kind.GOTO, dim, NavActions.modeFor(dim), "T", List.of(goals));
	}

	/** Code con le azioni date, navigazione attiva nella dimensione della prima. */
	private static NavQueues running(NavTask... tasks) {
		NavQueues q = new NavQueues();
		for (NavTask t : tasks) {
			q.get(t.dim()).enqueue(t);
		}
		q.resume(tasks[0].dim());
		return q;
	}

	/** {@code ticks} tick nel Nether, col cancello aperto, da {@code x} con {@code step} blocchi per tick in X. */
	private static double fly(NavEta eta, NavQueues q, double x, double step, int ticks) {
		for (int i = 0; i < ticks; i++) {
			eta.tick(q, DimKey.NETHER, true, x, Z);
			x += step;
		}
		return x;
	}

	@Test
	void aConstantSpeedTowardsTheGoalGivesTheExactEstimate() {
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(100_000, 0)));
		NavEta eta = new NavEta();
		fly(eta, q, 0.5, 1, 1 + NavEta.WINDOW_TICKS + 50); // 1 blocco/tick = 20 blocchi/s, oltre la finestra
		assertEquals(NavEta.WINDOW_TICKS, eta.samples());
		assertEquals(20, eta.speed(), 1e-9);
		assertEquals(100, NavEta.seconds(2000, eta.speed()), 1e-9);
	}

	@Test
	void noEstimateBelowMinTicks() {
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(100_000, 0)));
		NavEta eta = new NavEta();
		// Il primo tick ricorda solo la posizione: MIN_TICKS campioni vogliono MIN_TICKS + 1 tick.
		double x = fly(eta, q, 0.5, 1, NavEta.MIN_TICKS);
		assertEquals(NavEta.MIN_TICKS - 1, eta.samples());
		assertTrue(Double.isNaN(eta.speed()));
		assertTrue(Double.isNaN(NavEta.seconds(2000, eta.speed())));
		fly(eta, q, x, 1, 1);
		assertEquals(20, eta.speed(), 1e-9);
	}

	@Test
	void theGoalChangesWithoutAJump() {
		// Due goal sulla stessa retta: all'avanzamento la distanza dal goal salta di 200 blocchi, il progresso no.
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(100, 0), new BlockXZ(300, 0)));
		NavEta eta = new NavEta();
		double x = fly(eta, q, 0.5, 1, 60);
		q.get(DimKey.NETHER).advance();
		fly(eta, q, x, 1, 60);
		assertEquals(119, eta.samples());
		assertEquals(20, eta.speed(), 1e-9);
	}

	@Test
	void theNextGoalInAnotherDirectionCountsTheProgressTowardsIt() {
		// Prima verso (100, 0) lungo X, poi il goal dopo è a 90° lungo Z.
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(100, 0), new BlockXZ(100, 10_000)));
		NavEta eta = new NavEta();
		double x = fly(eta, q, 0.5, 1, 100); // x = 100.5: sul goal
		q.get(DimKey.NETHER).advance();
		// Il tick sul goal, misurato verso il goal nuovo: progresso quasi nullo (di lato), nessun salto.
		eta.tick(q, DimKey.NETHER, true, x, Z);
		assertTrue(eta.speed() > 19 && eta.speed() < 20, "un tick quasi fermo su 100: " + eta.speed());
		double z = Z;
		for (int i = 0; i < NavEta.WINDOW_TICKS; i++) {
			z += 2; // 40 blocchi/s verso il goal nuovo
			eta.tick(q, DimKey.NETHER, true, x, z);
		}
		assertEquals(40, eta.speed(), 1e-9, "la finestra ha solo i tick verso il goal nuovo");
	}

	@Test
	void idleTicksLowerTheSpeed() {
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(100_000, 0)));
		NavEta eta = new NavEta();
		double x = fly(eta, q, 0.5, 1, 101); // 100 campioni da 1 blocco, l'ultimo tick in x - 1
		fly(eta, q, x - 1, 0, 100); // 100 tick fermi (attesa dei chunk, decollo)
		assertEquals(NavEta.WINDOW_TICKS, eta.samples());
		assertEquals(10, eta.speed(), 1e-9, "100 blocchi in 10 s");
	}

	@Test
	void aTeleportIsSkippedAndTheWindowStays() {
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(100_000, 0)));
		NavEta eta = new NavEta();
		double x = fly(eta, q, 0.5, 1, 51);
		assertEquals(50, eta.samples());
		x += 500; // setback o teletrasporto: oltre TELEPORT_BLOCKS
		eta.tick(q, DimKey.NETHER, true, x, Z);
		assertEquals(50, eta.samples(), "il tick del salto non è un campione");
		assertEquals(20, eta.speed(), 1e-9);
		fly(eta, q, x + 1, 1, 10); // si riparte dalla posizione dopo il salto
		assertEquals(60, eta.samples());
		assertEquals(20, eta.speed(), 1e-9);
		// Uno spostamento di TELEPORT_BLOCKS esatti è ancora un campione.
		NavEta edge = new NavEta();
		edge.sample(new BlockXZ(100_000, 0), 0.5, Z);
		edge.sample(new BlockXZ(100_000, 0), 0.5 + NavEta.TELEPORT_BLOCKS, Z);
		assertEquals(1, edge.samples());
	}

	@Test
	void theWindowEmptiesOnPauseAndResume() {
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(100_000, 0)));
		NavEta eta = new NavEta();
		double x = fly(eta, q, 0.5, 1, 100);
		assertEquals(20, eta.speed(), 1e-9);
		q.pause();
		x = fly(eta, q, x, 1, 5);
		assertEquals(0, eta.samples());
		assertTrue(Double.isNaN(eta.speed()), "in pausa nessuna stima");
		q.resume(DimKey.NETHER);
		x = fly(eta, q, x, 1, NavEta.MIN_TICKS);
		assertTrue(Double.isNaN(eta.speed()), "dopo la ripresa si riparte da zero");
		fly(eta, q, x, 1, 1);
		assertEquals(20, eta.speed(), 1e-9);
	}

	@Test
	void theWindowEmptiesOnADimensionChange() {
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(100_000, 0)));
		q.get(DimKey.OVERWORLD).enqueue(go(DimKey.OVERWORLD, new BlockXZ(100_000, 0)));
		NavEta eta = new NavEta();
		double x = fly(eta, q, 0.5, 1, 100);
		// In Overworld, anche col cancello aperto e la coda OW in esecuzione: si riparte da zero.
		eta.tick(q, DimKey.OVERWORLD, true, x, Z);
		assertEquals(0, eta.samples());
		eta.tick(q, DimKey.OVERWORLD, true, x + 1, Z);
		assertEquals(1, eta.samples());
		// Di nuovo nel Nether: da zero.
		eta.tick(q, DimKey.NETHER, true, x + 2, Z);
		assertEquals(0, eta.samples());
		// Senza dimensione (mondo in caricamento): da zero.
		fly(eta, q, x + 3, 1, 10);
		eta.tick(q, null, true, x + 13, Z);
		assertEquals(0, eta.samples());
	}

	@Test
	void theWindowEmptiesWhileTheGateIsClosed() {
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(100_000, 0)));
		NavEta eta = new NavEta();
		double x = fly(eta, q, 0.5, 1, 100);
		eta.tick(q, DimKey.NETHER, false, x, Z);
		assertEquals(0, eta.samples());
		assertTrue(Double.isNaN(eta.speed()));
	}

	@Test
	void theWindowEmptiesWhenTheQueueEndsOrTheHeadIsOfAnotherDimension() {
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(100_000, 0)));
		NavEta eta = new NavEta();
		double x = fly(eta, q, 0.5, 1, 100);
		q.get(DimKey.NETHER).clear();
		eta.tick(q, DimKey.NETHER, true, x, Z);
		assertEquals(0, eta.samples(), "coda vuota");
		// Una dimensione senza coda (custom): nessun campione.
		eta.tick(q, new DimKey("mod:custom"), true, x, Z);
		eta.tick(q, new DimKey("mod:custom"), true, x + 1, Z);
		assertEquals(0, eta.samples());
		eta.reset();
		assertTrue(Double.isNaN(eta.speed()));
	}

	@Test
	void standingStillOrMovingAwayGivesNoEstimate() {
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(100_000, 0)));
		NavEta slow = new NavEta();
		fly(slow, q, 0.5, 0.02, 100); // 0,4 blocchi/s: sotto MIN_SPEED
		assertEquals(99, slow.samples());
		assertTrue(Double.isNaN(slow.speed()));
		NavEta away = new NavEta();
		fly(away, q, 0.5, -1, 100); // in allontanamento: velocità negativa
		assertTrue(Double.isNaN(away.speed()));
		assertTrue(Double.isNaN(NavEta.seconds(1000, -20)));
		assertTrue(Double.isNaN(NavEta.seconds(1000, Double.NaN)));
		// Appena sopra la soglia c'è.
		NavEta enough = new NavEta();
		fly(enough, q, 0.5, 0.03, 100); // 0,6 blocchi/s
		assertEquals(0.6, enough.speed(), 1e-9);
	}

	@Test
	void theSumDoesNotDriftOverManyWindows() {
		NavQueues q = running(go(DimKey.NETHER, new BlockXZ(10_000_000, 0)));
		NavEta eta = new NavEta();
		double x = 0.5;
		for (int i = 0; i < 50 * NavEta.WINDOW_TICKS; i++) {
			eta.tick(q, DimKey.NETHER, true, x, Z);
			x += i % 2 == 0 ? 0.7 : 1.3; // in media 1 blocco/tick
		}
		assertEquals(20, eta.speed(), 1e-6);
	}

	// ------------------------------------------------------------------ formato

	private static NavEta.Text text(String key, Long... args) {
		return new NavEta.Text(key, List.of(args));
	}

	@Test
	void underAMinuteIsLessThanOneMinute() {
		assertEquals(text("teoe_map.nav.eta.under_minute"), NavEta.format(0));
		assertEquals(text("teoe_map.nav.eta.under_minute"), NavEta.format(59.9));
	}

	@Test
	void underAnHourIsMinutesRoundedHalfUp() {
		assertEquals(text("teoe_map.nav.eta.minutes", 1L), NavEta.format(60));
		assertEquals(text("teoe_map.nav.eta.minutes", 1L), NavEta.format(89));
		assertEquals(text("teoe_map.nav.eta.minutes", 2L), NavEta.format(90), "metà per eccesso");
		assertEquals(text("teoe_map.nav.eta.minutes", 59L), NavEta.format(59 * 60 + 29));
	}

	@Test
	void hoursHaveTwoDigitMinutes() {
		// 59 min 30 s si arrotonda a 60 min prima della divisione: 1 h 00 min, non 0 h 60 min né 60 min.
		assertEquals(text("teoe_map.nav.eta.hours_minutes", 1L, 0L, 0L), NavEta.format(59 * 60 + 30));
		assertEquals(text("teoe_map.nav.eta.hours_minutes", 1L, 0L, 5L), NavEta.format(65 * 60));
		assertEquals(text("teoe_map.nav.eta.hours_minutes", 12L, 4L, 7L), NavEta.format(12 * 3600 + 47 * 60 + 10));
		assertEquals(text("teoe_map.nav.eta.hours_minutes", 99L, 5L, 9L), NavEta.format(99 * 3600 + 59 * 60));
	}

	@Test
	void fromAHundredHoursOnlyHours() {
		assertEquals(text("teoe_map.nav.eta.hours", 100L), NavEta.format(100 * 3600));
		assertEquals(text("teoe_map.nav.eta.hours", 100L), NavEta.format(99 * 3600 + 59 * 60 + 45),
				"5999,75 min → 6000 min → 100 h");
		assertEquals(text("teoe_map.nav.eta.hours", 100L), NavEta.format(100 * 3600 + 29 * 60));
		assertEquals(text("teoe_map.nav.eta.hours", 101L), NavEta.format(100 * 3600 + 30 * 60), "metà per eccesso");
		assertEquals(text("teoe_map.nav.eta.hours", 2500L), NavEta.format(2500 * 3600));
	}

	@Test
	void noTextForATimeThatIsNotFinite() {
		assertNull(NavEta.format(Double.NaN));
		assertNull(NavEta.format(Double.POSITIVE_INFINITY));
		assertNull(NavEta.format(-1));
	}
}
