package com.teoe.map.checkpoint;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.action.PointContext;
import com.teoe.map.core.CellState;
import com.teoe.map.core.DimKey;
import com.teoe.map.core.WorldId;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

class CheckpointLayerTest {
	private static final WorldId WORLD = WorldId.ofSingleplayer("test");
	private static final MapView OVERWORLD = new MapView("ow", Component.literal("OW"), DimKey.OVERWORLD, List.of());
	private static final MapView NETHER = new MapView("nether", Component.literal("N"), DimKey.NETHER, List.of());
	private static final Set<DimKey> OVERLAY = Set.of(DimKey.OVERWORLD, DimKey.NETHER);

	private static Checkpoint cp(String name, DimKey dim, int x, int z) {
		return new Checkpoint(UUID.randomUUID(), name, 0xFFFF0000, dim, x, z, 0);
	}

	/** 200×200 px, 4 px per chunk, centro (0, 0): il chunk c sta in 100 + 4c. */
	private static Camera camera() {
		Camera cam = new Camera();
		cam.setViewport(200, 200, 1);
		cam.setPixelsPerChunk(4);
		cam.centerOn(0, 0);
		return cam;
	}

	private static PointContext point(DimKey viewDim, Set<DimKey> dataDims, int cx, int cz) {
		return new PointContext(WORLD, viewDim, dataDims, cx * 16 + 8, cz * 16 + 8,
				CellState.EMPTY, null);
	}

	@Test
	void netherCheckpointIsDrawnTimesEightInOverworldSpace() {
		// Chunk Nether (10, -3), blocco al centro (168, -40): copre i chunk OW 80..87 × -24..-17, centro (84, -20).
		Checkpoint nether = cp("Portale", DimKey.NETHER, 168, -40);
		assertArrayEquals(new double[] {84, -20}, CheckpointLayer.viewPos(OVERWORLD, nether));
		assertArrayEquals(new double[] {10.5, -2.5}, CheckpointLayer.viewPos(NETHER, nether));
		Checkpoint ow = cp("Base", DimKey.OVERWORLD, 168, -40);
		assertArrayEquals(new double[] {10.5, -2.5}, CheckpointLayer.viewPos(OVERWORLD, ow));
		assertNull(CheckpointLayer.viewPos(OVERWORLD, cp("End", DimKey.END, 0, 0)));
	}

	@Test
	void hitTestUsesASixPixelRadiusAndPrefersTheNearest() {
		Camera cam = camera();
		Checkpoint nether = cp("Nether", DimKey.NETHER, 168, -40); // schermo (436, 20): fuori dal viewport
		Checkpoint a = cp("A", DimKey.OVERWORLD, 8, 8); // chunk (0.5, 0.5) → schermo (102, 102)
		Checkpoint b = cp("B", DimKey.OVERWORLD, 24, 8); // chunk (1.5, 0.5) → schermo (106, 102)
		List<Checkpoint> all = List.of(nether, a, b);

		assertSame(nether, CheckpointLayer.hitTest(all, OVERWORLD, cam, 436 + 4, 20 + 4)); // 5,66 px
		assertNull(CheckpointLayer.hitTest(all, OVERWORLD, cam, 436 + 5, 20 + 5)); // 7,07 px
		assertSame(a, CheckpointLayer.hitTest(all, OVERWORLD, cam, 101, 102));
		assertSame(b, CheckpointLayer.hitTest(all, OVERWORLD, cam, 105, 102));
		// A pari distanza vince quello disegnato sopra (l'ultimo della lista).
		assertSame(b, CheckpointLayer.hitTest(all, OVERWORLD, cam, 104, 102));
		assertNull(CheckpointLayer.hitTest(all, OVERWORLD, cam, 102, 109));
		// Nella vista Nether lo stesso checkpoint Nether sta in (100 + 4·10.5, 100 − 4·2.5) = (142, 90).
		assertSame(nether, CheckpointLayer.hitTest(List.of(nether), NETHER, cam, 142, 90));
	}

	@Test
	void tooltipShowsNameAndCoordinates() {
		Checkpoint nether = cp("Portale", DimKey.NETHER, 168, -40);
		List<String> lines = CheckpointLayer.tooltipLines(nether, OVERWORLD);
		assertEquals(3, lines.size());
		assertEquals("Portale", lines.get(0));
		assertTrue(lines.get(1).endsWith("X 168  Z -40"), lines.get(1));
		assertTrue(lines.get(2).endsWith("X 1344  Z -320"), lines.get(2));
		assertEquals(2, CheckpointLayer.tooltipLines(nether, NETHER).size());
	}

	/** WP-50: con <i>Nascondi coordinate</i> nessuna riga del tooltip ha coordinate; il nome resta. */
	@Test
	void tooltipHidesCoordinatesWhenAsked() {
		Checkpoint nether = cp("Portale", DimKey.NETHER, 168, -40);
		List<String> lines = CheckpointLayer.tooltipLines(nether, OVERWORLD, true);
		assertEquals(3, lines.size());
		assertEquals("Portale", lines.get(0));
		assertTrue(lines.get(1).endsWith("X ???  Z ???"), lines.get(1));
		assertTrue(lines.get(2).endsWith("X ???  Z ???"), lines.get(2));
		for (String l : lines.subList(1, 3)) {
			assertFalse(l.matches(".*\\d.*"), l);
		}
		assertEquals(CheckpointLayer.tooltipLines(nether, OVERWORLD), CheckpointLayer.tooltipLines(nether, OVERWORLD,
				false), "senza client l'opzione vale spenta");
		assertTrue(CheckpointLayer.tooltipLines(nether, OVERWORLD, false).get(2).endsWith("X 1344  Z -320"));
	}

	/** WP-50: la riga della posizione della schermata del checkpoint con le coordinate nascoste. */
	@Test
	void editScreenPositionHidesCoordinatesWhenAsked() {
		TranslatableContents shown = (TranslatableContents) CheckpointEditScreen.positionText(DimKey.NETHER, 168, -40,
				false).getContents();
		assertEquals("teoe_map.checkpoint.position", shown.getKey());
		assertEquals(List.of("168", "-40"), List.of(shown.getArgs()).subList(1, 3));
		TranslatableContents hidden = (TranslatableContents) CheckpointEditScreen.positionText(DimKey.NETHER, 168, -40,
				true).getContents();
		assertEquals(List.of("???", "???"), List.of(hidden.getArgs()).subList(1, 3));
	}

	@Test
	void labelsDoNotOverlap() {
		List<int[]> taken = List.of(new int[] {0, 0, 10, 10});
		assertTrue(CheckpointLayer.overlapsAny(new int[] {9, 9, 20, 20}, taken));
		assertFalse(CheckpointLayer.overlapsAny(new int[] {10, 0, 20, 10}, taken));
		assertFalse(CheckpointLayer.overlapsAny(new int[] {0, 10, 10, 20}, taken));
	}

	@Test
	void createdCheckpointUsesTheChosenDimension() {
		// Overlay: punto nel chunk OW (100, -3) = blocco (1608, -40); nel Nether (201, -5).
		PointContext overlay = point(DimKey.OVERWORLD, OVERLAY, 100, -3);
		assertEquals(List.of(DimKey.OVERWORLD, DimKey.NETHER), CheckpointEditScreen.dimChoices(overlay));
		UUID id = UUID.randomUUID();
		Checkpoint inNether = CheckpointEditScreen.build(overlay, null, DimKey.NETHER, "  Portale ", 0xFF00FF00, id, 42);
		assertEquals(new Checkpoint(id, "Portale", 0xFF00FF00, DimKey.NETHER, 201, -5, 42), inNether);
		Checkpoint inOw = CheckpointEditScreen.build(overlay, null, DimKey.OVERWORLD, "Base", 0xFF00FF00, id, 42);
		assertEquals(1608, inOw.blockX());
		assertEquals(-40, inOw.blockZ());
		// Il checkpoint Nether ricade nel chunk OW cliccato (nella cella Nether 8×8 che lo contiene).
		double[] pos = CheckpointLayer.viewPos(OVERWORLD, inNether);
		assertTrue(pos[0] >= 96 && pos[0] < 104 && pos[1] >= -8 && pos[1] < 0, pos[0] + ", " + pos[1]);

		// Viste di una sola dimensione: la dimensione è quella della vista.
		assertEquals(List.of(DimKey.NETHER), CheckpointEditScreen.dimChoices(point(DimKey.NETHER,
				Set.of(DimKey.NETHER), 0, 0)));
		assertEquals(List.of(DimKey.OVERWORLD), CheckpointEditScreen.dimChoices(point(DimKey.OVERWORLD,
				Set.of(DimKey.OVERWORLD), 0, 0)));

		// Modifica: cambiano solo nome e colore.
		Checkpoint edited = CheckpointEditScreen.build(null, inNether, DimKey.OVERWORLD, "Nuovo", 0xFF0000FF,
				UUID.randomUUID(), 99);
		assertEquals(new Checkpoint(id, "Nuovo", 0xFF0000FF, DimKey.NETHER, 201, -5, 42), edited);
	}

	@Test
	void hexOfOmitsOpaqueAlpha() {
		assertEquals("#E53935", CheckpointEditScreen.hexOf(0xFFE53935));
		assertEquals("#80123456", CheckpointEditScreen.hexOf(0x80123456));
	}
}
