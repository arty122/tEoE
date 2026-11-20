package com.teoe.map.action;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;

import net.minecraft.network.chat.Component;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

class ActionRegistryTest {
	static final WorldId WORLD = WorldId.ofSingleplayer("test");

	static PointContext point(DimKey viewDim, Set<DimKey> dataDims, int x, int z, CellState state) {
		return new PointContext(WORLD, viewDim, dataDims, x, z, state, null);
	}

	/** Un'azione finta: id, ordine e condizione di disponibilità. */
	record Fake(String id, int order, Predicate<PointContext> available) implements MapAction<PointContext> {
		Fake(String id, int order) {
			this(id, order, ctx -> true);
		}

		@Override
		public Component label(PointContext ctx) {
			throw new UnsupportedOperationException();
		}

		@Override
		public boolean isAvailable(PointContext ctx) {
			return available.test(ctx);
		}

		@Override
		public void execute(PointContext ctx) {
		}
	}

	private static List<String> ids(List<? extends MapAction<?>> actions) {
		return actions.stream().map(MapAction::id).toList();
	}

	@Test
	void sortsByOrderThenId() {
		ActionRegistry r = new ActionRegistry();
		r.registerPoint(new Fake("b:z", 0));
		r.registerPoint(new Fake("a:late", 10));
		r.registerPoint(new Fake("a:a", 0));
		r.registerPoint(new Fake("z:first", -5));
		assertEquals(List.of("z:first", "a:a", "b:z", "a:late"), ids(r.pointActions()));
		PointContext ctx = point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 8, 8, CellState.NEW);
		assertEquals(List.of("z:first", "a:a", "b:z", "a:late"), ids(r.available(ctx)));
	}

	@Test
	void filtersByAvailabilityAndContext() {
		ActionRegistry r = new ActionRegistry();
		r.registerPoint(new Fake("t:always", 0));
		r.registerPoint(new Fake("t:only_new", 1, ctx -> ctx.state() == CellState.NEW));
		r.registerPoint(new Fake("t:only_nether", 2, ctx -> ctx.viewDim().isNether()));
		r.registerPoint(new Fake("t:never", 3, ctx -> false));
		r.registerPoint(new Fake("t:throws", 4, ctx -> {
			throw new IllegalStateException("prova");
		}));

		assertEquals(List.of("t:always", "t:only_new"),
				ids(r.available(point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD), 0, 0, CellState.NEW))));
		assertEquals(List.of("t:always", "t:only_nether"),
				ids(r.available(point(DimKey.NETHER, Set.of(DimKey.NETHER), 0, 0, CellState.OLD))));
		// Il registro resta completo: il filtro non rimuove nulla.
		assertEquals(5, r.pointActions().size());
	}

	@Test
	void pointAndAreaAreSeparate() {
		ActionRegistry r = new ActionRegistry();
		r.registerPoint(new Fake("t:p", 0));
		assertTrue(r.areaActions().isEmpty());
		r.registerArea(new MapAction<>() {
			@Override
			public String id() {
				return "t:p"; // stesso id ammesso: è un'altra lista
			}

			@Override
			public Component label(AreaContext ctx) {
				throw new UnsupportedOperationException();
			}

			@Override
			public void execute(AreaContext ctx) {
			}
		});
		assertEquals(List.of("t:p"), ids(r.areaActions()));
	}

	@Test
	void rejectsDuplicateAndBlankIds() {
		ActionRegistry r = new ActionRegistry();
		r.registerPoint(new Fake("t:x", 0));
		assertThrows(IllegalArgumentException.class, () -> r.registerPoint(new Fake("t:x", 5)));
		assertThrows(IllegalArgumentException.class, () -> r.registerPoint(new Fake(" ", 0)));
		assertThrows(NullPointerException.class, () -> r.registerPoint(null));
		assertEquals(1, r.pointActions().size());
	}

	@Test
	void pointContextConvertsBetweenDimensions() {
		PointContext ow = point(DimKey.OVERWORLD, Set.of(DimKey.OVERWORLD, DimKey.NETHER), -9, 800, CellState.EMPTY);
		assertEquals(new BlockXZ(-9, 800), ow.in(DimKey.OVERWORLD));
		assertEquals(new BlockXZ(-2, 100), ow.in(DimKey.NETHER)); // floorDiv
		assertTrue(ow.shows(DimKey.NETHER));

		PointContext nether = point(DimKey.NETHER, Set.of(DimKey.NETHER), -3, 5, CellState.EMPTY);
		assertEquals(new BlockXZ(-24, 40), nether.in(DimKey.OVERWORLD));
		assertThrows(IllegalArgumentException.class, () -> nether.in(DimKey.END));
	}
}
