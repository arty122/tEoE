package com.teoe.map.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teoe.map.action.MapMessages;
import com.teoe.map.core.BlockXZ;
import com.teoe.map.core.DimKey;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

/**
 * <i>Nascondi coordinate</i> nei testi della navigazione (WP-50, WP-61): tooltip dei goal, etichette mostrate, messaggio
 * del salto e centro della spirale. Le coordinate vere restano nelle azioni.
 */
class NavHideCoordsTest {
	/** Lo spazio dell'overlay è quello dell'Overworld. */
	private static final MapView OVERLAY = new MapView("overlay", Component.literal("O"), DimKey.OVERWORLD,
			List.of());
	private static final Set<DimKey> BOTH = Set.of(DimKey.OVERWORLD, DimKey.NETHER);

	private static Camera camera() {
		Camera cam = new Camera();
		cam.setViewport(200, 200, 1);
		cam.setPixelsPerChunk(4);
		cam.centerOn(0, 0);
		return cam;
	}

	private static NavLayer.Marker netherGoal(String label) {
		NavTask task = NavTask.create(NavTask.Kind.GOTO, DimKey.NETHER, NavTask.Mode.ELYTRA, label,
				List.of(new BlockXZ(16, -24)));
		NavQueues queues = new NavQueues();
		queues.get(DimKey.NETHER).enqueue(task);
		List<NavLayer.Marker> m = NavLayer.place(queues, BOTH, OVERLAY, camera());
		assertEquals(1, m.size());
		return m.getFirst();
	}

	@Test
	void goalTooltipHasNoCoordinatesWhenHidden() {
		NavLayer.Marker m = netherGoal("Vai a 16 -24");
		List<String> hidden = NavLayer.tooltipLines(m, true, Double.NaN);
		assertEquals(2, hidden.size());
		for (String line : hidden) {
			assertFalse(line.contains("16") || line.contains("-24"), line);
		}
		assertTrue(hidden.get(1).endsWith("X ???  Z ???"), hidden.get(1));

		List<String> shown = NavLayer.tooltipLines(m, false, Double.NaN);
		assertTrue(shown.get(1).endsWith("X 16  Z -24"), shown.get(1));
		assertEquals(shown, NavLayer.tooltipLines(m, MapMessages.coordsHidden(), Double.NaN),
				"senza client l'opzione vale spenta");
	}

	/** WP-67: la distanza rimanente resta con le coordinate nascoste, perché è relativa. */
	@Test
	void theRemainingDistanceStaysWhenCoordinatesAreHidden() {
		NavTask spiral = NavTask.create(NavTask.Kind.SPIRAL, DimKey.NETHER, NavTask.Mode.ELYTRA,
				"Spirale da 16 -24 (5 giri)", List.of(new BlockXZ(16, -24), new BlockXZ(1016, -24)));
		NavQueues queues = new NavQueues();
		queues.get(DimKey.NETHER).enqueue(spiral);
		NavLayer layer = new NavLayer(BOTH);
		NavLayer.Marker m = NavLayer.place(queues, BOTH, OVERLAY, camera()).getFirst();
		double remaining = layer.tooltipRemaining(m, queues, DimKey.NETHER, null);
		assertEquals(1000, remaining, 1e-9);

		List<String> hidden = NavLayer.tooltipLines(m, true, remaining);
		List<String> shown = NavLayer.tooltipLines(m, false, remaining);
		assertEquals(3, hidden.size(), hidden.toString());
		assertTrue(hidden.get(1).endsWith("X ???  Z ???"), hidden.get(1));
		assertEquals(shown.get(2), hidden.get(2), "la terza riga non cambia");
		// La distanza non passa da CoordText: gli argomenti sono quelli veri.
		Component line = NavLayer.remainingLine(remaining);
		assertEquals(List.of(1L, 0L), args((Component) args(line).getFirst()));
	}

	/** WP-61: la prima riga ha coordinate solo in un'etichetta dell'API, mascherata come negli altri testi. */
	@Test
	void ownLabelOnTheFirstLineIsMaskedAndTheCountStays() {
		NavLayer.Marker m = netherGoal("Base 16 -24 livello 3");
		assertEquals("Base ??? ??? livello 3", NavLayer.tooltipLines(m, true, Double.NaN).getFirst());
		assertEquals("Base 16 -24 livello 3", NavLayer.tooltipLines(m, false, Double.NaN).getFirst());

		NavTask spiral = NavTask.create(NavTask.Kind.SPIRAL, DimKey.NETHER, NavTask.Mode.ELYTRA,
				"Spirale da 1200 -340 (5 giri)", List.of(new BlockXZ(1200, -340), new BlockXZ(1300, -340)));
		assertEquals("Spirale 2/2", NavLayer.actionLine(spiral, 1, true, "Spirale", ""), "x/y non sono coordinate");
	}

	@Test
	void shownLabelMasksOnlyOnScreen() {
		NavTask task = netherGoal("Vai a 16 -24").ref().task();
		assertEquals("Vai a ??? ???", Navigation.shownLabel(task, true));
		assertEquals("Vai a 16 -24", Navigation.shownLabel(task, false));
		assertEquals("Vai a 16 -24", task.label(), "l'etichetta salvata non cambia");
		assertEquals("Vai a 16 -24", Navigation.shownLabel(task), "senza client l'opzione vale spenta");
	}

	@Test
	void skippedMessageAndSpiralCenterHideCoordinates() {
		BlockXZ goal = new BlockXZ(1200, -340);
		assertEquals(List.of("1200", "-340"), args(Navigation.skipped(goal, false)));
		assertEquals(List.of("???", "???"), args(Navigation.skipped(goal, true)));
		assertEquals(List.of("1200", "-340"), args(SpiralScreen.centerText(DimKey.NETHER, goal, false)).subList(1, 3));
		assertEquals(List.of("???", "???"), args(SpiralScreen.centerText(DimKey.NETHER, goal, true)).subList(1, 3));
	}

	private static List<Object> args(Component c) {
		return List.of(((TranslatableContents) c.getContents()).getArgs());
	}
}
