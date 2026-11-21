package com.teoe.map.pin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.action.PointContext;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.storage.IoExecutor;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Le voci del menu dei pin (WP-79): stesse funzioni e stessi messaggi della rotellina ({@code NavQuickClickTest}),
 * disponibilità sul punto e sul pin.
 */
class PinActionsTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");

	@TempDir
	Path dir;
	private final IoExecutor io = new IoExecutor();

	@AfterEach
	void tearDown() {
		io.close();
	}

	private PinStore loaded() throws Exception {
		PinStore s = PinStore.open(WORLD, dir, io, Runnable::run);
		s.loaded().get(5, TimeUnit.SECONDS);
		return s;
	}

	private static PointContext point(int x, int z, @Nullable Pin pin) {
		return new PointContext(WORLD, DimKey.NETHER, Set.of(DimKey.NETHER), Math.floorDiv(x, 16) * 16 + 8,
				Math.floorDiv(z, 16) * 16 + 8, CellState.OLD, null, pin, x, z);
	}

	private static String key(Component c) {
		return ((TranslatableContents) c.getContents()).getKey();
	}

	@Test
	void addAndRemoveFromTheMenu() throws Exception {
		PinStore store = loaded();
		List<PinActions.Result> results = new ArrayList<>();
		PinActions.Add add = new PinActions.Add(() -> store, () -> DimKey.OVERWORLD, () -> 42L, results::add);
		PinActions.Remove remove = new PinActions.Remove(() -> store, results::add);

		PointContext empty = point(-7, 300, null);
		assertTrue(add.isAvailable(empty));
		assertFalse(remove.isAvailable(empty));
		add.execute(empty);
		Pin p = store.all().getFirst();
		assertEquals(new Pin(p.id(), DimKey.NETHER, -7, 300, 42L, null, null, null), p, "blocco esatto, vista Nether");

		PointContext onPin = point(-7, 300, p);
		assertFalse(add.isAvailable(onPin), "sopra un pin non se ne aggiunge un altro");
		assertTrue(remove.isAvailable(onPin));
		remove.execute(onPin);
		assertEquals(List.of(), store.all());
		remove.execute(onPin);
		assertEquals(List.of(PinActions.Result.ADDED, PinActions.Result.REMOVED, PinActions.Result.GONE), results);
		assertEquals("teoe_map.action.pin_add", key(add.label(empty)));
		assertEquals("teoe_map.action.pin_remove", key(remove.label(onPin)));

		// Senza sessione: errore.
		List<PinActions.Result> none = new ArrayList<>();
		new PinActions.Add(() -> null, () -> DimKey.NETHER, () -> 0L, none::add).execute(empty);
		new PinActions.Remove(() -> null, none::add).execute(onPin);
		assertEquals(List.of(PinActions.Result.NO_SESSION, PinActions.Result.NO_SESSION), none);
	}

	@Test
	void confirmationsInTheActionBarErrorsInChat() {
		for (PinActions.Result r : PinActions.Result.values()) {
			List<String> info = new ArrayList<>();
			List<String> error = new ArrayList<>();
			PinActions.report(r, c -> info.add(key(c)), c -> error.add(key(c)));
			switch (r) {
				case ADDED -> assertEquals(List.of("teoe_map.pin.added"), info);
				case REMOVED -> assertEquals(List.of("teoe_map.pin.removed"), info);
				case GONE -> assertEquals(List.of(), info);
				case NO_DIMENSION -> assertEquals(List.of("teoe_map.pin.no_dimension"), error);
				case NO_SESSION -> assertEquals(List.of("teoe_map.pin.no_session"), error);
				case NOT_LOADED -> assertEquals(List.of("teoe_map.pin.not_loaded"), error);
			}
			assertEquals(r == PinActions.Result.GONE ? 0 : 1, info.size() + error.size(), r.name());
		}
	}

	@Test
	void targetInTheOverlayFollowsThePlayer() {
		Set<DimKey> overlay = Set.of(DimKey.OVERWORLD, DimKey.NETHER);
		PointContext ctx = new PointContext(WORLD, DimKey.OVERWORLD, overlay, 8, 8, CellState.OLD, null, null, -9, 17);
		assertEquals(new PinActions.Target(DimKey.OVERWORLD, -9, 17), PinActions.target(ctx, DimKey.OVERWORLD));
		assertEquals(new PinActions.Target(DimKey.NETHER, -2, 2), PinActions.target(ctx, DimKey.NETHER));
		assertEquals(null, PinActions.target(ctx, DimKey.END));
		assertEquals(null, PinActions.target(ctx, null));
	}
}
