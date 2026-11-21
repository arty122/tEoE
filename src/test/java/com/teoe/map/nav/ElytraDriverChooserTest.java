package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.nav.NavQueueTest.FakeDriver;
import com.teoe.map.nav.NavQueueTest.Messages;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * WP-83: la scelta del driver elytra secondo {@code navElytraEngine} ({@link ElytraDriverChooser}) e la regola del cambio
 * di motore nel {@link NavRunner}: vale dalla prossima partenza di un driver, non a navigazione attiva.
 */
class ElytraDriverChooserTest {
	/** Un Baritone finto: disponibile o no, con un driver finto. */
	private static final class FakeBaritone implements ElytraDriverChooser.Baritone {
		boolean available;
		boolean initFails;
		final List<FakeDriver> created = new ArrayList<>();

		@Override
		public boolean isAvailable() {
			return available;
		}

		@Override
		public @Nullable NavDriver createDriver() {
			if (!available || initFails) {
				return null;
			}
			FakeDriver d = new FakeDriver();
			created.add(d);
			return d;
		}
	}

	private ElytraEngine engine;
	private FakeBaritone baritone;
	private List<FakeDriver> teoe;
	private int releases;
	private ElytraDriverChooser chooser;

	@BeforeEach
	void setUp() {
		engine = ElytraEngine.TEOE;
		baritone = new FakeBaritone();
		teoe = new ArrayList<>();
		releases = 0;
		chooser = new ElytraDriverChooser(() -> engine, baritone, () -> {
			FakeDriver d = new FakeDriver();
			teoe.add(d);
			return d;
		}, () -> releases++);
	}

	@Test
	void teoeIsTheModPilot() {
		baritone.available = true;
		NavDriver d = chooser.create();
		assertEquals(1, teoe.size());
		assertSame(teoe.getFirst(), d);
		assertTrue(baritone.created.isEmpty());
		assertEquals(0, releases);
	}

	@Test
	void baritoneWithoutBaritoneFallsBackToTheModAndWarnsOncePerSession() {
		engine = ElytraEngine.BARITONE;
		assertFalse(chooser.warnedThisSession());
		NavDriver d = chooser.create();
		assertSame(teoe.getFirst(), d, "senza Baritone vola la mod");
		assertTrue(chooser.warnedThisSession());
		chooser.create();
		assertEquals(2, teoe.size());
		assertEquals(0, releases, "il pilota della mod non si ferma");
		chooser.resetSession();
		assertFalse(chooser.warnedThisSession(), "sessione nuova: il warning si riscrive");
	}

	@Test
	void baritoneWithBaritoneIsBaritoneAndReleasesTheModPilot() {
		engine = ElytraEngine.BARITONE;
		baritone.available = true;
		NavDriver d = chooser.create();
		assertEquals(1, baritone.created.size());
		assertSame(baritone.created.getFirst(), d);
		assertTrue(teoe.isEmpty());
		assertEquals(1, releases, "pilota della mod fermo e contesto del pathfinder chiuso");
		assertFalse(chooser.warnedThisSession());
	}

	@Test
	void baritoneThatDoesNotInitializeFallsBackToTheMod() {
		engine = ElytraEngine.BARITONE;
		baritone.available = true;
		baritone.initFails = true;
		NavDriver d = chooser.create();
		assertSame(teoe.getFirst(), d);
		assertEquals(0, releases);
	}

	@Test
	void effectiveEngine() {
		assertEquals(ElytraEngine.TEOE, ElytraEngine.TEOE.effective(true));
		assertEquals(ElytraEngine.TEOE, ElytraEngine.TEOE.effective(false));
		assertEquals(ElytraEngine.BARITONE, ElytraEngine.BARITONE.effective(true));
		assertEquals(ElytraEngine.TEOE, ElytraEngine.BARITONE.effective(false));
	}

	/**
	 * Il runner chiede il driver quando ne parte uno: goal dopo goal resta quello di partenza anche se il motore cambia;
	 * dopo pausa e ripresa vola quello nuovo, e il vecchio si è fermato con la pausa.
	 */
	@Test
	void engineChangeTakesEffectAtTheNextStart() {
		baritone.available = true;
		NavQueues queues = new NavQueues();
		NavQueue nether = queues.get(DimKey.NETHER);
		NavRunner runner = new NavRunner(queues, mode -> mode == NavTask.Mode.ELYTRA ? chooser.create() : null,
				t -> 80, new Messages());
		nether.enqueue(NavTask.create(NavTask.Kind.GOTO, DimKey.NETHER, NavTask.Mode.ELYTRA, "A",
				List.of(new BlockXZ(0, 1000), new BlockXZ(0, 2000))));
		queues.resume(DimKey.NETHER);

		runner.tick(DimKey.NETHER, 0, 0);
		assertEquals(1, teoe.size());
		FakeDriver first = teoe.getFirst();
		assertSame(first, runner.activeDriver());

		engine = ElytraEngine.BARITONE; // cambiato in volo
		runner.tick(DimKey.NETHER, 0, 500);
		runner.tick(DimKey.NETHER, 0, 1000); // primo goal raggiunto
		runner.tick(DimKey.NETHER, 0, 1000); // secondo goal: stesso driver
		assertSame(first, runner.activeDriver(), "a navigazione attiva il motore non cambia");
		assertEquals(List.of("start 0 1000", "tick", "tick", "start 0 2000", "tick"), first.calls);
		assertTrue(baritone.created.isEmpty());

		queues.pause();
		runner.tick(DimKey.NETHER, 0, 1000);
		assertEquals(1, first.count("cancel"), "la pausa ferma il pilota della mod");
		queues.resume(DimKey.NETHER);
		runner.tick(DimKey.NETHER, 0, 1000);
		assertEquals(1, baritone.created.size(), "alla ripresa vola Baritone");
		assertSame(baritone.created.getFirst(), runner.activeDriver());
		assertEquals(List.of("start 0 2000", "tick"), baritone.created.getFirst().calls);
		assertEquals(1, releases);

		// e tornando a TEOE, alla ripresa dopo vola di nuovo la mod
		engine = ElytraEngine.TEOE;
		queues.pause();
		runner.tick(DimKey.NETHER, 0, 1000);
		assertEquals(1, baritone.created.getFirst().count("cancel"));
		queues.resume(DimKey.NETHER);
		runner.tick(DimKey.NETHER, 0, 1000);
		assertEquals(2, teoe.size());
		assertSame(teoe.get(1), runner.activeDriver());
	}
}
